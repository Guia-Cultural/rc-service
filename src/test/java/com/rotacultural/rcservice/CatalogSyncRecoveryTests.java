package com.rotacultural.rcservice;

import com.rotacultural.rcservice.config.CatalogProperties;
import com.rotacultural.rcservice.dtos.catalog.CatalogRunResp;
import com.rotacultural.rcservice.entities.CatalogSyncRun;
import com.rotacultural.rcservice.entities.CatalogSyncRun.Status;
import com.rotacultural.rcservice.entities.CatalogSyncRun.TriggerSource;
import com.rotacultural.rcservice.entities.Users;
import com.rotacultural.rcservice.entities.enums.Role;
import com.rotacultural.rcservice.repositories.CatalogSyncRunRepository;
import com.rotacultural.rcservice.repositories.PlaceImageRepository;
import com.rotacultural.rcservice.repositories.PlacesRepository;
import com.rotacultural.rcservice.repositories.UsersRepository;
import com.rotacultural.rcservice.repositories.FavoritesRepository;
import com.rotacultural.rcservice.repositories.FeedbacksRepository;
import com.rotacultural.rcservice.services.catalog.CatalogSource;
import com.rotacultural.rcservice.services.catalog.CatalogSyncService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Contrato de conclusão, recuperação direcionada, lease e proteção do token da sincronização do catálogo. */
@SpringBootTest(properties = {"app.seed.demo-users=false", "app.seed.demo-places=false"})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
class CatalogSyncRecoveryTests {
    private static final String RUNS = "/catalog/sync/runs";
    private static final String RECOVERY = "/catalog/sync/recovery";
    private static final String TOKEN_HEADER = "X-Catalog-Sync-Token";
    private static final String SYNC_TOKEN = UUID.randomUUID().toString();
    private static final String SALVADOR = "Salvador";
    private static final String RIO = "Rio de Janeiro";
    private static final OverpassStub OVERPASS = OverpassStub.start();

    @Autowired private CatalogSyncService catalog;
    @Autowired private CatalogSyncRunRepository runs;
    @Autowired private PlacesRepository places;
    @Autowired private PlaceImageRepository images;
    @Autowired private UsersRepository users;
    @Autowired private FavoritesRepository favorites;
    @Autowired private FeedbacksRepository feedbacks;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtEncoder jwtEncoder;
    @Autowired private MockMvc mvc;
    @Autowired private FakeSource source;
    @Autowired private CatalogProperties properties;

    @DynamicPropertySource
    static void catalogProperties(DynamicPropertyRegistry registry) {
        registry.add("catalog.sync.token", () -> SYNC_TOKEN);
        registry.add("catalog.overpass-url", () -> OVERPASS.url("/primary"));
        registry.add("catalog.overpass-fallback-url", () -> OVERPASS.url("/fallback"));
        registry.add("catalog.request-delay-ms", () -> "0");
        registry.add("catalog.retry-base-delay-ms", () -> "1");
        registry.add("catalog.max-retries", () -> "0");
    }

    @AfterAll
    static void stopOverpass() {
        OVERPASS.server.stop(0);
    }

    @BeforeEach
    void reset() {
        source.reset();
        properties.setOsmPois(false);
        properties.setMaxApiCallsPerRun(3000);
        properties.setStepDeadlineSeconds(150);
        OVERPASS.reset();
        feedbacks.deleteAllInBatch();
        favorites.deleteAllInBatch();
        images.deleteAllInBatch();
        places.deleteAllInBatch();
        runs.deleteAllInBatch();
        users.deleteAllInBatch();
    }

    @Test
    void successfulRunExposesTheCompletedContractWithoutPendencies() {
        source.candidates.put(SALVADOR, List.of(candidate("Museu do Porto")));
        CatalogRunResp run = catalog.step(catalog.start(false, TriggerSource.CLI, SALVADOR).run().id());

        assertThat(run.status()).isEqualTo(Status.COMPLETED);
        assertThat(run.state()).isEqualTo("COMPLETED");
        assertThat(run.done()).isTrue();
        assertThat(run.resumable()).isFalse();
        assertThat(run.pending()).isEmpty();
        assertThat(run.summary().failedCities()).isZero();
        assertThat(run.summary().processedCities()).isEqualTo(1);
        assertThat(run.report().getFirst()).doesNotContain("{rc:");
        assertThat(catalog.status().recoverable()).isFalse();
    }

    @Test
    void transientOsmFailureBecomesPendingAndTargetedRecoveryClearsItWithoutTouchingOtherSources() throws Exception {
        properties.setOsmPois(true);
        source.candidates.put(SALVADOR, List.of(candidate("Museu do Porto")));
        // Salvador: as duas rodadas (principal e espelho) recebem 503. Rio: responde na primeira tentativa.
        for (int index = 0; index < 2; index++) {
            OVERPASS.enqueue("/primary", 503, "{}");
            OVERPASS.enqueue("/fallback", 503, "{}");
        }
        OVERPASS.enqueue("/primary", 200, osm(501, "Bar Carioca"));
        CatalogRunResp run = catalog.start(false, TriggerSource.SCHEDULE, SALVADOR + "," + RIO).run();
        catalog.step(run.id());
        CatalogRunResp last = catalog.step(run.id());

        assertThat(last.status()).isEqualTo(Status.COMPLETED_WITH_ERRORS);
        assertThat(last.state()).isEqualTo("COMPLETED_WITH_ERRORS");
        assertThat(last.pending()).hasSize(1);
        assertThat(last.pending().getFirst().city()).isEqualTo(SALVADOR);
        assertThat(last.pending().getFirst().sources()).containsExactly("OSM");
        assertThat(last.summary().failedCities()).isEqualTo(1);
        assertThat(last.summary().affectedSources()).containsExactly("OSM");
        assertThat(last.summary().retries()).isGreaterThanOrEqualTo(1);
        assertThat(OVERPASS.bodies).hasSize(5); // 4 tentativas em Salvador (2 rodadas x 2 espelhos) + 1 em Rio
        long placesBefore = places.count();
        int wikidataVisits = source.visited.size();
        assertThat(catalog.status().recoverable()).isTrue();

        // Recuperação direcionada: só Salvador, só OSM (o Wikidata não é consultado de novo).
        OVERPASS.enqueue("/primary", 200, osm(101, "Restaurante Sabor Baiano"));
        MvcResult started = mvc.perform(post(RECOVERY).header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.triggerSource").value("RECOVERY"))
                .andExpect(jsonPath("$.totalCities").value(1))
                .andReturn();
        long recoveryId = json(started).path("id").asLong();
        CatalogRunResp recovered = catalog.step(recoveryId);

        assertThat(recovered.status()).isEqualTo(Status.COMPLETED);
        assertThat(recovered.pending()).isEmpty();
        assertThat(recovered.createdCount()).isEqualTo(1);
        assertThat(source.visited).hasSize(wikidataVisits);
        assertThat(places.count()).isEqualTo(placesBefore + 1);
        assertThat(catalog.status().pending()).isEmpty();
        assertThat(catalog.status().recoverable()).isFalse();
        mvc.perform(post(RECOVERY).header(TOKEN_HEADER, SYNC_TOKEN)).andExpect(status().isNoContent());

        // A recuperação é idempotente: repetir o passo da mesma execução não recria nada.
        assertThatThrownBy(() -> catalog.step(recoveryId)).hasMessageContaining("encerrada");
        assertThat(places.count()).isEqualTo(placesBefore + 1);
    }

    @Test
    void legacyReportOfTheScheduledRunCanBeRecoveredAfterDeploy() throws Exception {
        properties.setOsmPois(true);
        CatalogSyncRun legacy = new CatalogSyncRun();
        legacy.setTriggerSource("SCHEDULE");
        legacy.setStatus(Status.COMPLETED_WITH_ERRORS);
        legacy.setStartedAt(LocalDateTime.now(ZoneOffset.UTC).minusHours(2));
        legacy.setFinishedAt(LocalDateTime.now(ZoneOffset.UTC));
        legacy.setTotalCities(46);
        legacy.setNextCityIndex(46);
        legacy.setErrorCount(8);
        legacy.setReport(String.join("\n",
                "Salvador/BA — criados: 2, atualizados: 0, inalterados: 5 | OSM — gastronomia: 5, hospedagem: 2 (de 40 encontrados); criados: 7",
                "São Paulo/SP — erro: query.wikidata.org excedeu o tempo limite | OSM — erro: overpass.kumi.systems falhou ao responder",
                "São Luís/MA — criados: 1, atualizados: 0, inalterados: 2 | OSM — erro: overpass.kumi.systems falhou ao responder",
                "Florianópolis/SC — criados: 1, atualizados: 0 | Overpass indisponível. Enriquecimento OSM omitido (x) | OSM — erro: overpass-api.de respondeu HTTP 502",
                "Rio Branco/AC — criados: 0 | OSM — erro: overpass.kumi.systems falhou ao responder",
                "Paraty/RJ — criados: 0 | OSM — erro: overpass.kumi.systems falhou ao responder",
                "Mariana/MG — criados: 0 | OSM — erro: overpass.kumi.systems falhou ao responder",
                "Cachoeira/BA — criados: 0 | OSM — erro: overpass.kumi.systems falhou ao responder"));
        runs.save(legacy);

        var pending = catalog.status().pending();
        assertThat(pending).extracting(CatalogRunResp.Pending::city).containsExactlyInAnyOrder(
                "São Paulo", "São Luís", "Florianópolis", "Rio Branco", "Paraty", "Mariana", "Cachoeira");
        assertThat(pending).filteredOn(item -> item.city().equals("São Paulo")).singleElement()
                .satisfies(item -> assertThat(item.sources()).containsExactly("OSM", "WIKIDATA"));
        assertThat(pending).filteredOn(item -> !item.city().equals("São Paulo"))
                .allSatisfy(item -> assertThat(item.sources()).containsExactly("OSM"));

        MvcResult started = mvc.perform(post(RECOVERY).header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.totalCities").value(7))
                .andReturn();
        long id = json(started).path("id").asLong();
        CatalogRunResp last = null;
        for (int step = 0; step < 7; step++) {
            last = catalog.step(id);
        }
        assertThat(last.status()).isEqualTo(Status.COMPLETED);
        assertThat(source.visited).containsExactly("São Paulo");   // Wikidata só onde estava pendente
        assertThat(OVERPASS.bodies).hasSize(7);                    // OSM nas 7 cidades pendentes, nenhuma outra
        assertThat(catalog.status().pending()).isEmpty();
        // O histórico da execução original não é alterado.
        assertThat(runs.findById(legacy.getIdRun()).orElseThrow().getReport()).contains("São Paulo/SP — erro:");
    }

    @Test
    void activeLeaseAnswers409WithRetryAfterOnStartStepAndRecovery() throws Exception {
        CatalogRunResp run = catalog.start(false, TriggerSource.CLI, SALVADOR).run();
        var entity = runs.findById(run.id()).orElseThrow();
        entity.setLeaseUntil(LocalDateTime.now(ZoneOffset.UTC).plusSeconds(25));
        runs.save(entity);

        for (var request : List.of(post(RUNS), post(RUNS + "/{id}/step", run.id()), post(RECOVERY))) {
            MvcResult result = mvc.perform(request.header(TOKEN_HEADER, SYNC_TOKEN))
                    .andExpect(status().isConflict()).andReturn();
            long retryAfter = Long.parseLong(result.getResponse().getHeader("Retry-After"));
            assertThat(retryAfter).isBetween(5L, 60L);
        }
        assertThat(source.visited).isEmpty();
    }

    @Test
    void expiredLeaseIsReportedAsInterruptedAndTheSameRunIsResumed() throws Exception {
        source.candidates.put(SALVADOR, List.of(candidate("Museu do Porto")));
        CatalogRunResp run = catalog.start(false, TriggerSource.CLI, SALVADOR).run();
        var entity = runs.findById(run.id()).orElseThrow();
        entity.setLeaseUntil(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1));
        runs.save(entity);

        CatalogRunResp interrupted = catalog.get(run.id());
        assertThat(interrupted.state()).isEqualTo("INTERRUPTED");
        assertThat(interrupted.resumable()).isTrue();
        assertThat(interrupted.done()).isFalse();
        mvc.perform(post(RUNS).header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(run.id()));
        mvc.perform(post(RUNS + "/{id}/step", run.id()).header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("COMPLETED"));
        assertThat(runs.count()).isEqualTo(1);
    }

    @Test
    void permanentFailureNeverBecomesSuccessAndIsNotRepeatedInsideTheStep() {
        properties.setOsmPois(true);
        source.failures.add(SALVADOR);
        OVERPASS.enqueue("/primary", 400, "erro");
        OVERPASS.enqueue("/fallback", 400, "erro");
        CatalogRunResp run = catalog.step(catalog.start(false, TriggerSource.SCHEDULE, SALVADOR).run().id());

        assertThat(run.status()).isEqualTo(Status.COMPLETED_WITH_ERRORS);
        assertThat(run.done()).isTrue();
        assertThat(run.errorCount()).isEqualTo(2);
        assertThat(run.pending().getFirst().sources()).containsExactly("OSM", "WIKIDATA");
        assertThat(OVERPASS.bodies).hasSize(2); // 4xx permanente: uma tentativa por espelho, sem segunda rodada
    }

    @Test
    void stepDeadlineLeavesTheSourcePendingInsteadOfHoldingTheRequest() {
        properties.setStepDeadlineSeconds(0);
        source.calls = 1;
        source.candidates.put(SALVADOR, List.of(candidate("Museu do Porto")));
        CatalogRunResp run = catalog.step(catalog.start(false, TriggerSource.SCHEDULE, SALVADOR).run().id());

        assertThat(run.status()).isEqualTo(Status.COMPLETED_WITH_ERRORS);
        assertThat(run.pending().getFirst().sources()).containsExactly("WIKIDATA");
        assertThat(run.pending().getFirst().detail()).contains("Tempo máximo do passo");
        assertThat(places.count()).isZero();
    }

    @Test
    void budgetPauseIsReportedAsResumableAndRecoveryResumesTheSameRun() throws Exception {
        properties.setMaxApiCallsPerRun(1);
        source.calls = 2;
        source.candidates.put(SALVADOR, List.of(candidate("Museu do Porto")));
        CatalogRunResp run = catalog.start(false, TriggerSource.CLI, SALVADOR).run();
        CatalogRunResp paused = catalog.step(run.id());

        assertThat(paused.state()).isEqualTo("PAUSED_BUDGET");
        assertThat(paused.resumable()).isTrue();
        assertThat(paused.done()).isFalse();
        mvc.perform(post(RECOVERY).header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(run.id()));
    }

    @Test
    void unexpectedProcessingFailureReleasesTheLeaseAndNeverCompletesTheRun() {
        source.candidates.put(SALVADOR, List.of(candidate("Museu do Porto")));
        CatalogRunResp run = catalog.start(false, TriggerSource.CLI, SALVADOR).run();
        users.deleteAllInBatch(); // sem o usuário do sistema a gravação do local falha (erro de processamento)

        assertThatThrownBy(() -> catalog.step(run.id())).isInstanceOf(RuntimeException.class);
        CatalogRunResp after = catalog.get(run.id());
        assertThat(after.status()).isEqualTo(Status.RUNNING);
        assertThat(after.leaseUntil()).isNull();
        assertThat(after.nextCityIndex()).isZero();
        assertThat(after.resumable()).isTrue();
        assertThat(places.count()).isZero();
    }

    @Test
    void concurrentStartsCreateASingleRun() throws Exception {
        List<Object> outcomes = runConcurrently(4, () -> catalog.start(false, TriggerSource.CLI, SALVADOR));
        assertThat(runs.count()).isEqualTo(1);
        assertThat(outcomes).hasSize(4);
        // Quem não pega o lock recebe 409 com Retry-After; quem chega depois retoma a mesma execução.
        assertThat(outcomes.stream().filter(Throwable.class::isInstance)).allSatisfy(ex ->
                assertThat(((org.springframework.web.server.ResponseStatusException) ex).getStatusCode().value())
                        .isEqualTo(409));
        assertThat(outcomes.stream().filter(CatalogSyncService.StartResult.class::isInstance)
                .filter(result -> ((CatalogSyncService.StartResult) result).created()).count()).isEqualTo(1);
    }

    @Test
    void concurrentStepsProcessTheCityOnlyOnce() throws Exception {
        source.candidates.put(SALVADOR, List.of(candidate("Museu do Porto")));
        source.delayMillis = 600;
        long id = catalog.start(false, TriggerSource.CLI, SALVADOR).run().id();
        List<Object> outcomes = runConcurrently(3, () -> catalog.step(id));

        assertThat(source.visited).containsExactly(SALVADOR);
        assertThat(outcomes.stream().filter(CatalogRunResp.class::isInstance)).hasSize(1);
        assertThat(outcomes.stream().filter(Throwable.class::isInstance)).hasSize(2);
        assertThat(places.count()).isEqualTo(1);
        assertThat(catalog.get(id).state()).isEqualTo("COMPLETED");
    }

    @Test
    void invalidOrMissingCredentialsAreRejectedAndTheTokenIsNeverEchoedNorLogged(CapturedOutput output) throws Exception {
        String wrong = UUID.randomUUID().toString();
        MvcResult denied = mvc.perform(post(RECOVERY).header(TOKEN_HEADER, wrong))
                .andExpect(status().isUnauthorized()).andReturn();
        mvc.perform(post(RECOVERY)).andExpect(status().isUnauthorized());
        mvc.perform(post(RECOVERY).header("Authorization", bearer(Role.USUARIO))).andExpect(status().isForbidden());
        mvc.perform(get("/catalog/sync/status").header("Authorization", bearer(Role.NATIVO)))
                .andExpect(status().isForbidden());
        MvcResult allowed = mvc.perform(get("/catalog/sync/status").header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isOk()).andReturn();
        MvcResult busy = null;
        long id = catalog.start(false, TriggerSource.CLI, SALVADOR).run().id();
        var entity = runs.findById(id).orElseThrow();
        entity.setLeaseUntil(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(1));
        runs.save(entity);
        busy = mvc.perform(post(RECOVERY).header(TOKEN_HEADER, SYNC_TOKEN)).andExpect(status().isConflict()).andReturn();

        for (MvcResult result : List.of(denied, allowed, busy)) {
            assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain(SYNC_TOKEN, wrong);
            assertThat(result.getResponse().getHeaderNames().stream()
                    .map(name -> String.valueOf(result.getResponse().getHeaders(name))).toList().toString())
                    .doesNotContain(SYNC_TOKEN, wrong);
        }
        assertThat(output.getAll()).doesNotContain(SYNC_TOKEN).doesNotContain(wrong);
    }

    // ---- apoio ----

    private List<Object> runConcurrently(int threads, Callable<Object> action) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (int index = 0; index < threads; index++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                try {
                    return action.call();
                } catch (Exception ex) {
                    return ex;
                }
            }));
        }
        ready.await();
        go.countDown();
        List<Object> outcomes = new ArrayList<>();
        for (Future<Object> future : futures) {
            outcomes.add(future.get());
        }
        pool.shutdown();
        return outcomes;
    }

    private tools.jackson.databind.JsonNode json(MvcResult result) throws Exception {
        return JsonMapper.builder().build().readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static String osm(long id, String name) {
        return JsonMapper.builder().build().writeValueAsString(Map.of("elements", List.of(Map.of(
                "type", "node", "id", id, "lat", -12.98, "lon", -38.51,
                "tags", Map.of("amenity", "restaurant", "name", name)))));
    }

    private static CatalogSource.Photo photo() {
        return new CatalogSource.Photo("File:Fachada.jpg", "https://upload.wikimedia.org/thumb/Fachada.jpg",
                "image/jpeg", "https://commons.wikimedia.org/wiki/File:Fachada.jpg", "Pessoa", "CC BY-SA 4.0",
                "https://creativecommons.org/licenses/by-sa/4.0/");
    }

    private static CatalogSource.Candidate candidate(String name) {
        return new CatalogSource.Candidate("Q900001", name, "Arte & Museus", new java.math.BigDecimal("-12.97500000"),
                new java.math.BigDecimal("-38.51300000"), "Descrição", "Rua do Porto", "40020010", null, null,
                null, null, "Wikidata: CC0", "Wikidata", List.of(photo()));
    }

    private Users user(Role role) {
        Users person = new Users();
        person.setName("Pessoa de teste");
        person.setEmail(UUID.randomUUID() + "@example.com");
        person.setPassword(passwordEncoder.encode(UUID.randomUUID().toString()));
        person.setRole(role);
        return users.save(person);
    }

    private String bearer(Role role) {
        Users person = user(role);
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer("rc-service").issuedAt(now).expiresAt(now.plusSeconds(60))
                .subject(person.getIdUser().toString()).build();
        return "Bearer " + jwtEncoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    @TestConfiguration
    static class Sources {
        @Bean
        @Primary
        FakeSource fakeCatalogSource() {
            return new FakeSource();
        }
    }

    static class FakeSource implements CatalogSource {
        final Map<String, List<Candidate>> candidates = new HashMap<>();
        final Set<String> failures = new HashSet<>();
        final List<String> visited = Collections.synchronizedList(new ArrayList<>());
        int calls;
        long delayMillis;

        void reset() {
            candidates.clear();
            failures.clear();
            visited.clear();
            calls = 0;
            delayMillis = 0;
        }

        @Override
        public CityResult fetch(City city, Runnable countApiCall) {
            visited.add(city.name());
            for (int index = 0; index < calls; index++) {
                countApiCall.run();
            }
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            if (failures.contains(city.name())) {
                throw new IllegalStateException("Falha de fonte simulada");
            }
            return new CityResult(candidates.getOrDefault(city.name(), List.of()), 0, null);
        }
    }

    static class OverpassStub {
        final HttpServer server;
        final Map<String, Deque<String[]>> responses = new ConcurrentHashMap<>();
        final List<String> bodies = Collections.synchronizedList(new ArrayList<>());

        private OverpassStub(HttpServer server) {
            this.server = server;
        }

        static OverpassStub start() {
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                OverpassStub stub = new OverpassStub(server);
                server.createContext("/", exchange -> {
                    stub.bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    String[] response = stub.responses
                            .computeIfAbsent(exchange.getRequestURI().getPath(), ignored -> new ArrayDeque<>()).poll();
                    int code = response == null ? 200 : Integer.parseInt(response[0]);
                    byte[] body = (response == null ? "{\"elements\":[]}" : response[1]).getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(code, body.length);
                    try (OutputStream output = exchange.getResponseBody()) {
                        output.write(body);
                    }
                });
                server.start();
                return stub;
            } catch (IOException ex) {
                throw new IllegalStateException(ex);
            }
        }

        String url(String path) {
            return "http://127.0.0.1:" + server.getAddress().getPort() + path;
        }

        void enqueue(String path, int code, String body) {
            responses.computeIfAbsent(path, ignored -> new ArrayDeque<>()).add(new String[]{String.valueOf(code), body});
        }

        void reset() {
            responses.clear();
            bodies.clear();
        }
    }
}
