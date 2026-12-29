package org.contractcompare.comparison;

import java.util.*;
import org.contractcompare.common.AppException;
import org.contractcompare.identity.Users;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Lifecycle {
    private final JdbcClient db;
    private final Users users;

    public Lifecycle(JdbcClient db, Users users) {
        this.db = db;
        this.users = users;
    }

    @Transactional
    public void deleteTask(String owner, String id) {
        lock(owner);
        var row =
                db.sql("SELECT * FROM comparison_task WHERE id=? AND owner_id=? FOR UPDATE")
                        .params(id, owner)
                        .query(new ColumnMapRowMapper())
                        .optional()
                        .orElseThrow(AppException::notFound);
        if (row.get("deleted_at") != null) return;
        db.sql(
                        "UPDATE comparison_task SET deleted_at=CURRENT_TIMESTAMP(6),lifecycle='DELETING',status=CASE WHEN status='QUEUED' THEN 'CANCELED' WHEN status='RUNNING' THEN 'CANCEL_REQUESTED' ELSE status END,name='',error_message=NULL,attempt_token=attempt_token+1,lease_until=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 25 MINUTE) WHERE id=?")
                .param(id)
                .update();
        db.sql("UPDATE report SET status='DELETED',claim_token=NULL WHERE task_id=?")
                .param(id)
                .update();
        enqueue("TASK", id, "subjects/" + owner + "/tasks/" + id + "/");
        users.audit(owner, "COMPARISON_DELETE", id);
        reclaimFile(owner, (String) row.get("left_file_id"), false);
        reclaimFile(owner, (String) row.get("right_file_id"), false);
    }

    @Transactional
    public void deleteFile(String owner, String id) {
        lock(owner);
        reclaimFile(owner, id, true);
    }

    private void lock(String owner) {
        db.sql("SELECT id FROM app_user WHERE id=? FOR UPDATE")
                .param(owner)
                .query(String.class)
                .single();
    }

    private void reclaimFile(String owner, String id, boolean explicit) {
        var row =
                db.sql("SELECT * FROM stored_file WHERE id=? AND owner_id=? FOR UPDATE")
                        .params(id, owner)
                        .query(new ColumnMapRowMapper())
                        .optional()
                        .orElseThrow(AppException::notFound);
        if (row.get("deleted_at") != null) return;
        long references =
                db.sql(
                                "SELECT COUNT(*) FROM comparison_task WHERE (left_file_id=? OR right_file_id=?) AND deleted_at IS NULL AND expires_at>CURRENT_TIMESTAMP(6)")
                        .params(id, id)
                        .query(Long.class)
                        .single();
        if (references > 0) {
            if (explicit) throw new AppException(409, "FILE_IN_USE", "文件仍被有效任务引用，请先删除引用任务");
            return;
        }
        db.sql(
                        "UPDATE stored_file SET deleted_at=CURRENT_TIMESTAMP(6),filename='',scan_status='DELETED' WHERE id=?")
                .param(id)
                .update();
        enqueue("FILE", id, (String) row.get("object_key"));
        users.audit(owner, "FILE_DELETE", id);
    }

    private void enqueue(String kind, String resource, String prefix) {
        // Allow any already executing worker to reach its hard time limit before purging.
        db.sql(
                        "INSERT INTO cleanup_job(id,kind,resource_id,object_prefix,available_at) VALUES(?,?,?,?,DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 25 MINUTE)) ON DUPLICATE KEY UPDATE resource_id=resource_id")
                .params(UUID.randomUUID().toString(), kind, resource, prefix)
                .update();
    }
}
