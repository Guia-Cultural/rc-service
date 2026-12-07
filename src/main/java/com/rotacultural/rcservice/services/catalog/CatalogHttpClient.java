package com.rotacultural.rcservice.services.catalog;

import com.rotacultural.rcservice.config.CatalogProperties;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Component
class CatalogHttpClient {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final Map<String, HostRequests> hosts = new ConcurrentHashMap<>();
    private final CatalogProperties properties;
    private final JsonMapper json;

    CatalogHttpClient(CatalogProperties properties, JsonMapper json) {
        this.properties = properties;
        this.json = json;
    }

    JsonNode post(String url, String accept, Map<String, String> parameters, Runnable countApiCall) {
        return post(url, accept, parameters, countApiCall, properties.getHttpTimeoutSeconds(),
                properties.getMaxRetries());
    }

    /** Versão com tempo limite e retentativas próprios, para consultas longas como a do Overpass por cidade. */
    JsonNode post(String url, String accept, Map<String, String> parameters, Runnable countApiCall,
                  int timeoutSeconds, int maxRetries) {
        return send(request(URI.create(url), accept, timeoutSeconds)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(parameters)))
                .build(), countApiCall, maxRetries);
    }

    private HttpRequest.Builder request(URI uri, String accept, int timeoutSeconds) {
        return HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("User-Agent", properties.getUserAgent())
                .header("Accept", accept);
    }

    private JsonNode send(HttpRequest request, Runnable countApiCall, int maxRetries) {
        String host = request.uri().getHost();
        for (int attempt = 0; ; attempt++) {
            long delay = Math.min(90, 2L << Math.min(attempt, 6));
            Failure failure;
            try {
                waitForHost(host, countApiCall);
                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                if (status >= 200 && status < 300) {
                    return json.readTree(response.body());
                }

                String body = response.body().toLowerCase(Locale.ROOT);
                // 502/504 do gateway do Wikidata Query Service indicam consulta pesada demais: tratar como
                // timeout permite dividir a consulta da cidade por categoria.
                boolean timeout = status == 408 || status == 502 || status == 504
                        || (status >= 500 && (body.contains("timeout") || body.contains("time limit")));
                failure = new Failure(host + " respondeu HTTP " + status, timeout);
                if (!timeout && status != 429 && (status < 500 || status >= 600)) {
                    throw failure;
                }
                delay = response.headers().firstValue("Retry-After")
                        .map(CatalogHttpClient::retryAfter).orElse(delay);
                if (delay < 0) {
                    delay = Math.min(90, 2L << Math.min(attempt, 6));
                }
            } catch (IOException | JacksonException ex) {
                boolean timeout = ex instanceof HttpTimeoutException;
                failure = new Failure(host + (timeout ? " excedeu o tempo limite" : " falhou ao responder"), timeout);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Consulta do catálogo interrompida", ex);
            }
            if (attempt >= maxRetries) {
                throw failure;
            }
            pause(Duration.ofSeconds(delay));
        }
    }

    private void waitForHost(String host, Runnable countApiCall) {
        HostRequests requests = hosts.computeIfAbsent(host, ignored -> new HostRequests());
        synchronized (requests) {
            if (requests.lastRequestAt != null) {
                long elapsed = System.nanoTime() - requests.lastRequestAt;
                long remaining = Duration.ofMillis(properties.getRequestDelayMs()).toNanos() - elapsed;
                if (remaining > 0) {
                    pause(Duration.ofNanos(remaining));
                }
            }
            countApiCall.run();
            requests.lastRequestAt = System.nanoTime();
        }
    }

    private static void pause(Duration delay) {
        try {
            Thread.sleep(delay);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Consulta do catálogo interrompida", ex);
        }
    }

    private static String form(Map<String, String> parameters) {
        return parameters.entrySet().stream()
                .map(entry -> URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8)
                        + "=" + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    private static long retryAfter(String value) {
        try {
            return Math.clamp(Long.parseLong(value.strip()), 0, 90);
        } catch (NumberFormatException ex) {
            try {
                return Math.clamp(Duration.between(ZonedDateTime.now(),
                        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)).toSeconds(), 0, 90);
            } catch (DateTimeParseException invalidDate) {
                return -1;
            }
        }
    }

    private static class HostRequests {
        private Long lastRequestAt;
    }

    static class Failure extends RuntimeException {
        final boolean timeout;

        Failure(String message, boolean timeout) {
            super(message);
            this.timeout = timeout;
        }
    }
}
