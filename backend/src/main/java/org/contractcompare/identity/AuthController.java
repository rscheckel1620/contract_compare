package org.contractcompare.identity;

import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(name = "app.role", havingValue = "api", matchIfMissing = true)
public class AuthController {
    private final Users users;

    public AuthController(Users users) {
        this.users = users;
    }

    @GetMapping("/auth/csrf")
    Map<String, String> csrf(CsrfToken token) {
        return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
    }

    @GetMapping("/auth/me")
    Users.View me(Principal p) {
        return users.view(users.byName(p.getName()));
    }

    public record PasswordChange(String oldPassword, String newPassword) {}

    @PostMapping("/auth/password")
    Map<String, Boolean> password(
            Principal p, @RequestBody PasswordChange body, HttpServletRequest request) {
        users.changePassword(users.byName(p.getName()), body.oldPassword(), body.newPassword());
        request.getSession().invalidate();
        return Map.of("loginRequired", true);
    }

    @GetMapping("/admin/users")
    Object list(Principal p) {
        return users.list(users.byName(p.getName()));
    }

    public record NewUser(String username, String displayName, String password) {}

    @PostMapping("/admin/users")
    Object create(Principal p, @RequestBody NewUser b) {
        return users.create(users.byName(p.getName()), b.username(), b.displayName(), b.password());
    }

    public record Enabled(boolean enabled) {}

    public record Role(String role) {}

    @PostMapping("/admin/users/{id}/role")
    Object role(Principal p, @PathVariable String id, @RequestBody Role b) {
        users.role(users.byName(p.getName()), id, b.role());
        return Map.of("updated", true);
    }

    public record Reset(String password) {}

    @PostMapping("/admin/users/{id}/password")
    Object reset(Principal p, @PathVariable String id, @RequestBody Reset b) {
        users.reset(users.byName(p.getName()), id, b.password());
        return Map.of("reset", true);
    }

    @PostMapping("/admin/users/{id}/enabled")
    Map<String, Boolean> enabled(Principal p, @PathVariable String id, @RequestBody Enabled b) {
        users.setEnabled(users.byName(p.getName()), id, b.enabled());
        return Map.of("enabled", b.enabled());
    }
}
