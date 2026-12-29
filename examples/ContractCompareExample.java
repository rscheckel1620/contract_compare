// Java 21 / Spring Boot 4.1.1 project: requires Spring Web and its Jackson JSON converter.
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

public final class ContractCompareExample {
    private static final ParameterizedTypeReference<Map<String, Object>> OBJECT =
            new ParameterizedTypeReference<>() {};

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || System.getenv("CONTRACT_API_KEY") == null) {
            throw new IllegalArgumentException("Set CONTRACT_API_KEY and provide two file paths.");
        }
        String origin = System.getenv().getOrDefault("CONTRACT_BASE_URL", "http://localhost:18120");
        var client = RestClient.builder().baseUrl(origin + "/api/v1")
                .defaultHeader("Authorization", "Bearer " + System.getenv("CONTRACT_API_KEY"))
                .build();
        String left = upload(client, Path.of(args[0])), right = upload(client, Path.of(args[1]));
        String key = UUID.randomUUID().toString(); // Persist and reuse for an uncertain create retry.
        var payload = new java.util.LinkedHashMap<String, Object>();
        payload.put("leftFileId", left);
        payload.put("rightFileId", right);
        payload.put("mode", "CONTENT");
        payload.put("name", "Java 示例");
        // Optional opt-in ignore flags (all default to false / empty):
        // payload.put("ignoreHeadersFooters", true);
        // payload.put("ignoreFootnotes", false);
        // payload.put("ignoreFullHalfWidth", false);
        // payload.put("ignorePunctuation", false);
        // payload.put("ignoreCase", false);
        // payload.put("ignorePatterns", "内部机密\n/打印时间[:：]\\s*\\d{4}-\\d{2}-\\d{2}/");
        if ("true".equalsIgnoreCase(System.getenv("CONTRACT_IGNORE_HEADERS_FOOTERS"))) {
            payload.put("ignoreHeadersFooters", true);
        }
        var task = client.post().uri("/comparisons").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve().body(OBJECT);
        String id = (String) task.get("id");
        long deadline = System.nanoTime() + Duration.ofMinutes(25).toNanos();
        while (java.util.Set.of("QUEUED", "RUNNING", "CANCEL_REQUESTED").contains(task.get("status"))) {
            if (System.nanoTime() > deadline) throw new IllegalStateException("Polling timed out for " + id);
            Thread.sleep(5000);
            task = client.get().uri("/comparisons/{id}", id).retrieve().body(OBJECT);
        }
        if (!"SUCCEEDED".equals(task.get("status"))) {
            throw new IllegalStateException(task.get("status") + ": " + task.get("errorCode"));
        }
        String cursor = null;
        int rows = 0;
        do {
            final String next = cursor;
            var result = client.get().uri(builder -> {
                builder.path("/comparisons/{id}/result").queryParam("limit", 1000);
                if (next != null) builder.queryParam("cursor", next);
                return builder.build(id);
            }).retrieve().body(OBJECT);
            // Handle rows here; indices are Unicode code points, not Java char offsets.
            rows += ((java.util.List<?>) result.get("rows")).size();
            cursor = (String) result.get("nextCursor");
        } while (cursor != null);
        System.out.println("Completed " + id + ": " + rows + " aligned rows.");
    }

    private static String upload(RestClient client, Path path) {
        var body = new LinkedMultiValueMap<String, Object>();
        body.add("file", new FileSystemResource(path));
        return (String) client.post().uri("/files").contentType(MediaType.MULTIPART_FORM_DATA)
                .body(body).retrieve().body(OBJECT).get("id");
    }
}
