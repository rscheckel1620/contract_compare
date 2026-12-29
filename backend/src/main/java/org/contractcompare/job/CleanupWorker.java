package org.contractcompare.job;

import java.util.*;
import org.contractcompare.comparison.Lifecycle;
import org.contractcompare.storage.ObjectStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name = "app.role", havingValue = "worker")
public class CleanupWorker {
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Lifecycle lifecycle;
    private final ObjectStore store;

    public CleanupWorker(
            JdbcClient db, TransactionTemplate tx, Lifecycle lifecycle, ObjectStore store) {
        this.db = db;
        this.tx = tx;
        this.lifecycle = lifecycle;
        this.store = store;
    }

    @Scheduled(fixedDelay = 60000)
    public void expire() {
        try {
            for (var r :
                    db.sql(
                                    "SELECT id,owner_id FROM comparison_task WHERE deleted_at IS NULL AND expires_at<=CURRENT_TIMESTAMP(6) LIMIT 100")
                            .query(new ColumnMapRowMapper())
                            .list())
                lifecycle.deleteTask((String) r.get("owner_id"), (String) r.get("id"));
            for (var r :
                    db.sql(
                                    "SELECT f.id,f.owner_id FROM stored_file f WHERE f.deleted_at IS NULL AND f.created_at<DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 24 HOUR) AND NOT EXISTS(SELECT 1 FROM comparison_task t WHERE (t.left_file_id=f.id OR t.right_file_id=f.id) AND t.deleted_at IS NULL AND t.expires_at>CURRENT_TIMESTAMP(6)) LIMIT 100")
                            .query(new ColumnMapRowMapper())
                            .list())
                lifecycle.deleteFile((String) r.get("owner_id"), (String) r.get("id"));
            db.sql(
                            "DELETE FROM rate_bucket WHERE window_id<FLOOR(UNIX_TIMESTAMP(CURRENT_TIMESTAMP)/60)-5")
                    .update();
            int days =
                    Integer.parseInt(
                            db.sql("SELECT value FROM system_setting WHERE name='audit_days'")
                                    .query(String.class)
                                    .single());
            db.sql(
                            "DELETE FROM audit_event WHERE created_at<DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL ? DAY) LIMIT 1000")
                    .param(days)
                    .update();
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(getClass())
                    .warn("Retention sweep deferred: {}", e.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelay = 10000)
    public void clean() {
        Map<String, Object> row = null;
        String token = UUID.randomUUID().toString();
        try {
            db.sql(
                            "UPDATE cleanup_job SET status='QUEUED' WHERE status='RUNNING' AND lease_until<CURRENT_TIMESTAMP(6)")
                    .update();
            row =
                    tx.execute(
                            s -> {
                                var next =
                                        db.sql(
                                                        "SELECT * FROM cleanup_job WHERE status='QUEUED' AND available_at<=CURRENT_TIMESTAMP(6) ORDER BY available_at LIMIT 1 FOR UPDATE SKIP LOCKED")
                                                .query(new ColumnMapRowMapper())
                                                .optional();
                                if (next.isEmpty()) return null;
                                db.sql(
                                                "UPDATE cleanup_job SET status='RUNNING',claim_token=?,attempt=attempt+1,lease_until=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 10 MINUTE) WHERE id=?")
                                        .params(token, next.get().get("id"))
                                        .update();
                                return next.get();
                            });
            if (row == null) return;
            store.purge((String) row.get("object_prefix"));
            db.sql(
                            "UPDATE cleanup_job SET status='DONE',completed_at=CURRENT_TIMESTAMP(6),lease_until=NULL WHERE id=? AND claim_token=?")
                    .params(row.get("id"), token)
                    .update();
            if (row.get("kind").equals("TASK")) {
                db.sql(
                                "UPDATE comparison_task SET result_key=NULL,lifecycle='DELETED',status=IF(status='CANCEL_REQUESTED','CANCELED',status),lease_until=NULL WHERE id=? AND deleted_at IS NOT NULL")
                        .param(row.get("resource_id"))
                        .update();
                db.sql("UPDATE report SET object_key=NULL WHERE task_id=? AND status='DELETED'")
                        .param(row.get("resource_id"))
                        .update();
            }
        } catch (Exception e) {
            if (row != null)
                try {
                    db.sql(
                                    "UPDATE cleanup_job SET status='QUEUED',available_at=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 5 MINUTE),lease_until=NULL WHERE id=? AND claim_token=?")
                            .params(row.get("id"), token)
                            .update();
                } catch (Exception ignored) {
                }
        }
    }
}
