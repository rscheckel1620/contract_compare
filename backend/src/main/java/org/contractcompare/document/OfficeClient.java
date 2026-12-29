package org.contractcompare.document;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import org.contractcompare.common.AppException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Internal, network-isolated Office normalization; never sends data to a public service. */
@Component
public class OfficeClient {
    private final URI endpoint;
    private final HttpClient client =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public OfficeClient(@Value("${app.office.endpoint:http://office:8091}") String endpoint) {
        this.endpoint = URI.create(endpoint.endsWith("/") ? endpoint : endpoint + "/");
    }

    public Path normalize(Path input) {
        byte[] bytes = convert(input, "normalize", "doc");
        try {
            Path result = Files.createTempFile(input.getParent(), "normalized-", ".docx");
            try {
                Files.write(result, bytes);
                return result;
            } catch (Exception e) {
                Files.deleteIfExists(result);
                throw e;
            }
        } catch (Exception e) {
            throw new AppException(503, "OFFICE_UNAVAILABLE", "Word 兼容解析服务暂不可用，稍后自动重试");
        }
    }

    public byte[] preview(Path input, String format) {
        if (!java.util.Set.of("doc", "docx").contains(format))
            throw new AppException(415, "UNSUPPORTED_PREVIEW", "此格式无需 Word 预览转换");
        return convert(input, "preview", format);
    }

    private byte[] convert(Path input, String operation, String format) {
        try {
            var request =
                    HttpRequest.newBuilder(endpoint.resolve(operation))
                            .timeout(Duration.ofSeconds(90))
                            .header("Content-Type", "application/octet-stream")
                            .header("X-Document-Format", format)
                            .POST(HttpRequest.BodyPublishers.ofFile(input))
                            .build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var body = response.body()) {
                if (response.statusCode() == 422 || response.statusCode() == 413)
                    throw new AppException(
                            422, "INVALID_DOCUMENT", "旧版 Word 无法转换为可读取结构，请另存为 DOCX 后重试");
                if (response.statusCode() != 200)
                    throw new AppException(503, "OFFICE_UNAVAILABLE", "Word 兼容解析服务暂不可用，稍后自动重试");
                byte[] bytes = body.readNBytes(50 * 1024 * 1024 + 1);
                if (bytes.length > 50 * 1024 * 1024)
                    throw new AppException(413, "DOCUMENT_LIMIT", "Word 转换结果超过 50 MB");
                return bytes;
            }
        } catch (AppException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AppException(503, "OFFICE_UNAVAILABLE", "Word 兼容解析已中断");
        } catch (Exception e) {
            throw new AppException(503, "OFFICE_UNAVAILABLE", "Word 兼容解析服务暂不可用，稍后自动重试");
        }
    }
}
