package org.contractcompare.identity;

import java.security.Principal;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(name = "app.role", havingValue = "api", matchIfMissing = true)
public class OidcController {
    private final Oidc oidc;
    private final Users users;

    public OidcController(Oidc oidc, Users users) {
        this.oidc = oidc;
        this.users = users;
    }

    @GetMapping("/auth/oidc")
    Object info() {
        return oidc.publicInfo();
    }

    @GetMapping("/admin/oidc")
    Object config(Principal p) {
        return oidc.configuration(users.byName(p.getName()));
    }

    @PostMapping("/admin/oidc/test")
    Object test(Principal p, @RequestBody Oidc.Configuration c) {
        return oidc.test(users.byName(p.getName()), c);
    }

    @PostMapping("/admin/oidc")
    Object save(Principal p, @RequestBody Oidc.Configuration c) {
        oidc.save(users.byName(p.getName()), c);
        return Map.of("saved", true);
    }

    @GetMapping("/admin/oidc/identities")
    Object identities(Principal p) {
        return oidc.identities(users.byName(p.getName()));
    }

    public record Identity(String issuer, String subject, String displayName) {}

    @PostMapping("/admin/oidc/identities")
    Object authorize(Principal p, @RequestBody Identity b) {
        oidc.authorize(users.byName(p.getName()), b.issuer(), b.subject(), b.displayName());
        return Map.of("authorized", true);
    }
}
