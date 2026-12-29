package org.contractcompare.identity;

import java.net.URI;
import java.util.*;
import org.contractcompare.common.AppException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.*;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.core.oidc.user.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name = "app.role", havingValue = "api", matchIfMissing = true)
public class Oidc implements ClientRegistrationRepository {
    public record Configuration(
            boolean enabled,
            String displayName,
            String issuer,
            String clientId,
            String clientSecret,
            String admission,
            String groupClaim,
            List<String> allowedGroups) {}

    private final JdbcClient db;
    private final Users users;
    private final ConfigurationCipher cipher;
    private final String publicUrl;
    private final boolean allowHttp;
    private final org.springframework.transaction.support.TransactionTemplate tx;
    private volatile ClientRegistration cached;
    private volatile long cachedRevision = -1;

    public Oidc(
            JdbcClient db,
            Users users,
            ConfigurationCipher cipher,
            org.springframework.transaction.support.TransactionTemplate tx,
            @Value("${app.public-url:http://localhost:18120}") String publicUrl,
            @Value("${app.oidc.allow-http:false}") boolean allowHttp) {
        this.db = db;
        this.users = users;
        this.cipher = cipher;
        this.tx = tx;
        this.publicUrl = publicUrl.replaceAll("/$", "");
        this.allowHttp = allowHttp;
    }

    private Optional<Map<String, Object>> row() {
        return db.sql("SELECT * FROM oidc_configuration WHERE id=1")
                .query(new ColumnMapRowMapper())
                .optional();
    }

    public Map<String, Object> publicInfo() {
        var r = row();
        return r.isEmpty()
                ? Map.of("enabled", false)
                : Map.of(
                        "enabled",
                        r.get().get("enabled"),
                        "displayName",
                        r.get().get("display_name"));
    }

    public Map<String, Object> configuration(Users.User actor) {
        users.requireAdmin(actor);
        var r = row().orElseGet(HashMap::new);
        r.remove("encrypted_secret");
        r.put("callback", publicUrl + "/login/oauth2/code/organization");
        r.put("encryptionConfigured", cipher.configured());
        return r;
    }

    private String secret(Configuration c) {
        if (c.clientSecret() != null && !c.clientSecret().isBlank()) return c.clientSecret();
        return cipher.decrypt(
                (String)
                        row().orElseThrow(
                                        () ->
                                                new AppException(
                                                        400,
                                                        "CLIENT_SECRET_REQUIRED",
                                                        "首次配置需要 Client Secret"))
                                .get("encrypted_secret"));
    }

    private ClientRegistration registration(Configuration c, String secret) {
        try {
            URI uri = URI.create(c.issuer());
            if (uri.getHost() == null
                    || uri.getUserInfo() != null
                    || uri.getQuery() != null
                    || uri.getFragment() != null
                    || !(uri.getScheme().equals("https")
                            || allowHttp && uri.getScheme().equals("http")))
                throw new IllegalArgumentException();
            return ClientRegistrations.fromIssuerLocation(c.issuer())
                    .registrationId("organization")
                    .clientId(c.clientId())
                    .clientSecret(secret)
                    .scope("openid", "profile", "email")
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri(publicUrl + "/login/oauth2/code/organization")
                    .clientName(c.displayName())
                    .build();
        } catch (Exception e) {
            throw new AppException(
                    422, "OIDC_DISCOVERY_FAILED", "身份提供方发现失败，请核对 HTTPS Issuer、网络和发现文档");
        }
    }

    public Map<String, Object> test(Users.User actor, Configuration c) {
        users.requireAdmin(actor);
        validate(c);
        var registration = registration(c, secret(c));
        return Map.of(
                "issuer",
                registration.getProviderDetails().getIssuerUri(),
                "authorizationEndpoint",
                registration.getProviderDetails().getAuthorizationUri(),
                "callback",
                registration.getRedirectUri(),
                "discoveryReachable",
                true,
                "note",
                "仅验证发现文档；Client Secret 与登录准入需通过真实登录验证。");
    }

    private void validate(Configuration c) {
        if (c.issuer() == null
                || c.issuer().length() > 512
                || c.clientId() == null
                || c.clientId().isBlank()
                || c.clientId().length() > 255
                || c.displayName() == null
                || c.displayName().isBlank()
                || c.displayName().length() > 100
                || !Set.of("PREAUTHORIZED", "GROUPS")
                        .contains(c.admission() == null ? "" : c.admission()))
            throw new AppException(400, "INVALID_OIDC_CONFIGURATION", "请填写完整的身份提供方配置");
        if (c.admission().equals("GROUPS")
                && (c.groupClaim() == null
                        || !c.groupClaim().matches("[A-Za-z_][A-Za-z0-9_]{0,99}")
                        || c.allowedGroups() == null
                        || c.allowedGroups().isEmpty()
                        || c.allowedGroups().size() > 50
                        || c.allowedGroups().stream()
                                .anyMatch(
                                        g -> g.isBlank() || g.length() > 100 || g.contains("\n"))))
            throw new AppException(400, "INVALID_GROUP_POLICY", "受控首次创建需指定声明和非空组白名单");
    }

    @Transactional
    public void save(Users.User actor, Configuration c) {
        users.requireAdmin(actor);
        validate(c);
        String secret = secret(c);
        registration(c, secret);
        db.sql(
                        """
            INSERT INTO oidc_configuration(id,enabled,display_name,issuer,client_id,encrypted_secret,admission,group_claim,allowed_groups)
            VALUES(1,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE enabled=VALUES(enabled),display_name=VALUES(display_name),issuer=VALUES(issuer),client_id=VALUES(client_id),encrypted_secret=VALUES(encrypted_secret),admission=VALUES(admission),group_claim=VALUES(group_claim),allowed_groups=VALUES(allowed_groups),revision=revision+1
            """)
                .params(
                        c.enabled(),
                        c.displayName(),
                        c.issuer(),
                        c.clientId(),
                        cipher.encrypt(secret),
                        c.admission(),
                        c.groupClaim() == null ? "groups" : c.groupClaim(),
                        String.join(
                                "\n", c.allowedGroups() == null ? List.of() : c.allowedGroups()))
                .update();
        db.sql("UPDATE app_user SET security_version=security_version+1 WHERE auth_source='OIDC'")
                .update();
        users.audit(actor.id(), "OIDC_CONFIGURE", "organization");
        cachedRevision = -1;
    }

    @Override
    public ClientRegistration findByRegistrationId(String id) {
        if (!id.equals("organization")) return null;
        var optional = row();
        if (optional.isEmpty()) return null;
        var r = optional.get();
        if (!Boolean.TRUE.equals(r.get("enabled"))) return null;
        long revision = ((Number) r.get("revision")).longValue();
        if (cached != null && cachedRevision == revision) return cached;
        var c =
                new Configuration(
                        true,
                        (String) r.get("display_name"),
                        (String) r.get("issuer"),
                        (String) r.get("client_id"),
                        null,
                        (String) r.get("admission"),
                        (String) r.get("group_claim"),
                        List.of());
        var registration = registration(c, cipher.decrypt((String) r.get("encrypted_secret")));
        cached = registration;
        cachedRevision = revision;
        return registration;
    }

    public OidcUser load(OidcUserRequest request) {
        var verified = new OidcUserService().loadUser(request);
        try {
            return tx.execute(s -> bind(verified));
        } catch (AppException e) {
            throw new OAuth2AuthenticationException(
                    new OAuth2Error("access_denied"), "Identity is not admitted");
        }
    }

    // The configuration row serializes first-login provisioning across API replicas.
    @Transactional
    public OidcUser bind(OidcUser verified) {
        var cfg =
                db.sql("SELECT * FROM oidc_configuration WHERE id=1 AND enabled=TRUE FOR UPDATE")
                        .query(new ColumnMapRowMapper())
                        .optional()
                        .orElseThrow(() -> new AppException(403, "OIDC_DISABLED", "统一身份登录未启用"));
        String issuer = verified.getIssuer().toString(), subject = verified.getSubject();
        if (!issuer.equals(cfg.get("issuer")) || subject == null || subject.length() > 255)
            throw new AppException(403, "OIDC_NOT_ADMITTED", "外部身份未获准进入");
        var existing =
                db.sql(
                                "SELECT u.username FROM oidc_identity i JOIN app_user u ON u.id=i.user_id WHERE i.issuer=? AND i.subject=?")
                        .params(issuer, subject)
                        .query(String.class)
                        .optional();
        String username;
        if (existing.isPresent()) username = existing.get();
        else {
            if (!cfg.get("admission").equals("GROUPS"))
                throw new AppException(403, "OIDC_NOT_ADMITTED", "请联系管理员预授权此身份");
            Object claim = verified.getClaims().get((String) cfg.get("group_claim"));
            Set<String> allowed =
                    new HashSet<>(Arrays.asList(((String) cfg.get("allowed_groups")).split("\n")));
            if (!(claim instanceof Collection<?> groups)
                    || groups.stream().noneMatch(g -> g instanceof String s && allowed.contains(s)))
                throw new AppException(403, "OIDC_NOT_ADMITTED", "身份不满足组白名单");
            username =
                    createIdentity(
                            issuer,
                            subject,
                            Optional.ofNullable(verified.getFullName()).orElse("统一身份用户"));
        }
        var user = users.byName(username);
        if (!user.enabled()) throw new AppException(403, "USER_DISABLED", "账号已停用");
        return new LocalOidcUser(verified, username, user.role());
    }

    private String createIdentity(String issuer, String subject, String display) {
        String id = UUID.randomUUID().toString(), username = "oidc_" + id;
        db.sql(
                        "INSERT INTO app_user(id,username,display_name,password_hash,role,must_change_password,auth_source) VALUES(?,?,?,'!','USER',FALSE,'OIDC')")
                .params(id, username, display.substring(0, Math.min(100, display.length())))
                .update();
        db.sql("INSERT INTO oidc_identity(issuer,subject,user_id) VALUES(?,?,?)")
                .params(issuer, subject, id)
                .update();
        return username;
    }

    @Transactional
    public void authorize(Users.User actor, String issuer, String subject, String display) {
        users.requireAdmin(actor);
        if (issuer == null
                || subject == null
                || subject.isBlank()
                || subject.length() > 255
                || display == null
                || display.isBlank()
                || display.length() > 100)
            throw new AppException(400, "INVALID_IDENTITY", "请填写 Issuer、Subject 和显示名");
        var cfg =
                db.sql("SELECT issuer FROM oidc_configuration WHERE id=1 FOR UPDATE")
                        .query(String.class)
                        .optional()
                        .orElseThrow(
                                () -> new AppException(409, "OIDC_NOT_CONFIGURED", "请先配置身份提供方"));
        if (!cfg.equals(issuer))
            throw new AppException(400, "ISSUER_MISMATCH", "Issuer 与当前身份提供方不一致");
        try {
            String username = createIdentity(issuer, subject, display);
            users.audit(actor.id(), "OIDC_AUTHORIZE", users.byName(username).id());
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new AppException(409, "IDENTITY_EXISTS", "该外部身份已存在");
        }
    }

    public List<Map<String, Object>> identities(Users.User actor) {
        users.requireAdmin(actor);
        return db.sql(
                        "SELECT i.issuer,i.subject,i.user_id AS userId,u.display_name AS displayName,u.enabled FROM oidc_identity i JOIN app_user u ON u.id=i.user_id ORDER BY u.created_at DESC LIMIT 500")
                .query(new ColumnMapRowMapper())
                .list();
    }

    private static final class LocalOidcUser extends DefaultOidcUser {
        private static final long serialVersionUID = 1L;
        private final String localName;

        LocalOidcUser(OidcUser user, String username, String role) {
            super(
                    List.of(new SimpleGrantedAuthority("ROLE_" + role)),
                    user.getIdToken(),
                    user.getUserInfo());
            localName = username;
        }

        @Override
        public String getName() {
            return localName;
        }
    }
}
