package com.rotacultural.rcservice.services;

import com.rotacultural.rcservice.dtos.places.LocReq;
import com.rotacultural.rcservice.dtos.places.LocResp;
import com.rotacultural.rcservice.dtos.places.PendingEditReviewReq;
import com.rotacultural.rcservice.dtos.places.PlaceImageResp;
import com.rotacultural.rcservice.dtos.places.PlaceStatusReq;
import com.rotacultural.rcservice.entities.Categories;
import com.rotacultural.rcservice.entities.Feedbacks;
import com.rotacultural.rcservice.entities.PlaceImage;
import com.rotacultural.rcservice.entities.Places;
import com.rotacultural.rcservice.entities.Users;
import com.rotacultural.rcservice.entities.enums.Origin;
import com.rotacultural.rcservice.entities.enums.Price;
import com.rotacultural.rcservice.entities.enums.Role;
import com.rotacultural.rcservice.entities.enums.Status;
import com.rotacultural.rcservice.repositories.CategoriesRepository;
import com.rotacultural.rcservice.repositories.FavoritesRepository;
import com.rotacultural.rcservice.repositories.FeedbacksRepository;
import com.rotacultural.rcservice.repositories.ItineraryRepository;
import com.rotacultural.rcservice.repositories.PlaceImageRepository;
import com.rotacultural.rcservice.repositories.PlaceReportsRepository;
import com.rotacultural.rcservice.repositories.PlacesRepository;
import com.rotacultural.rcservice.services.storage.ImageFileValidator;
import com.rotacultural.rcservice.services.storage.MediaAccessService;
import com.rotacultural.rcservice.services.storage.StorageService;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Subquery;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

@Service
public class PlacesService {

    private static final int MIN_IMAGES_PER_PLACE = 1;
    private static final int MAX_IMAGES_PER_PLACE = 5;

    private final PlacesRepository placesRepository;
    private final CategoriesRepository categoriesRepository;
    private final PlaceImageRepository placeImageRepository;
    private final FeedbacksRepository feedbacksRepository;
    private final PlaceReportsRepository reportsRepository;
    private final FavoritesRepository favoritesRepository;
    private final ItineraryRepository itineraryRepository;
    private final AuthService authService;
    private final StorageService storageService;
    private final MediaAccessService mediaAccessService;
    private final JsonMapper jsonMapper;

    public PlacesService(
            PlacesRepository placesRepository,
            CategoriesRepository categoriesRepository,
            PlaceImageRepository placeImageRepository,
            FeedbacksRepository feedbacksRepository,
            PlaceReportsRepository reportsRepository,
            FavoritesRepository favoritesRepository,
            ItineraryRepository itineraryRepository,
            AuthService authService,
            StorageService storageService,
            MediaAccessService mediaAccessService,
            JsonMapper jsonMapper
    ) {
        this.placesRepository = placesRepository;
        this.categoriesRepository = categoriesRepository;
        this.placeImageRepository = placeImageRepository;
        this.feedbacksRepository = feedbacksRepository;
        this.reportsRepository = reportsRepository;
        this.favoritesRepository = favoritesRepository;
        this.itineraryRepository = itineraryRepository;
        this.authService = authService;
        this.storageService = storageService;
        this.mediaAccessService = mediaAccessService;
        this.jsonMapper = jsonMapper;
    }

    public LocResp create(LocReq req) {
        validateCoordinates(req);

        Users creator = authService.getCurrentUser();
        Categories category = getCategory(req.getCatId());

        Places place = new Places();
        setCommonFields(place, req, category);
        place.setCreateBy(creator);

        // A criação não recebe fotos. Mesmo para ADMIN, a aprovação aguarda o upload.
        if (creator.getRole() == Role.ADMIN && req.getStatus() == Status.REJEITADO) {
            place.setStatus(req.getStatus());
        } else {
            place.setStatus(Status.EM_AVALIACAO);
        }
        place.setRejectionReason(null);

        return toResponse(placesRepository.save(place));
    }

    @Transactional(readOnly = true)
    public List<LocResp> getPublicPlaces(String q, String city, String state, Long catId, Price price) {
        String normalizedQ = normalizeText(q);
        String normalizedCity = normalizeText(city);
        String normalizedState = normalizeText(state);

        List<Places> filtered = placesRepository.findByStatusOrderByDateCreateDesc(Status.APROVADO)
                .stream()
                .filter(place -> matchesFilters(place, normalizedQ, normalizedCity, normalizedState, catId, price))
                .toList();
        return toResponses(filtered);
    }

    @Transactional(readOnly = true)
    public Page<LocResp> getPublicPlacesPaged(
            String q,
            String city,
            String state,
            Long catId,
            Price price,
            int page,
            int size,
            String sort
    ) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 50);

        if (!List.of("recent", "nota", "az", "free").contains(sort)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ordenação inválida");
        }
        // O ORDER BY pertence à consulta SQL, antes de LIMIT/OFFSET, em todo o catálogo filtrado.
        PageRequest pageable = PageRequest.of(safePage, safeSize);
        Page<Places> pageResult = placesRepository.findAll(
                buildPublicPlacesSpec(q, city, state, catId, price).and(publicCatalogOrder(sort)),
                pageable
        );
        List<LocResp> content = toResponses(pageResult.getContent());
        return new PageImpl<>(content, pageResult.getPageable(), pageResult.getTotalElements());
    }

    private Specification<Places> publicCatalogOrder(String sort) {
        return (root, query, cb) -> {
            // A consulta de contagem usa apenas os filtros; não precisa de subconsultas nem ordenação.
            if (query.getResultType() == Long.class || query.getResultType() == long.class) {
                return cb.conjunction();
            }
            Subquery<Integer> photo = query.subquery(Integer.class);
            var image = photo.from(PlaceImage.class);
            // As fotos reais entram por upload validado ou pela importação Wikimedia. Capas soltas,
            // assets de categoria e placeholders não demonstram que o local tem uma foto própria.
            photo.select(cb.literal(1)).where(
                    cb.equal(image.get("place"), root),
                    cb.isFalse(image.get("pending")),
                    cb.or(cb.like(image.get("url"), "/uploads/places/%"),
                            cb.like(image.get("url"), "https://upload.wikimedia.org/%"),
                            cb.like(image.get("url"), "https://thumb.wikimedia.org/%"))
            );
            List<Order> orders = new ArrayList<>();
            orders.add(cb.asc(cb.<Integer>selectCase().when(cb.exists(photo), 0).otherwise(1)));
            if ("az".equals(sort)) {
                orders.add(cb.asc(cb.lower(root.get("name"))));
            } else if ("recent".equals(sort)) {
                orders.add(cb.desc(root.get("dateCreate")));
            } else {
                if ("free".equals(sort)) {
                    orders.add(cb.asc(cb.<Price, Integer>selectCase(root.get("price"))
                            .when(Price.GRATUITO, 0).when(Price.BARATO, 1)
                            .when(Price.MODERADO, 2).when(Price.CARO, 3).otherwise(9)));
                }
                Subquery<Double> rating = query.subquery(Double.class);
                var feedback = rating.from(Feedbacks.class);
                rating.select(cb.avg(feedback.get("assessment")))
                        .where(cb.equal(feedback.get("places"), root));
                orders.add(cb.desc(cb.function("round", Double.class, cb.coalesce(rating, 0.0), cb.literal(1))));
                Subquery<Long> reviews = query.subquery(Long.class);
                var review = reviews.from(Feedbacks.class);
                reviews.select(cb.count(review)).where(cb.equal(review.get("places"), root));
                orders.add(cb.desc(reviews));
            }
            orders.add(cb.asc(root.get("idLoc")));
            query.orderBy(orders);
            return cb.conjunction();
        };
    }

    @Transactional(readOnly = true)
    public List<LocResp> getMyPlaces() {
        Users currentUser = authService.getCurrentUser();
        return toResponses(placesRepository.findByCreateBy_IdUserOrderByDateCreateDesc(currentUser.getIdUser()));
    }

    @Transactional(readOnly = true)
    public List<LocResp> getAdminPlaces(Status status) {
        List<Places> places = status != null
                ? placesRepository.findByStatusOrderByDateCreateDesc(status)
                : placesRepository.findAllByOrderByDateCreateDesc();

        return toResponses(places);
    }

    @Transactional(readOnly = true)
    public LocResp getById(Long id) {
        Places place = getPlace(id);
        ensureCanViewPlace(place);
        return toResponse(place);
    }

    /** Resultado da edição: pendingReview = true quando a alteração aguarda o ADMIN (HTTP 202). */
    public record UpdateResult(LocResp place, boolean pendingReview) {
    }

    @Transactional
    public UpdateResult update(Long id, LocReq req) {
        Places place = getPlaceForUpdate(id);
        authService.requireOwnerOrAdmin(place.getCreateBy().getIdUser());

        validateCoordinates(req);
        Categories category = getCategory(req.getCatId());
        Users currentUser = authService.getCurrentUser();

        // Local já publicado: a alteração do dono vira uma proposta e a versão aprovada continua no ar.
        if (currentUser.getRole() != Role.ADMIN && place.getStatus() == Status.APROVADO) {
            place.setPendingChanges(writePendingChanges(req));
            place.setPendingSubmittedAt(LocalDateTime.now());
            place.setPendingRejectionReason(null);
            lockCatalogSync(place);
            return new UpdateResult(toResponse(placesRepository.save(place)), true);
        }

        setCommonFields(place, req, category);

        // Não permite alteração indevida de criador ou autoprovação pelo NATIVO
        if (currentUser.getRole() != Role.ADMIN) {
            if (place.getStatus() == Status.REJEITADO) {
                place.setStatus(Status.EM_AVALIACAO);
                place.setRejectionReason(null);
            }
        } else if (req.getStatus() != null) {
            validateApprovalImages(id, req.getStatus());
            place.setStatus(req.getStatus());
            if (req.getStatus() == Status.APROVADO) {
                place.setRejectionReason(null);
            }
        }

        lockCatalogSync(place);
        return new UpdateResult(toResponse(placesRepository.save(place)), false);
    }

    @Transactional(readOnly = true)
    public List<LocResp> getPendingEdits() {
        requireAdmin("Somente administradores podem revisar alterações");
        return toResponses(placesRepository.findByPendingSubmittedAtIsNotNullOrderByPendingSubmittedAtAsc());
    }

    @Transactional
    public LocResp reviewPendingEdit(Long id, PendingEditReviewReq req) {
        requireAdmin("Somente administradores podem revisar alterações");
        Places place = getPlaceForUpdate(id);
        if (place.getPendingSubmittedAt() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Este local não tem alteração aguardando revisão");
        }
        if (place.getCreateBy().getIdUser().equals(authService.getCurrentUser().getIdUser())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Você não pode revisar uma alteração sua");
        }

        List<PlaceImage> pendingImages = placeImageRepository.findByPlace_IdLocAndPendingTrue(id);
        if (Boolean.TRUE.equals(req.getApprove())) {
            if (place.getPendingChanges() != null) {
                LocReq proposed = readPendingChanges(place.getPendingChanges());
                setCommonFields(place, proposed, getCategory(proposed.getCatId()));
            }
            for (PlaceImage image : pendingImages) {
                image.setPending(false);
            }
            if ((place.getCoverImage() == null || place.getCoverImage().isBlank()) && !pendingImages.isEmpty()) {
                pendingImages.getFirst().setCover(true);
                place.setCoverImage(pendingImages.getFirst().getUrl());
            }
            place.setPendingRejectionReason(null);
        } else {
            String reason = req.getRejectionReason() == null ? "" : req.getRejectionReason().trim();
            if (reason.length() < 5) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe o motivo da recusa (mínimo de 5 caracteres)");
            }
            discardPendingImages(pendingImages);
            place.setPendingRejectionReason(reason);
        }

        place.setPendingChanges(null);
        place.setPendingSubmittedAt(null);
        lockCatalogSync(place);
        return toResponse(placesRepository.save(place));
    }

    @Transactional
    public void cancelPendingEdit(Long id) {
        Places place = getPlaceForUpdate(id);
        authService.requireOwnerOrAdmin(place.getCreateBy().getIdUser());
        if (place.getPendingSubmittedAt() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Este local não tem alteração aguardando revisão");
        }
        discardPendingImages(placeImageRepository.findByPlace_IdLocAndPendingTrue(id));
        place.setPendingChanges(null);
        place.setPendingSubmittedAt(null);
        placesRepository.save(place);
    }

    private void discardPendingImages(List<PlaceImage> pendingImages) {
        List<String> urls = pendingImages.stream().map(PlaceImage::getUrl).toList();
        placeImageRepository.deleteAll(pendingImages);
        // Os arquivos só são apagados depois do commit.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                urls.forEach(storageService::delete);
            }
        });
    }

    private String writePendingChanges(LocReq req) {
        LocReq proposed = new LocReq();
        proposed.setName(req.getName().trim());
        proposed.setDescription(req.getDescription().trim());
        proposed.setCatId(req.getCatId());
        proposed.setAddress(req.getAddress().trim());
        proposed.setCity(req.getCity().trim());
        proposed.setState(req.getState().trim());
        proposed.setCountry(req.getCountry().trim());
        proposed.setLatitude(req.getLatitude());
        proposed.setLongitude(req.getLongitude());
        proposed.setBusinessHours(req.getBusinessHours().trim());
        proposed.setPrice(req.getPrice());
        proposed.setEstimatedCost(req.getEstimatedCost());
        proposed.setOfficialWebsite(trimToNull(req.getOfficialWebsite()));
        proposed.setTicketLink(trimToNull(req.getTicketLink()));
        proposed.setContact(trimToNull(req.getContact()));
        return jsonMapper.writeValueAsString(proposed);
    }

    private LocReq readPendingChanges(String json) {
        try {
            return jsonMapper.readValue(json, LocReq.class);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Alteração pendente ilegível no local", ex);
        }
    }

    private void requireAdmin(String message) {
        if (!authService.isAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, message);
        }
    }

    @Transactional
    public LocResp updateStatus(Long id, PlaceStatusReq req) {
        if (!authService.isAdmin()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Somente administradores podem aprovar ou rejeitar locais"
            );
        }

        Places place = getPlaceForUpdate(id);
        // Regra: um local só pode ser aprovado se tiver pelo menos 1 foto
        validateApprovalImages(id, req.getStatus());
        place.setStatus(req.getStatus());

        if (req.getStatus() == Status.REJEITADO) {
            String reason = req.getRejectionReason() != null && !req.getRejectionReason().isBlank()
                    ? req.getRejectionReason().trim()
                    : "Local não atendeu aos critérios de moderação.";
            place.setRejectionReason(reason);
        } else {
            place.setRejectionReason(null);
        }

        return toResponse(placesRepository.save(place));
    }

    @Transactional
    public void delete(Long id) {
        Places place = getPlaceForUpdate(id);
        authService.requireOwnerOrAdmin(place.getCreateBy().getIdUser());

        List<String> imageUrls = placeImageRepository.findByPlace_IdLocOrderByCoverDescDateCreateAsc(id)
                .stream()
                .map(PlaceImage::getUrl)
                .toList();
        // Os arquivos só são apagados depois do commit: se a exclusão no banco falhar,
        // os registros continuam apontando para fotos que ainda existem.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                imageUrls.forEach(storageService::delete);
            }
        });

        favoritesRepository.deleteByPlace_IdLoc(id);
        feedbacksRepository.deleteByPlaces_IdLoc(id);
        reportsRepository.deleteByPlace_IdLoc(id);
        itineraryRepository.deleteByLocale_IdLoc(id);
        placeImageRepository.deleteByPlace_IdLoc(id);
        placesRepository.delete(place);
    }

    @Transactional
    public List<PlaceImageResp> uploadImages(Long placeId, List<MultipartFile> files, boolean cover) {
        Places place = getPlaceForUpdate(placeId);
        authService.requireOwnerOrAdmin(place.getCreateBy().getIdUser());

        if (files == null || files.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Envie pelo menos uma imagem");
        }

        long existingCount = placeImageRepository.countByPlace_IdLoc(placeId);
        if (existingCount + files.size() > MAX_IMAGES_PER_PLACE) {
            long available = Math.max(0, MAX_IMAGES_PER_PLACE - existingCount);
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Cada local pode ter no máximo %d fotos. Este local já tem %d; envie no máximo %d."
                            .formatted(MAX_IMAGES_PER_PLACE, existingCount, available)
            );
        }

        for (MultipartFile file : files) {
            ImageFileValidator.validateImage(file);
        }

        List<PlaceImageResp> uploaded = new ArrayList<>();
        List<String> storedUrls = new ArrayList<>();
        // Também cobre falhas de flush/commit, que ocorrem após o retorno do método.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    for (String url : storedUrls) {
                        storageService.delete(url);
                    }
                }
            }
        });
        // Foto do dono para um local já publicado: aguarda o ADMIN e não vira capa antes disso.
        boolean pendingReview = place.getStatus() == Status.APROVADO && !authService.isAdmin();
        boolean shouldMarkCover = !pendingReview
                && (cover || place.getCoverImage() == null || place.getCoverImage().isBlank());

        try {
            for (int i = 0; i < files.size(); i++) {
                MultipartFile file = files.get(i);
                String canonicalUrl = storageService.store(file, "places/" + placeId);
                storedUrls.add(canonicalUrl);

                boolean isFirstCover = shouldMarkCover && i == 0;
                if (isFirstCover) {
                    List<PlaceImage> existingImages = placeImageRepository
                            .findByPlace_IdLocOrderByCoverDescDateCreateAsc(placeId);
                    for (PlaceImage img : existingImages) {
                        if (Boolean.TRUE.equals(img.getCover())) {
                            img.setCover(false);
                            placeImageRepository.save(img);
                        }
                    }
                    place.setCoverImage(canonicalUrl);
                    placesRepository.save(place);
                }

                PlaceImage image = new PlaceImage();
                image.setPlace(place);
                image.setUrl(canonicalUrl);
                image.setOriginalName(file.getOriginalFilename());
                image.setContentType(file.getContentType());
                image.setSizeBytes(file.getSize());
                image.setCover(isFirstCover);
                image.setPending(pendingReview);

                uploaded.add(toImageResponse(placeImageRepository.save(image), place.getStatus()));
            }
        } catch (RuntimeException ex) {
            throw ex;
        }

        if (pendingReview && place.getPendingSubmittedAt() == null) {
            place.setPendingSubmittedAt(LocalDateTime.now());
            place.setPendingRejectionReason(null);
        }
        lockCatalogSync(place);
        placesRepository.save(place);
        return uploaded;
    }

    @Transactional(readOnly = true)
    public List<PlaceImageResp> listImages(Long placeId) {
        Places place = getPlace(placeId);
        ensureCanViewPlace(place);
        return listImageResponses(place);
    }

    @Transactional
    public List<PlaceImageResp> updateCover(Long placeId, Long imageId) {
        Places place = getPlaceForUpdate(placeId);
        authService.requireOwnerOrAdmin(place.getCreateBy().getIdUser());

        PlaceImage image = getPlaceImage(placeId, imageId);
        if (image.isPending()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Esta foto ainda aguarda aprovação e não pode ser a capa");
        }
        if (place.getStatus() == Status.APROVADO && !authService.isAdmin()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A capa de um local aprovado só pode ser trocada pelo administrador");
        }
        List<PlaceImage> images = placeImageRepository.findByPlace_IdLocOrderByCoverDescDateCreateAsc(placeId);
        setCover(place, images, image);
        lockCatalogSync(place);
        return listImageResponses(place);
    }

    @Transactional
    public void deleteImage(Long placeId, Long imageId) {
        Places place = getPlaceForUpdate(placeId);
        authService.requireOwnerOrAdmin(place.getCreateBy().getIdUser());

        PlaceImage image = getPlaceImage(placeId, imageId);
        if (image.isPending()) {
            // Retirar uma foto que ainda não foi publicada não altera o local público.
            discardPendingImages(List.of(image));
            return;
        }
        if (place.getStatus() == Status.APROVADO && !authService.isAdmin()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Fotos de um local aprovado só podem ser removidas pelo administrador");
        }
        if (placeImageRepository.countByPlace_IdLocAndPendingFalse(placeId) <= MIN_IMAGES_PER_PLACE) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "O local precisa manter pelo menos 1 foto. Envie outra foto antes de excluir esta."
            );
        }

        boolean wasCover = Boolean.TRUE.equals(image.getCover())
                || image.getUrl().equals(place.getCoverImage());
        placeImageRepository.delete(image);
        lockCatalogSync(place);

        if (wasCover) {
            List<PlaceImage> remaining = placeImageRepository.findByPlace_IdLocOrderByCoverDescDateCreateAsc(placeId)
                    .stream().filter(img -> !img.isPending()).toList();
            setCover(place, remaining, remaining.getFirst());
        }

        // Remove o arquivo só após confirmar a exclusão no banco.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                storageService.delete(image.getUrl());
            }
        });
    }

    private void lockCatalogSync(Places place) {
        if (place.getOrigin() == Origin.IMPORTADO) {
            place.setSyncLocked(true);
        }
    }

    private void validateApprovalImages(Long placeId, Status status) {
        if (status == Status.APROVADO && placeImageRepository.countByPlace_IdLoc(placeId) < MIN_IMAGES_PER_PLACE) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Envie pelo menos 1 foto antes de aprovar o local."
            );
        }
    }

    private PlaceImage getPlaceImage(Long placeId, Long imageId) {
        PlaceImage image = placeImageRepository.findById(imageId)
                .orElseThrow(() -> new EntityNotFoundException("Imagem não encontrada"));
        if (!image.getPlace().getIdLoc().equals(placeId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Imagem não pertence a este local");
        }
        return image;
    }

    private void setCover(Places place, List<PlaceImage> images, PlaceImage coverImage) {
        for (PlaceImage image : images) {
            if (image.isPending()) {
                continue;
            }
            image.setCover(image.getIdImage().equals(coverImage.getIdImage()));
        }
        place.setCoverImage(coverImage.getUrl());
    }

    private List<PlaceImageResp> listImageResponses(Places place) {
        boolean canSeePending = canSeePending(place, authService.getOptionalCurrentUser());
        return placeImageRepository.findByPlace_IdLocOrderByCoverDescDateCreateAsc(place.getIdLoc())
                .stream()
                .filter(image -> canSeePending || !image.isPending())
                .map(image -> toImageResponse(image, place.getStatus()))
                .toList();
    }

    /** Proposta de alteração e fotos pendentes: só o dono do local e o ADMIN enxergam. */
    private boolean canSeePending(Places place, Optional<Users> viewer) {
        return viewer.isPresent() && (viewer.get().getRole() == Role.ADMIN
                || place.getCreateBy().getIdUser().equals(viewer.get().getIdUser()));
    }

    private void ensureCanViewPlace(Places place) {
        if (place.getStatus() == Status.APROVADO) {
            return;
        }
        Optional<Users> currentUser = authService.getOptionalCurrentUser();
        boolean allowed = currentUser.isPresent()
                && (currentUser.get().getRole() == Role.ADMIN
                || place.getCreateBy().getIdUser().equals(currentUser.get().getIdUser()));
        if (!allowed) {
            throw new EntityNotFoundException("Local não encontrado");
        }
    }

    private Places getPlace(Long id) {
        return placesRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Local não encontrado"));
    }

    private Places getPlaceForUpdate(Long id) {
        // Serializa as alterações do local e das fotos até o fim da transação.
        return placesRepository.findForUpdateByIdLoc(id)
                .orElseThrow(() -> new EntityNotFoundException("Local não encontrado"));
    }

    private Categories getCategory(Long id) {
        return categoriesRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Categoria não encontrada"));
    }

    private void validateCoordinates(LocReq req) {
        BigDecimal latitude = req.getLatitude();
        BigDecimal longitude = req.getLongitude();

        if (latitude == null && longitude == null) {
            return;
        }
        if (latitude == null || longitude == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Informe latitude e longitude juntas"
            );
        }

        if (latitude.compareTo(BigDecimal.valueOf(-90)) < 0
                || latitude.compareTo(BigDecimal.valueOf(90)) > 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Latitude deve estar entre -90 e 90"
            );
        }

        if (longitude.compareTo(BigDecimal.valueOf(-180)) < 0
                || longitude.compareTo(BigDecimal.valueOf(180)) > 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Longitude deve estar entre -180 e 180"
            );
        }
    }

    private void setCommonFields(Places place, LocReq req, Categories category) {
        place.setName(req.getName().trim());
        place.setDescription(req.getDescription().trim());
        place.setCategory(category);
        place.setAddress(req.getAddress().trim());
        place.setCity(req.getCity().trim());
        place.setState(req.getState().trim());
        place.setCountry(req.getCountry().trim());
        place.setLatitude(req.getLatitude());
        place.setLongitude(req.getLongitude());
        place.setBusinessHours(req.getBusinessHours().trim());
        place.setPrice(req.getPrice());
        place.setEstimatedCost(req.getEstimatedCost());
        // A capa NÃO vem do corpo da requisição: ela só muda pelo upload de fotos
        // ou por PATCH /places/{id}/images/{imageId}/cover, garantindo que aponte
        // sempre para uma foto real deste local (sem URLs externas ou de outro local).
        place.setOfficialWebsite(trimToNull(req.getOfficialWebsite()));
        place.setTicketLink(trimToNull(req.getTicketLink()));
        place.setContact(trimToNull(req.getContact()));
    }

    private boolean matchesFilters(
            Places place,
            String normalizedQ,
            String normalizedCity,
            String normalizedState,
            Long catId,
            Price price
    ) {
        if (catId != null && (place.getCategory() == null || !place.getCategory().getIdCat().equals(catId))) {
            return false;
        }
        if (price != null && place.getPrice() != price) {
            return false;
        }
        if (!normalizedCity.isEmpty() && !normalizeText(place.getCity()).contains(normalizedCity)) {
            return false;
        }
        if (!normalizedState.isEmpty() && !normalizeText(place.getState()).equals(normalizedState)
                && !normalizeText(place.getState()).contains(normalizedState)) {
            return false;
        }
        if (!normalizedQ.isEmpty()) {
            String haystack = normalizeText(
                    place.getName() + " " + place.getDescription() + " "
                            + place.getCity() + " " + place.getState() + " " + place.getAddress()
                            + " " + (place.getCategory() != null ? place.getCategory().getName() : "")
            );
            return haystack.contains(normalizedQ);
        }
        return true;
    }

    private String normalizeText(String value) {
        if (value == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(value.trim(), Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
    }

    private String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private Specification<Places> buildPublicPlacesSpec(
            String q,
            String city,
            String state,
            Long catId,
            Price price
    ) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("status"), Status.APROVADO));

            Join<Places, Categories> categoryJoin = root.join("category", JoinType.LEFT);

            if (catId != null) {
                predicates.add(cb.equal(categoryJoin.get("idCat"), catId));
            }
            if (price != null) {
                predicates.add(cb.equal(root.get("price"), price));
            }
            if (city != null && !city.isBlank()) {
                String pattern = "%" + city.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.like(cb.lower(root.get("city")), pattern));
            }
            if (state != null && !state.isBlank()) {
                String normalizedState = state.trim().toLowerCase(Locale.ROOT);
                String pattern = "%" + normalizedState + "%";
                predicates.add(cb.or(
                        cb.equal(cb.lower(root.get("state")), normalizedState),
                        cb.like(cb.lower(root.get("state")), pattern)
                ));
            }
            if (q != null && !q.isBlank()) {
                String pattern = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("name")), pattern),
                        cb.like(cb.lower(root.get("description")), pattern),
                        cb.like(cb.lower(root.get("city")), pattern),
                        cb.like(cb.lower(root.get("state")), pattern),
                        cb.like(cb.lower(root.get("address")), pattern),
                        cb.like(cb.lower(categoryJoin.get("name")), pattern)
                ));
            }

            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    public LocResp toResponse(Places place) {
        return toResponses(List.of(place)).get(0);
    }

    private List<LocResp> toResponses(List<Places> places) {
        if (places == null || places.isEmpty()) {
            return List.of();
        }

        List<Long> placeIds = places.stream().map(Places::getIdLoc).toList();
        Optional<Users> viewer = authService.getOptionalCurrentUser();

        // Carrega imagens e métricas de avaliação em lote para eliminar consultas N+1 nas listagens
        Map<Long, List<PlaceImageResp>> imagesByPlaceId = new HashMap<>();
        Map<Long, Status> statusByPlaceId = new HashMap<>();
        for (Places place : places) {
            statusByPlaceId.put(place.getIdLoc(), place.getStatus());
        }

        Map<Long, Places> placeById = new HashMap<>();
        for (Places place : places) {
            placeById.put(place.getIdLoc(), place);
        }
        for (PlaceImage image : placeImageRepository.findByPlace_IdLocInOrderByCoverDescDateCreateAsc(placeIds)) {
            Long placeId = image.getPlace().getIdLoc();
            if (image.isPending() && !canSeePending(placeById.get(placeId), viewer)) {
                continue;
            }
            Status placeStatus = statusByPlaceId.getOrDefault(placeId, Status.EM_AVALIACAO);
            imagesByPlaceId
                    .computeIfAbsent(placeId, ignored -> new ArrayList<>())
                    .add(toImageResponse(image, placeStatus));
        }

        Map<Long, RatingStats> statsByPlaceId = new HashMap<>();
        for (Object[] row : feedbacksRepository.findRatingStatsByPlaceIds(placeIds)) {
            Long placeId = ((Number) row[0]).longValue();
            double avg = row[1] != null ? ((Number) row[1]).doubleValue() : 0.0;
            int count = row[2] != null ? ((Number) row[2]).intValue() : 0;
            statsByPlaceId.put(placeId, new RatingStats(Math.round(avg * 10.0) / 10.0, count));
        }

        List<LocResp> responses = new ArrayList<>(places.size());
        for (Places place : places) {
            LocResp response = new LocResp();
            response.setId(place.getIdLoc());
            response.setName(place.getName());
            response.setDescription(place.getDescription());
            response.setCatId(place.getCategory() != null ? place.getCategory().getIdCat() : null);
            response.setCategoryName(place.getCategory() != null ? place.getCategory().getName() : null);
            response.setAddress(place.getAddress());
            response.setCity(place.getCity());
            response.setState(place.getState());
            response.setCountry(place.getCountry());
            response.setLatitude(place.getLatitude());
            response.setLongitude(place.getLongitude());
            response.setBusinessHours(place.getBusinessHours());
            response.setPrice(place.getPrice());
            response.setEstimatedCost(place.getEstimatedCost());
            response.setCoverImage(mediaAccessService.toAccessibleUrl(place.getCoverImage(), place.getStatus()));
            response.setOfficialWebsite(place.getOfficialWebsite());
            response.setTicketLink(place.getTicketLink());
            response.setContact(place.getContact());
            response.setUserId(place.getCreateBy().getIdUser());
            response.setCreatorName(place.getCreateBy().getName());
            response.setStatus(place.getStatus());
            response.setRejectionReason(place.getRejectionReason());
            response.setDateCreate(place.getDateCreate());
            response.setOrigin(place.getOrigin());
            response.setSource(place.getSource());
            response.setSourceUrl(place.getSourceUrl());
            response.setDataLicense(place.getDataLicense());
            response.setAttribution(place.getAttribution());
            response.setPostalCode(place.getPostalCode());
            response.setLastSyncedAt(place.getLastSyncedAt());
            if (canSeePending(place, viewer)) {
                response.setHasPendingEdit(place.getPendingSubmittedAt() != null);
                response.setPendingEditSubmittedAt(place.getPendingSubmittedAt());
                response.setPendingEditRejectionReason(place.getPendingRejectionReason());
                if (place.getPendingChanges() != null) {
                    response.setPendingEdit(readPendingChanges(place.getPendingChanges()));
                }
            }

            List<PlaceImageResp> imageResps = imagesByPlaceId.getOrDefault(place.getIdLoc(), Collections.emptyList());
            response.setImages(imageResps);

            if (response.getCoverImage() == null || response.getCoverImage().isBlank()) {
                imageResps.stream().filter(img -> !img.isPending()).findFirst()
                        .ifPresent(img -> response.setCoverImage(img.getUrl()));
            }

            RatingStats stats = statsByPlaceId.get(place.getIdLoc());
            if (stats != null) {
                response.setAverageRating(stats.average());
                response.setReviewCount(stats.count());
            } else {
                response.setAverageRating(0.0);
                response.setReviewCount(0);
            }

            responses.add(response);
        }

        return responses;
    }

    private record RatingStats(double average, int count) {
    }

    private PlaceImageResp toImageResponse(PlaceImage image, Status placeStatus) {
        PlaceImageResp resp = new PlaceImageResp();
        resp.setId(image.getIdImage());
        resp.setPlaceId(image.getPlace().getIdLoc());
        // Foto pendente usa URL assinada e temporária, como as de locais ainda não aprovados.
        Status accessStatus = image.isPending() ? Status.EM_AVALIACAO : placeStatus;
        resp.setUrl(mediaAccessService.toAccessibleUrl(image.getUrl(), accessStatus));
        resp.setPending(image.isPending());
        resp.setOriginalName(image.getOriginalName());
        resp.setContentType(image.getContentType());
        resp.setSizeBytes(image.getSizeBytes());
        resp.setCover(Boolean.TRUE.equals(image.getCover()));
        resp.setDateCreate(image.getDateCreate());
        resp.setSourceUrl(image.getSourceUrl());
        resp.setAuthor(image.getAuthor());
        resp.setLicense(image.getLicense());
        resp.setLicenseUrl(image.getLicenseUrl());
        return resp;
    }
}
