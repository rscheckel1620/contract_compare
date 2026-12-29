package org.contractcompare.document;

import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.contractcompare.common.AppException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class OcrClient {
    public record Block(String text, double confidence, List<List<Double>> polygon) {}

    public record Result(
            String model,
            int width,
            int height,
            List<Block> blocks,
            java.util.Map<String, String> modelHashes,
            int orientationDegrees,
            Double orientationConfidence) {
        public Result(
                String model,
                int width,
                int height,
                List<Block> blocks,
                java.util.Map<String, String> modelHashes) {
            this(model, width, height, blocks, modelHashes, 0, null);
        }
    }

    private final HttpClient client =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final URI endpoint;
    private final JsonMapper json;

    public OcrClient(
            @Value("${app.ocr.endpoint:http://ocr-gateway:8090}") String endpoint,
            JsonMapper json) {
        this.endpoint = URI.create(endpoint + "/recognize");
        this.json = json;
    }

    public Result recognize(Path image) {
        try {
            var request =
                    HttpRequest.newBuilder(endpoint)
                            .timeout(Duration.ofSeconds(160))
                            .header("Content-Type", "application/octet-stream")
                            .POST(HttpRequest.BodyPublishers.ofFile(image))
                            .build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() == 422 || response.statusCode() == 413)
                throw new AppException(422, "INVALID_IMAGE", "图片无法识别或超过 4000 万像素限制");
            if (response.statusCode() != 200)
                throw new AppException(503, "OCR_UNAVAILABLE", "OCR 服务忙碌或暂不可用，请稍后重试");
            return json.readValue(response.body(), Result.class);
        } catch (AppException e) {
            throw e;
        } catch (Exception e) {
            throw new AppException(503, "OCR_UNAVAILABLE", "OCR 服务暂不可用，请稍后重试");
        }
    }
}
