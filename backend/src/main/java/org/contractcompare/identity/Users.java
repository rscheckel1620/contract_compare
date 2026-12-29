package org.contractcompare.identity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.contractcompare.common.AppException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Users implements UserDetailsService {
    public record User(
            String id,
            String username,
            String displayName,
            String role,
            boolean enabled,
            boolean mustChangePassword,
            long securityVersion,
            String passwordHash,
            Instant lockedUntil,
            String authSource) {}

    public record View(
            String id,
            String username,
            String displayName,
            String role,
            boolean enabled,
            boolean mustChangePassword,
            String authSource) {}

    private final JdbcClient db;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);

    public Users(JdbcClient db) {
        this.db = db;
    }

    public BCryptPasswordEncoder encoder() {
        return encoder;
    }

    public User byName(String name) {
        return db.sql("SELECT * FROM app_user WHERE username=?")
                .param(name)
                .query(
                        (r, n) ->
                                new User(
                                        r.getString("id"),
                                        r.getString("username"),
                                        r.getString("display_name"),
                                        r.getString("role"),
                                        r.getBoolean("enabled"),
                                        r.getBoolean("must_change_password"),
                                        r.getLong("security_version"),
                                        r.getString("password_hash"),
                                        r.getTimestamp("locked_until") == null
                                                ? null
                                                : r.getTimestamp("locked_until").toInstant(),
                                        r.getString("auth_source")))
                .optional()
                .orElseThrow(() -> new UsernameNotFoundException("Invalid credentials"));
    }

    public View view(User u) {
        return new View(
                u.id(),
                u.username(),
                u.displayName(),
                u.role(),
                u.enabled(),
                u.mustChangePassword(),
                u.authSource());
    }

    @Override
    public UserDetails loadUserByUsername(String name) {
        User u = byName(name);
        if (u.role().equals("APP") || !u.authSource().equals("LOCAL"))
            throw new UsernameNotFoundException("Invalid credentials");
        return org.springframework.security.core.userdetails.User.withUsername(u.username())
                .password(u.passwordHash())
                .roles(u.role())
                .disabled(!u.enabled())
                .accountLocked(u.lockedUntil() != null && u.lockedUntil().isAfter(Instant.now()))
                .build();
    }

    public void audit(String actor, String action, String target) {
        db.sql(
                        "INSERT INTO audit_event(actor_id,action,target_id,request_id,source_ip) VALUES(?,?,?,?,?)")
                .params(
                        actor,
                        action,
                        target,
                        org.contractcompare.common.RequestAudit.requestId(),
                        org.contractcompare.common.RequestAudit.sourceIp())
                .update();
    }

    public void loginFailed(String username) {
        db.sql(
                        """
            UPDATE app_user SET
            failed_logins=IF(locked_until IS NOT NULL AND locked_until<CURRENT_TIMESTAMP(6),1,failed_logins+1),
            locked_until=IF(failed_logins>=5,DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 15 MINUTE),NULL)
            WHERE username=?
            """)
                .param(username)
                .update();
    }

    public void loginSucceeded(User user) {
        db.sql("UPDATE app_user SET failed_logins=0,locked_until=NULL WHERE id=?")
                .param(user.id())
                .update();
        audit(user.id(), "LOGIN", user.id());
    }

    public void requireAdmin(User user) {
        if (!user.role().equals("ADMIN")) throw new AppException(403, "FORBIDDEN", "需要管理员权限");
    }

    public List<View> list(User actor) {
        requireAdmin(actor);
        return db.sql(
                        "SELECT id,username,display_name,role,enabled,must_change_password,auth_source FROM app_user WHERE role<>'APP' ORDER BY created_at DESC LIMIT 500")
                .query(
                        (r, n) ->
                                new View(
                                        r.getString(1),
                                        r.getString(2),
                                        r.getString(3),
                                        r.getString(4),
                                        r.getBoolean(5),
                                        r.getBoolean(6),
                                        r.getString(7)))
                .list();
    }

    @Transactional
    public View create(User actor, String username, String displayName, String password) {
        requireAdmin(actor);
        validatePassword(password);
        if (username == null
                || !username.matches("[a-zA-Z0-9_.-]{3,64}")
                || displayName == null
                || displayName.isBlank()
                || displayName.length() > 100)
            throw new AppException(400, "INVALID_USER", "账号需为 3–64 位字母、数字、点、短横线或下划线；请填写显示名");
        String id = UUID.randomUUID().toString();
        try {
            db.sql(
                            "INSERT INTO app_user(id,username,display_name,password_hash,role) VALUES(?,?,?,?, 'USER')")
                    .params(id, username, displayName, encoder.encode(password))
                    .update();
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new AppException(409, "USERNAME_EXISTS", "账号已存在");
        }
        audit(actor.id(), "USER_CREATE", id);
        return view(byName(username));
    }

    @Transactional
    public void setEnabled(User actor, String id, boolean enabled) {
        requireAdmin(actor);
        guardLastAdmin(id, enabled, null);
        if (db.sql(
                                "UPDATE app_user SET enabled=?,security_version=security_version+1 WHERE id=? AND role<>'APP'")
                        .params(enabled, id)
                        .update()
                != 1) throw new AppException(404, "NOT_FOUND", "账号不存在");
        if (!enabled)
            db.sql(
                            "UPDATE comparison_task SET status=IF(status='QUEUED','CANCELED','CANCEL_REQUESTED'),completed_at=IF(status='CANCELED',CURRENT_TIMESTAMP(6),completed_at) WHERE owner_id=? AND status IN ('QUEUED','RUNNING')")
                    .param(id)
                    .update();
        audit(actor.id(), enabled ? "USER_ENABLE" : "USER_DISABLE", id);
    }

    private void guardLastAdmin(String id, Boolean enabled, String role) {
        var admins =
                db.sql(
                                "SELECT id FROM app_user WHERE role='ADMIN' AND enabled=TRUE ORDER BY id FOR UPDATE")
                        .query(String.class)
                        .list();
        if (admins.size() == 1
                && admins.contains(id)
                && (Boolean.FALSE.equals(enabled) || role != null && !role.equals("ADMIN")))
            throw new AppException(409, "LAST_ADMIN", "不能停用或降级最后一名可用超级管理员");
    }

    @Transactional
    public void role(User actor, String id, String role) {
        requireAdmin(actor);
        if (!List.of("ADMIN", "USER").contains(role == null ? "" : role))
            throw new AppException(400, "INVALID_ROLE", "角色不正确");
        guardLastAdmin(id, null, role);
        if (db.sql(
                                "UPDATE app_user SET role=?,security_version=security_version+1 WHERE id=? AND role<>'APP'")
                        .params(role, id)
                        .update()
                != 1) throw AppException.notFound();
        audit(actor.id(), "USER_ROLE_" + role, id);
    }

    @Transactional
    public void reset(User actor, String id, String password) {
        requireAdmin(actor);
        validatePassword(password);
        if (db.sql(
                                "UPDATE app_user SET password_hash=?,must_change_password=TRUE,security_version=security_version+1,failed_logins=0,locked_until=NULL WHERE id=? AND auth_source='LOCAL' AND role<>'APP'")
                        .params(encoder.encode(password), id)
                        .update()
                != 1)
            throw new AppException(409, "PASSWORD_RESET_UNAVAILABLE", "此账号不存在或密码由统一身份提供方管理");
        audit(actor.id(), "PASSWORD_RESET", id);
    }

    @Transactional
    public void changePassword(User actor, String oldPassword, String newPassword) {
        if (!actor.authSource().equals("LOCAL"))
            throw new AppException(403, "OIDC_PASSWORD_MANAGED", "请在统一身份提供方管理密码");
        validatePassword(newPassword);
        if (oldPassword == null || !encoder.matches(oldPassword, actor.passwordHash()))
            throw new AppException(400, "INVALID_PASSWORD", "当前密码不正确");
        if (oldPassword.equals(newPassword))
            throw new AppException(400, "PASSWORD_UNCHANGED", "新密码不能与原密码相同");
        db.sql(
                        "UPDATE app_user SET password_hash=?,must_change_password=FALSE,security_version=security_version+1 WHERE id=?")
                .params(encoder.encode(newPassword), actor.id())
                .update();
        audit(actor.id(), "PASSWORD_CHANGE", actor.id());
    }

    public static void validatePassword(String p) {
        if (p == null
                || p.length() < 12
                || p.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72
                || p.isBlank()
                || p.chars().distinct().count() < 4
                || List.of("password123456", "123456789012", "administrator", "qwerty12345678")
                        .contains(p.toLowerCase(java.util.Locale.ROOT)))
            throw new AppException(400, "WEAK_PASSWORD", "密码至少 12 位，UTF-8 编码不超过 72 字节");
    }
}
