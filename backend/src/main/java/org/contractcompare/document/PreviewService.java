package org.contractcompare.document;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import org.apache.pdfbox.Loader;
import org.contractcompare.common.AppException;
import org.springframework.stereotype.Service;

/**
 * On-demand Word page preview with a bounded, access-checked in-memory LRU cache. No derived
 * document is retained on disk or in object storage; every cache hit re-verifies ownership, expiry
 * and deletion status before returning bytes.
 */
@Service
public class PreviewService {
    private static final int MAX_CACHE_ENTRIES = 12;
    private static final long MAX_CACHE_BYTES = 48L * 1024 * 1024;
    private static final long CACHE_TTL_NANOS = Duration.ofMinutes(15).toNanos();

    private record CachedPdf(byte[] bytes, long expiresAtNanos) {}

    private final FilesService files;
    private final OfficeClient office;
    private final Semaphore slots = new Semaphore(4);
    private final Map<String, CachedPdf> cache = new LinkedHashMap<>(16, 0.75f, true);
    private long cachedBytes = 0;

    public PreviewService(FilesService files, OfficeClient office) {
        this.files = files;
        this.office = office;
    }

    public byte[] pdf(String owner, String id) {
        var info = files.info(owner, id);
        if (!Set.of("doc", "docx").contains(info.format()))
            throw new AppException(415, "UNSUPPORTED_PREVIEW", "此接口仅用于 Word 原文预览");
        String cacheKey = owner + ":" + id + ":" + info.sha256();
        byte[] hit = getCached(cacheKey);
        if (hit != null) {
            try {
                files.get(owner, id);
                return hit;
            } catch (AppException e) {
                evict(cacheKey);
                throw e;
            }
        }
        if (!slots.tryAcquire()) throw new AppException(503, "PREVIEW_BUSY", "原文预览正在准备中，请稍后重试");
        Path input = null;
        try {
            byte[] original =
                    files.content(owner, id); // Includes ownership, expiry and scan checks.
            input = Files.createTempFile("cc-preview-", "." + info.format());
            Files.write(input, original);
            byte[] pdf = office.preview(input, info.format());
            try (var document = Loader.loadPDF(pdf)) {
                if (document.isEncrypted() || document.getNumberOfPages() > 200)
                    throw new AppException(422, "PREVIEW_LIMIT", "预览最多支持 200 页且不可加密，请下载原件核对");
            }
            // Deletion/expiry while converting must not make a previously authorized result
            // readable.
            files.get(owner, id);
            putCached(cacheKey, pdf);
            return pdf;
        } catch (AppException e) {
            throw e;
        } catch (Exception e) {
            throw new AppException(422, "PREVIEW_FAILED", "未能生成原文页面预览，请下载原件核对");
        } finally {
            if (input != null)
                try {
                    Files.deleteIfExists(input);
                } catch (Exception ignored) {
                }
            slots.release();
        }
    }

    private synchronized byte[] getCached(String key) {
        CachedPdf entry = cache.get(key);
        if (entry == null) return null;
        if (System.nanoTime() > entry.expiresAtNanos()) {
            cache.remove(key);
            cachedBytes -= entry.bytes().length;
            return null;
        }
        return entry.bytes();
    }

    private synchronized void evict(String key) {
        CachedPdf removed = cache.remove(key);
        if (removed != null) cachedBytes -= removed.bytes().length;
    }

    private synchronized void putCached(String key, byte[] pdf) {
        if (pdf.length > MAX_CACHE_BYTES / 2) return;
        CachedPdf existing = cache.remove(key);
        if (existing != null) cachedBytes -= existing.bytes().length;
        long now = System.nanoTime();
        var iter = cache.entrySet().iterator();
        while (iter.hasNext()) {
            var e = iter.next();
            if (now > e.getValue().expiresAtNanos()
                    || cache.size() >= MAX_CACHE_ENTRIES
                    || cachedBytes + pdf.length > MAX_CACHE_BYTES) {
                cachedBytes -= e.getValue().bytes().length;
                iter.remove();
            } else {
                break;
            }
        }
        cache.put(key, new CachedPdf(pdf, now + CACHE_TTL_NANOS));
        cachedBytes += pdf.length;
    }
}
