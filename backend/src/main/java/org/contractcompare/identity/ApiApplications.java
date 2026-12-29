package org.contractcompare.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.contractcompare.common.AppException;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ApiApplications {
    public static final Set<String> SCOPES =
            Set.of(
                    "files:write",
                    "files:read",
                    "comparisons:write",
                    "comparisons:read",
                    "reports:read",
                    "resources:delete");

    public record Grant(String username, String id, Set<String> scopes) {}

    public record Create(
            String name,
            List<String> scopes,
            Integer validDays,
            Integer readPerMinute,
            Integer writePerMinute,
            Integer activeLimit) {}

    public record Issued(
            String applicationId,
            String keyId,
            String apiKey,
            String expiresAt,
            List<String> scopes) {}

    private final JdbcClient db;
    private final Users users;
    private final SecureRandom random = new SecureRandom();

    public ApiApplications(JdbcClient db, Users users) {
        this.db = db;
        this.users = users;
    }

    public List<Map<String, Object>> list(Users.User actor) {
        users.requireAdmin(actor);
        return db.sql(
                        "SELECT u.id,u.display_name AS name,u.enabled,u.created_at,a.read_per_minute,a.write_per_minute,a.active_limit FROM api_application a JOIN app_user u ON u.id=a.id ORDER BY u.created_at DESC")
                .query(new ColumnMapRowMapper())
                .list();
    }

    @Transactional
    public Issued create(Users.User actor, Create body) {
        users.requireAdmin(actor);
        if (body.name() == null || body.name().isBlank() || body.name().length() > 100)
            throw new AppException(400, "INVALID_NAME", "应用名称为必填，最多 100 字符");
        String id = UUID.randomUUID().toString();
        db.sql(
                        "INSERT INTO app_user(id,username,display_name,password_hash,role,must_change_password) VALUES(?,?,?,'!','APP',FALSE)")
                .params(id, "app_" + id, body.name())
                .update();
        db.sql(
                        "INSERT INTO api_application(id,created_by,read_per_minute,write_per_minute,active_limit) VALUES(?,?,?,?,?)")
                .params(
                        id,
                        actor.id(),
                        limit(body.readPerMinute(), 60, 10000),
                        limit(body.writePerMinute(), 20, 1000),
                        limit(body.activeLimit(), 5, 50))
                .update();
        users.audit(actor.id(), "APPLICATION_CREATE", id);
        return issue(actor, id, body.scopes(), body.validDays());
    }

    private int limit(Integer value, int fallback, int max) {
        int n = value == null ? fallback : value;
        if (n < 1 || n > max) throw new AppException(400, "INVALID_LIMIT", "配额超出允许范围");
        return n;
    }

    private void requireApplication(String id) {
        if (db.sql("SELECT COUNT(*) FROM api_application WHERE id=?")
                        .param(id)
                        .query(Long.class)
                        .single()
                != 1) throw AppException.notFound();
    }

    @Transactional
    public Issued rotate(Users.User actor, String id, List<String> scopes, Integer days) {
        users.requireAdmin(actor);
        requireApplication(id);
        db.sql("SELECT id FROM app_user WHERE id=? FOR UPDATE")
                .param(id)
                .query(String.class)
                .single();
        db.sql("UPDATE api_key SET revoked=TRUE WHERE application_id=?").param(id).update();
        return issue(actor, id, scopes, days);
    }

    private Issued issue(Users.User actor, String id, List<String> scopes, Integer days) {
        if (scopes == null || scopes.isEmpty() || !SCOPES.containsAll(scopes))
            throw new AppException(400, "INVALID_SCOPES", "请选择有效的 API 权限范围");
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String key = "cc_" + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        String keyId = UUID.randomUUID().toString();
        Instant expires = Instant.now().plusSeconds(limit(days, 90, 365) * 86400L);
        List<String> ordered = scopes.stream().distinct().sorted().toList();
        db.sql(
                        "INSERT INTO api_key(id,application_id,key_hash,prefix,scopes,expires_at) VALUES(?,?,?,?,?,?)")
                .params(
                        keyId,
                        id,
                        hash(key),
                        key.substring(0, 11),
                        String.join(" ", ordered),
                        Timestamp.from(expires))
                .update();
        users.audit(actor.id(), "API_KEY_ISSUE", keyId);
        return new Issued(id, keyId, key, expires.toString(), ordered);
    }

    @Transactional
    public void enabled(Users.User actor, String id, boolean enabled) {
        users.requireAdmin(actor);
        requireApplication(id);
        db.sql("UPDATE app_user SET enabled=?,security_version=security_version+1 WHERE id=?")
                .params(enabled, id)
                .update();
        if (!enabled)
            db.sql(
                            "UPDATE comparison_task SET status=IF(status='QUEUED','CANCELED','CANCEL_REQUESTED'),completed_at=IF(status='CANCELED',CURRENT_TIMESTAMP(6),completed_at) WHERE owner_id=? AND status IN ('QUEUED','RUNNING')")
                    .param(id)
                    .update();
        users.audit(actor.id(), enabled ? "APPLICATION_ENABLE" : "APPLICATION_DISABLE", id);
    }

    public List<Map<String, Object>> keys(Users.User actor, String id) {
        users.requireAdmin(actor);
        requireApplication(id);
        return db.sql(
                        "SELECT id,prefix,scopes,expires_at,revoked,created_at FROM api_key WHERE application_id=? ORDER BY created_at DESC")
                .param(id)
                .query(new ColumnMapRowMapper())
                .list();
    }

    @Transactional
    public void revoke(Users.User actor, String id, String key) {
        users.requireAdmin(actor);
        if (db.sql("UPDATE api_key SET revoked=TRUE WHERE id=? AND application_id=?")
                        .params(key, id)
                        .update()
                != 1) throw AppException.notFound();
        users.audit(actor.id(), "API_KEY_REVOKE", key);
    }

    @Transactional
    public Grant authenticate(String raw, String scope, boolean write) {
        if (raw.length() > 128 || !raw.startsWith("cc_"))
            throw new AppException(401, "INVALID_API_KEY", "应用凭据无效");
        var row =
                db.sql(
                                """
            SELECT u.id,u.username,k.scopes,a.read_per_minute,a.write_per_minute FROM api_key k
            JOIN api_application a ON a.id=k.application_id JOIN app_user u ON u.id=a.id
            WHERE k.key_hash=? AND k.revoked=FALSE AND k.expires_at>CURRENT_TIMESTAMP(6) AND u.enabled=TRUE
            FOR UPDATE
            """)
                        .param(hash(raw))
                        .query(new ColumnMapRowMapper())
                        .optional()
                        .orElseThrow(
                                () -> new AppException(401, "INVALID_API_KEY", "应用凭据无效、已撤销或已到期"));
        var scopes = Set.of(((String) row.get("scopes")).split(" "));
        if (scope == null || !scopes.contains(scope))
            throw new AppException(403, "INSUFFICIENT_SCOPE", "应用无此接口权限");
        long window =
                db.sql("SELECT FLOOR(UNIX_TIMESTAMP(CURRENT_TIMESTAMP)/60)")
                        .query(Long.class)
                        .single();
        String id = (String) row.get("id"), category = write ? "WRITE" : "READ";
        db.sql(
                        "INSERT INTO rate_bucket(subject_id,window_id,category,count) VALUES(?,?,?,1) ON DUPLICATE KEY UPDATE count=count+1")
                .params(id, window, category)
                .update();
        int count =
                db.sql(
                                "SELECT count FROM rate_bucket WHERE subject_id=? AND window_id=? AND category=?")
                        .params(id, window, category)
                        .query(Integer.class)
                        .single();
        if (count > ((Number) row.get(write ? "write_per_minute" : "read_per_minute")).intValue())
            throw new AppException(429, "RATE_LIMIT", "应用调用频率超限，请稍后重试");
        return new Grant((String) row.get("username"), id, scopes);
    }

    private String hash(String key) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
