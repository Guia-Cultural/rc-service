package com.rotacultural.rcservice.services.catalog;

import com.rotacultural.rcservice.config.CatalogProperties;
import com.rotacultural.rcservice.entities.Categories;
import com.rotacultural.rcservice.entities.CatalogSyncRun;
import com.rotacultural.rcservice.entities.PlaceImage;
import com.rotacultural.rcservice.entities.Places;
import com.rotacultural.rcservice.entities.Users;
import com.rotacultural.rcservice.entities.enums.Origin;
import com.rotacultural.rcservice.entities.enums.Price;
import com.rotacultural.rcservice.entities.enums.Role;
import com.rotacultural.rcservice.entities.enums.Status;
import com.rotacultural.rcservice.repositories.CategoriesRepository;
import com.rotacultural.rcservice.repositories.PlaceImageRepository;
import com.rotacultural.rcservice.repositories.PlacesRepository;
import com.rotacultural.rcservice.repositories.UsersRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Component
@RequiredArgsConstructor
class CatalogPlaceWriter {
    private static final String SOURCE = "wikidata";
    private static final int MAX_PHOTOS = 5;

    private final PlacesRepository places;
    private final PlaceImageRepository images;
    private final CategoriesRepository categories;
    private final UsersRepository users;
    private final PasswordEncoder passwordEncoder;
    private final CatalogProperties properties;

    void ensureSystemUser() {
        if (users.findByEmailIgnoreCase(properties.getSystemUserEmail()).isPresent()) {
            return;
        }
        byte[] password = new byte[32];
        new SecureRandom().nextBytes(password);
        Users user = new Users();
        user.setName("Curadoria Rota Cultural (dados abertos)");
        user.setEmail(properties.getSystemUserEmail());
        user.setRole(Role.USUARIO);
        user.setPassword(passwordEncoder.encode(Base64.getEncoder().encodeToString(password)));
        users.save(user);
    }

    Counts apply(CatalogSource.City city, CatalogSource.CityResult result, boolean dryRun, LocalDateTime now) {
        Counts counts = new Counts();
        counts.rejected = result.rejectedCount();
        if (result.candidates().isEmpty()) {
            return counts;
        }
        Map<String, Categories> byName = new HashMap<>();
        categories.findAll().forEach(category -> byName.putIfAbsent(category.getName(), category));
        List<Match> nearby = new ArrayList<>();
        for (PlacesRepository.NearbyPlace place : places.findByCityAndStateOrderByIdLoc(city.name(), city.state())) {
            nearby.add(new Match(String.valueOf(place.getIdLoc()), CatalogText.normalizeName(place.getName()),
                    place.getLatitude(), place.getLongitude()));
        }
        Set<String> seen = new HashSet<>();
        for (CatalogSource.Candidate candidate : result.candidates()) {
            String qid = candidate.qid();
            if (qid == null || !qid.matches("Q[1-9][0-9]{0,18}")) {
                counts.rejected++;
                continue;
            }
            if (!seen.add(qid)) {
                continue;
            }
            Places existing = places.findForUpdateBySourceAndExternalId(SOURCE, qid).orElse(null);
            if (existing != null && existing.isSyncLocked()) {
                if (!dryRun) {
                    existing.setLastSyncedAt(now);
                }
                counts.locked++;
                continue;
            }

            Categories category = byName.get(candidate.category());
            BigDecimal latitude = CatalogText.coordinate(candidate.latitude(), 90);
            BigDecimal longitude = CatalogText.coordinate(candidate.longitude(), 180);
            String name = CatalogText.limited(candidate.name(), 150);
            if (name == null || category == null || latitude == null || longitude == null) {
                counts.rejected++;
                continue;
            }

            String normalizedName = CatalogText.normalizeName(name);
            if (existing == null) {
                String duplicate = duplicateId(qid, nearby, normalizedName, latitude, longitude);
                if (duplicate != null) {
                    counts.duplicates.add(duplicate);
                    continue;
                }
            }

            Map<String, CatalogSource.Photo> photos = validPhotos(candidate.photos(), counts);
            if (existing == null && photos.isEmpty() && !properties.isImportWithoutPhoto()) {
                counts.withoutPhoto++;
                continue;
            }

            List<PlaceImage> current = existing == null
                    ? List.of() : images.findByPlace_IdLocOrderByIdImage(existing.getIdLoc());
            boolean keepPreviousPhotos = existing != null && existing.getStatus() == Status.APROVADO
                    && photos.isEmpty() && current.stream().noneMatch(image -> image.getSourceUrl() == null);
            if (keepPreviousPhotos && current.isEmpty()) {
                counts.withoutPhoto++;
                continue;
            }
            PhotoUpdate photoUpdate = new PhotoUpdate(current, photos, keepPreviousPhotos);
            Content content = new Content(name, required(candidate.description(), 500), category.getIdCat(),
                    required(candidate.address(), 150), CatalogText.postalCode(candidate.postalCode()),
                    latitude, longitude, required(candidate.businessHours(), 150), candidate.price(),
                    CatalogText.limited(candidate.website(), 300), CatalogText.limited(candidate.contact(), 150),
                    withCommons(candidate.dataLicense(), "Wikimedia Commons: licenças por imagem", 200, photoUpdate),
                    withCommons(candidate.attribution(), "Wikimedia Commons (créditos nas imagens)", 300, photoUpdate));

            if (existing == null) {
                Places created = dryRun ? null : create(city, qid, category, content, photoUpdate, now);
                nearby.add(new Match(created == null ? qid + " (simulado)" : String.valueOf(created.getIdLoc()),
                        normalizedName, latitude, longitude));
                counts.created++;
            } else {
                if (!dryRun) {
                    existing.setLastSyncedAt(now);
                }
                boolean photosChanged = photoUpdate.changed(existing.getCoverImage());
                if (content.equals(Content.of(existing)) && !photosChanged) {
                    counts.unchanged++;
                    continue;
                }
                if (!dryRun) {
                    content.writeTo(existing, category);
                    if (photosChanged) {
                        photoUpdate.save(existing, images);
                    }
                }
                String id = existing.getIdLoc().toString();
                if (nearby.removeIf(place -> id.equals(place.id()))) {
                    nearby.add(new Match(id, normalizedName, latitude, longitude));
                }
                counts.updated++;
            }
        }
        return counts;
    }

    private Places create(CatalogSource.City city, String qid, Categories category, Content content,
                          PhotoUpdate photoUpdate, LocalDateTime now) {
        Places place = new Places();
        place.setCreateBy(users.findByEmailIgnoreCase(properties.getSystemUserEmail()).orElseThrow());
        place.setCity(city.name());
        place.setState(city.state());
        place.setCountry("Brasil");
        place.setOrigin(Origin.IMPORTADO);
        place.setSource(SOURCE);
        place.setExternalId(qid);
        place.setWikidataId(qid);
        place.setSourceUrl("https://www.wikidata.org/wiki/" + qid);
        place.setLastSyncedAt(now);
        place.setStatus(photoUpdate.imported.isEmpty() ? Status.EM_AVALIACAO : Status.APROVADO);
        content.writeTo(place, category);
        places.save(place);
        photoUpdate.save(place, images);
        return place;
    }

    private String duplicateId(String qid, List<Match> nearby, String name, BigDecimal lat, BigDecimal lon) {
        var exact = places.findFirstByWikidataIdOrderByIdLoc(qid);
        if (exact.isPresent()) {
            return String.valueOf(exact.get().getIdLoc());
        }
        return nearby.stream()
                .filter(place -> !name.isEmpty() && name.equals(place.name()) && isNear(place, lat, lon))
                .map(Match::id).findFirst().orElse(null);
    }

    private static boolean isNear(Match place, BigDecimal latitude, BigDecimal longitude) {
        if (place.lat() == null || place.lon() == null) {
            return true;
        }
        double firstLat = Math.toRadians(place.lat().doubleValue());
        double secondLat = Math.toRadians(latitude.doubleValue());
        double deltaLat = secondLat - firstLat;
        double deltaLon = Math.toRadians(longitude.subtract(place.lon()).doubleValue());
        double a = Math.pow(Math.sin(deltaLat / 2), 2)
                + Math.cos(firstLat) * Math.cos(secondLat) * Math.pow(Math.sin(deltaLon / 2), 2);
        return 12_742_000 * Math.asin(Math.sqrt(Math.min(a, 1))) <= 300;
    }

    private static Map<String, CatalogSource.Photo> validPhotos(List<CatalogSource.Photo> photos, Counts counts) {
        Map<String, CatalogSource.Photo> validated = new LinkedHashMap<>();
        for (CatalogSource.Photo raw : photos) {
            CatalogSource.Photo photo = raw == null ? null : CatalogText.validPhoto(raw);
            if (photo == null) {
                counts.rejected++;
            } else if (validated.size() < 3) {
                validated.putIfAbsent(photo.sourceUrl(), photo);
            }
        }
        return validated;
    }

    private static String withCommons(String value, String label, int limit, PhotoUpdate photoUpdate) {
        String base = CatalogText.first(value, "Wikidata");
        return CatalogText.limited(photoUpdate.imported.isEmpty() ? base : base + " | " + label, limit);
    }

    private static String required(String value, int limit) {
        return CatalogText.first(CatalogText.limited(value, limit), CatalogText.UNKNOWN);
    }

    private record Match(String id, String name, BigDecimal lat, BigDecimal lon) {}

    static class Counts {
        int created;
        int updated;
        int unchanged;
        int locked;
        int withoutPhoto;
        int rejected;
        final List<String> duplicates = new ArrayList<>();

        void addTo(CatalogSyncRun run) {
            run.setCreatedCount(run.getCreatedCount() + created);
            run.setUpdatedCount(run.getUpdatedCount() + updated);
            run.setUnchangedCount(run.getUnchangedCount() + unchanged);
            run.setLockedCount(run.getLockedCount() + locked);
            run.setDuplicateCount(run.getDuplicateCount() + duplicates.size());
            run.setWithoutPhotoCount(run.getWithoutPhotoCount() + withoutPhoto);
            run.setRejectedCount(run.getRejectedCount() + rejected);
        }

        String reportLine(boolean dryRun) {
            String line = "%s: %d, %s: %d, inalterados: %d, protegidos: %d, duplicados: %d, sem foto: %d, rejeições: %d"
                    .formatted(dryRun ? "criaria" : "criados", created, dryRun ? "atualizaria" : "atualizados",
                            updated, unchanged, locked, duplicates.size(), withoutPhoto, rejected);
            return duplicates.isEmpty() ? line : line + ", IDs de duplicatas: " + String.join(", ", duplicates);
        }
    }

    private record Content(String name, String description, Long categoryId, String address, String postalCode,
                           BigDecimal latitude, BigDecimal longitude, String hours, Price price, String website,
                           String contact, String license, String attribution) {
        static Content of(Places place) {
            return new Content(place.getName(), place.getDescription(),
                    place.getCategory() == null ? null : place.getCategory().getIdCat(), place.getAddress(),
                    place.getPostalCode(), place.getLatitude(), place.getLongitude(), place.getBusinessHours(),
                    place.getPrice(), place.getOfficialWebsite(), place.getContact(), place.getDataLicense(),
                    place.getAttribution());
        }

        void writeTo(Places place, Categories category) {
            place.setName(name);
            place.setDescription(description);
            place.setCategory(category);
            place.setAddress(address);
            place.setPostalCode(postalCode);
            place.setLatitude(latitude);
            place.setLongitude(longitude);
            place.setBusinessHours(hours);
            place.setPrice(price);
            place.setOfficialWebsite(website);
            place.setContact(contact);
            place.setDataLicense(license);
            place.setAttribution(attribution);
        }
    }

    private static class PhotoUpdate {
        final Map<String, CatalogSource.Photo> imported = new LinkedHashMap<>();
        final Map<String, PlaceImage> previous = new LinkedHashMap<>();
        final String coverUrl;
        final String coverSource;

        PhotoUpdate(List<PlaceImage> current, Map<String, CatalogSource.Photo> incoming, boolean keepPrevious) {
            List<PlaceImage> uploads = new ArrayList<>();
            for (PlaceImage image : current) {
                if (image.getSourceUrl() == null) {
                    uploads.add(image);
                } else {
                    previous.put(image.getSourceUrl(), image);
                }
            }
            if (keepPrevious) {
                previous.values().forEach(image -> imported.put(image.getSourceUrl(), photoOf(image)));
            } else {
                int available = Math.max(0, MAX_PHOTOS - uploads.size());
                incoming.values().stream().limit(available).forEach(photo -> imported.put(photo.sourceUrl(), photo));
            }

            PlaceImage userCover = uploads.stream().filter(image -> Boolean.TRUE.equals(image.getCover()))
                    .findFirst().orElse(null);
            if (userCover != null) {
                coverSource = null;
                coverUrl = userCover.getUrl();
            } else if (!imported.isEmpty()) {
                CatalogSource.Photo first = imported.values().iterator().next();
                coverSource = first.sourceUrl();
                coverUrl = first.url();
            } else {
                coverSource = null;
                coverUrl = uploads.isEmpty() ? null : uploads.getFirst().getUrl();
            }
        }

        boolean changed(String oldCover) {
            return !Objects.equals(oldCover, coverUrl) || !previous.keySet().equals(imported.keySet())
                    || imported.values().stream().anyMatch(photo -> {
                        PlaceImage image = previous.get(photo.sourceUrl());
                        return !photo.equals(photoOf(image)) || Boolean.TRUE.equals(image.getCover())
                                != Objects.equals(photo.sourceUrl(), coverSource);
                    });
        }

        void save(Places place, PlaceImageRepository images) {
            place.setCoverImage(coverUrl);
            for (PlaceImage obsolete : previous.values()) {
                if (!imported.containsKey(obsolete.getSourceUrl())) {
                    images.delete(obsolete);
                }
            }
            for (CatalogSource.Photo photo : imported.values()) {
                PlaceImage image = previous.get(photo.sourceUrl());
                if (image == null) {
                    image = new PlaceImage();
                    image.setPlace(place);
                    image.setSourceUrl(photo.sourceUrl());
                }
                image.setUrl(photo.url());
                image.setOriginalName(photo.title());
                image.setContentType(photo.mime());
                image.setAuthor(photo.author());
                image.setLicense(photo.license());
                image.setLicenseUrl(photo.licenseUrl());
                image.setCover(Objects.equals(photo.sourceUrl(), coverSource));
                images.save(image);
            }
        }

        private static CatalogSource.Photo photoOf(PlaceImage image) {
            return new CatalogSource.Photo(image.getOriginalName(), image.getUrl(), image.getContentType(),
                    image.getSourceUrl(), image.getAuthor(), image.getLicense(), image.getLicenseUrl());
        }
    }
}
