package com.rotacultural.rcservice;

import com.rotacultural.rcservice.config.CatalogProperties;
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
import com.rotacultural.rcservice.repositories.FavoritesRepository;
import com.rotacultural.rcservice.repositories.FeedbacksRepository;
import com.rotacultural.rcservice.repositories.PlaceImageRepository;
import com.rotacultural.rcservice.repositories.PlacesRepository;
import com.rotacultural.rcservice.repositories.UsersRepository;
import com.rotacultural.rcservice.services.catalog.CatalogSource;
import com.rotacultural.rcservice.services.catalog.CatalogSource.Candidate;
import com.rotacultural.rcservice.services.catalog.CatalogSource.Photo;
import com.rotacultural.rcservice.services.catalog.CatalogSyncService;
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

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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

    @DynamicPropertySource
    static void catalogToken(DynamicPropertyRegistry registry) {
        registry.add("catalog.sync.token", () -> SYNC_TOKEN);
    }

    @BeforeEach
    void reset() {
        source.candidates.clear();
        source.visited.clear();
        source.failures.clear();
        source.calls = 0;
        properties.setImportWithoutPhoto(false);
        properties.setMaxApiCallsPerRun(3000);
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
