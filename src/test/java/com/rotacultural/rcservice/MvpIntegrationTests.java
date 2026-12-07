package com.rotacultural.rcservice;

import com.azure.core.util.BinaryData;
import com.azure.storage.blob.BlobClient;
import com.azure.storage.blob.BlobContainerClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rotacultural.rcservice.config.JwtConfig;
import com.rotacultural.rcservice.entities.Categories;
import com.rotacultural.rcservice.entities.Users;
import com.rotacultural.rcservice.entities.enums.Role;
import com.rotacultural.rcservice.entities.enums.Status;
import com.rotacultural.rcservice.repositories.CategoriesRepository;
import com.rotacultural.rcservice.repositories.PlacesRepository;
import com.rotacultural.rcservice.repositories.UsersRepository;
import com.rotacultural.rcservice.services.storage.AzureBlobStorageService;
import com.rotacultural.rcservice.services.storage.ImageFileValidator;
import com.rotacultural.rcservice.services.storage.StoredResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MvpIntegrationTests {

    // Senha aleatória por execução: as contas demo do teste não usam senha fixa versionada.
    private static final String DEMO_PASSWORD = "Demo-" + java.util.UUID.randomUUID();

    @org.springframework.test.context.DynamicPropertySource
    static void demoPassword(org.springframework.test.context.DynamicPropertyRegistry registry) {
        registry.add("app.seed.demo-password", () -> DEMO_PASSWORD);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UsersRepository usersRepository;

    @Autowired
    private CategoriesRepository categoriesRepository;

    @Autowired
    private PlacesRepository placesRepository;

    @Autowired
    private JwtEncoder jwtEncoder;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String adminToken;
    private String nativoToken;
    private String usuarioToken;
    private Users usuarioSeed;
    private Users nativoSeed;
    private Long defaultCategoryId;

    @BeforeEach
    void setup() throws Exception {
        adminToken = loginAndGetToken("admin@rotacultural.com", DEMO_PASSWORD);
        nativoToken = loginAndGetToken("nativo@rotacultural.com", DEMO_PASSWORD);
        usuarioToken = loginAndGetToken("usuario@rotacultural.com", DEMO_PASSWORD);

        usuarioSeed = usersRepository.findByEmailIgnoreCase("usuario@rotacultural.com").orElseThrow();
        nativoSeed = usersRepository.findByEmailIgnoreCase("nativo@rotacultural.com").orElseThrow();

        Categories cat = categoriesRepository.findAll().stream().findFirst().orElseThrow();
        defaultCategoryId = cat.getIdCat();
    }

    @Test
    void demotedAdminMustLosePermissionsWithPreviouslyIssuedToken() throws Exception {
        String email = "role.audit." + UUID.randomUUID() + "@example.com";
        Users user = new Users();
        user.setName("Role audit");
        user.setEmail(email);
        user.setPassword(usersRepository.findByEmailIgnoreCase("admin@rotacultural.com").orElseThrow().getPassword());
        user.setRole(Role.ADMIN);
        user = usersRepository.save(user);
        String oldToken = loginAndGetToken(email, DEMO_PASSWORD);
        mockMvc.perform(get("/user").header("Authorization", "Bearer " + oldToken))
                .andExpect(status().isOk());
        user.setRole(Role.USUARIO);
        usersRepository.save(user);
        mockMvc.perform(get("/user").header("Authorization", "Bearer " + oldToken))
                .andExpect(status().isForbidden());
        usersRepository.delete(user);
        mockMvc.perform(get("/auth/me").header("Authorization", "Bearer " + oldToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void publicRegistrationShouldEnforceRoleSafetyAndRejectDuplicateEmail() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String email = "novo." + suffix + "@rotacultural.com";

        // Tentativa de autocadastro como ADMIN deve falhar com 400
        String adminRegisterJson = """
                {
                  "name": "Tentativa Admin",
                  "email": "hack.%s@rotacultural.com",
                  "password": "Password@123",
                  "role": "ADMIN"
                }
                """.formatted(suffix);
        mockMvc.perform(post("/user")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(adminRegisterJson))
                .andExpect(status().isBadRequest());

        // Cadastro solicitando NATIVO deve iniciar como USUARIO com nativeRequested=true
        String nativeRequestJson = """
                {
                  "name": "Novo Morador",
                  "email": "%s",
                  "password": "Password@123",
                  "cep": "01310-100",
                  "role": "NATIVO",
                  "requestNative": true,
                  "city": "São Paulo",
                  "state": "SP"
                }
                """.formatted(email);
        MvcResult createResult = mockMvc.perform(post("/user")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(nativeRequestJson))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("USUARIO"))
                .andExpect(jsonPath("$.nativeRequested").value(true))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andReturn();

        Long createdId = objectMapper.readTree(createResult.getResponse().getContentAsString()).get("id").asLong();

        // E-mail duplicado deve retornar 409 Conflict
        mockMvc.perform(post("/user")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(nativeRequestJson))
                .andExpect(status().isConflict());

        // ADMIN aprova a solicitação para NATIVO
        mockMvc.perform(patch("/user/" + createdId + "/role")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"NATIVO\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("NATIVO"))
                .andExpect(jsonPath("$.nativeRequested").value(false));
    }

    @Test
    void authenticationShouldValidateCredentialsValidTokenMissingTokenAndExpiredToken() throws Exception {
        // Sem token -> 401
        mockMvc.perform(get("/auth/me"))
                .andExpect(status().isUnauthorized());

        // Senha errada -> 401
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"usuario@rotacultural.com\",\"password\":\"errada123\"}"))
                .andExpect(status().isUnauthorized());

        // Token válido -> 200
        mockMvc.perform(get("/auth/me")
                        .header("Authorization", "Bearer " + usuarioToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("usuario@rotacultural.com"))
                .andExpect(jsonPath("$.role").value("USUARIO"));

        // Token expirado -> 401
        Instant past = Instant.now().minusSeconds(3600);
        JwtClaimsSet expiredClaims = JwtClaimsSet.builder()
                .issuer("rc-service")
                .issuedAt(past.minusSeconds(60))
                .expiresAt(past)
                .subject(String.valueOf(usuarioSeed.getIdUser()))
                .claim("role", List.of(Role.USUARIO.name()))
                .build();
        String expiredToken = jwtEncoder.encode(
                JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), expiredClaims)
        ).getTokenValue();

        mockMvc.perform(get("/auth/me")
                        .header("Authorization", "Bearer " + expiredToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void roleHierarchyAndOwnershipShouldBlockUnauthorizedAccess() throws Exception {
        // USUARIO não pode cadastrar local (403)
        String placeJson = """
                {
                  "name": "Local Proibido",
                  "description": "Tentativa de usuário comum",
                  "catId": %d,
                  "address": "Rua Teste, 10",
                  "city": "São Paulo",
                  "state": "SP",
                  "country": "Brasil",
                  "businessHours": "09h às 17h",
                  "price": "GRATUITO"
                }
                """.formatted(defaultCategoryId);

        mockMvc.perform(post("/places")
                        .header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(placeJson))
                .andExpect(status().isForbidden());

        // USUARIO não pode listar todos os usuários (403) nem editar outro usuário (403)
        mockMvc.perform(get("/user")
                        .header("Authorization", "Bearer " + usuarioToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/user/" + nativoSeed.getIdUser())
                        .header("Authorization", "Bearer " + usuarioToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/user/" + nativoSeed.getIdUser())
                        .header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Invasor\",\"email\":\"nativo@rotacultural.com\"}"))
                .andExpect(status().isForbidden());

        // USUARIO cria uma viagem própria (userId do token prevalece)
        MvcResult tripRes = mockMvc.perform(post("/trip")
                        .header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "destination": "São Paulo",
                                  "startDate": "2026-12-01",
                                  "endDate": "2026-12-03",
                                  "budget": 300.00
                                }
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        Long usuarioTripId = objectMapper.readTree(tripRes.getResponse().getContentAsString()).get("id").asLong();

        // NATIVO (outro usuário, não ADMIN) não pode acessar nem excluir a viagem do USUARIO
        mockMvc.perform(get("/trip/" + usuarioTripId)
                        .header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/trip/" + usuarioTripId)
                        .header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isForbidden());

        // Tentativa de manipular favorito de outro usuário -> 403
        mockMvc.perform(post("/favorites")
                        .header("Authorization", "Bearer " + nativoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + usuarioSeed.getIdUser() + ",\"locId\":1}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void placeLifecycleModerationImageUploadAndPublicVisibilityShouldWork() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String placeName = "Centro Cultural Teste " + suffix;

        // Mesmo enviando userId de outro e status APROVADO, backend força creator=NATIVO e status=EM_AVALIACAO
        String createPlaceJson = """
                {
                  "name": "%s",
                  "description": "Espaço cultural de teste completo",
                  "catId": %d,
                  "address": "Rua da Cultura, 250",
                  "city": "Campinas",
                  "state": "SP",
                  "country": "Brasil",
                  "latitude": -22.90556,
                  "longitude": -47.06083,
                  "businessHours": "Terça a Domingo: 10h às 18h",
                  "price": "BARATO",
                  "estimatedCost": 25.00,
                  "userId": %d,
                  "status": "APROVADO"
                }
                """.formatted(placeName, defaultCategoryId, usuarioSeed.getIdUser());

        MvcResult created = mockMvc.perform(post("/places")
                        .header("Authorization", "Bearer " + nativoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPlaceJson))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("EM_AVALIACAO"))
                .andExpect(jsonPath("$.userId").value(nativoSeed.getIdUser()))
                .andReturn();

        Long placeId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();

        // Enquanto EM_AVALIACAO, não aparece na consulta pública
        mockMvc.perform(get("/places"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem(placeName))));

        mockMvc.perform(get("/places/" + placeId))
                .andExpect(status().isNotFound());

        // NATIVO não pode autoaprovar o local
        mockMvc.perform(patch("/places/" + placeId + "/status")
                        .header("Authorization", "Bearer " + nativoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"APROVADO\"}"))
                .andExpect(status().isForbidden());

        // Upload de imagem PNG válida pelo NATIVO criador
        MockMultipartFile pngFile = new MockMultipartFile("files", "fachada.png", "image/png", pngBytes());

        MvcResult uploadResult = mockMvc.perform(multipart("/places/" + placeId + "/images")
                        .file(pngFile)
                        .param("cover", "true")
                        .header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].cover").value(true))
                .andReturn();
        JsonNode imageNode = objectMapper.readTree(uploadResult.getResponse().getContentAsString()).get(0);
        Long imageId = imageNode.get("id").asLong();
        String signedImageUrl = imageNode.get("url").asText();
        String canonicalImageUrl = ImageFileValidator.stripQuery(signedImageUrl);

        // Enquanto EM_AVALIACAO: acesso anônimo sem assinatura -> 403; com assinatura ou ADMIN -> 200
        mockMvc.perform(get(canonicalImageUrl))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(canonicalImageUrl + "?exp=1&sig=invalida"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(signedImageUrl))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.IMAGE_PNG));
        mockMvc.perform(get(canonicalImageUrl)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());

        // Upload com conteúdo inválido disfarçado de PNG deve ser bloqueado (400)
        MockMultipartFile invalidFile = new MockMultipartFile(
                "files", "fake.png", "image/png", "not-an-image".getBytes()
        );
        mockMvc.perform(multipart("/places/" + placeId + "/images")
                        .file(invalidFile)
                        .header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isBadRequest());

        // ADMIN aprova o local
        mockMvc.perform(patch("/places/" + placeId + "/status")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"APROVADO\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APROVADO"));

        // Local aprovado expõe foto pública sem necessidade de assinatura e aparece no catálogo
        mockMvc.perform(get(canonicalImageUrl))
                .andExpect(status().isOk());
        mockMvc.perform(get("/places").param("city", "Campinas"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", hasItem(placeName)));

        // Rejeição de outro local mantém oculto da vitrine pública
        String rejectedName = "Local Rejeitado Teste " + suffix;
        MvcResult rejectedCreate = mockMvc.perform(post("/places")
                        .header("Authorization", "Bearer " + nativoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPlaceJson.replace(placeName, rejectedName)))
                .andExpect(status().isCreated())
                .andReturn();
        Long rejectedId = objectMapper.readTree(rejectedCreate.getResponse().getContentAsString()).get("id").asLong();

        mockMvc.perform(patch("/places/" + rejectedId + "/status")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"REJEITADO\",\"rejectionReason\":\"Dados incompletos\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJEITADO"));

        mockMvc.perform(get("/places"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem(rejectedName))));

        // Local aprovado: a foto nova do dono aguarda revisão e a publicada não sai sem o ADMIN.
        uploadPhotos(placeId, nativoToken, 1).andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].pending").value(true));
        mockMvc.perform(delete("/places/" + placeId + "/images/" + imageId)
                        .header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isConflict());
        mockMvc.perform(patch("/places/" + placeId + "/pending-edit")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"approve\":true}"))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/places/" + placeId + "/images/" + imageId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNoContent());
    }

    @Test
    void uploadShouldEnforcePhotoLimitsAcrossRequests() throws Exception {
        long placeId = createPlaceForPhotos(nativoToken);
        uploadPhotos(placeId, nativoToken, 0)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Envie pelo menos uma imagem"));
        uploadPhotos(placeId, nativoToken, 6)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        "Cada local pode ter no máximo 5 fotos. Este local já tem 0; envie no máximo 5."));
        uploadPhotos(placeId, nativoToken, 5)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.length()").value(5));

        long otherPlaceId = createPlaceForPhotos(nativoToken);
        uploadPhotos(otherPlaceId, nativoToken, 3).andExpect(status().isCreated());
        uploadPhotos(otherPlaceId, nativoToken, 3)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        "Cada local pode ter no máximo 5 fotos. Este local já tem 3; envie no máximo 2."));
        mockMvc.perform(get("/places/{id}/images", otherPlaceId).header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));
    }

    @Test
    void deletionShouldKeepAtLeastOnePhotoAndReassignTheCover() throws Exception {
        long placeId = createPlaceForPhotos(nativoToken);
        MvcResult firstUpload = uploadPhotos(placeId, nativoToken, 1)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].cover").value(true))
                .andReturn();
        JsonNode firstPhoto = objectMapper.readTree(firstUpload.getResponse().getContentAsString()).get(0);
        long firstPhotoId = firstPhoto.get("id").asLong();

        mockMvc.perform(delete("/places/{id}/images/{imageId}", placeId, firstPhotoId)
                        .header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        "O local precisa manter pelo menos 1 foto. Envie outra foto antes de excluir esta."));
        mockMvc.perform(get("/places/{id}/images", placeId).header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(firstPhotoId));
        mockMvc.perform(get(ImageFileValidator.stripQuery(firstPhoto.get("url").asText()))
                        .header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isOk());

        MvcResult secondUpload = uploadPhotos(placeId, nativoToken, 1)
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode secondPhoto = objectMapper.readTree(secondUpload.getResponse().getContentAsString()).get(0);
        long secondPhotoId = secondPhoto.get("id").asLong();

        mockMvc.perform(delete("/places/{id}/images/{imageId}", placeId, firstPhotoId)
                        .header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/places/{id}/images", placeId).header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(secondPhotoId))
                .andExpect(jsonPath("$[0].cover").value(true));
        assertThat(placesRepository.findById(placeId).orElseThrow().getCoverImage())
                .isEqualTo(ImageFileValidator.stripQuery(secondPhoto.get("url").asText()));
    }

    @Test
    void adminShouldOnlyApprovePlacesWithPhotos() throws Exception {
        long placeId = createPlaceForPhotos(adminToken);
        String approvalMessage = "Envie pelo menos 1 foto antes de aprovar o local.";
        mockMvc.perform(patch("/places/{id}/status", placeId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"APROVADO\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(approvalMessage));
        mockMvc.perform(put("/places/{id}", placeId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(placePhotoRequest()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(approvalMessage));

        uploadPhotos(placeId, adminToken, 1).andExpect(status().isCreated());
        mockMvc.perform(patch("/places/{id}/status", placeId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"APROVADO\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APROVADO"));
    }

    @Test
    void legacyApprovedPlaceWithoutPhotosShouldRemainPublic() throws Exception {
        long placeId = createPlaceForPhotos(adminToken);
        var legacyPlace = placesRepository.findById(placeId).orElseThrow();
        legacyPlace.setStatus(Status.APROVADO);
        placesRepository.save(legacyPlace);

        mockMvc.perform(get("/places").param("q", legacyPlace.getName()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(placeId))
                .andExpect(jsonPath("$[0].images").isEmpty());
        mockMvc.perform(get("/places/paged").param("q", legacyPlace.getName()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(placeId))
                .andExpect(jsonPath("$.content[0].images").isEmpty());
    }

    @Test
    void coverShouldBeUniqueCanonicalAndRestrictedToTheOwnerOrAdmin() throws Exception {
        long placeId = createPlaceForPhotos(nativoToken);
        long adminPlaceId = createPlaceForPhotos(adminToken);
        MvcResult upload = uploadPhotos(placeId, nativoToken, 2)
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode photos = objectMapper.readTree(upload.getResponse().getContentAsString());
        long originalCoverId = photos.get(0).get("id").asLong();
        long newCoverId = photos.get(1).get("id").asLong();
        String canonicalUrl = ImageFileValidator.stripQuery(photos.get(1).get("url").asText());
        String coverRoute = "/places/{id}/images/{imageId}/cover";

        mockMvc.perform(patch(coverRoute, placeId, newCoverId)).andExpect(status().isUnauthorized());
        mockMvc.perform(patch(coverRoute, adminPlaceId, newCoverId)
                        .header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch(coverRoute, adminPlaceId, newCoverId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch(coverRoute, placeId, Long.MAX_VALUE)
                        .header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isNotFound());

        mockMvc.perform(patch(coverRoute, placeId, newCoverId)
                        .header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(newCoverId))
                .andExpect(jsonPath("$[0].cover").value(true))
                .andExpect(jsonPath("$[1].id").value(originalCoverId))
                .andExpect(jsonPath("$[1].cover").value(false));
        assertThat(placesRepository.findById(placeId).orElseThrow().getCoverImage()).isEqualTo(canonicalUrl);

        // Com o local aprovado, o PATCH e a listagem retornam URLs públicas.
        mockMvc.perform(put("/places/{id}", placeId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(placePhotoRequest()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APROVADO"))
                .andExpect(jsonPath("$.coverImage").value(canonicalUrl));
        MvcResult adminUpdate = mockMvc.perform(patch(coverRoute, placeId, originalCoverId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(originalCoverId))
                .andReturn();
        MvcResult listing = mockMvc.perform(get("/places/{id}/images", placeId))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(listing.getResponse().getContentAsString()))
                .isEqualTo(objectMapper.readTree(adminUpdate.getResponse().getContentAsString()));
    }

    @Test
    void coverImageFromRequestBodyShouldBeIgnored() throws Exception {
        long placeId = createPlaceForPhotos(nativoToken);
        MvcResult upload = uploadPhotos(placeId, nativoToken, 1)
                .andExpect(status().isCreated())
                .andReturn();
        String canonicalUrl = ImageFileValidator.stripQuery(
                objectMapper.readTree(upload.getResponse().getContentAsString()).get(0).get("url").asText());

        // Tentativa de apontar a capa para uma URL externa pelo PUT do próprio dono
        String body = placePhotoRequest().replace(
                "\"status\": \"APROVADO\"",
                "\"coverImage\": \"https://exemplo.invalid/rastreador.png\"");
        mockMvc.perform(put("/places/{id}", placeId)
                        .header("Authorization", "Bearer " + nativoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                // Local ainda em avaliação: a resposta traz a URL canônica assinada (?exp=&sig=)
                .andExpect(jsonPath("$.coverImage").value(org.hamcrest.Matchers.startsWith(canonicalUrl)));
        assertThat(placesRepository.findById(placeId).orElseThrow().getCoverImage()).isEqualTo(canonicalUrl);
    }

    @Test
    void tripsValidationFavoritesFeedbacksRecommendationsAndItineraryGenerationShouldWork() throws Exception {
        // Data final anterior à inicial -> 400
        mockMvc.perform(post("/trip")
                        .header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "destination": "São Paulo",
                                  "startDate": "2026-12-10",
                                  "endDate": "2026-12-05",
                                  "budget": 500
                                }
                                """))
                .andExpect(status().isBadRequest());

        // Período maior que 30 dias -> 400
        mockMvc.perform(post("/trip")
                        .header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "destination": "São Paulo",
                                  "startDate": "2026-12-01",
                                  "endDate": "2027-01-05",
                                  "budget": 500
                                }
                                """))
                .andExpect(status().isBadRequest());

        // Criação válida com preferências
        MvcResult tripResult = mockMvc.perform(post("/trip")
                        .header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "destination": "São Paulo",
                                  "startDate": "2026-12-01",
                                  "endDate": "2026-12-03",
                                  "budget": 400.00,
                                  "categoryIds": [%d]
                                }
                                """.formatted(defaultCategoryId)))
                .andExpect(status().isCreated())
                .andReturn();
        Long tripId = objectMapper.readTree(tripResult.getResponse().getContentAsString()).get("id").asLong();

        // Recomendações reais para a viagem
        MvcResult recResult = mockMvc.perform(get("/recommendations/trip/" + tripId)
                        .header("Authorization", "Bearer " + usuarioToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.places").isArray())
                .andReturn();
        JsonNode recPlaces = objectMapper.readTree(recResult.getResponse().getContentAsString()).get("places");
        assertThat(recPlaces.size()).isGreaterThan(0);

        // Gerar e consultar roteiro salvo
        mockMvc.perform(post("/itineraries/generate/" + tripId)
                        .header("Authorization", "Bearer " + usuarioToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].tripId").value(tripId));

        mockMvc.perform(get("/itineraries/trip/" + tripId)
                        .header("Authorization", "Bearer " + usuarioToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].placeCity").value("São Paulo"));

        // Favoritar e desfavoritar local aprovado
        Long approvedPlaceId = recPlaces.get(0).get("place").get("id").asLong();
        mockMvc.perform(post("/favorites")
                        .header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"locId\":" + approvedPlaceId + "}"))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/favorites/me")
                        .header("Authorization", "Bearer " + usuarioToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].locId", hasItem(approvedPlaceId.intValue())));

        mockMvc.perform(delete("/favorites/place/" + approvedPlaceId)
                        .header("Authorization", "Bearer " + usuarioToken))
                .andExpect(status().isNoContent());

        // Avaliação: uma por usuário/local, com edição permitida
        MvcResult placesRes = mockMvc.perform(get("/places").param("city", "Salvador")).andReturn();
        Long salvadorPlaceId = objectMapper.readTree(placesRes.getResponse().getContentAsString()).get(0).get("id").asLong();

        MvcResult feedRes = mockMvc.perform(post("/feedbacks")
                        .header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "locId": %d,
                                  "assessment": 4.0,
                                  "commentary": "Muito bom!"
                                }
                                """.formatted(salvadorPlaceId)))
                .andExpect(status().isCreated())
                .andReturn();
        Long feedId = objectMapper.readTree(feedRes.getResponse().getContentAsString()).get("id").asLong();

        // Segunda avaliação do mesmo usuário no mesmo local -> 409
        mockMvc.perform(post("/feedbacks")
                        .header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "locId": %d,
                                  "assessment": 5.0,
                                  "commentary": "Duplicada"
                                }
                                """.formatted(salvadorPlaceId)))
                .andExpect(status().isConflict());

        // Edição da própria avaliação -> 200
        mockMvc.perform(put("/feedbacks/" + feedId)
                        .header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "locId": %d,
                                  "assessment": 5.0,
                                  "commentary": "Experiência incrível!"
                                }
                                """.formatted(salvadorPlaceId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assessment").value(5.0));
    }

    @Test
    void healthProdSecretGuardAndAzureBlobServiceShouldWork() throws Exception {
        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.storageProvider").value("local"));

        JwtConfig jwtConfig = new JwtConfig();
        MockEnvironment prodEnv = new MockEnvironment().withProperty("dummy", "1");
        prodEnv.setActiveProfiles("prod");
        assertThatThrownBy(() -> jwtConfig.jwtSecretKey("", prodEnv))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> jwtConfig.jwtSecretKey(JwtConfig.DEV_DEFAULT_SECRET_BASE64, prodEnv))
                .isInstanceOf(IllegalStateException.class);

        // Valida AzureBlobStorageService armazenando referência canônica (sem URL SAS no banco)
        BlobContainerClient containerClient = Mockito.mock(BlobContainerClient.class);
        BlobClient blobClient = Mockito.mock(BlobClient.class);
        Mockito.when(containerClient.exists()).thenReturn(true);
        Mockito.when(containerClient.getBlobClient(Mockito.anyString())).thenReturn(blobClient);
        Mockito.when(blobClient.exists()).thenReturn(true);
        byte[] validPng = pngBytes();
        Mockito.when(blobClient.downloadContent()).thenReturn(BinaryData.fromBytes(validPng));

        AzureBlobStorageService azureStorage = new AzureBlobStorageService(containerClient);
        MockMultipartFile file = new MockMultipartFile("files", "azure.png", "image/png", validPng);
        String storedUrl = azureStorage.store(file, "places/99");
        assertThat(storedUrl).startsWith("/uploads/places/99/").endsWith(".png");
        assertThat(azureStorage.providerName()).isEqualTo("azure");

        StoredResource loaded = azureStorage.load(storedUrl);
        assertThat(loaded.content()).isEqualTo(validPng);
        assertThat(loaded.contentType()).isEqualTo("image/png");

        azureStorage.delete(storedUrl);
        Mockito.verify(blobClient).deleteIfExists();
    }

    @Test
    void publicPagedPlacesShouldPaginateAndFilterInDatabase() throws Exception {
        MvcResult page0Result = mockMvc.perform(get("/places/paged")
                        .param("page", "0")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.number").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.content.length()").value(2))
                .andReturn();

        JsonNode page0 = objectMapper.readTree(page0Result.getResponse().getContentAsString());
        long totalElements = page0.get("totalElements").asLong();
        assertThat(totalElements).isGreaterThanOrEqualTo(3);

        MvcResult page1Result = mockMvc.perform(get("/places/paged")
                        .param("page", "1")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.number").value(1))
                .andExpect(jsonPath("$.size").value(2))
                .andReturn();

        JsonNode page1 = objectMapper.readTree(page1Result.getResponse().getContentAsString());
        assertThat(page1.get("content").size()).isGreaterThanOrEqualTo(1);
        assertThat(page1.get("content").get(0).get("id").asLong())
                .isNotEqualTo(page0.get("content").get(0).get("id").asLong());

        // Filtro por estado + texto + categoria combinados no SQL
        mockMvc.perform(get("/places/paged")
                        .param("state", "BA")
                        .param("q", "Pelourinho")
                        .param("page", "0")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].city").value("Salvador"));
    }

    @Test
    void tripPlanShouldRoundTripAndCheckOptionsAndOwnership() throws Exception {
        String plan = """
                {
                  "destination": "São Paulo", "startDate": "2026-12-01", "endDate": "2026-12-03",
                  "budget": 460.50, "state": "SP", "groupType": "Família", "pace": "Equilibrado",
                  "budgetProfile": "Econômico", "stayType": "hotel", "stayOption": "hotel-centro",
                  "meals": ["Café da manhã", "Janta"],
                  "foodPreferences": ["Comida local", "Comida de rua", "Cafeterias", "Lanchonetes",
                                      "Bares", "Restaurantes", "Comida típica"],
                  "transports": ["Metrô", "A pé"],
                  "costLodging": 200.50, "costFood": 120, "costTickets": 90, "costTransport": 50
                }
                """;
        String updatedPlan = """
                {
                  "destination": "Rio de Janeiro", "startDate": "2026-12-10", "endDate": "2026-12-14",
                  "budget": 600.25, "state": "RJ", "groupType": "Casal", "pace": "Intenso",
                  "budgetProfile": "Sem preocupações", "stayType": "pousada", "stayOption": "pousada-praia",
                  "meals": ["Almoço", "Café da tarde"], "foodPreferences": [],
                  "transports": ["Ônibus", "Aplicativo"],
                  "costLodging": 300, "costFood": 150, "costTickets": 0, "costTransport": 150.25
                }
                """;

        MvcResult created = mockMvc.perform(post("/trip").header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content(plan))
                .andExpect(status().isCreated())
                .andExpect(content().json(plan))
                .andReturn();
        long id = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();

        mockMvc.perform(get("/trip/{id}", id).header("Authorization", "Bearer " + usuarioToken))
                .andExpect(status().isOk())
                .andExpect(content().json(plan))
                .andExpect(jsonPath("$.meals[0]").value("Café da manhã"));

        mockMvc.perform(put("/trip/{id}", id).header("Authorization", "Bearer " + nativoToken)
                        .contentType(MediaType.APPLICATION_JSON).content(updatedPlan))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/trip/{id}", id).header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content(updatedPlan))
                .andExpect(status().isOk())
                .andExpect(content().json(updatedPlan));

        mockMvc.perform(put("/trip/{id}", id).header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content(updatedPlan.replace("Ônibus", "Avião")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Opção inválida em Transporte"));
        mockMvc.perform(post("/trip").header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content(plan.replace("\"SP\"", "\"XX\"")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Opção inválida em UF"));
        mockMvc.perform(post("/trip").header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content(plan.replace("200.50", "-1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.costLodging").value("O custo de hospedagem não pode ser negativo"));

        mockMvc.perform(get("/trip/{id}", id).header("Authorization", "Bearer " + usuarioToken))
                .andExpect(status().isOk())
                .andExpect(content().json(updatedPlan))
                .andExpect(jsonPath("$.foodPreferences.length()").value(0));
    }

    @Test
    void myFeedbacksShouldRequireAuthenticationAndReturnOnlyMineNewestFirst() throws Exception {
        mockMvc.perform(get("/feedbacks/me")).andExpect(status().isUnauthorized());

        long firstPlace = createApprovedTestPlace();
        long secondPlace = createApprovedTestPlace();
        long first = createTestFeedback(firstPlace, usuarioToken);
        long second = createTestFeedback(secondPlace, usuarioToken);
        long other = createTestFeedback(firstPlace, nativoToken);

        mockMvc.perform(get("/feedbacks/me").header("Authorization", "Bearer " + usuarioToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(second))
                .andExpect(jsonPath("$[1].id").value(first))
                .andExpect(jsonPath("$[*].id", not(hasItem((int) other))))
                .andExpect(jsonPath("$[*].userId", everyItem(is(usuarioSeed.getIdUser().intValue()))));
        mockMvc.perform(get("/feedbacks/{id}", other)).andExpect(status().isOk());
    }

    @Test
    void reportsShouldApplyRulesForOwnerAndAdmin() throws Exception {
        long pendingPlace = createPlaceForPhotos(adminToken);
        long place = createApprovedTestPlace();
        String request = """
                {"locId": %d, "reason": "INFORMACAO_INCORRETA", "details": "Horário desatualizado"}
                """;
        String resolve = """
                {"status": "RESOLVIDA", "adminNote": "Horário corrigido"}
                """;

        mockMvc.perform(post("/reports").header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content(request.formatted(-1)))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/reports").header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content(request.formatted(pendingPlace)))
                .andExpect(status().isBadRequest());
        MvcResult created = mockMvc.perform(post("/reports").header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content(request.formatted(place)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.locId").value(place))
                .andExpect(jsonPath("$.placeName").isNotEmpty())
                .andExpect(jsonPath("$.userId").value(usuarioSeed.getIdUser().intValue()))
                .andExpect(jsonPath("$.userName").value(usuarioSeed.getName()))
                .andExpect(jsonPath("$.reason").value("INFORMACAO_INCORRETA"))
                .andExpect(jsonPath("$.details").value("Horário desatualizado"))
                .andExpect(jsonPath("$.status").value("ABERTA"))
                .andExpect(jsonPath("$.dateCreate").isNotEmpty())
                .andExpect(jsonPath("$.dateResolved").doesNotExist())
                .andReturn();
        long reportId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();

        mockMvc.perform(post("/reports").header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content(request.formatted(place)))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/reports").header("Authorization", "Bearer " + usuarioToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/reports/{id}", reportId).header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content(resolve))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/reports/me")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/reports/me").header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", not(hasItem((int) reportId))));

        mockMvc.perform(get("/reports").param("status", "ABERTA").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem((int) reportId)));
        mockMvc.perform(get("/reports").param("status", "INVALIDO").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/reports/{id}", reportId).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ABERTA\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/reports/{id}", reportId).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(resolve))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVIDA"))
                .andExpect(jsonPath("$.adminNote").value("Horário corrigido"))
                .andExpect(jsonPath("$.dateResolved").isNotEmpty());

        mockMvc.perform(get("/reports").param("status", "ABERTA").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", not(hasItem((int) reportId))));
        mockMvc.perform(get("/reports/me").header("Authorization", "Bearer " + usuarioToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(reportId))
                .andExpect(jsonPath("$[0].status").value("RESOLVIDA"));
        mockMvc.perform(post("/reports").header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content(request.formatted(place)))
                .andExpect(status().isCreated());

        mockMvc.perform(delete("/places/{id}", place).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/reports").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].locId", not(hasItem((int) place))));
    }

    private long createApprovedTestPlace() throws Exception {
        long id = createPlaceForPhotos(adminToken);
        var place = placesRepository.findById(id).orElseThrow();
        place.setStatus(Status.APROVADO);
        placesRepository.save(place);
        return id;
    }

    private long createTestFeedback(long placeId, String token) throws Exception {
        MvcResult created = mockMvc.perform(post("/feedbacks").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"locId\": %d, \"assessment\": 4}".formatted(placeId)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();
    }

    private long createPlaceForPhotos(String token) throws Exception {
        MvcResult result = mockMvc.perform(post("/places")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(placePhotoRequest()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("EM_AVALIACAO"))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asLong();
    }

    private String placePhotoRequest() {
        return """
                {
                  "name": "Local de teste %s",
                  "description": "Local para testar as regras de fotos",
                  "catId": %d,
                  "address": "Rua Teste, 10",
                  "city": "Campinas",
                  "state": "SP",
                  "country": "Brasil",
                  "businessHours": "09h às 17h",
                  "price": "GRATUITO",
                  "status": "APROVADO"
                }
                """.formatted(UUID.randomUUID(), defaultCategoryId);
    }

    private ResultActions uploadPhotos(long placeId, String token, int count) throws Exception {
        var request = multipart("/places/{id}/images", placeId);
        byte[] png = pngBytes();
        for (int number = 1; number <= count; number++) {
            request.file(new MockMultipartFile("files", "foto-" + number + ".png", "image/png", png));
        }
        return mockMvc.perform(request.header("Authorization", "Bearer " + token));
    }

    private static byte[] pngBytes() throws IOException {
        var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }

    private String loginAndGetToken(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "%s"
                                }
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("token").asText();
    }

    @Test
    void userShouldChangeOwnPasswordOnlyWithCurrentPassword() throws Exception {
        String email = "senha.audit." + UUID.randomUUID() + "@example.com";
        mockMvc.perform(post("/user").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Troca Senha\",\"email\":\"" + email + "\",\"password\":\"Original@123\"}"))
                .andExpect(status().isCreated());
        String token = loginAndGetToken(email, "Original@123");

        mockMvc.perform(patch("/user/me/password").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"Original@123\",\"newPassword\":\"NovaSenha@456\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(patch("/user/me/password").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"errada000\",\"newPassword\":\"NovaSenha@456\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/user/me/password").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"Original@123\",\"newPassword\":\"curta\"}"))
                .andExpect(status().isBadRequest());
        // Mesma regra do cadastro: maiúscula, minúscula, número e caractere especial
        mockMvc.perform(patch("/user/me/password").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"Original@123\",\"newPassword\":\"semsimbolo123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.newPassword").exists());
        mockMvc.perform(patch("/user/me/password").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"Original@123\",\"newPassword\":\"NovaSenha@456\"}"))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"Original@123\"}"))
                .andExpect(status().isUnauthorized());
        assertThat(loginAndGetToken(email, "NovaSenha@456")).isNotBlank();

        usersRepository.findByEmailIgnoreCase(email).ifPresent(usersRepository::delete);
    }


    @Test
    void registrationShouldRejectWeakOrTooLongPasswords() throws Exception {
        String email = "senha.fraca." + UUID.randomUUID() + "@example.com";
        mockMvc.perform(post("/user").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Senha Fraca\",\"email\":\"" + email + "\",\"password\":\"semmaiuscula1!\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.password").exists());
        String tooLong = "Aa1!" + "x".repeat(69); // 73 caracteres: acima do limite do BCrypt
        mockMvc.perform(post("/user").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Senha Longa\",\"email\":\"" + email + "\",\"password\":\"" + tooLong + "\"}"))
                .andExpect(status().isBadRequest());
        String accented = "Aa1!" + "ç".repeat(40); // 44 caracteres, mas 84 bytes em UTF-8
        mockMvc.perform(post("/user").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Senha Acentuada\",\"email\":\"" + email + "\",\"password\":\"" + accented + "\"}"))
                .andExpect(status().isBadRequest());
        assertThat(usersRepository.findByEmailIgnoreCase(email)).isEmpty();
    }

    @Test
    void frameworkErrorsShouldReturnProperStatusWithoutInternalDetails() throws Exception {
        mockMvc.perform(get("/places/abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Parâmetro inválido na requisição"));
        mockMvc.perform(get("/places/999999"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/user").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"   \",\"email\":\"nao-e-email\",\"password\":\"Valida@123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.name").exists())
                .andExpect(jsonPath("$.errors.email").exists());
    }

    @Test
    void nativeEditOnApprovedPlaceShouldWaitForAdminAndKeepPublicVersion() throws Exception {
        long placeId = createPlaceForPhotos(nativoToken);
        uploadPhotos(placeId, nativoToken, 1).andExpect(status().isCreated());
        mockMvc.perform(patch("/places/{id}/status", placeId).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APROVADO\"}"))
                .andExpect(status().isOk());
        String originalName = placesRepository.findById(placeId).orElseThrow().getName();
        long favoriteCheck = placeId;
        mockMvc.perform(post("/favorites").header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"locId\": %d}".formatted(favoriteCheck)))
                .andExpect(status().isCreated());

        // NATIVO propõe alteração: 202, versão pública intacta, status não muda
        String proposal = placePhotoRequest().replaceFirst("Local de teste [^\"]+", "Nome proposto pelo nativo");
        mockMvc.perform(put("/places/{id}", placeId).header("Authorization", "Bearer " + nativoToken)
                        .contentType(MediaType.APPLICATION_JSON).content(proposal))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.name").value(originalName))
                .andExpect(jsonPath("$.status").value("APROVADO"))
                .andExpect(jsonPath("$.hasPendingEdit").value(true))
                .andExpect(jsonPath("$.pendingEdit.name").value("Nome proposto pelo nativo"));
        mockMvc.perform(get("/places/{id}", placeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(originalName))
                .andExpect(jsonPath("$.hasPendingEdit").value(false))
                .andExpect(jsonPath("$.pendingEdit").doesNotExist());

        // Foto nova fica pendente e escondida do público
        uploadPhotos(placeId, nativoToken, 1).andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].pending").value(true));
        mockMvc.perform(get("/places/{id}/images", placeId))
                .andExpect(jsonPath("$.length()").value(1));

        // ADMIN vê a pendência; NATIVO e USUARIO não conseguem revisar
        mockMvc.perform(get("/places/admin/pending-edits").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == %d)].pendingEdit.name".formatted(placeId)).value("Nome proposto pelo nativo"));
        mockMvc.perform(get("/places/admin/pending-edits").header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/places/{id}/pending-edit", placeId).header("Authorization", "Bearer " + nativoToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"approve\":true}"))
                .andExpect(status().isForbidden());

        // Recusa: mantém a versão aprovada e registra o motivo
        mockMvc.perform(patch("/places/{id}/pending-edit", placeId).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"approve\":false}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/places/{id}/pending-edit", placeId).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"approve\":false,\"rejectionReason\":\"Nome sem fonte\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(originalName))
                .andExpect(jsonPath("$.hasPendingEdit").value(false))
                .andExpect(jsonPath("$.pendingEditRejectionReason").value("Nome sem fonte"));
        mockMvc.perform(get("/places/{id}/images", placeId).header("Authorization", "Bearer " + adminToken))
                .andExpect(jsonPath("$.length()").value(1));

        // Nova proposta e aprovação: os dados públicos mudam, o favorito continua ligado
        mockMvc.perform(put("/places/{id}", placeId).header("Authorization", "Bearer " + nativoToken)
                        .contentType(MediaType.APPLICATION_JSON).content(proposal))
                .andExpect(status().isAccepted());
        mockMvc.perform(patch("/places/{id}/pending-edit", placeId).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"approve\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Nome proposto pelo nativo"))
                .andExpect(jsonPath("$.status").value("APROVADO"));
        mockMvc.perform(patch("/places/{id}/pending-edit", placeId).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"approve\":true}"))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/favorites/me").header("Authorization", "Bearer " + usuarioToken))
                .andExpect(jsonPath("$[?(@.locId == %d)]".formatted(placeId)).exists());

        // Dono não troca capa nem apaga foto publicada sozinho
        long imageId = objectMapper.readTree(mockMvc.perform(get("/places/{id}/images", placeId))
                .andReturn().getResponse().getContentAsString()).get(0).get("id").asLong();
        mockMvc.perform(delete("/places/{id}/images/{img}", placeId, imageId).header("Authorization", "Bearer " + nativoToken))
                .andExpect(status().isConflict());
    }

    @Test
    void adminCannotDemoteOrDeleteSelfNorRemoveTheLastAdmin() throws Exception {
        Users admin = usersRepository.findByEmailIgnoreCase("admin@rotacultural.com").orElseThrow();
        mockMvc.perform(patch("/user/{id}/role", admin.getIdUser()).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"USUARIO\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(delete("/user/{id}", admin.getIdUser()).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isConflict());

        // Segundo ADMIN tenta rebaixar o primeiro quando só existem os dois: permitido;
        // depois, o que sobrou não pode ser removido por ninguém.
        String email = "admin2." + UUID.randomUUID() + "@example.com";
        Users second = new Users();
        second.setName("Segundo admin");
        second.setEmail(email);
        second.setPassword(admin.getPassword());
        second.setRole(Role.ADMIN);
        second = usersRepository.save(second);
        String secondToken = loginAndGetToken(email, DEMO_PASSWORD);
        long otherAdmins = usersRepository.findAll().stream().filter(u -> u.getRole() == Role.ADMIN).count();
        assertThat(otherAdmins).isGreaterThanOrEqualTo(2);

        // USUARIO e NATIVO não escalam privilégio
        mockMvc.perform(patch("/user/{id}/role", usuarioSeed.getIdUser()).header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/user/{id}/role", nativoSeed.getIdUser()).header("Authorization", "Bearer " + nativoToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/user/{id}", usuarioSeed.getIdUser()).header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Usuario\",\"email\":\"usuario@rotacultural.com\",\"role\":\"ADMIN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("USUARIO"));

        mockMvc.perform(patch("/user/{id}/role", second.getIdUser()).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"USUARIO\"}"))
                .andExpect(status().isOk());
        // Token antigo do rebaixado perde o acesso imediatamente
        mockMvc.perform(get("/user").header("Authorization", "Bearer " + secondToken))
                .andExpect(status().isForbidden());
        usersRepository.deleteById(second.getIdUser());

        if (usersRepository.findAll().stream().filter(u -> u.getRole() == Role.ADMIN).count() == 1) {
            Users other = new Users();
            other.setName("Admin temporário");
            other.setEmail("admin3." + UUID.randomUUID() + "@example.com");
            other.setPassword(admin.getPassword());
            other.setRole(Role.ADMIN);
            other = usersRepository.save(other);
            String otherToken = loginAndGetToken(other.getEmail(), DEMO_PASSWORD);
            // Rebaixar o temporário deixaria só o admin seed: permitido. Rebaixar o seed pelo temporário também
            // é permitido enquanto há dois; o teste do último admin usa o seed sozinho.
            mockMvc.perform(patch("/user/{id}/role", other.getIdUser()).header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"USUARIO\"}"))
                    .andExpect(status().isOk());
            mockMvc.perform(patch("/user/{id}/role", admin.getIdUser()).header("Authorization", "Bearer " + otherToken)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"USUARIO\"}"))
                    .andExpect(status().isForbidden());
            usersRepository.deleteById(other.getIdUser());
        }
    }

    @Test
    void lastAdminCannotBeDemotedEvenByAnotherAdminSession() throws Exception {
        // Simula um segundo token do mesmo ADMIN único tentando rebaixar a si mesmo e excluir-se.
        Users admin = usersRepository.findByEmailIgnoreCase("admin@rotacultural.com").orElseThrow();
        long admins = usersRepository.findAll().stream().filter(u -> u.getRole() == Role.ADMIN).count();
        assertThat(admins).isEqualTo(1);
        String otherSession = loginAndGetToken("admin@rotacultural.com", DEMO_PASSWORD);
        mockMvc.perform(put("/user/{id}/role", admin.getIdUser()).header("Authorization", "Bearer " + otherSession)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"NATIVO\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").exists());
        assertThat(usersRepository.findById(admin.getIdUser()).orElseThrow().getRole()).isEqualTo(Role.ADMIN);
    }

    @Test
    void feedbackShouldIdentifyLocalNativeAndBlockOwnPlaceReview() throws Exception {
        long placeId = createApprovedTestPlace(); // criado pelo ADMIN em Campinas/SP
        mockMvc.perform(post("/feedbacks").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"locId\": %d, \"assessment\": 5}".formatted(placeId)))
                .andExpect(status().isForbidden());

        String email = "nativo.campinas." + UUID.randomUUID() + "@example.com";
        mockMvc.perform(post("/user").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Nativa\",\"email\":\"" + email + "\",\"password\":\"Original@123\",\"requestNative\":true}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/user").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Nativa\",\"email\":\"" + email + "\",\"password\":\"Original@123\",\"requestNative\":true,\"city\":\"Campinas\",\"state\":\"sp\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("USUARIO"))
                .andExpect(jsonPath("$.state").value("SP"));
        Users nativa = usersRepository.findByEmailIgnoreCase(email).orElseThrow();
        String token = loginAndGetToken(email, "Original@123");
        createTestFeedback(placeId, token);
        mockMvc.perform(get("/feedbacks/place/{id}", placeId))
                .andExpect(jsonPath("$[0].authorLocalNative").value(false))
                .andExpect(jsonPath("$[0].authorRole").value("USUARIO"));

        mockMvc.perform(patch("/user/{id}/role", nativa.getIdUser()).header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"NATIVO\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/feedbacks/place/{id}", placeId))
                .andExpect(jsonPath("$[0].authorLocalNative").value(true))
                .andExpect(jsonPath("$[0].authorCity").value("Campinas"));
        // NATIVO não troca a própria cidade para ganhar o selo em outro lugar
        mockMvc.perform(put("/user/{id}", nativa.getIdUser()).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Nativa\",\"email\":\"" + email + "\",\"city\":\"Salvador\",\"state\":\"BA\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownRoutesShouldReturn404AndWrongMethods405WithoutOpeningPrivateRoutes() throws Exception {
        mockMvc.perform(get("/rota-que-nao-existe")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
        mockMvc.perform(get("/rota-que-nao-existe").header("Authorization", "Bearer " + usuarioToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/places/1/qualquer-coisa")).andExpect(status().isNotFound());
        mockMvc.perform(delete("/categories")).andExpect(status().isUnauthorized());
        mockMvc.perform(patch("/health")).andExpect(status().isMethodNotAllowed());
        mockMvc.perform(delete("/auth/login")).andExpect(status().isMethodNotAllowed());
        // Rotas privadas continuam protegidas
        mockMvc.perform(get("/user")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/user").header("Authorization", "Bearer " + usuarioToken)).andExpect(status().isForbidden());
        mockMvc.perform(get("/trip/me")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/places/admin/pending-edits")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/trip/999999").header("Authorization", "Bearer " + usuarioToken))
                .andExpect(result -> assertThat(result.getResponse().getStatus()).isIn(403, 404));
        mockMvc.perform(post("/places").header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content(placePhotoRequest()))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/feedbacks").header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{bad json"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void automaticItineraryShouldSkipLodgingAndUnrequestedOsmFood() throws Exception {
        String city = "Cidade Teste " + UUID.randomUUID().toString().substring(0, 8);
        Categories lodging = categoriesRepository.findAll().stream()
                .filter(c -> c.getName().equals("Hospedagem")).findFirst().orElseThrow();
        long culture = createApprovedTestPlace();
        var culturePlace = placesRepository.findById(culture).orElseThrow();
        culturePlace.setCity(city);
        placesRepository.save(culturePlace);
        long hotel = createApprovedTestPlace();
        var hotelPlace = placesRepository.findById(hotel).orElseThrow();
        hotelPlace.setCity(city);
        hotelPlace.setCategory(lodging);
        placesRepository.save(hotelPlace);

        MvcResult tripResult = mockMvc.perform(post("/trip").header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"destination\":\"%s\",\"startDate\":\"2026-12-01\",\"endDate\":\"2026-12-02\",\"budget\":400.00,\"categoryIds\":[%d]}".formatted(city, defaultCategoryId)))
                .andExpect(status().isCreated()).andReturn();
        long tripId = objectMapper.readTree(tripResult.getResponse().getContentAsString()).get("id").asLong();
        String body = mockMvc.perform(post("/itineraries/generate/{id}", tripId).header("Authorization", "Bearer " + usuarioToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"maxPerDay\":3}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertThat(body).contains("\"locId\":" + culture).doesNotContain("\"locId\":" + hotel);
    }
}
