package org.contractcompare.identity;

import java.net.*;
import java.net.http.*;
import java.security.Principal;
import java.time.Duration;
import java.util.*;
import org.contractcompare.common.AppException;
import org.contractcompare.document.FileScanner;
import org.contractcompare.storage.ObjectStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
@ConditionalOnProperty(name = "app.role", havingValue = "api", matchIfMissing = true)
public class OperationsController {
    private final Users users;
    private final JdbcClient db;
    private final ObjectStore store;
    private final FileScanner scanner;
    private final String ocr;

    public OperationsController(
            Users users,
            JdbcClient db,
            ObjectStore store,
            FileScanner scanner,
            @Value("${app.ocr.endpoint:http://ocr-gateway:8090}") String ocr) {
        this.users = users;
        this.db = db;
        this.store = store;
        this.scanner = scanner;
        this.ocr = ocr;
    }

    @GetMapping("/status")
    Object status(Principal p) {
        users.requireAdmin(users.byName(p.getName()));
        var result = new LinkedHashMap<String, Object>();
        result.put(
                "tasks",
                db.sql(
                                "SELECT status,COUNT(*) AS count FROM comparison_task WHERE deleted_at IS NULL GROUP BY status")
                        .query(new ColumnMapRowMapper())
                        .list());
        result.put(
                "storageBytes",
                db.sql(
                                "SELECT COALESCE(SUM(size_bytes),0) FROM stored_file WHERE deleted_at IS NULL")
                        .query(Long.class)
                        .single());
        result.put(
                "cleanupPending",
                db.sql("SELECT COUNT(*) FROM cleanup_job WHERE status<>'DONE'")
                        .query(Long.class)
                        .single());
        result.put(
                "cleanupRetries",
                db.sql("SELECT COUNT(*) FROM cleanup_job WHERE status<>'DONE' AND attempt>0")
                        .query(Long.class)
                        .single());
        result.put(
                "oldestQueueSeconds",
                db.sql(
                                "SELECT COALESCE(MAX(TIMESTAMPDIFF(SECOND,created_at,CURRENT_TIMESTAMP)),0) FROM comparison_task WHERE status='QUEUED' AND deleted_at IS NULL")
                        .query(Long.class)
                        .single());
        result.put(
                "processing24h",
                db.sql(
                                "SELECT COUNT(*) AS samples,AVG(TIMESTAMPDIFF(MICROSECOND,created_at,started_at)/1000) AS queueMs,AVG(scan_ms) AS scanMs,AVG(extract_ms) AS extractMs,AVG(ocr_ms) AS ocrMs,AVG(compare_ms) AS compareMs FROM comparison_task WHERE completed_at>DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 24 HOUR) AND scan_ms IS NOT NULL")
                        .query(new ColumnMapRowMapper())
                        .single());
        result.put(
                "failures24h",
                db.sql(
                                "SELECT error_code AS code,COUNT(*) AS count FROM comparison_task WHERE status='FAILED' AND completed_at>DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 24 HOUR) GROUP BY error_code")
                        .query(new ColumnMapRowMapper())
                        .list());
        result.put(
                "maintenance",
                db.sql("SELECT name,last_success AS lastSuccess,failures FROM maintenance_lease")
                        .query(new ColumnMapRowMapper())
                        .list());
        var runtime = Runtime.getRuntime();
        result.put(
                "currentApiMemory",
                Map.of(
                        "usedBytes",
                        runtime.totalMemory() - runtime.freeMemory(),
                        "maxBytes",
                        runtime.maxMemory()));
        boolean ocrUp = false;
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            ocrUp =
                    client.send(
                                            HttpRequest.newBuilder(URI.create(ocr + "/health"))
                                                    .timeout(Duration.ofSeconds(5))
                                                    .build(),
                                            HttpResponse.BodyHandlers.discarding())
                                    .statusCode()
                            == 200;
        } catch (Exception ignored) {
        }
        result.put(
                "dependencies",
                Map.of(
                        "mysql",
                        true,
                        "objectStorage",
                        store.healthy(),
                        "scanner",
                        scanner.healthy(),
                        "ocr",
                        ocrUp));
        return result;
    }

    @GetMapping("/tasks")
    Object tasks(Principal p, @RequestParam(defaultValue = "0") int offset) {
        users.requireAdmin(users.byName(p.getName()));
        if (offset < 0 || offset > 1000000)
            throw new AppException(400, "INVALID_OFFSET", "分页位置不正确");
        return db.sql(
                        "SELECT id,owner_id,status,stage,lifecycle,created_at,started_at,completed_at,attempt,error_code FROM comparison_task ORDER BY created_at DESC LIMIT 100 OFFSET ?")
                .param(offset)
                .query(new ColumnMapRowMapper())
                .list();
    }

    @GetMapping("/audit")
    Object audit(Principal p, @RequestParam(defaultValue = "0") long before) {
        users.requireAdmin(users.byName(p.getName()));
        return db.sql(
                        "SELECT id,actor_id,action,target_id,created_at,request_id,source_ip,outcome FROM audit_event WHERE (?=0 OR id<?) ORDER BY id DESC LIMIT 100")
                .params(before, before)
                .query(new ColumnMapRowMapper())
                .list();
    }

    @GetMapping("/retention")
    Object retention(Principal p) {
        users.requireAdmin(users.byName(p.getName()));
        return db.sql(
                        "SELECT name,value FROM system_setting WHERE name IN ('retention_days','audit_days')")
                .query(new ColumnMapRowMapper())
                .list();
    }

    public record Retention(int retentionDays, int auditDays) {}

    @PostMapping("/retention")
    Object retention(Principal p, @RequestBody Retention body) {
        var actor = users.byName(p.getName());
        users.requireAdmin(actor);
        if (body.retentionDays() < 1
                || body.retentionDays() > 3650
                || body.auditDays() < 1
                || body.auditDays() > 3650)
            throw new AppException(400, "INVALID_RETENTION", "保留天数须为 1–3650");
        db.sql("UPDATE system_setting SET value=? WHERE name='retention_days'")
                .param(Integer.toString(body.retentionDays()))
                .update();
        db.sql("UPDATE system_setting SET value=? WHERE name='audit_days'")
                .param(Integer.toString(body.auditDays()))
                .update();
        users.audit(actor.id(), "RETENTION_CONFIGURE", "system");
        return Map.of("saved", true, "appliesTo", "NEW_TASKS");
    }
}
