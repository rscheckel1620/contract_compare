package org.contractcompare;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;

public class HealthProbe {
    public static void main(String[] args) throws Exception {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        var response =
                client.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080/actuator/health"))
                                .timeout(Duration.ofSeconds(5))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.discarding());
        System.exit(response.statusCode() == 200 ? 0 : 1);
    }
}
