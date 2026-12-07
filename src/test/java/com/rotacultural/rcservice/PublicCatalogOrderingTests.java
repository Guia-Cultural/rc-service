package com.rotacultural.rcservice;

import com.rotacultural.rcservice.entities.*;
import com.rotacultural.rcservice.entities.enums.*;
import com.rotacultural.rcservice.repositories.*;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"app.seed.demo-users=false", "app.seed.demo-places=false",
        "spring.jpa.properties.hibernate.generate_statistics=true"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class PublicCatalogOrderingTests {
    @Autowired MockMvc mvc;
    @Autowired PlacesRepository places;
    @Autowired PlaceImageRepository images;
    @Autowired UsersRepository users;
    @Autowired CategoriesRepository categories;
    @Autowired FeedbacksRepository feedbacks;
    @Autowired EntityManager em;
    private Users owner;
    private Categories category;
    private final JsonMapper json = JsonMapper.builder().build();
    private final String city = "CatalogOrderingTest";

    @BeforeEach
    void setup() {
        owner = new Users();
        owner.setName("Test owner");
        owner.setEmail(UUID.randomUUID() + "@example.test");
        owner.setPassword(UUID.randomUUID().toString());
        owner.setRole(Role.NATIVO);
        owner = users.save(owner);
        category = categories.save(new Categories(null, "Ordering test category"));
    }

    @Test
    void realPublicPhotosComeFirstAcrossPagesWithoutDuplicates() throws Exception {
        var noPhoto = place("A no photo", Price.GRATUITO);
        var placeholder = place("B placeholder", Price.GRATUITO);
        placeholder.setCoverImage("/assets/images/categories/ia_comida.svg");
        image(placeholder, "/assets/images/categories/ia_comida.svg", false);
        var pending = place("C pending", Price.GRATUITO);
        image(pending, "/uploads/places/" + pending.getIdLoc() + "/pending.jpg", true);
        var commons = place("Z Wikimedia", Price.CARO);
        image(commons, "https://upload.wikimedia.org/wikipedia/commons/a/ab/photo.jpg", false);
        image(commons, "https://thumb.wikimedia.org/wikipedia/commons/a/ab/second.jpg", false);
        var upload = place("Y upload", Price.BARATO);
        image(upload, "/uploads/places/" + upload.getIdLoc() + "/photo.jpg", false);
        var thumb = place("X thumbnail", Price.MODERADO);
        image(thumb, "https://thumb.wikimedia.org/wikipedia/commons/a/ab/photo.jpg", false);
        var hidden = place("Hidden", Price.GRATUITO);
        hidden.setStatus(Status.EM_AVALIACAO);
        image(hidden, "/uploads/places/" + hidden.getIdLoc() + "/photo.jpg", false);
        em.flush();

        var ids = new ArrayList<Long>();
        for (int page = 0; page < 3; page++) {
            JsonNode result = paged("az", page, 2);
            assertThat(result.path("totalElements").asInt()).isEqualTo(6);
            result.path("content").forEach(p -> ids.add(p.path("id").asLong()));
        }
        assertThat(ids).containsExactly(thumb.getIdLoc(), upload.getIdLoc(), commons.getIdLoc(),
                noPhoto.getIdLoc(), placeholder.getIdLoc(), pending.getIdLoc());
        assertThat(new HashSet<>(ids)).hasSize(6);
        JsonNode pendingDto = paged("az", 2, 2).path("content").get(1);
        assertThat(pendingDto.path("images").size()).isZero();
        mvc.perform(get("/places/" + noPhoto.getIdLoc())).andExpect(status().isOk());
    }

    @Test
    void selectedPriceAndRatingOrdersApplyInsideEachPhotoGroupWithStableTies() throws Exception {
        var noPhoto = place("A no photo", Price.GRATUITO);
        rating(noPhoto, 5.0);
        var cheap = place("Cheap", Price.GRATUITO);
        var best = place("Best", Price.CARO);
        var tie = place("Tie", Price.CARO);
        for (var p : List.of(cheap, best, tie)) {
            image(p, "/uploads/places/" + p.getIdLoc() + "/photo.jpg", false);
        }
        rating(cheap, 2.0);
        rating(best, 4.0);
        rating(tie, 4.0);
        em.flush();
        assertThat(ids(paged("nota", 0, 12))).containsExactly(best.getIdLoc(), tie.getIdLoc(), cheap.getIdLoc(), noPhoto.getIdLoc());
        assertThat(ids(paged("free", 0, 12))).containsExactly(cheap.getIdLoc(), best.getIdLoc(), tie.getIdLoc(), noPhoto.getIdLoc());
        assertThat(ids(paged("nota", 0, 12))).isEqualTo(ids(paged("nota", 0, 12)));
    }

    @Test
    void filtersAndCountArePreservedAndInvalidSortIsRejected() throws Exception {
        var target = place("Museum target", Price.GRATUITO);
        image(target, "https://thumb.wikimedia.org/wikipedia/commons/a/photo.jpg", false);
        var otherCity = place("Museum elsewhere", Price.GRATUITO);
        otherCity.setCity("Elsewhere");
        var otherState = place("Museum other state", Price.GRATUITO);
        otherState.setState("SP");
        var otherCategory = place("Museum other category", Price.GRATUITO);
        otherCategory.setCategory(categories.save(new Categories(null, "Other category")));
        place("Museum paid", Price.CARO);
        em.flush();
        var result = mvc.perform(get("/places/paged").param("city", city).param("state", "BA")
                .param("catId", category.getIdCat().toString()).param("price", "GRATUITO")
                .param("q", "Museum").param("sort", "az")).andExpect(status().isOk()).andReturn();
        JsonNode page = json.readTree(result.getResponse().getContentAsString());
        assertThat(page.path("totalElements").asInt()).isEqualTo(1);
        assertThat(ids(page)).containsExactly(target.getIdLoc());
        mvc.perform(get("/places/paged").param("sort", "invalid")).andExpect(status().isBadRequest());
    }

    @Test
    void queryCountStaysBoundedWithMoreThan2100PlacesAndUsesDatabasePagination() throws Exception {
        for (int i = 0; i < 2150; i++) {
            var p = place(String.format("Place %04d", i), Price.GRATUITO);
            if (i % 2 == 0) image(p, "/uploads/places/" + p.getIdLoc() + "/photo.jpg", false);
        }
        em.flush();
        em.clear();
        var stats = em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        for (var sort : List.of("recent", "az", "nota", "free")) {
            stats.clear();
            long start = System.nanoTime();
            JsonNode page = paged(sort, 50, 12);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            assertThat(page.path("content").size()).isEqualTo(12);
            assertThat(page.path("totalElements").asInt()).isEqualTo(2150);
            assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(4);
            assertThat(elapsedMs).isLessThan(5000);
            System.out.printf("CATALOG_PERF sort=%s places=2150 page=50 elapsedMs=%d statements=%d%n",
                    sort, elapsedMs, stats.getPrepareStatementCount());
        }
    }

    private JsonNode paged(String sort, int page, int size) throws Exception {
        var r = mvc.perform(get("/places/paged").param("city", city).param("sort", sort)
                .param("page", String.valueOf(page)).param("size", String.valueOf(size)))
                .andExpect(status().isOk()).andReturn();
        return json.readTree(r.getResponse().getContentAsString());
    }

    private List<Long> ids(JsonNode page) {
        var ids = new ArrayList<Long>();
        page.path("content").forEach(p -> ids.add(p.path("id").asLong()));
        return ids;
    }

    private Places place(String name, Price price) {
        var p = new Places();
        p.setName(name); p.setDescription("Integration test"); p.setAddress("Test address");
        p.setCity(city); p.setState("BA"); p.setCountry("Brasil"); p.setBusinessHours("09:00-17:00");
        p.setPrice(price); p.setCategory(category); p.setCreateBy(owner); p.setStatus(Status.APROVADO);
        return places.save(p);
    }

    private void image(Places p, String url, boolean pending) {
        var image = new PlaceImage();
        image.setPlace(p); image.setUrl(url); image.setContentType("image/jpeg"); image.setPending(pending);
        images.save(image);
    }

    private void rating(Places p, double value) {
        var f = new Feedbacks();
        f.setPlaces(p); f.setUser(owner); f.setAssessment(value);
        feedbacks.save(f);
    }
}
