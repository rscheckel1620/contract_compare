package org.contractcompare.comparison;

import io.swagger.v3.oas.annotations.media.Schema;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.util.*;
import org.contractcompare.common.AppException;
import org.contractcompare.document.FilesService;
import org.contractcompare.identity.Users;
import org.contractcompare.storage.ObjectStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class Tasks {
    public record Create(
            @Schema(description = "基准文件 ID（A 侧，来自 POST /api/v1/files）", requiredMode = Schema.RequiredMode.REQUIRED)
                    String leftFileId,
            @Schema(description = "待审文件 ID（B 侧，来自 POST /api/v1/files）", requiredMode = Schema.RequiredMode.REQUIRED)
                    String rightFileId,
            @Schema(
                            description = "比对模式：CONTENT（全文内容比对，推荐）、STRICT（严格文本比对）或 IGNORE_WHITESPACE（忽略行内排版空白）",
                            allowableValues = {"CONTENT", "STRICT", "IGNORE_WHITESPACE"},
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    String mode,
            @Schema(description = "可选任务名称（最多 200 字符；留空时自动按两侧文件名生成）") String name,
            @Schema(
                            description = "基准文件文字提取方式：AUTO（自动识别，默认）或 OCR（强制整页 OCR，仅 PDF/图片）",
                            defaultValue = "AUTO",
                            allowableValues = {"AUTO", "OCR"})
                    String leftExtractionMode,
            @Schema(
                            description = "待审文件文字提取方式：AUTO（自动识别，默认）或 OCR（强制整页 OCR，仅 PDF/图片）",
                            defaultValue = "AUTO",
                            allowableValues = {"AUTO", "OCR"})
                    String rightExtractionMode,
            @Schema(
                            description = "基准 TXT 文件编码（仅 TXT 适用）：UTF-8、UTF-16、UTF-16LE、UTF-16BE、GB18030",
                            defaultValue = "UTF-8",
                            allowableValues = {"UTF-8", "UTF-16", "UTF-16LE", "UTF-16BE", "GB18030"})
                    String leftTextEncoding,
            @Schema(
                            description = "待审 TXT 文件编码（仅 TXT 适用）：UTF-8、UTF-16、UTF-16LE、UTF-16BE、GB18030",
                            defaultValue = "UTF-8",
                            allowableValues = {"UTF-8", "UTF-16", "UTF-16LE", "UTF-16BE", "GB18030"})
                    String rightTextEncoding,
            @Schema(
                            description = "是否忽略页眉与页脚（默认 false）。Word 按结构精确排除；PDF/扫描件按页边位置与跨页重复规则保守排除；被忽略项在 layoutItems 中以 HEADER_FOOTER 返回。",
                            defaultValue = "false")
                    Boolean ignoreHeadersFooters,
            @Schema(
                            description = "是否忽略 Word 脚注与尾注（默认 false）。被忽略项在 layoutItems 中以 FOOTNOTE_ENDNOTE 返回。",
                            defaultValue = "false")
                    Boolean ignoreFootnotes,
            @Schema(
                            description = "是否忽略全角/半角差异（默认 false），将全半角标点、数字及字母视为一致，仍保留原始展示文字。",
                            defaultValue = "false")
                    Boolean ignoreFullHalfWidth,
            @Schema(
                            description = "是否忽略标点符号差异（默认 false）。仍强制保留 %、‰、￥、$、€、£、§ 等比率与货币符号。",
                            defaultValue = "false")
                    Boolean ignorePunctuation,
            @Schema(
                            description = "是否忽略英文字母大小写（默认 false），仍保留原始大小写展示。",
                            defaultValue = "false")
                    Boolean ignoreCase,
            @Schema(
                            description = "自定义忽略规则（默认空）：换行分隔，最多 20 条、总计 1000 字符、单条 120 字符；字面文本按原文匹配，以 /.../ 包裹按正则匹配；命中项在 layoutItems 中以 IGNORED_RULE 返回。",
                            example = "内部机密\n/打印时间[:：]\\s*\\d{4}-\\d{2}-\\d{2}/")
                    String ignorePatterns) {}

    public record View(
            String id,
            String name,
            String status,
            String stage,
            String mode,
            String leftFilename,
            String rightFilename,
            String createdAt,
            String completedAt,
            int inserted,
            int deleted,
            int replaced,
            String errorCode,
            String errorMessage,
            int attempt,
            String leftFileId,
            String rightFileId,
            String leftFormat,
            String rightFormat,
            String expiresAt,
            String lifecycle,
            String leftSha256,
            String rightSha256,
            Map<String, String> configuration) {}

    private final JdbcClient db;
    private final FilesService files;
    private final ObjectStore store;
    private final JsonMapper json;
    private final Users users;

    public Tasks(
            JdbcClient db, FilesService files, ObjectStore store, JsonMapper json, Users users) {
        this.db = db;
        this.files = files;
        this.store = store;
        this.json = json;
        this.users = users;
    }

    @Transactional
    public View create(String owner, String key, Create c) throws Exception {
        if (key == null
                || !key.matches("[a-zA-Z0-9_.:-]{1,128}")
                || c.leftFileId() == null
                || c.rightFileId() == null)
            throw new AppException(400, "INVALID_REQUEST", "需要两个文件 ID 和有效的 Idempotency-Key");
        if (!Set.of("CONTENT", "STRICT", "IGNORE_WHITESPACE")
                .contains(c.mode() == null ? "" : c.mode()))
            throw new AppException(400, "INVALID_MODE", "请选择比对模式");
        String name = c.name() == null ? "" : c.name().strip();
        if (name.length() > 200) throw new AppException(400, "INVALID_NAME", "任务名称不能超过 200 字符");
        String leftMode = c.leftExtractionMode() == null ? "AUTO" : c.leftExtractionMode(),
                rightMode = c.rightExtractionMode() == null ? "AUTO" : c.rightExtractionMode();
        if (!Set.of("AUTO", "OCR").contains(leftMode) || !Set.of("AUTO", "OCR").contains(rightMode))
            throw new AppException(400, "INVALID_EXTRACTION", "提取方式必须为 AUTO 或 OCR");
        String leftEncoding = c.leftTextEncoding() == null ? "UTF-8" : c.leftTextEncoding(),
                rightEncoding = c.rightTextEncoding() == null ? "UTF-8" : c.rightTextEncoding();
        var encodings = Set.of("UTF-8", "UTF-16", "UTF-16LE", "UTF-16BE", "GB18030");
        if (!encodings.contains(leftEncoding) || !encodings.contains(rightEncoding))
            throw new AppException(400, "INVALID_ENCODING_OPTION", "不支持的 TXT 编码选项");
        boolean ignoreHeadersFooters = Boolean.TRUE.equals(c.ignoreHeadersFooters());
        boolean ignoreFootnotes = Boolean.TRUE.equals(c.ignoreFootnotes());
        boolean ignoreFullHalfWidth = Boolean.TRUE.equals(c.ignoreFullHalfWidth());
        boolean ignorePunctuation = Boolean.TRUE.equals(c.ignorePunctuation());
        boolean ignoreCase = Boolean.TRUE.equals(c.ignoreCase());
        var parsedPatterns = CompareOptions.parsePatterns(c.ignorePatterns());
        String serializedPatterns = CompareOptions.serializePatterns(parsedPatterns);
        var requestFields =
                new ArrayList<String>(
                        List.of(
                                c.leftFileId(),
                                c.rightFileId(),
                                c.mode(),
                                name,
                                leftMode,
                                rightMode));
        // Preserve the original v1 fingerprint for existing default-option requests.
        if (!leftEncoding.equals("UTF-8") || !rightEncoding.equals("UTF-8")) {
            requestFields.add(leftEncoding);
            requestFields.add(rightEncoding);
        }
        if (ignoreHeadersFooters
                || ignoreFootnotes
                || ignoreFullHalfWidth
                || ignorePunctuation
                || ignoreCase
                || !serializedPatterns.isEmpty()) {
            requestFields.add("ignoreHeadersFooters=" + ignoreHeadersFooters);
            requestFields.add("ignoreFootnotes=" + ignoreFootnotes);
            requestFields.add("ignoreFullHalfWidth=" + ignoreFullHalfWidth);
            requestFields.add("ignorePunctuation=" + ignorePunctuation);
            requestFields.add("ignoreCase=" + ignoreCase);
            requestFields.add("ignorePatterns=" + serializedPatterns);
        }
        String fingerprint =
                HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                        .digest(json.writeValueAsBytes(requestFields)));
        db.sql("SELECT id FROM app_user WHERE id=? FOR UPDATE")
                .param(owner)
                .query(String.class)
                .single();
        var existing =
                db.sql(
                                "SELECT id,request_hash FROM comparison_task WHERE owner_id=? AND idempotency_key=?")
                        .params(owner, key)
                        .query(new org.springframework.jdbc.core.ColumnMapRowMapper())
                        .optional();
        if (existing.isPresent()) {
            if (!fingerprint.equals(existing.get().get("request_hash")))
                throw new AppException(409, "IDEMPOTENCY_CONFLICT", "同一幂等键不能用于不同请求");
            return view(
                    db.sql(SELECT + " WHERE t.id=? AND t.owner_id=?")
                            .params(existing.get().get("id"), owner)
                            .query(new org.springframework.jdbc.core.ColumnMapRowMapper())
                            .single());
        }
        long active =
                db.sql(
                                "SELECT COUNT(*) FROM comparison_task WHERE owner_id=? AND deleted_at IS NULL AND expires_at>CURRENT_TIMESTAMP(6) AND status IN ('QUEUED','RUNNING','CANCEL_REQUESTED')")
                        .param(owner)
                        .query(Long.class)
                        .single();
        int quota =
                db.sql("SELECT active_limit FROM api_application WHERE id=?")
                        .param(owner)
                        .query(Integer.class)
                        .optional()
                        .orElse(5);
        if (active >= quota) throw new AppException(429, "TASK_QUOTA", "未完成任务达到配额，请等待已有任务完成");
        var left = files.get(owner, c.leftFileId());
        var right = files.get(owner, c.rightFileId());
        if ((leftMode.equals("OCR")
                        && !Set.of("pdf", "png", "jpg", "jpeg").contains(left.get("format")))
                || (rightMode.equals("OCR")
                        && !Set.of("pdf", "png", "jpg", "jpeg").contains(right.get("format"))))
            throw new AppException(400, "INVALID_EXTRACTION", "强制 OCR 仅适用于 PDF 和图片");
        if (name.isBlank()) {
            name = left.get("filename") + " ↔ " + right.get("filename");
            if (name.length() > 200) name = name.substring(0, 200);
        }
        String id = UUID.randomUUID().toString();
        int days =
                Integer.parseInt(
                        db.sql("SELECT value FROM system_setting WHERE name='retention_days'")
                                .query(String.class)
                                .single());
        db.sql(
                        "INSERT INTO comparison_task(id,owner_id,left_file_id,right_file_id,name,mode,idempotency_key,request_hash,left_extraction,right_extraction,left_text_encoding,right_text_encoding,ignore_headers_footers,ignore_foot_end_notes,ignore_full_half_width,ignore_punctuation,ignore_case,ignore_patterns,expires_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL ? DAY))")
                .params(
                        id,
                        owner,
                        c.leftFileId(),
                        c.rightFileId(),
                        name,
                        c.mode(),
                        key,
                        fingerprint,
                        leftMode,
                        rightMode,
                        leftEncoding,
                        rightEncoding,
                        ignoreHeadersFooters,
                        ignoreFootnotes,
                        ignoreFullHalfWidth,
                        ignorePunctuation,
                        ignoreCase,
                        serializedPatterns.isEmpty() ? null : serializedPatterns,
                        days)
                .update();
        users.audit(owner, "COMPARISON_CREATE", id);
        return get(owner, id);
    }

    private static final String SELECT =
            """
        SELECT t.*, l.filename AS left_name,r.filename AS right_name,l.format AS left_format,r.format AS right_format,l.sha256 AS left_hash,r.sha256 AS right_hash FROM comparison_task t
        JOIN stored_file l ON l.id=t.left_file_id JOIN stored_file r ON r.id=t.right_file_id
        """;

    private View view(Map<String, Object> r) {
        return new View(
                (String) r.get("id"),
                (String) r.get("name"),
                (String) r.get("status"),
                (String) r.get("stage"),
                (String) r.get("mode"),
                (String) r.get("left_name"),
                (String) r.get("right_name"),
                time(r.get("created_at")),
                time(r.get("completed_at")),
                ((Number) r.get("insert_count")).intValue(),
                ((Number) r.get("delete_count")).intValue(),
                ((Number) r.get("replace_count")).intValue(),
                (String) r.get("error_code"),
                (String) r.get("error_message"),
                ((Number) r.get("attempt")).intValue(),
                (String) r.get("left_file_id"),
                (String) r.get("right_file_id"),
                (String) r.get("left_format"),
                (String) r.get("right_format"),
                time(r.get("expires_at")),
                r.get("deleted_at") == null
                                && ((Timestamp) r.get("expires_at"))
                                        .toInstant()
                                        .isBefore(java.time.Instant.now())
                        ? "EXPIRED"
                        : (String) r.get("lifecycle"),
                (String) r.get("left_hash"),
                (String) r.get("right_hash"),
                Map.ofEntries(
                        Map.entry("leftExtractionMode", (String) r.get("left_extraction")),
                        Map.entry("rightExtractionMode", (String) r.get("right_extraction")),
                        Map.entry("leftTextEncoding", (String) r.get("left_text_encoding")),
                        Map.entry("rightTextEncoding", (String) r.get("right_text_encoding")),
                        Map.entry(
                                "ignoreHeadersFooters",
                                String.valueOf(boolVal(r.get("ignore_headers_footers")))),
                        Map.entry(
                                "ignoreFootnotes",
                                String.valueOf(boolVal(r.get("ignore_foot_end_notes")))),
                        Map.entry(
                                "ignoreFullHalfWidth",
                                String.valueOf(boolVal(r.get("ignore_full_half_width")))),
                        Map.entry(
                                "ignorePunctuation",
                                String.valueOf(boolVal(r.get("ignore_punctuation")))),
                        Map.entry("ignoreCase", String.valueOf(boolVal(r.get("ignore_case")))),
                        Map.entry(
                                "ignorePatterns",
                                r.get("ignore_patterns") == null
                                        ? ""
                                        : (String) r.get("ignore_patterns"))));
    }

    private static boolean boolVal(Object v) {
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.intValue() != 0;
        return false;
    }

    private String time(Object v) {
        return v == null ? null : ((Timestamp) v).toInstant().toString();
    }

    private static final String VISIBLE =
            " AND t.deleted_at IS NULL AND t.expires_at>CURRENT_TIMESTAMP(6)";

    public View get(String owner, String id) {
        return view(
                db.sql(SELECT + " WHERE t.id=? AND t.owner_id=?" + VISIBLE)
                        .params(id, owner)
                        .query(new org.springframework.jdbc.core.ColumnMapRowMapper())
                        .optional()
                        .orElseThrow(AppException::notFound));
    }

    public List<View> list(String owner) {
        return db
                .sql(
                        SELECT
                                + " WHERE t.owner_id=?"
                                + VISIBLE
                                + " ORDER BY t.created_at DESC LIMIT 100")
                .param(owner)
                .query(new org.springframework.jdbc.core.ColumnMapRowMapper())
                .list()
                .stream()
                .map(this::view)
                .toList();
    }

    public record History(List<View> items, int page, int pageSize, long total) {}

    public History history(
            String owner,
            String query,
            String status,
            String from,
            String until,
            int page,
            int size) {
        if (page < 1 || page > 100000 || size < 1 || size > 100)
            throw new AppException(400, "INVALID_PAGE_SIZE", "分页参数超出范围");
        var args = new ArrayList<Object>();
        args.add(owner);
        String where = " WHERE t.owner_id=?" + VISIBLE;
        if (query != null && !query.isBlank()) {
            if (query.length() > 200)
                throw new AppException(400, "INVALID_QUERY", "搜索词不能超过 200 字符");
            where += " AND LOCATE(LOWER(?),LOWER(t.name))>0";
            args.add(query.strip());
        }
        if (status != null && !status.isBlank()) {
            if (!Set.of("QUEUED", "RUNNING", "CANCEL_REQUESTED", "CANCELED", "SUCCEEDED", "FAILED")
                    .contains(status)) throw new AppException(400, "INVALID_STATUS", "任务状态不正确");
            where += " AND t.status=?";
            args.add(status);
        }
        try {
            if (from != null && !from.isBlank()) {
                where += " AND t.created_at>=?";
                args.add(Timestamp.from(java.time.Instant.parse(from)));
            }
            if (until != null && !until.isBlank()) {
                where += " AND t.created_at<?";
                args.add(Timestamp.from(java.time.Instant.parse(until)));
            }
        } catch (java.time.format.DateTimeParseException e) {
            throw new AppException(400, "INVALID_DATE", "时间须为带时区的 ISO 8601 格式");
        }
        long total =
                db.sql("SELECT COUNT(*) FROM comparison_task t" + where)
                        .params(args)
                        .query(Long.class)
                        .single();
        args.add(size);
        args.add((page - 1) * size);
        var items =
                db
                        .sql(
                                SELECT
                                        + where
                                        + " ORDER BY t.created_at DESC,t.id DESC LIMIT ? OFFSET ?")
                        .params(args)
                        .query(new org.springframework.jdbc.core.ColumnMapRowMapper())
                        .list()
                        .stream()
                        .map(this::view)
                        .toList();
        return new History(items, page, size, total);
    }

    @Transactional
    public View rename(String owner, String id, String name) {
        if (name == null || name.isBlank() || name.strip().length() > 200)
            throw new AppException(400, "INVALID_NAME", "请输入 1–200 字符的名称");
        int changed =
                db.sql(
                                "UPDATE comparison_task t SET name=? WHERE t.id=? AND t.owner_id=?"
                                        + VISIBLE)
                        .params(name.strip(), id, owner)
                        .update();
        if (changed == 0) get(owner, id);
        users.audit(owner, "COMPARISON_RENAME", id);
        return get(owner, id);
    }

    public byte[] result(String owner, String id) {
        var row =
                db.sql(
                                "SELECT status,result_key FROM comparison_task t WHERE id=? AND owner_id=?"
                                        + VISIBLE)
                        .params(id, owner)
                        .query(new org.springframework.jdbc.core.ColumnMapRowMapper())
                        .optional()
                        .orElseThrow(AppException::notFound);
        if (!"SUCCEEDED".equals(row.get("status")))
            throw new AppException(409, "RESULT_NOT_READY", "任务结果尚未就绪");
        return store.get((String) row.get("result_key"));
    }

    public record ResultPage(
            String engineVersion,
            String mode,
            DiffEngine.Summary summary,
            List<String> warnings,
            List<DiffEngine.Row> rows,
            String leftParser,
            String rightParser,
            int totalRows,
            String nextCursor,
            Map<String, String> leftModelHashes,
            Map<String, String> rightModelHashes,
            Double ocrConfidenceThreshold,
            List<DiffEngine.LayoutItem> layoutItems) {}

    public ResultPage page(
            String owner, String id, String cursor, int limit, String type, boolean differences) {
        if (limit < 1 || limit > 1000)
            throw new AppException(400, "INVALID_PAGE_SIZE", "每页数量须为 1–1000");
        String filter = type == null ? "ALL" : type;
        if (!Set.of("ALL", "INSERT", "DELETE", "REPLACE").contains(filter))
            throw new AppException(400, "INVALID_FILTER", "差异类型不正确");
        String prefix = id + ":" + (differences ? "DIFF-" + filter : "ROWS") + ":";
        int offset = 0;
        if (cursor != null && !cursor.isBlank())
            try {
                String decoded =
                        new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
                if (!decoded.startsWith(prefix)) throw new IllegalArgumentException();
                offset = Integer.parseInt(decoded.substring(prefix.length()));
                if (offset < 0) throw new IllegalArgumentException();
            } catch (Exception e) {
                throw new AppException(400, "INVALID_CURSOR", "分页游标不正确或不属于当前查询");
            }
        var result = json.readValue(result(owner, id), DiffEngine.Result.class);
        var rows =
                differences
                        ? result.rows().stream()
                                .filter(
                                        r ->
                                                !r.type().equals("EQUAL")
                                                        && (filter.equals("ALL")
                                                                || r.type().equals(filter)))
                                .toList()
                        : result.rows();
        if (offset > rows.size()) throw new AppException(400, "INVALID_CURSOR", "分页位置超出结果范围");
        int end = Math.min(offset + limit, rows.size());
        String next =
                end < rows.size()
                        ? Base64.getUrlEncoder()
                                .withoutPadding()
                                .encodeToString((prefix + end).getBytes(StandardCharsets.UTF_8))
                        : null;
        return new ResultPage(
                result.engineVersion(),
                result.mode(),
                result.summary(),
                result.warnings(),
                rows.subList(offset, end),
                result.leftParser(),
                result.rightParser(),
                rows.size(),
                next,
                result.leftModelHashes(),
                result.rightModelHashes(),
                result.ocrConfidenceThreshold(),
                result.layoutItems());
    }

    @Transactional
    public View cancel(String owner, String id) {
        get(owner, id);
        int n =
                db.sql(
                                """
            UPDATE comparison_task SET status=IF(status='QUEUED','CANCELED','CANCEL_REQUESTED'),
              completed_at=IF(status='CANCELED',CURRENT_TIMESTAMP(6),completed_at)
            WHERE id=? AND owner_id=? AND status IN ('QUEUED','RUNNING')
            """)
                        .params(id, owner)
                        .update();
        if (n == 0) {
            var t = get(owner, id);
            if (!Set.of("CANCELED", "CANCEL_REQUESTED").contains(t.status()))
                throw new AppException(409, "ALREADY_FINISHED", "任务已经结束，无法取消");
        }
        users.audit(owner, "COMPARISON_CANCEL", id);
        return get(owner, id);
    }
}
