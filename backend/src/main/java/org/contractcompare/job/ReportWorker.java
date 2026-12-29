package org.contractcompare.job;

import java.util.*;
import org.contractcompare.comparison.*;
import org.contractcompare.storage.ObjectStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(name = "app.role", havingValue = "worker")
public class ReportWorker {
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Tasks tasks;
    private final ObjectStore store;
    private final JsonMapper json;

    public ReportWorker(
            JdbcClient db,
            TransactionTemplate tx,
            Tasks tasks,
            ObjectStore store,
            JsonMapper json) {
        this.db = db;
        this.tx = tx;
        this.tasks = tasks;
        this.store = store;
        this.json = json;
    }

    @Scheduled(fixedDelay = 3000)
    public void poll() {
        Map<String, Object> row = null;
        String token = UUID.randomUUID().toString();
        try {
            db.sql(
                            "UPDATE report SET status=IF(attempt<3,'QUEUED','FAILED') WHERE status='RUNNING' AND lease_until<CURRENT_TIMESTAMP(6)")
                    .update();
            row =
                    tx.execute(
                            s -> {
                                var next =
                                        db.sql(
                                                        "SELECT * FROM report WHERE status='QUEUED' ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED")
                                                .query(new ColumnMapRowMapper())
                                                .optional();
                                if (next.isEmpty()) return null;
                                db.sql(
                                                "UPDATE report SET status='RUNNING',claim_token=?,attempt=attempt+1,lease_until=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 5 MINUTE) WHERE id=?")
                                        .params(token, next.get().get("id"))
                                        .update();
                                return next.get();
                            });
            if (row == null) return;
            String owner = (String) row.get("owner_id"),
                    taskId = (String) row.get("task_id"),
                    id = (String) row.get("id"),
                    format = (String) row.get("format");
            var task = tasks.get(owner, taskId);
            byte[] raw = tasks.result(owner, taskId);
            var result = json.readValue(raw, DiffEngine.Result.class);
            byte[] report =
                    format.equals("HTML")
                            ? Reports.html(task, result)
                            : json.writeValueAsBytes(Map.of("task", task, "result", result));
            String key =
                    "subjects/"
                            + owner
                            + "/tasks/"
                            + taskId
                            + "/reports/"
                            + id
                            + "/"
                            + token
                            + "."
                            + format.toLowerCase(Locale.ROOT);
            store.put(
                    key,
                    report,
                    format.equals("HTML") ? "text/html;charset=UTF-8" : "application/json");
            db.sql(
                            "UPDATE report r JOIN comparison_task t ON t.id=r.task_id SET r.status='READY',r.object_key=?,r.lease_until=NULL WHERE r.id=? AND r.claim_token=? AND r.status='RUNNING' AND r.lease_until>CURRENT_TIMESTAMP(6) AND t.deleted_at IS NULL AND t.expires_at>CURRENT_TIMESTAMP(6)")
                    .params(key, id, token)
                    .update();
        } catch (Exception e) {
            if (row != null)
                try {
                    db.sql(
                                    "UPDATE report SET status=IF(attempt<3,'QUEUED','FAILED'),lease_until=NULL WHERE id=? AND claim_token=? AND status='RUNNING'")
                            .params(row.get("id"), token)
                            .update();
                } catch (Exception ignored) {
                }
        }
    }
}
