package com.rotacultural.rcservice;

import com.rotacultural.rcservice.config.CatalogProperties;
import com.rotacultural.rcservice.entities.CatalogSyncRun;
import com.rotacultural.rcservice.dtos.catalog.CatalogRunResp;
import com.rotacultural.rcservice.entities.CatalogSyncRun.Status;
import com.rotacultural.rcservice.entities.CatalogSyncRun.TriggerSource;
import com.rotacultural.rcservice.entities.Favorites;
import com.rotacultural.rcservice.entities.Feedbacks;
import com.rotacultural.rcservice.entities.PlaceImage;
import com.rotacultural.rcservice.entities.Places;
import com.rotacultural.rcservice.entities.Users;
import com.rotacultural.rcservice.entities.enums.Origin;
import com.rotacultural.rcservice.entities.enums.Role;
import com.rotacultural.rcservice.repositories.CatalogSyncRunRepository;
import com.rotacultural.rcservice.repositories.CategoriesRepository;
import com.rotacultural.rcservice.repositories.FavoritesRepository;
import com.rotacultural.rcservice.repositories.FeedbacksRepository;
import com.rotacultural.rcservice.repositories.PlaceImageRepository;
import com.rotacultural.rcservice.repositories.PlacesRepository;
import com.rotacultural.rcservice.repositories.UsersRepository;
import com.rotacultural.rcservice.services.catalog.CatalogSource;
import com.rotacultural.rcservice.services.catalog.CatalogSource.Candidate;
import com.rotacultural.rcservice.services.catalog.CatalogSource.Photo;
import com.rotacultural.rcservice.services.catalog.CatalogSyncService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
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
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"app.seed.demo-users=false", "app.seed.demo-places=false",
        "catalog.import-without-photo=false"})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
class CatalogSyncIntegrationTests {
    private static final String RUNS = "/catalog/sync/runs";
    private static final String TOKEN_HEADER = "X-Catalog-Sync-Token";
    private static final String SYNC_TOKEN = UUID.randomUUID().toString();
    private static final String SYSTEM_EMAIL = "catalogo@rotacultural.local";
    private static final String SALVADOR = "Salvador";
    private static final String RIO = "Rio de Janeiro";
    private static final String QID = "Q900001";
    private static final BigDecimal LATITUDE = new BigDecimal("-12.97500000");
    private static final BigDecimal LONGITUDE = new BigDecimal("-38.51300000");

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
    @Autowired private CategoriesRepository categories;

    // Overpass falso: responde, em ordem, o que cada teste enfileirar para /primary e /fallback.
    private static final OverpassStub OVERPASS = OverpassStub.start();

    @DynamicPropertySource
    static void catalogToken(DynamicPropertyRegistry registry) {
        registry.add("catalog.sync.token", () -> SYNC_TOKEN);
        registry.add("catalog.overpass-url", () -> OVERPASS.url("/primary"));
        registry.add("catalog.overpass-fallback-url", () -> OVERPASS.url("/fallback"));
        registry.add("catalog.request-delay-ms", () -> "0");
        registry.add("catalog.max-retries", () -> "0");
    }

    @AfterAll
    static void stopOverpass() {
        OVERPASS.server.stop(0);
    }

    @BeforeEach
    void reset() {
        source.candidates.clear();
        source.visited.clear();
        source.failures.clear();
        source.calls = 0;
        properties.setImportWithoutPhoto(false);
        properties.setMaxApiCallsPerRun(3000);
        properties.setOsmPois(false);
        properties.setOsmMaxFood(25);
        properties.setOsmMaxLodging(12);
        OVERPASS.reset();
        feedbacks.deleteAllInBatch();
        favorites.deleteAllInBatch();
        images.deleteAllInBatch();
        places.deleteAllInBatch();
        runs.deleteAllInBatch();
        users.deleteAllInBatch();
    }

    @Test
    void createsApprovedPlaceWithAttributionAndRemainsIdempotent() throws Exception {
        supply("Museu do Porto", "Descrição original", validPhoto("Fachada"), validPhoto("Interior"));
        source.calls = 2;

        CatalogRunResp first = syncOne(false);
        assertThat(first.status()).isEqualTo(Status.COMPLETED);
        assertThat(first.createdCount()).isEqualTo(1);
        assertThat(first.apiCalls()).isEqualTo(2);
        assertThat(first.report()).hasSize(1);
        Places place = catalogPlace();
        assertThat(place.getOrigin()).isEqualTo(Origin.IMPORTADO);
        assertThat(place.getWikidataId()).isEqualTo(QID);
        assertThat(place.getStatus().name()).isEqualTo("APROVADO");
        assertThat(place.getCoverImage()).isEqualTo(validPhoto("Fachada").url());
        assertThat(place.getCreateBy().getEmail()).isEqualTo(SYSTEM_EMAIL);
        assertThat(place.getCreateBy().getRole()).isEqualTo(Role.USUARIO);
        mvc.perform(get("/places/{id}", place.getIdLoc()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.origin").value("IMPORTADO"))
                .andExpect(jsonPath("$.postalCode").value("40020-010"))
                .andExpect(jsonPath("$.images[0].cover").value(true))
                .andExpect(jsonPath("$.images[0].author").value("Pessoa & equipe"))
                .andExpect(jsonPath("$.images[0].license").value("CC BY-SA 4.0"));

        CatalogRunResp second = syncOne(false);
        assertThat(second.createdCount()).isZero();
        assertThat(second.unchangedCount()).isEqualTo(1);
        assertThat(places.count()).isEqualTo(1);
        assertThat(images.count()).isEqualTo(2);
        assertThat(users.count()).isEqualTo(1);
        assertThat(catalogPlace().getIdLoc()).isEqualTo(place.getIdLoc());
    }

    @Test
    void updatesInPlaceAndPreservesStatusOwnerUploadsFavoritesAndFeedback() {
        supply("Museu do Porto", "Descrição original", validPhoto("Fachada"));
        syncOne(false);
        Places place = catalogPlace();
        place.setStatus(com.rotacultural.rcservice.entities.enums.Status.REJEITADO);
        places.save(place);

        Users visitor = user(Role.USUARIO);
        favorites.save(new Favorites(visitor, place, null));
        Feedbacks feedback = new Feedbacks();
        feedback.setPlaces(place);
        feedback.setUser(visitor);
        feedback.setAssessment(4.0);
        Long feedbackId = feedbacks.save(feedback).getIdFeed();

        PlaceImage upload = new PlaceImage();
        upload.setPlace(place);
        upload.setUrl("/uploads/places/test-cover.jpg");
        upload.setCover(true);
        Long uploadId = images.save(upload).getIdImage();

        supply("Museu do Porto", "Descrição atualizada", validPhoto("Interior"));
        CatalogRunResp update = syncOne(false);

        Places updated = catalogPlace();
        assertThat(update.updatedCount()).isEqualTo(1);
        assertThat(updated.getIdLoc()).isEqualTo(place.getIdLoc());
        assertThat(updated.getDescription()).isEqualTo("Descrição atualizada");
        assertThat(updated.getStatus().name()).isEqualTo("REJEITADO");
        assertThat(updated.getCreateBy().getIdUser()).isEqualTo(place.getCreateBy().getIdUser());
        assertThat(updated.getCoverImage()).isEqualTo(upload.getUrl());
        assertThat(images.findById(uploadId)).isPresent().get().satisfies(image -> {
            assertThat(image.getCover()).isTrue();
            assertThat(image.getSourceUrl()).isNull();
        });
        assertThat(images.findByPlace_IdLocOrderByIdImage(place.getIdLoc())).hasSize(2);
        assertThat(favorites.count()).isEqualTo(1);
        assertThat(feedbacks.findById(feedbackId)).isPresent();
    }

    @Test
    void adminPutLocksImportedPlace() throws Exception {
        supply("Museu do Porto", "Descrição original", validPhoto("Fachada"));
        syncOne(false);
        Places place = catalogPlace();
        String payload = """
                {"name":"Museu revisado","description":"Revisão da curadoria","catId":%d,
                 "address":"Rua do Porto","city":"Salvador","state":"BA","country":"Brasil",
                 "businessHours":"09h às 17h","price":"GRATUITO"}
                """.formatted(place.getCategory().getIdCat());
        mvc.perform(put("/places/{id}", place.getIdLoc()).header("Authorization", bearer(Role.ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Museu revisado"));

        LocalDateTime edited = catalogPlace().getLastSyncedAt();
        supply("Nome posterior", "Descrição da fonte", validPhoto("Interior"));
        CatalogRunResp update = syncOne(false);
        Places locked = catalogPlace();
        assertThat(update.lockedCount()).isEqualTo(1);
        assertThat(locked.isSyncLocked()).isTrue();
        assertThat(locked.getName()).isEqualTo("Museu revisado");
        assertThat(locked.getCoverImage()).isEqualTo(validPhoto("Fachada").url());
        assertThat(locked.getLastSyncedAt()).isAfter(edited);
    }

    @Test
    void reportsManualDuplicateWithoutChangingIt() {
        Places manual = new Places();
        manual.setName("Museu, do Pôrto!");
        manual.setAddress("Endereço manual");
        manual.setBusinessHours("Horário manual");
        manual.setDescription("Descrição manual");
        manual.setCity(SALVADOR);
        manual.setState("BA");
        manual.setCountry("Brasil");
        manual.setCreateBy(user(Role.ADMIN));
        manual.setLatitude(LATITUDE);
        manual.setLongitude(LONGITUDE.add(new BigDecimal("0.001")));
        Long id = places.save(manual).getIdLoc();

        supply("Museu do Porto", "Descrição importada", validPhoto("Fachada"));
        CatalogRunResp run = syncOne(false);
        assertThat(run.duplicateCount()).isEqualTo(1);
        assertThat(run.createdCount()).isZero();
        assertThat(run.report().getFirst()).contains("IDs de duplicatas: " + id);
        assertThat(places.findById(id)).isPresent().get().satisfies(unchanged -> {
            assertThat(unchanged.getDescription()).isEqualTo("Descrição manual");
            assertThat(unchanged.getOrigin()).isEqualTo(Origin.MANUAL);
            assertThat(unchanged.getLastSyncedAt()).isNull();
        });
        assertThat(places.count()).isEqualTo(1);
    }

    @Test
    void dryRunCountsCreationsAndUpdatesWithoutWritingPlacesImagesOrUsers() {
        supply("Museu do Porto", "Descrição original", validPhoto("Fachada"));

        CatalogRunResp simulation = syncOne(true);
        assertThat(simulation.dryRun()).isTrue();
        assertThat(simulation.createdCount()).isEqualTo(1);
        assertThat(simulation.report().getFirst()).contains("criaria: 1");
        assertThat(places.count()).isZero();
        assertThat(images.count()).isZero();
        assertThat(users.count()).isZero();
        assertThat(runs.count()).isEqualTo(1);

        syncOne(false);
        Places original = catalogPlace();
        supply("Museu do Porto", "Descrição atualizada", validPhoto("Interior"));
        assertThat(syncOne(true).updatedCount()).isEqualTo(1);
        Places unchanged = catalogPlace();
        assertThat(unchanged.getDescription()).isEqualTo(original.getDescription());
        assertThat(unchanged.getLastSyncedAt()).isEqualTo(original.getLastSyncedAt());
        assertThat(unchanged.getCoverImage()).isEqualTo(original.getCoverImage());
        assertThat(images.count()).isEqualTo(1);
        assertThat(users.count()).isEqualTo(1);
    }

    @Test
    void advancesAfterCityFailureAndDoesNotReturnTheInternalCityPlan() {
        source.failures.add(SALVADOR);
        source.candidates.put(RIO, List.of(candidate("Museu do Porto", "Descrição", validPhoto("Fachada"))));
        CatalogRunResp run = catalog.start(false, TriggerSource.CLI, SALVADOR + "," + RIO).run();

        CatalogRunResp first = catalog.step(run.id());
        assertThat(first.nextCityIndex()).isEqualTo(1);
        assertThat(first.errorCount()).isEqualTo(1);
        assertThat(first.report()).hasSize(1);
        assertThat(first.report().getFirst()).contains(SALVADOR, "erro");

        CatalogRunResp last = catalog.step(run.id());
        assertThat(last.done()).isTrue();
        assertThat(last.status()).isEqualTo(Status.COMPLETED_WITH_ERRORS);
        assertThat(last.createdCount()).isEqualTo(1);
        assertThat(last.report()).hasSize(2);
        assertThat(source.visited).containsExactly(SALVADOR, RIO);
    }

    @Test
    void rejectsActiveLeaseAndResumesAnExpiredLease() throws Exception {
        supply("Museu do Porto", "Descrição original", validPhoto("Fachada"));
        CatalogRunResp run = catalog.start(false, TriggerSource.CLI, SALVADOR).run();
        var entity = runs.findById(run.id()).orElseThrow();
        entity.setLeaseUntil(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(1));
        runs.save(entity);

        mvc.perform(post(RUNS).header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isConflict());
        mvc.perform(post(RUNS + "/{id}/step", run.id()).header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isConflict());
        assertThat(source.visited).isEmpty();

        entity.setLeaseUntil(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1));
        runs.save(entity);
        mvc.perform(post(RUNS).header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(run.id()));
        mvc.perform(post(RUNS + "/{id}/step", run.id()).header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.done").value(true));
        assertThat(source.visited).containsExactly(SALVADOR);
    }

    @Test
    void enforcesAccessAndReturnsRunResponses() throws Exception {
        mvc.perform(get(RUNS)).andExpect(status().isUnauthorized());
        mvc.perform(get(RUNS).header("Authorization", bearer(Role.USUARIO))).andExpect(status().isForbidden());
        mvc.perform(get(RUNS).header("Authorization", bearer(Role.NATIVO))).andExpect(status().isForbidden());
        mvc.perform(get(RUNS).header(TOKEN_HEADER, UUID.randomUUID().toString()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(RUNS).header(TOKEN_HEADER, SYNC_TOKEN)).andExpect(status().isOk());
        String admin = bearer(Role.ADMIN);

        mvc.perform(post(RUNS).param("dryRun", "true").header("Authorization", admin))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.dryRun").value(true))
                .andExpect(jsonPath("$.triggerSource").value("ADMIN"));
        CatalogRunResp run = catalog.list().getFirst();
        mvc.perform(get(RUNS + "/{id}", run.id()).header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(run.id()));
        mvc.perform(post(RUNS + "/{id}/step", Long.MAX_VALUE).header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isNotFound());
    }

    @Test
    void endsWithBadRequestIfTheRunIsAlreadyFinished() {
        CatalogRunResp run = syncOne(false);
        assertThatThrownBy(() -> catalog.step(run.id())).isInstanceOfSatisfying(
                ResponseStatusException.class, ex -> assertThat(ex.getStatusCode().value()).isEqualTo(400));
    }

    @Test
    void withoutPhotoDefaultsToSkippingAndOptInCreatesPendingPlace() {
        supply("Museu do Porto", "Descrição");
        CatalogRunResp first = syncOne(false);
        assertThat(first.withoutPhotoCount()).isEqualTo(1);
        assertThat(places.count()).isZero();

        properties.setImportWithoutPhoto(true);
        assertThat(syncOne(false).createdCount()).isEqualTo(1);
        assertThat(catalogPlace().getStatus().name()).isEqualTo("EM_AVALIACAO");
        assertThat(catalogPlace().getCoverImage()).isNull();
        assertThat(images.count()).isZero();
    }

    @Test
    void discardsAnIncompatibleLicenseAndUsesTheFirstValidPhotoAsCover() {
        Photo raw = validPhoto("Proibida");
        Photo restricted = new Photo(raw.title(), raw.url(), raw.mime(), raw.sourceUrl(),
                raw.author(), "CC BY-NC 4.0", raw.licenseUrl());
        supply("Museu do Porto", "Descrição", restricted, validPhoto("Fachada"));
        CatalogRunResp run = syncOne(false);
        assertThat(run.rejectedCount()).isEqualTo(1);
        assertThat(images.count()).isEqualTo(1);
        assertThat(catalogPlace().getCoverImage()).isEqualTo(validPhoto("Fachada").url());
    }

    @Test
    void budgetPausesWithoutCommittingTheCityAndResumesAfterIncrease() {
        properties.setMaxApiCallsPerRun(1);
        source.calls = 2;
        supply("Museu do Porto", "Descrição", validPhoto("Fachada"));
        CatalogRunResp run = catalog.start(false, TriggerSource.CLI, SALVADOR).run();

        CatalogRunResp paused = catalog.step(run.id());
        assertThat(paused.status()).isEqualTo(Status.RUNNING);
        assertThat(paused.nextCityIndex()).isZero();
        assertThat(paused.apiCalls()).isEqualTo(1);
        assertThat(paused.lastError()).contains("Limite de chamadas externas");
        assertThat(paused.leaseUntil()).isNull();
        assertThat(places.count()).isZero();

        properties.setMaxApiCallsPerRun(3);
        assertThat(catalog.start(false, TriggerSource.CLI, SALVADOR).created()).isFalse();
        CatalogRunResp finished = catalog.step(run.id());
        assertThat(finished.status()).isEqualTo(Status.COMPLETED);
        assertThat(finished.apiCalls()).isEqualTo(3);
        assertThat(finished.createdCount()).isEqualTo(1);
        assertThat(finished.lastError()).isNull();
    }

    @Test
    void importsOsmFoodAndLodgingAsPublicPlacesWithoutPhotoOrPriceAndIsIdempotent() throws Exception {
        properties.setOsmPois(true);
        String body = overpass(
                node(101, -12.9800, -38.5100, "amenity", "restaurant", "name", "Restaurante Sabor Baiano",
                        "cuisine", "regional;seafood", "phone", "+55 71 3333-0000",
                        "website", "https://sabor.example.com", "opening_hours", "Mo-Su 11:00-22:00",
                        "addr:street", "Rua das Laranjeiras", "addr:housenumber", "12", "addr:suburb", "Pelourinho",
                        "addr:postcode", "40026-280"),
                way(202, -12.9900, -38.5200, "tourism", "hotel", "name", "Hotel Farol", "stars", "4",
                        "contact:website", "ftp://hotel.example.com", "wikidata", "Q999999"));
        OVERPASS.enqueue("/primary", 200, body);

        CatalogRunResp simulation = syncOne(true);
        assertThat(simulation.createdCount()).isEqualTo(2);
        assertThat(simulation.report().getFirst()).contains("OSM", "gastronomia: 1", "hospedagem: 1", "criaria: 2");
        assertThat(places.count()).isZero();
        assertThat(OVERPASS.bodies.getFirst()).contains("wikidata%22%3D%22Q36947"); // área de Salvador

        OVERPASS.enqueue("/primary", 200, body);
        CatalogRunResp first = syncOne(false);
        assertThat(first.status()).isEqualTo(Status.COMPLETED);
        assertThat(first.createdCount()).isEqualTo(2);

        Places restaurant = osmPlace("node/101");
        assertThat(restaurant.getOrigin()).isEqualTo(Origin.IMPORTADO);
        assertThat(restaurant.getSource()).isEqualTo("openstreetmap");
        assertThat(restaurant.getStatus().name()).isEqualTo("APROVADO");
        assertThat(restaurant.getPrice()).isNull();
        assertThat(restaurant.getEstimatedCost()).isNull();
        assertThat(restaurant.getCoverImage()).isNull();
        assertThat(restaurant.isSyncLocked()).isFalse();
        assertThat(categoryName(restaurant)).isEqualTo("Gastronomia & Sabores");
        assertThat(restaurant.getCity()).isEqualTo(SALVADOR);
        assertThat(restaurant.getState()).isEqualTo("BA");
        assertThat(restaurant.getLatitude()).isEqualByComparingTo("-12.98");
        assertThat(restaurant.getAddress()).isEqualTo("Rua das Laranjeiras, 12, Pelourinho");
        assertThat(restaurant.getPostalCode()).isEqualTo("40026-280");
        assertThat(restaurant.getOfficialWebsite()).isEqualTo("https://sabor.example.com");
        assertThat(restaurant.getContact()).isEqualTo("+55 71 3333-0000");
        assertThat(restaurant.getBusinessHours()).isEqualTo("Mo-Su 11:00-22:00");
        assertThat(restaurant.getDescription()).isEqualTo("Restaurante em Salvador (BA). Cozinha: regional, "
                + "frutos do mar. Dados do OpenStreetMap; podem estar desatualizados.");
        assertThat(restaurant.getSourceUrl()).isEqualTo("https://www.openstreetmap.org/node/101");
        assertThat(restaurant.getDataLicense()).isEqualTo("ODbL 1.0");
        assertThat(restaurant.getAttribution()).isEqualTo("© Colaboradores do OpenStreetMap (ODbL)");
        assertThat(restaurant.getCreateBy().getEmail()).isEqualTo(SYSTEM_EMAIL);

        Places hotel = osmPlace("way/202");
        assertThat(categoryName(hotel)).isEqualTo("Hospedagem");
        assertThat(hotel.getLongitude()).isEqualByComparingTo("-38.52");
        assertThat(hotel.getWikidataId()).isEqualTo("Q999999");
        assertThat(hotel.getOfficialWebsite()).isNull();
        assertThat(hotel.getAddress()).isEqualTo("Endereço não informado no OpenStreetMap");
        assertThat(hotel.getBusinessHours()).isEqualTo("Horário não informado");
        assertThat(hotel.getDescription()).startsWith("Hotel em Salvador (BA). Classificação: 4 estrelas.");
        assertThat(images.count()).isZero();
        mvc.perform(get("/places/{id}", hotel.getIdLoc())).andExpect(status().isOk())
                .andExpect(jsonPath("$.origin").value("IMPORTADO"));

        OVERPASS.enqueue("/primary", 200, body);
        CatalogRunResp second = syncOne(false);
        assertThat(second.createdCount()).isZero();
        assertThat(second.unchangedCount()).isEqualTo(2);
        assertThat(places.count()).isEqualTo(2);
    }

    @Test
    void osmQualityFilterRejectsIncompleteEntriesAndRanksBestFirstMixingKinds() {
        properties.setOsmPois(true);
        properties.setOsmMaxFood(4);
        OVERPASS.enqueue("/primary", 200, overpass(
                node(1, -12.97, -38.50, "amenity", "restaurant"),
                node(2, -12.97, -38.50, "amenity", "restaurant", "name", "Fechado", "disused", "yes"),
                node(3, -12.97, -38.50, "amenity", "cafe", "name", "Clube", "access", "private"),
                Map.of("type", "way", "id", 4, "tags", Map.of("amenity", "restaurant", "name", "Sem ponto")),
                node(5, -12.97, -38.50, "amenity", "bar", "name", "Bar fora do escopo"),
                node(11, -12.9701, -38.5001, "amenity", "restaurant", "name", "Completo",
                        "website", "https://a.example.com", "phone", "1", "cuisine", "pizza"),
                node(12, -12.9702, -38.5002, "amenity", "restaurant", "name", "Bom",
                        "opening_hours", "24/7", "addr:street", "Rua A"),
                node(13, -12.9703, -38.5003, "amenity", "restaurant", "name", "Simples A"),
                node(14, -12.9704, -38.5004, "amenity", "restaurant", "name", "Simples B"),
                node(15, -12.9705, -38.5005, "amenity", "cafe", "name", "Café Médio", "phone", "2"),
                node(16, -12.9706, -38.5006, "amenity", "fast_food", "name", "Lanche")));

        CatalogRunResp run = syncOne(false);
        assertThat(run.rejectedCount()).isEqualTo(5);
        assertThat(run.createdCount()).isEqualTo(4);
        assertThat(osmNames()).containsExactlyInAnyOrder("Completo", "Bom", "Café Médio", "Lanche");
    }

    @Test
    void osmDuplicatesByWikidataTagAndByNameCategoryAndDistance() {
        properties.setOsmPois(true);
        Long food = categoryId("Gastronomia & Sabores");
        Places tagged = manualPlace("Mercado Modelo", food, "-12.97000000", "-38.51300000");
        tagged.setWikidataId("Q555555");
        tagged.setBusinessHours("Não informado");
        places.save(tagged);
        Places named = manualPlace("Restaurante Sabor da Bahia", food, "-12.98000000", "-38.50000000");

        OVERPASS.enqueue("/primary", 200, overpass(
                node(301, -12.9600, -38.5200, "amenity", "food_court", "name", "Outro nome no OSM",
                        "wikidata", "Q555555", "website", "https://mercado.example.com",
                        "opening_hours", "Mo-Sa 09:00-18:00"),
                node(302, -12.9809, -38.5000, "amenity", "restaurant", "name", "Restaurante Sabor da Bahia!"),
                node(303, -12.9900, -38.5000, "amenity", "restaurant", "name", "Restaurante Sabor da Bahia"),
                node(304, -12.9800, -38.5001, "tourism", "guest_house", "name", "Restaurante Sabor da Bahia")));

        CatalogRunResp run = syncOne(false);
        assertThat(run.duplicateCount()).isEqualTo(2);
        assertThat(run.createdCount()).isEqualTo(2);
        assertThat(osmIds()).containsExactlyInAnyOrder("node/303", "node/304");
        assertThat(places.findById(tagged.getIdLoc())).isPresent().get().satisfies(place -> {
            assertThat(place.getName()).isEqualTo("Mercado Modelo");
            assertThat(place.getOrigin()).isEqualTo(Origin.MANUAL);
            assertThat(place.getOfficialWebsite()).isEqualTo("https://mercado.example.com");
            assertThat(place.getBusinessHours()).isEqualTo("Mo-Sa 09:00-18:00");
        });
        assertThat(places.findById(named.getIdLoc())).isPresent().get()
                .satisfies(place -> assertThat(place.getOfficialWebsite()).isNull());
    }

    @Test
    void osmUpdatesByExternalIdButPreservesSyncLockedPlaces() {
        properties.setOsmPois(true);
        OVERPASS.enqueue("/primary", 200, overpass(
                node(401, -12.97, -38.50, "amenity", "cafe", "name", "Café Antigo"),
                node(402, -12.96, -38.49, "amenity", "cafe", "name", "Café Protegido")));
        syncOne(false);
        Places locked = osmPlace("node/402");
        locked.setName("Nome revisado pela curadoria");
        locked.setSyncLocked(true);
        places.save(locked);

        OVERPASS.enqueue("/primary", 200, overpass(
                node(401, -12.97, -38.50, "amenity", "cafe", "name", "Café Novo", "opening_hours", "Mo-Fr 08:00-18:00"),
                node(402, -12.96, -38.49, "amenity", "cafe", "name", "Café da Fonte")));
        CatalogRunResp run = syncOne(false);
        assertThat(run.updatedCount()).isEqualTo(1);
        assertThat(run.lockedCount()).isEqualTo(1);
        assertThat(run.createdCount()).isZero();
        assertThat(osmPlace("node/401").getName()).isEqualTo("Café Novo");
        assertThat(osmPlace("node/401").getBusinessHours()).isEqualTo("Mo-Fr 08:00-18:00");
        assertThat(osmPlace("node/402").getName()).isEqualTo("Nome revisado pela curadoria");
        assertThat(places.count()).isEqualTo(2);
    }

    @Test
    void osmFailureOfOneCityIsRecordedAndTheRunContinuesWithFallback() {
        properties.setOsmPois(true);
        supply("Museu do Porto", "Descrição", validPhoto("Fachada"));
        OVERPASS.enqueue("/primary", 400, "erro");
        OVERPASS.enqueue("/fallback", 400, "erro");
        OVERPASS.enqueue("/primary", 400, "erro");
        OVERPASS.enqueue("/fallback", 200, overpass(node(501, -22.90, -43.17, "amenity", "restaurant",
                "name", "Bar Carioca")));
        CatalogRunResp run = catalog.start(false, TriggerSource.SCHEDULE, SALVADOR + "," + RIO).run();

        CatalogRunResp first = catalog.step(run.id());
        assertThat(first.nextCityIndex()).isEqualTo(1);
        assertThat(first.errorCount()).isEqualTo(1);
        assertThat(first.createdCount()).isEqualTo(1); // o Wikidata da cidade foi gravado mesmo assim
        assertThat(first.lastError()).startsWith("OpenStreetMap:");
        assertThat(first.report().getFirst()).contains(SALVADOR, "OSM — erro");

        CatalogRunResp last = catalog.step(run.id());
        assertThat(last.status()).isEqualTo(Status.COMPLETED_WITH_ERRORS);
        assertThat(last.createdCount()).isEqualTo(2);
        assertThat(osmPlace("node/501").getCity()).isEqualTo(RIO);
    }

    @Test
    void recordsTriggerSourceAndKeepsASingleOpenRun() throws Exception {
        mvc.perform(post(RUNS).param("trigger", "SCHEDULE").header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.triggerSource").value("SCHEDULE"));
        long id = catalog.list().getFirst().id();

        // Disparo manual durante a execução agendada retoma a mesma execução, sem abrir outra.
        mvc.perform(post(RUNS).header("Authorization", bearer(Role.ADMIN)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.triggerSource").value("SCHEDULE"));
        var entity = runs.findById(id).orElseThrow();
        entity.setLeaseUntil(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(1));
        runs.save(entity);
        mvc.perform(post(RUNS).param("trigger", "MANUAL").header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isConflict());
        assertThat(runs.count()).isEqualTo(1);

        runs.deleteAllInBatch();
        mvc.perform(post(RUNS).header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.triggerSource").value("MANUAL"));
        runs.deleteAllInBatch();
        mvc.perform(post(RUNS).param("trigger", "SCHEDULE").header("Authorization", bearer(Role.ADMIN)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.triggerSource").value("ADMIN"));
        mvc.perform(post(RUNS).param("trigger", "CLI").header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isBadRequest());
    }

    @Test
    void statusReturnsLastRunsAndNextSundayAtThreeInBrasilia() throws Exception {
        mvc.perform(get("/catalog/sync/status")).andExpect(status().isUnauthorized());
        mvc.perform(get("/catalog/sync/status").header("Authorization", bearer(Role.USUARIO)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/catalog/sync/status").header(TOKEN_HEADER, SYNC_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastRun").doesNotExist())
                .andExpect(jsonPath("$.lastScheduledRun").doesNotExist());

        Long scheduled = finishedRun(TriggerSource.SCHEDULE);
        Long manual = finishedRun(TriggerSource.MANUAL);
        String json = mvc.perform(get("/catalog/sync/status").header("Authorization", bearer(Role.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastRun.id").value(manual))
                .andExpect(jsonPath("$.lastScheduledRun.id").value(scheduled))
                .andExpect(jsonPath("$.lastScheduledRun.triggerSource").value("SCHEDULE"))
                .andExpect(jsonPath("$.schedule").value("Domingos às 03:00 (horário de Brasília)"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String next = JsonMapper.builder().build().readTree(json).path("nextScheduledRunAt").asString();
        assertThat(next).matches("\\d{4}-\\d{2}-\\d{2}T03:00:00-03:00");
        OffsetDateTime nextRun = OffsetDateTime.parse(next);
        assertThat(nextRun.getDayOfWeek()).isEqualTo(DayOfWeek.SUNDAY);
        assertThat(nextRun).isAfter(OffsetDateTime.now()).isBefore(OffsetDateTime.now().plusDays(7).plusMinutes(1));
    }

    private CatalogRunResp syncOne(boolean dryRun) {
        return catalog.step(catalog.start(dryRun, TriggerSource.CLI, SALVADOR).run().id());
    }

    private Places catalogPlace() {
        return places.findAllByOrderByDateCreateDesc().stream()
                .filter(place -> QID.equals(place.getExternalId())).findFirst().orElseThrow();
    }

    private void supply(String name, String description, Photo... photos) {
        source.candidates.put(SALVADOR, List.of(candidate(name, description, photos)));
    }

    private static Candidate candidate(String name, String description, Photo... photos) {
        return new Candidate(QID, name, "Arte & Museus", LATITUDE, LONGITUDE,
                description, "Rua do Porto", "40020010", null, null, null,
                null, "Wikidata: CC0", "Wikidata", List.of(photos));
    }

    private Long finishedRun(TriggerSource trigger) {
        CatalogSyncRun run = new CatalogSyncRun();
        run.setTriggerSource(trigger.name());
        run.setStatus(Status.COMPLETED);
        run.setStartedAt(LocalDateTime.now(ZoneOffset.UTC));
        run.setFinishedAt(LocalDateTime.now(ZoneOffset.UTC));
        run.setTotalCities(1);
        run.setNextCityIndex(1);
        return runs.save(run).getIdRun();
    }

    private Places osmPlace(String externalId) {
        return places.findAllByOrderByDateCreateDesc().stream()
                .filter(place -> "openstreetmap".equals(place.getSource()) && externalId.equals(place.getExternalId()))
                .findFirst().orElseThrow();
    }

    private List<String> osmIds() {
        return places.findAll().stream().filter(place -> "openstreetmap".equals(place.getSource()))
                .map(Places::getExternalId).toList();
    }

    private List<String> osmNames() {
        return places.findAll().stream().filter(place -> "openstreetmap".equals(place.getSource()))
                .map(Places::getName).toList();
    }

    private String categoryName(Places place) {
        return categories.findById(place.getCategory().getIdCat()).orElseThrow().getName();
    }

    private Long categoryId(String name) {
        return categories.findAll().stream().filter(category -> name.equals(category.getName()))
                .findFirst().orElseThrow().getIdCat();
    }

    private Places manualPlace(String name, Long categoryId, String latitude, String longitude) {
        Places place = new Places();
        place.setName(name);
        place.setAddress("Endereço manual");
        place.setBusinessHours("Horário manual");
        place.setDescription("Descrição manual");
        place.setCity(SALVADOR);
        place.setState("BA");
        place.setCountry("Brasil");
        place.setCreateBy(user(Role.ADMIN));
        place.setCategory(categories.getReferenceById(categoryId));
        place.setLatitude(new BigDecimal(latitude));
        place.setLongitude(new BigDecimal(longitude));
        return places.save(place);
    }

    private static Map<String, Object> node(long id, double lat, double lon, String... tags) {
        return Map.of("type", "node", "id", id, "lat", lat, "lon", lon, "tags", tags(tags));
    }

    private static Map<String, Object> way(long id, double lat, double lon, String... tags) {
        return Map.of("type", "way", "id", id, "center", Map.of("lat", lat, "lon", lon), "tags", tags(tags));
    }

    private static Map<String, String> tags(String... pairs) {
        Map<String, String> tags = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            tags.put(pairs[index], pairs[index + 1]);
        }
        return tags;
    }

    @SafeVarargs
    private static String overpass(Map<String, Object>... elements) {
        return JsonMapper.builder().build().writeValueAsString(Map.of("elements", List.of(elements)));
    }

    static class OverpassStub {
        final HttpServer server;
        final Map<String, Deque<String[]>> responses = new ConcurrentHashMap<>();
        final List<String> bodies = new ArrayList<>();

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
                            .computeIfAbsent(exchange.getRequestURI().getPath(), ignored -> new ArrayDeque<>())
                            .poll();
                    int code = response == null ? 200 : Integer.parseInt(response[0]);
                    byte[] body = (response == null ? "{\"elements\":[]}" : response[1])
                            .getBytes(StandardCharsets.UTF_8);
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

    private static Photo validPhoto(String title) {
        return new Photo("File:" + title + ".jpg", "https://upload.wikimedia.org/thumb/" + title + ".jpg",
                "image/jpeg", "https://commons.wikimedia.org/wiki/File:" + title + ".jpg",
                "<a>Pessoa</a> &amp; <span>equipe</span>", "CC BY-SA 4.0",
                "https://creativecommons.org/licenses/by-sa/4.0/");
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
        final List<String> visited = new ArrayList<>();
        int calls;

        @Override
        public CityResult fetch(City city, Runnable countApiCall) {
            visited.add(city.name());
            for (int index = 0; index < calls; index++) {
                countApiCall.run();
            }
            if (failures.contains(city.name())) {
                throw new IllegalStateException("Falha de fonte simulada");
            }
            return new CityResult(candidates.getOrDefault(city.name(), List.of()), 0, null);
        }
    }
}
