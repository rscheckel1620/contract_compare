package org.contractcompare.identity;

import java.security.Principal;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/applications")
@ConditionalOnProperty(name = "app.role", havingValue = "api", matchIfMissing = true)
public class ApplicationsController {
    private final ApiApplications apps;
    private final Users users;

    public ApplicationsController(ApiApplications apps, Users users) {
        this.apps = apps;
        this.users = users;
    }

    @GetMapping
    Object list(Principal p) {
        return apps.list(users.byName(p.getName()));
    }

    @PostMapping
    Object create(Principal p, @RequestBody ApiApplications.Create body) {
        return apps.create(users.byName(p.getName()), body);
    }

    public record Enabled(boolean enabled) {}

    @PostMapping("/{id}/enabled")
    Object enabled(Principal p, @PathVariable String id, @RequestBody Enabled b) {
        apps.enabled(users.byName(p.getName()), id, b.enabled());
        return Map.of("enabled", b.enabled());
    }

    public record Rotate(List<String> scopes, Integer validDays) {}

    @PostMapping("/{id}/rotate")
    Object rotate(Principal p, @PathVariable String id, @RequestBody Rotate b) {
        return apps.rotate(users.byName(p.getName()), id, b.scopes(), b.validDays());
    }

    @GetMapping("/{id}/keys")
    Object keys(Principal p, @PathVariable String id) {
        return apps.keys(users.byName(p.getName()), id);
    }

    @DeleteMapping("/{id}/keys/{key}")
    Object revoke(Principal p, @PathVariable String id, @PathVariable String key) {
        apps.revoke(users.byName(p.getName()), id, key);
        return Map.of("revoked", true);
    }
}
