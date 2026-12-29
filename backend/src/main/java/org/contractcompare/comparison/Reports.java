package org.contractcompare.comparison;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.contractcompare.common.AppException;
import org.contractcompare.storage.ObjectStore;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Reports {
    private final JdbcClient db;
    private final Tasks tasks;
    private final ObjectStore store;

    public Reports(JdbcClient db, Tasks tasks, ObjectStore store) {
        this.db = db;
        this.tasks = tasks;
        this.store = store;
    }

    @Transactional
    public Map<String, Object> create(String owner, String task, String format) {
        if (!Set.of("HTML", "JSON").contains(format == null ? "" : format))
            throw new AppException(400, "INVALID_REPORT_FORMAT", "报告格式为 HTML 或 JSON");
        db.sql("SELECT id FROM app_user WHERE id=? FOR UPDATE")
                .param(owner)
                .query(String.class)
                .single();
        if (!tasks.get(owner, task).status().equals("SUCCEEDED"))
            throw new AppException(409, "RESULT_NOT_READY", "比对成功后才能生成报告");
        String id = UUID.randomUUID().toString();
        db.sql(
                        "INSERT INTO report(id,task_id,owner_id,format) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE task_id=task_id")
                .params(id, task, owner, format)
                .update();
        id =
                db.sql("SELECT id FROM report WHERE task_id=? AND format=?")
                        .params(task, format)
                        .query(String.class)
                        .single();
        db.sql("UPDATE report SET status='QUEUED',attempt=0 WHERE id=? AND status='FAILED'")
                .param(id)
                .update();
        return get(owner, id);
    }

    public Map<String, Object> get(String owner, String id) {
        var r =
                db.sql(
                                "SELECT id,task_id AS taskId,format,status,created_at AS createdAt FROM report WHERE id=? AND owner_id=?")
                        .params(id, owner)
                        .query(new ColumnMapRowMapper())
                        .optional()
                        .orElseThrow(AppException::notFound);
        var task = tasks.get(owner, (String) r.get("taskId"));
        r.put("expiresAt", task.expiresAt());
        return r;
    }

    public byte[] content(String owner, String id) {
        var r = get(owner, id);
        if (!r.get("status").equals("READY"))
            throw new AppException(409, "REPORT_NOT_READY", "报告尚未就绪");
        return store.get(
                db.sql("SELECT object_key FROM report WHERE id=?")
                        .param(id)
                        .query(String.class)
                        .single());
    }

    public static byte[] html(Tasks.View task, DiffEngine.Result result) {
        var out =
                new StringBuilder(
                        "<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\"><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'\"><meta name=\"viewport\" content=\"width=device-width\"><title>合同文字比对报告</title><style>body{font:15px/1.7 system-ui,sans-serif;color:#243b47;margin:32px}h1{font-size:24px}table{border-collapse:collapse;width:100%;table-layout:fixed}td,th{border:1px solid #cad8df;padding:12px;vertical-align:top;overflow-wrap:anywhere;white-space:pre-wrap;text-align:left}th{background:#edf4f7}ins{background:#d8f4e6;text-decoration:none}del{background:#ffe3e1;text-decoration:none}.warning{border-left:4px solid #d99800;padding:8px 16px;background:#fff9e8}small{color:#657a87}footer{margin-top:24px}@media print{body{margin:0}tr{break-inside:avoid}}</style><h1>");
        out.append(escape(task.name()))
                .append("</h1><p>任务：")
                .append(escape(task.id()))
                .append(" · 模式：")
                .append(escape(task.mode()))
                .append(" · 完成时间：")
                .append(escape(task.completedAt()))
                .append("</p><p>基准 SHA-256：")
                .append(escape(task.leftSha256()))
                .append("<br>待审 SHA-256：")
                .append(escape(task.rightSha256()))
                .append("</p><p>新增 ")
                .append(result.summary().inserted())
                .append(" / 删除 ")
                .append(result.summary().deleted())
                .append(" / 修改 ")
                .append(result.summary().replaced())
                .append("</p>");
        for (String warning : result.warnings())
            out.append("<p class=\"warning\">").append(escape(warning)).append("</p>");
        if (result.summary().total() == 0) out.append("<p>在当前规则和已提取文字范围内未发现文本差异。</p>");
        if ("CONTENT".equals(result.mode()))
            out.append("<p>全文内容对齐：忽略中文排版间距与自动折行；默认保留数字、标点、否定词、大小写及英文词间空格。</p>");
        if (result.layoutItems() != null && !result.layoutItems().isEmpty()) {
            out.append(
                    "<details><summary>附加核对项（页眉页脚 / 脚注尾注 / 规则忽略 / 隐藏文字 / 页码，共 "
                            + result.layoutItems().size()
                            + " 项）</summary>");
            for (var item : result.layoutItems())
                out.append("<p>")
                        .append(item.side().equals("left") ? "基准" : "待审")
                        .append(" · ")
                        .append(escape(item.source().location()))
                        .append("：")
                        .append(escape(item.text()))
                        .append(" · ")
                        .append(escape(item.reason()))
                        .append("</p>");
            out.append("</details>");
        }
        out.append("<table><thead><tr><th>基准：")
                .append(escape(task.leftFilename()))
                .append("</th><th>待审：")
                .append(escape(task.rightFilename()))
                .append("</th></tr></thead><tbody>");
        for (var row : result.rows()) {
            out.append("<tr>");
            cell(out, row.left());
            cell(out, row.right());
            out.append("</tr>");
        }
        out.append("</tbody></table><footer><small>文字比对不覆盖印章、签名、版式或法律效力。引擎：")
                .append(escape(result.engineVersion()))
                .append("；解析：")
                .append(escape(result.leftParser()))
                .append(" / ")
                .append(escape(result.rightParser()))
                .append("<br>创建时配置：")
                .append(escape(new TreeMap<>(task.configuration()).toString()))
                .append("<br>基准 OCR 模型 SHA-256：")
                .append(escape(String.valueOf(result.leftModelHashes())))
                .append("<br>待审 OCR 模型 SHA-256：")
                .append(escape(String.valueOf(result.rightModelHashes())))
                .append("</small></footer></html>");
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void cell(StringBuilder out, DiffEngine.Side side) {
        out.append("<td>");
        if (side == null) out.append("<small>无对应内容</small>");
        else {
            out.append("<small>原文位置 ").append(side.line());
            if (side.source() != null)
                out.append(" · ")
                        .append(escape(side.source().location()))
                        .append(
                                side.source().confidence() != null
                                        ? " · OCR "
                                                + String.format(
                                                        Locale.ROOT,
                                                        "%.1f%%",
                                                        side.source().confidence() * 100)
                                        : "");
            out.append("</small><br>");
            if (side.sourceRanges() != null && side.sourceRanges().size() > 1) {
                out.append("<small>");
                side.sourceRanges().stream()
                        .map(r -> r.source().location())
                        .distinct()
                        .forEach(location -> out.append(escape(location)).append(" · "));
                out.append("</small><br>");
            }
            for (var span : side.spans()) {
                String tag =
                        span.kind().equals("INSERT")
                                ? "ins"
                                : span.kind().equals("DELETE") ? "del" : "span";
                out.append('<')
                        .append(tag)
                        .append('>')
                        .append(escape(span.text()))
                        .append("</")
                        .append(tag)
                        .append('>');
            }
            if (side.originalText() != null && !side.originalText().equals(side.text()))
                out.append("<details><summary>规范化前文字</summary>")
                        .append(escape(side.originalText()))
                        .append("</details>");
        }
        out.append("</td>");
    }

    private static String escape(String text) {
        return text == null
                ? ""
                : text.replace("&", "&amp;")
                        .replace("<", "&lt;")
                        .replace(">", "&gt;")
                        .replace("\"", "&quot;")
                        .replace("'", "&#39;");
    }
}
