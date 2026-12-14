package com.rotacultural.rcservice.services.catalog;

import com.rotacultural.rcservice.config.CatalogProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Resiliência dos provedores contra um servidor HTTP local: nenhuma chamada sai para a internet. */
class CatalogProvidersTests {
    private static final CatalogSource.City CITY = new CatalogSource.City("Q36947", "Salvador", "BA");

    private HttpServer server;
    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Function<String, Reply>> routes = new java.util.concurrent.ConcurrentHashMap<>();
    private CatalogProperties properties;
    private CatalogHttpClient http;

    record Reply(int status, String body, String retryAfter, long delayMillis) {
        static Reply ok(String body) { return new Reply(200, body, null, 0); }
        static Reply status(int code) { return new Reply(code, "{}", null, 0); }
        static Reply status(int code, String retryAfter) { return new Reply(code, "{}", retryAfter, 0); }
        static Reply slow(long millis) { return new Reply(200, "{}", null, millis); }
    }

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        properties = new CatalogProperties();
        properties.setUserAgent("teste");
        properties.setRequestDelayMs(0);
        properties.setRetryBaseDelayMs(1);
        properties.setHttpTimeoutSeconds(5);
        properties.setMaxRetries(3);
        properties.setOsmTimeoutSeconds(5);
        properties.setWikidataSparqlUrl(url("/wikidata"));
        properties.setOverpassUrl(url("/primary"));
        properties.setOverpassFallbackUrl(url("/fallback"));
        http = new CatalogHttpClient(properties, JsonMapper.builder().build());
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(path + "|" + body);
        Reply reply = routes.getOrDefault(path, ignored -> Reply.ok("{}")).apply(body);
        try {
            Thread.sleep(reply.delayMillis());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        if (reply.retryAfter() != null) {
            exchange.getResponseHeaders().add("Retry-After", reply.retryAfter());
        }
        byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        try {
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
        } catch (IOException clientGone) {
            // O cliente desistiu (teste de timeout).
        } finally {
            exchange.close();
        }
    }

    private String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private void sequence(String path, Reply... replies) {
        Deque<Reply> queue = new ArrayDeque<>(List.of(replies));
        Reply last = replies[replies.length - 1];
        routes.put(path, ignored -> {
            synchronized (queue) {
                return queue.isEmpty() ? last : queue.poll();
            }
        });
    }

    private long count(String path) {
        return requests.stream().filter(request -> request.startsWith(path + "|")).count();
    }

    @Test
    void retriesAfterTooManyRequestsHonoringRetryAfterAndCountsTheRetry() {
        sequence("/wikidata", Reply.status(429, "1"), Reply.ok("{\"ok\":true}"));
        Retries counter = new Retries();
        long begin = System.nanoTime();

        assertThat(http.post(url("/wikidata"), "application/json", Map.of("q", "x"), counter).path("ok").asBoolean())
                .isTrue();
        assertThat((System.nanoTime() - begin) / 1_000_000).isGreaterThanOrEqualTo(900);
        assertThat(counter.calls).isEqualTo(2);
        assertThat(counter.retries).isEqualTo(1);
    }

    @Test
    void retriesTransientGatewayErrorsAndStopsAfterTheLimit() {
        sequence("/wikidata", Reply.status(503), Reply.status(503), Reply.ok("{\"ok\":true}"));
        assertThat(http.post(url("/wikidata"), "application/json", Map.of("q", "x"), () -> { })
                .path("ok").asBoolean()).isTrue();
        assertThat(count("/wikidata")).isEqualTo(3);

        requests.clear();
        sequence("/wikidata", Reply.status(503));
        assertThatThrownBy(() -> http.post(url("/wikidata"), "application/json", Map.of("q", "x"), () -> { }))
                .isInstanceOfSatisfying(CatalogHttpClient.Failure.class, failure -> {
                    assertThat(failure.timeout).isFalse();
                    assertThat(failure.permanent).isFalse();
                });
        assertThat(count("/wikidata")).isEqualTo(4); // 1 + maxRetries

        requests.clear();
        sequence("/wikidata", Reply.status(502));
        assertThatThrownBy(() -> http.post(url("/wikidata"), "application/json", Map.of("q", "x"), () -> { }))
                .isInstanceOfSatisfying(CatalogHttpClient.Failure.class, failure -> {
                    assertThat(failure.timeout).isTrue(); // 502 sinaliza consulta pesada: o Wikidata divide
                    assertThat(failure.permanent).isFalse();
                });
        assertThat(count("/wikidata")).isEqualTo(2); // gateway: só uma retentativa
    }

    @Test
    void permanentClientErrorsAreNotRetried() {
        sequence("/wikidata", Reply.status(400));
        assertThatThrownBy(() -> http.post(url("/wikidata"), "application/json", Map.of("q", "x"), () -> { }))
                .isInstanceOfSatisfying(CatalogHttpClient.Failure.class, failure -> assertThat(failure.permanent).isTrue());
        assertThat(count("/wikidata")).isEqualTo(1);
    }

    @Test
    void aVeryLongRetryAfterStopsRetryingImmediately() {
        sequence("/wikidata", Reply.status(429, "600"));
        assertThatThrownBy(() -> http.post(url("/wikidata"), "application/json", Map.of("q", "x"), () -> { }))
                .isInstanceOfSatisfying(CatalogHttpClient.Failure.class, failure -> {
                    assertThat(failure.permanent).isTrue();
                    assertThat(failure.retryAfter).isEqualTo(600);
                });
        assertThat(count("/wikidata")).isEqualTo(1);
    }

    @Test
    void aRequestThatTimedOutIsNotRepeatedAndIsFlaggedAsTimeout() {
        sequence("/wikidata", Reply.slow(2500));
        assertThatThrownBy(() -> http.post(url("/wikidata"), "application/json", Map.of("q", "x"), () -> { }, 1, 3))
                .isInstanceOfSatisfying(CatalogHttpClient.Failure.class, failure -> {
                    assertThat(failure.timeout).isTrue();
                    assertThat(failure.getMessage()).contains("excedeu o tempo limite");
                });
        assertThat(count("/wikidata")).isEqualTo(1);
    }

    @Test
    void doesNotSleepPastTheStepDeadline() {
        sequence("/wikidata", Reply.status(503));
        Retries counter = new Retries();
        counter.secondsLeft = 0; // sem tempo para esperar o próximo backoff
        assertThatThrownBy(() -> http.post(url("/wikidata"), "application/json", Map.of("q", "x"), counter))
                .isInstanceOf(CatalogHttpClient.Failure.class);
        assertThat(count("/wikidata")).isEqualTo(1);
        assertThat(counter.retries).isZero();
    }

    @Test
    void wikidataSplitsATimedOutCityByCategoryAndThenByClass() {
        WikidataClient wikidata = new WikidataClient(http, properties);
        // A cidade inteira e a categoria Gastronomia (3 classes) estouram; consultas menores respondem.
        routes.put("/wikidata", body -> {
            String query = java.net.URLDecoder.decode(body, StandardCharsets.UTF_8);
            long classes = query.lines().filter(line -> line.contains("VALUES ?class")).findFirst().orElse("")
                    .chars().filter(ch -> ch == ':').count();
            boolean heavy = classes > 5 || (query.contains("wd:Q11707") && classes == 3);
            return heavy ? Reply.status(504) : Reply.ok("{\"results\":{\"bindings\":[]}}");
        });

        assertThat(wikidata.fetch(CITY, () -> { })).isEmpty();
        // completa (2 tentativas) + 7 categorias, sendo Gastronomia 2 tentativas + 3 consultas por classe
        assertThat(requests).hasSize(2 + 6 + 2 + 3);
        long perClass = requests.stream().filter(request -> {
            String query = java.net.URLDecoder.decode(request.substring(request.indexOf('|') + 1), StandardCharsets.UTF_8);
            return query.lines().anyMatch(line -> line.contains("VALUES ?class { wd:Q30022 }"));
        }).count();
        assertThat(perClass).isEqualTo(1);
    }

    @Test
    void wikidataDoesNotSplitOnAPermanentError() {
        WikidataClient wikidata = new WikidataClient(http, properties);
        sequence("/wikidata", Reply.status(400));
        assertThatThrownBy(() -> wikidata.fetch(CITY, () -> { })).isInstanceOf(CatalogHttpClient.Failure.class);
        assertThat(count("/wikidata")).isEqualTo(1);
    }

    @Test
    void overpassAlternatesMirrorsAndRecoversFromATransientFailure() {
        OsmPoiClient osm = new OsmPoiClient(http, properties);
        sequence("/primary", Reply.status(503));
        sequence("/fallback", Reply.ok("{\"elements\":[]}"));
        assertThat(osm.fetch(CITY, () -> { }).found()).isZero();
        assertThat(count("/primary")).isEqualTo(1);
        assertThat(count("/fallback")).isEqualTo(1);
    }

    @Test
    void overpassRetriesASecondRoundAfterTooManyRequestsAndRespectsRetryAfter() {
        OsmPoiClient osm = new OsmPoiClient(http, properties);
        sequence("/primary", Reply.status(429, "1"), Reply.ok("{\"elements\":[]}"));
        sequence("/fallback", Reply.status(502));
        Retries counter = new Retries();
        long begin = System.nanoTime();

        assertThat(osm.fetch(CITY, counter).found()).isZero();
        assertThat((System.nanoTime() - begin) / 1_000_000).isGreaterThanOrEqualTo(900);
        assertThat(counter.calls).isEqualTo(3); // primary 429, fallback 502, primary 200
        assertThat(counter.retries).isEqualTo(1);
    }

    @Test
    void overpassGivesUpAfterTwoRoundsAndDoesNotExceedTheCallBudget() {
        OsmPoiClient osm = new OsmPoiClient(http, properties);
        sequence("/primary", Reply.status(503));
        sequence("/fallback", Reply.status(503));
        Retries counter = new Retries();

        assertThatThrownBy(() -> osm.fetch(CITY, counter)).isInstanceOf(CatalogHttpClient.Failure.class);
        assertThat(counter.calls).isEqualTo(4);
    }

    @Test
    void overpassPermanentErrorDoesNotRepeatTheRound() {
        OsmPoiClient osm = new OsmPoiClient(http, properties);
        sequence("/primary", Reply.status(400));
        sequence("/fallback", Reply.status(400));
        assertThatThrownBy(() -> osm.fetch(CITY, () -> { })).isInstanceOf(CatalogHttpClient.Failure.class);
        assertThat(requests).hasSize(2);
    }

    @Test
    void overpassIncompleteAnswerRemarkIsTreatedAsTransient() {
        OsmPoiClient osm = new OsmPoiClient(http, properties);
        sequence("/primary", Reply.ok("{\"elements\":[],\"remark\":\"runtime error: timeout\"}"),
                Reply.ok("{\"elements\":[]}"));
        sequence("/fallback", Reply.ok("{\"elements\":[],\"remark\":\"out of memory\"}"));
        assertThat(osm.fetch(CITY, () -> { }).found()).isZero();
        assertThat(count("/primary")).isEqualTo(2);
    }

    /** Contador de chamadas com tempo restante configurável. */
    private static class Retries implements CatalogHttpClient.ApiCallCounter {
        int calls;
        int retries;
        long secondsLeft = Long.MAX_VALUE;

        @Override
        public void run() {
            calls++;
        }

        @Override
        public void retried() {
            retries++;
        }

        @Override
        public long secondsLeft() {
            return secondsLeft;
        }
    }
}
