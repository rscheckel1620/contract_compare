package org.contractcompare.storage;

import java.net.URI;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

@Component
public class ObjectStore implements AutoCloseable {
    private final S3Client client;
    private final String bucket;

    public ObjectStore(
            @Value("${app.storage.endpoint}") String endpoint,
            @Value("${app.storage.region}") String region,
            @Value("${app.storage.bucket}") String bucket,
            @Value("${app.storage.access-key}") String access,
            @Value("${app.storage.secret-key}") String secret) {
        this.bucket = bucket;
        client =
                S3Client.builder()
                        .endpointOverride(URI.create(endpoint))
                        .region(Region.of(region))
                        .forcePathStyle(true)
                        .serviceConfiguration(
                                software.amazon.awssdk.services.s3.S3Configuration.builder()
                                        .chunkedEncodingEnabled(false)
                                        .build())
                        .requestChecksumCalculation(
                                software.amazon.awssdk.core.checksums.RequestChecksumCalculation
                                        .WHEN_REQUIRED)
                        .credentialsProvider(
                                StaticCredentialsProvider.create(
                                        AwsBasicCredentials.create(access, secret)))
                        .httpClientBuilder(
                                UrlConnectionHttpClient.builder()
                                        .connectionTimeout(java.time.Duration.ofSeconds(5))
                                        .socketTimeout(java.time.Duration.ofSeconds(30)))
                        .overrideConfiguration(
                                c -> c.apiCallTimeout(java.time.Duration.ofSeconds(90)))
                        .build();
    }

    public void initialize() {
        try {
            client.headBucket(r -> r.bucket(bucket));
        } catch (S3Exception e) {
            if (e.statusCode() != 404) throw e;
            client.createBucket(r -> r.bucket(bucket));
        }
    }

    public boolean healthy() {
        try {
            client.headBucket(r -> r.bucket(bucket));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public void put(String key, Path file, String type) {
        client.putObject(
                r -> r.bucket(bucket).key(key).contentType(type), RequestBody.fromFile(file));
    }

    public void put(String key, byte[] data, String type) {
        client.putObject(
                r -> r.bucket(bucket).key(key).contentType(type), RequestBody.fromBytes(data));
    }

    public byte[] get(String key) {
        return client.getObjectAsBytes(r -> r.bucket(bucket).key(key)).asByteArray();
    }

    public void download(String key, Path path) {
        client.getObject(r -> r.bucket(bucket).key(key), ResponseTransformer.toFile(path));
    }

    public void delete(String key) {
        client.deleteObject(r -> r.bucket(bucket).key(key));
    }

    public record StoredObject(String key, java.time.Instant modified) {}

    public record ScanPage(java.util.List<StoredObject> objects, String next) {}

    private static String encode(String value) {
        return java.util.Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(
                        (value == null ? "" : value)
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String decode(String value) {
        String result =
                new String(
                        java.util.Base64.getUrlDecoder().decode(value),
                        java.nio.charset.StandardCharsets.UTF_8);
        return result.isEmpty() ? null : result;
    }

    public ScanPage scanManaged(String cursor) {
        if (cursor == null || cursor.startsWith("C:")) {
            String token = cursor == null ? null : decode(cursor.substring(2));
            var page =
                    client.listObjectsV2(
                            r ->
                                    r.bucket(bucket)
                                            .prefix("subjects/")
                                            .maxKeys(100)
                                            .continuationToken(token));
            return new ScanPage(
                    page.contents().stream()
                            .map(o -> new StoredObject(o.key(), o.lastModified()))
                            .toList(),
                    page.isTruncated() ? "C:" + encode(page.nextContinuationToken()) : "V::");
        }
        String[] parts = cursor.split(":", -1);
        String key = decode(parts[1]), version = decode(parts[2]);
        var page =
                client.listObjectVersions(
                        r ->
                                r.bucket(bucket)
                                        .prefix("subjects/")
                                        .maxKeys(100)
                                        .keyMarker(key)
                                        .versionIdMarker(version));
        var entries = new java.util.ArrayList<StoredObject>();
        page.versions().forEach(o -> entries.add(new StoredObject(o.key(), o.lastModified())));
        page.deleteMarkers().forEach(o -> entries.add(new StoredObject(o.key(), o.lastModified())));
        return new ScanPage(
                entries,
                page.isTruncated()
                        ? "V:"
                                + encode(page.nextKeyMarker())
                                + ":"
                                + encode(page.nextVersionIdMarker())
                        : null);
    }

    public void purgeExact(String key) {
        for (int batch = 0; batch < 100; batch++) {
            var page = client.listObjectVersions(r -> r.bucket(bucket).prefix(key).maxKeys(1000));
            var versions = page.versions().stream().filter(v -> v.key().equals(key)).toList();
            var markers = page.deleteMarkers().stream().filter(v -> v.key().equals(key)).toList();
            if (versions.isEmpty() && markers.isEmpty()) {
                var current = client.listObjectsV2(r -> r.bucket(bucket).prefix(key).maxKeys(1));
                if (current.contents().stream().anyMatch(o -> o.key().equals(key))) delete(key);
                return;
            }
            for (var v : versions)
                client.deleteObject(r -> r.bucket(bucket).key(key).versionId(v.versionId()));
            for (var v : markers)
                client.deleteObject(r -> r.bucket(bucket).key(key).versionId(v.versionId()));
        }
        throw new IllegalStateException("Object versions require another cleanup pass");
    }

    public void purge(String prefix) {
        // Removing current objects alone leaves confidential historical versions behind.
        for (int batch = 0; batch < 100; batch++) {
            var versions =
                    client.listObjectVersions(r -> r.bucket(bucket).prefix(prefix).maxKeys(1000));
            if (versions.versions().isEmpty() && versions.deleteMarkers().isEmpty()) break;
            for (var v : versions.versions())
                client.deleteObject(r -> r.bucket(bucket).key(v.key()).versionId(v.versionId()));
            for (var v : versions.deleteMarkers())
                client.deleteObject(r -> r.bucket(bucket).key(v.key()).versionId(v.versionId()));
            if (batch == 99)
                throw new IllegalStateException("Version cleanup requires another pass");
        }
        for (int batch = 0; batch < 100; batch++) {
            var objects = client.listObjectsV2(r -> r.bucket(bucket).prefix(prefix).maxKeys(1000));
            if (objects.contents().isEmpty()) return;
            for (var object : objects.contents()) delete(object.key());
        }
        throw new IllegalStateException("Object cleanup requires another pass");
    }

    @Override
    public void close() {
        client.close();
    }
}
