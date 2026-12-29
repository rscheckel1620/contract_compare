package org.contractcompare.document;

import java.nio.file.*;
import java.security.*;
import java.util.*;
import org.contractcompare.common.AppException;
import org.contractcompare.storage.ObjectStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class FilesService {
    public record FileInfo(
            String id, String filename, String format, long sizeBytes, String sha256) {}

    private final JdbcClient db;
    private final ObjectStore store;

    public FilesService(JdbcClient db, ObjectStore store) {
        this.db = db;
        this.store = store;
    }

    public FileInfo upload(String owner, MultipartFile part) throws Exception {
        if (part.isEmpty()) throw new AppException(422, "EMPTY_FILE", "文件不能为空");
        if (part.getSize() > 50L * 1024 * 1024)
            throw new AppException(413, "FILE_TOO_LARGE", "文件不能超过 50 MiB");
        String filename =
                Optional.ofNullable(part.getOriginalFilename())
                        .orElse("document.txt")
                        .replace('\\', '/');
        filename = filename.substring(filename.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "");
        if (filename.isBlank() || filename.length() > 255)
            throw new AppException(400, "INVALID_FILENAME", "文件名为空或过长");
        String format = filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (!Set.of("txt", "docx", "doc", "pdf", "png", "jpg", "jpeg").contains(format))
            throw new AppException(415, "UNSUPPORTED_FORMAT", "支持 TXT、DOCX、DOC、PDF、PNG 和 JPG");
        String id = UUID.randomUUID().toString(), key = "subjects/" + owner + "/files/" + id;
        Path temp = Files.createTempFile("cc-upload-", ".bin");
        boolean stored = false;
        try {
            part.transferTo(temp);
            validateSignature(temp, format);
            var digest = MessageDigest.getInstance("SHA-256");
            try (var stream = new DigestInputStream(Files.newInputStream(temp), digest)) {
                stream.transferTo(java.io.OutputStream.nullOutputStream());
            }
            String hash = HexFormat.of().formatHex(digest.digest());
            store.put(key, temp, "application/octet-stream");
            stored = true;
            db.sql(
                            "INSERT INTO stored_file(id,owner_id,filename,format,object_key,size_bytes,sha256) VALUES(?,?,?,?,?,?,?)")
                    .params(id, owner, filename, format, key, part.getSize(), hash)
                    .update();
            return new FileInfo(id, filename, format, part.getSize(), hash);
        } catch (Exception e) {
            if (stored)
                try {
                    if (db.sql("SELECT COUNT(*) FROM stored_file WHERE id=?")
                                    .param(id)
                                    .query(Long.class)
                                    .single()
                            == 0) store.delete(key);
                } catch (Exception ignored) {
                }
            throw e;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public Map<String, Object> get(String owner, String id) {
        return db.sql(
                        "SELECT * FROM stored_file f WHERE id=? AND owner_id=? AND deleted_at IS NULL AND (created_at>DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 24 HOUR) OR EXISTS(SELECT 1 FROM comparison_task t WHERE (t.left_file_id=f.id OR t.right_file_id=f.id) AND t.deleted_at IS NULL AND t.expires_at>CURRENT_TIMESTAMP(6)))")
                .params(id, owner)
                .query(new org.springframework.jdbc.core.ColumnMapRowMapper())
                .optional()
                .orElseThrow(AppException::notFound);
    }

    private void validateSignature(Path path, String format) throws Exception {
        byte[] header;
        try (var input = Files.newInputStream(path)) {
            header = input.readNBytes(8);
        }
        String hex = HexFormat.of().formatHex(header);
        boolean valid =
                switch (format) {
                    case "png" -> hex.equals("89504e470d0a1a0a");
                    case "jpg", "jpeg" -> hex.startsWith("ffd8ff");
                    case "pdf" ->
                            new String(header, java.nio.charset.StandardCharsets.US_ASCII)
                                    .startsWith("%PDF-");
                    case "doc" -> hex.equals("d0cf11e0a1b11ae1");
                    case "docx" -> hex.startsWith("504b0304");
                    default -> true;
                };
        if (!valid) throw new AppException(415, "FORMAT_MISMATCH", "文件内容与扩展名不符，请使用原始文档格式上传");
    }

    public FileInfo info(String owner, String id) {
        var row = get(owner, id);
        return new FileInfo(
                id,
                (String) row.get("filename"),
                (String) row.get("format"),
                ((Number) row.get("size_bytes")).longValue(),
                (String) row.get("sha256"));
    }

    public byte[] content(String owner, String id) {
        var row = get(owner, id);
        if (!"CLEAN".equals(row.get("scan_status")))
            throw new AppException(409, "FILE_NOT_READY", "文件尚未通过安全检查，请先创建比对并等待处理");
        return store.get((String) row.get("object_key"));
    }
}
