package org.contractcompare.job;

import jakarta.annotation.PreDestroy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.contractcompare.common.AppException;
import org.contractcompare.comparison.CompareOptions;
import org.contractcompare.comparison.DiffEngine;
import org.contractcompare.document.*;
import org.contractcompare.storage.ObjectStore;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(name = "app.role", havingValue = "worker")
public class Worker {
    private static final Logger LOG = LoggerFactory.getLogger(Worker.class);

    private record Claim(
            String id,
            String owner,
            String left,
            String right,
            String mode,
            long token,
            int attempt,
            CompareOptions options) {}

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final ObjectStore store;
    private final Extractor extractor;
    private final FileScanner scanner;
    private final DiffEngine engine;
    private final JsonMapper json;
    private final String workerId = UUID.randomUUID().toString();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor();
    private final AtomicReference<Claim> active = new AtomicReference<>();
    private final AtomicReference<Thread> activeThread = new AtomicReference<>();
    private volatile boolean stopping = false;

    private static class Metrics {
        long scan, extract, ocr, compare;
    }

    public Worker(
            JdbcClient db,
            TransactionTemplate tx,
            ObjectStore store,
            Extractor extractor,
            FileScanner scanner,
            DiffEngine engine,
            JsonMapper json) {
        this.db = db;
        this.tx = tx;
        this.store = store;
        this.extractor = extractor;
        this.scanner = scanner;
        this.engine = engine;
        this.json = json;
    }

    @Scheduled(fixedDelayString = "${app.worker.poll-ms}")
    public void poll() {
        if (stopping || active.get() != null) return;
        try {
            recover();
            Claim c =
                    tx.execute(
                            status -> {
                                var row =
                                        db.sql(
                                                        "SELECT * FROM comparison_task WHERE status='QUEUED' AND available_at<=CURRENT_TIMESTAMP(6) ORDER BY available_at,id LIMIT 1 FOR UPDATE SKIP LOCKED")
                                                .query(
                                                        new org.springframework.jdbc.core
                                                                .ColumnMapRowMapper())
                                                .optional();
                                if (row.isEmpty()) return null;
                                var r = row.get();
                                long token = ((Number) r.get("attempt_token")).longValue() + 1;
                                int attempt = ((Number) r.get("attempt")).intValue() + 1;
                                String id = (String) r.get("id");
                                db.sql(
                                                "UPDATE comparison_task SET status='RUNNING',stage='SCANNING',worker_id=?,attempt_token=?,attempt=?,lease_until=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 60 SECOND),started_at=COALESCE(started_at,CURRENT_TIMESTAMP(6)) WHERE id=?")
                                        .params(workerId, token, attempt, id)
                                        .update();
                                return new Claim(
                                        id,
                                        (String) r.get("owner_id"),
                                        (String) r.get("left_file_id"),
                                        (String) r.get("right_file_id"),
                                        (String) r.get("mode"),
                                        token,
                                        attempt,
                                        new CompareOptions(
                                                boolVal(r.get("ignore_headers_footers")),
                                                boolVal(r.get("ignore_foot_end_notes")),
                                                boolVal(r.get("ignore_full_half_width")),
                                                boolVal(r.get("ignore_punctuation")),
                                                boolVal(r.get("ignore_case")),
                                                CompareOptions.parsePatterns(
                                                        (String) r.get("ignore_patterns"))));
                            });
            if (c != null) {
                active.set(c);
                executor.submit(() -> run(c));
            }
        } catch (Exception e) {
            LOG.warn("Worker polling unavailable: {}", e.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelay = 10000)
    public void heartbeat() {
        var c = active.get();
        if (c == null) return;
        int renewed =
                db.sql(
                                "UPDATE comparison_task SET lease_until=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 60 SECOND) WHERE id=? AND worker_id=? AND attempt_token=? AND status='RUNNING' AND lease_until>CURRENT_TIMESTAMP(6) AND started_at>DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 20 MINUTE)")
                        .params(c.id(), workerId, c.token())
                        .update();
        synchronized (this) {
            if (renewed == 0 && active.get() == c) {
                Thread thread = activeThread.get();
                if (thread != null) thread.interrupt();
            }
        }
    }

    private void recover() {
        db.sql(
                        "UPDATE comparison_task SET status='CANCELED',stage='CANCELED',completed_at=CURRENT_TIMESTAMP(6) WHERE status='CANCEL_REQUESTED' AND lease_until<CURRENT_TIMESTAMP(6)")
                .update();
        db.sql(
                        "UPDATE comparison_task SET status='FAILED',stage='FAILED',error_code='TASK_TIMEOUT',error_message='任务超过处理时限，请拆分文件或稍后重试',completed_at=CURRENT_TIMESTAMP(6) WHERE (status='RUNNING' AND (attempt>=3 AND lease_until<CURRENT_TIMESTAMP(6) OR started_at<DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 20 MINUTE))) OR (status='QUEUED' AND created_at<DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 30 MINUTE))")
                .update();
        db.sql(
                        "UPDATE comparison_task SET status='QUEUED',stage='RECOVERING',worker_id=NULL,lease_until=NULL,available_at=CURRENT_TIMESTAMP(6) WHERE status='RUNNING' AND lease_until<CURRENT_TIMESTAMP(6) AND attempt<3")
                .update();
    }

    private void stage(Claim c, String stage) {
        if (db.sql(
                                "UPDATE comparison_task SET stage=? WHERE id=? AND worker_id=? AND attempt_token=? AND status='RUNNING' AND lease_until>CURRENT_TIMESTAMP(6)")
                        .params(stage, c.id(), workerId, c.token())
                        .update()
                != 1) throw new AppException(409, "LEASE_LOST", "任务已停止或执行权已转移");
    }

    private Extractor.Document document(
            Claim c, String file, Path root, boolean left, Metrics metrics) throws Exception {
        var r =
                db.sql("SELECT * FROM stored_file WHERE id=? AND owner_id=?")
                        .params(file, c.owner())
                        .query(new org.springframework.jdbc.core.ColumnMapRowMapper())
                        .single();
        Path path = root.resolve(UUID.randomUUID().toString());
        store.download((String) r.get("object_key"), path);
        stage(c, "SCANNING");
        long start = System.nanoTime();
        try {
            scanner.scan(path);
        } finally {
            metrics.scan += (System.nanoTime() - start) / 1_000_000;
        }
        db.sql("UPDATE stored_file SET scan_status='CLEAN' WHERE id=?").param(file).update();
        stage(c, "EXTRACTING");
        String column = left ? "left_extraction" : "right_extraction";
        String extraction =
                db.sql("SELECT " + column + " FROM comparison_task WHERE id=?")
                        .param(c.id())
                        .query(String.class)
                        .single();
        start = System.nanoTime();
        try {
            String encodingColumn = left ? "left_text_encoding" : "right_text_encoding";
            String encoding =
                    db.sql("SELECT " + encodingColumn + " FROM comparison_task WHERE id=?")
                            .param(c.id())
                            .query(String.class)
                            .single();
            var document =
                    extractor.extract(
                            path, (String) r.get("format"), extraction, encoding, c.options());
            metrics.ocr += document.ocrMillis();
            return document;
        } finally {
            metrics.extract += (System.nanoTime() - start) / 1_000_000;
        }
    }

    private void run(Claim c) {
        synchronized (this) {
            activeThread.set(Thread.currentThread());
        }
        Path root = null;
        String resultKey = null;
        boolean published = false;
        var metrics = new Metrics();
        var deadline =
                watchdog.schedule(
                        () -> {
                            LOG.error(
                                    "Worker hard processing deadline reached; terminating isolated worker");
                            Runtime.getRuntime().halt(70);
                        },
                        20,
                        TimeUnit.MINUTES);
        try {
            root = Files.createTempDirectory("cc-task-");
            var left = document(c, c.left(), root, true, metrics);
            var right = document(c, c.right(), root, false, metrics);
            stage(c, "COMPARING");
            long compareStart = System.nanoTime();
            var result = engine.compare(left, right, c.mode(), c.options());
            metrics.compare = (System.nanoTime() - compareStart) / 1_000_000;
            stage(c, "SAVING");
            resultKey =
                    "subjects/"
                            + c.owner()
                            + "/tasks/"
                            + c.id()
                            + "/attempts/"
                            + c.token()
                            + "/result.json";
            store.put(resultKey, json.writeValueAsBytes(result), "application/json");
            published =
                    db.sql(
                                            "UPDATE comparison_task SET status='SUCCEEDED',stage='DONE',result_key=?,insert_count=?,delete_count=?,replace_count=?,completed_at=CURRENT_TIMESTAMP(6),lease_until=NULL WHERE id=? AND worker_id=? AND attempt_token=? AND status='RUNNING' AND lease_until>CURRENT_TIMESTAMP(6)")
                                    .params(
                                            resultKey,
                                            result.summary().inserted(),
                                            result.summary().deleted(),
                                            result.summary().replaced(),
                                            c.id(),
                                            workerId,
                                            c.token())
                                    .update()
                            == 1;
        } catch (Exception e) {
            String code = e instanceof AppException a ? a.code : "PROCESSING_ERROR";
            String message = e instanceof AppException ? aMessage(e) : "处理服务暂不可用，请稍后重试";
            LOG.warn("task={} attempt={} code={}", c.id(), c.token(), code);
            boolean retry =
                    (!(e instanceof AppException) || ((AppException) e).status == 503)
                            && c.attempt() < 3;
            try {
                db.sql(
                                "UPDATE comparison_task SET status=?,stage=?,error_code=?,error_message=?,worker_id=NULL,lease_until=NULL,available_at=DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 10 SECOND),completed_at=? WHERE id=? AND worker_id=? AND attempt_token=? AND status='RUNNING' AND lease_until>CURRENT_TIMESTAMP(6)")
                        .params(
                                retry ? "QUEUED" : "FAILED",
                                retry ? "RETRYING" : "FAILED",
                                code,
                                message,
                                retry ? null : new java.sql.Timestamp(System.currentTimeMillis()),
                                c.id(),
                                workerId,
                                c.token())
                        .update();
            } catch (Exception ignored) {
                LOG.warn("task={} result update deferred to lease recovery", c.id());
            }
        } finally {
            deadline.cancel(false);
            try {
                db.sql(
                                "UPDATE comparison_task SET scan_ms=?,extract_ms=?,ocr_ms=?,compare_ms=? WHERE id=? AND attempt_token=?")
                        .params(
                                metrics.scan,
                                metrics.extract,
                                metrics.ocr,
                                metrics.compare,
                                c.id(),
                                c.token())
                        .update();
            } catch (Exception ignored) {
            }
            try {
                db.sql(
                                "UPDATE comparison_task SET status='CANCELED',stage='CANCELED',completed_at=CURRENT_TIMESTAMP(6),lease_until=NULL WHERE id=? AND worker_id=? AND attempt_token=? AND status='CANCEL_REQUESTED'")
                        .params(c.id(), workerId, c.token())
                        .update();
            } catch (Exception ignored) {
            }
            // A connection failure can hide a successful DB commit. Never delete a published
            // artifact.
            if (!published && resultKey != null)
                try {
                    long references =
                            db.sql("SELECT COUNT(*) FROM comparison_task WHERE result_key=?")
                                    .param(resultKey)
                                    .query(Long.class)
                                    .single();
                    if (references == 0) store.delete(resultKey);
                } catch (Exception ignored) {
                }
            if (root != null)
                try (var paths = Files.walk(root)) {
                    paths.sorted(Comparator.reverseOrder())
                            .forEach(
                                    p -> {
                                        try {
                                            Files.deleteIfExists(p);
                                        } catch (Exception ignored) {
                                        }
                                    });
                } catch (Exception ignored) {
                }
            synchronized (this) {
                activeThread.compareAndSet(Thread.currentThread(), null);
                active.compareAndSet(c, null);
            }
        }
    }

    private static boolean boolVal(Object v) {
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.intValue() != 0;
        return false;
    }

    private String aMessage(Exception e) {
        return e.getMessage().substring(0, Math.min(450, e.getMessage().length()));
    }

    @PreDestroy
    public void close() throws InterruptedException {
        stopping = true;
        executor.shutdown();
        if (!executor.awaitTermination(30, TimeUnit.SECONDS)) executor.shutdownNow();
        watchdog.shutdownNow();
    }
}
