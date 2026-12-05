package com.testpilot.engine;

import com.testpilot.dto.HttpResult;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

@Component
public class HttpExecutor {
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public HttpResult execute(HttpRequest request) throws IOException, InterruptedException {
        long start = System.nanoTime();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        return new HttpResult(response.statusCode(), response.body(), durationMs,
                response.headers().firstValue("Content-Type").orElse(null));
    }
}
