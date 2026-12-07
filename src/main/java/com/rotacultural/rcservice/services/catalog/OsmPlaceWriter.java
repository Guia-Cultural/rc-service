package com.rotacultural.rcservice.services.catalog;

import com.rotacultural.rcservice.config.CatalogProperties;
import com.rotacultural.rcservice.entities.Categories;
import com.rotacultural.rcservice.entities.Places;
import com.rotacultural.rcservice.entities.enums.Origin;
import com.rotacultural.rcservice.entities.enums.Status;
import com.rotacultural.rcservice.repositories.CategoriesRepository;
import com.rotacultural.rcservice.repositories.PlacesRepository;
import com.rotacultural.rcservice.repositories.UsersRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Grava no catálogo os restaurantes e hospedagens do OpenStreetMap. Só insere ou atualiza linhas de
 * places (nunca apaga), então favoritos, avaliações e roteiros continuam ligados aos mesmos locais.
 */
@Component
@RequiredArgsConstructor
class OsmPlaceWriter {
    static final String SOURCE = "openstreetmap";
    static final String NO_ADDRESS = "Endereço não informado no OpenStreetMap";
    static final String NO_HOURS = "Horário não informado";
    static final String LICENSE = "ODbL 1.0";
    static final String ATTRIBUTION = "© Colaboradores do OpenStreetMap (ODbL)";
    private static final String DISCLAIMER = " Dados do OpenStreetMap; podem estar desatualizados.";
    private static final int DUPLICATE_RADIUS_METERS = 150;
    private static final Map<String, String> CUISINES = Map.ofEntries(
            Map.entry("regional", "regional"), Map.entry("brazilian", "brasileira"),
            Map.entry("pizza", "pizza"), Map.entry("burger", "hambúrguer"), Map.entry("japanese", "japonesa"),
            Map.entry("sushi", "sushi"), Map.entry("italian", "italiana"), Map.entry("chinese", "chinesa"),
            Map.entry("arab", "árabe"), Map.entry("seafood", "frutos do mar"), Map.entry("fish", "peixes"),
            Map.entry("steak_house", "churrascaria"), Map.entry("barbecue", "churrasco"),
            Map.entry("vegetarian", "vegetariana"), Map.entry("vegan", "vegana"),
            Map.entry("coffee_shop", "cafeteria"), Map.entry("ice_cream", "sorvetes"),
            Map.entry("sandwich", "sanduíches"), Map.entry("chicken", "frango"), Map.entry("bakery", "padaria"),
            Map.entry("açaí", "açaí"), Map.entry("acai", "açaí"), Map.entry("juice", "sucos"),
            Map.entry("international", "internacional"), Map.entry("mexican", "mexicana"),
            Map.entry("french", "francesa"), Map.entry("portuguese", "portuguesa"));

    private final PlacesRepository places;
    private final CategoriesRepository categories;
    private final UsersRepository users;
    private final CatalogProperties properties;

    CatalogPlaceWriter.Counts apply(CatalogSource.City city, OsmPoiClient.Result result, boolean dryRun,
                                    LocalDateTime now) {
        CatalogPlaceWriter.Counts counts = new CatalogPlaceWriter.Counts();
        counts.rejected = result.rejected();
        List<OsmPoiClient.Poi> pois = new ArrayList<>(result.food());
        pois.addAll(result.lodging());
        if (pois.isEmpty()) {
            return counts;
        }
        Map<String, Categories> byName = new HashMap<>();
        categories.findAll().forEach(category -> byName.putIfAbsent(category.getName(), category));
        List<Match> nearby = new ArrayList<>();
        for (PlacesRepository.CategorizedPlace place : places.findCategorizedByCityAndState(city.name(), city.state())) {
            nearby.add(new Match(String.valueOf(place.getIdLoc()), CatalogText.normalizeName(place.getName()),
                    place.getCategoryId(), place.getLatitude(), place.getLongitude()));
        }

        Set<String> seen = new HashSet<>();
        for (OsmPoiClient.Poi poi : pois) {
            Categories category = byName.get(poi.category());
            if (category == null) {
                counts.rejected++;
                continue;
            }
            if (!seen.add(poi.externalId())) {
                continue;
            }
            Content content = Content.from(city, poi, category.getIdCat());
            Places existing = places.findForUpdateBySourceAndExternalId(SOURCE, poi.externalId()).orElse(null);
            if (existing != null) {
                if (!dryRun) {
                    existing.setLastSyncedAt(now);
                }
                if (existing.isSyncLocked()) {
                    counts.locked++;
                } else if (content.equals(Content.of(existing))) {
                    counts.unchanged++;
                } else {
                    if (!dryRun) {
                        content.writeTo(existing, category);
                    }
                    counts.updated++;
                }
                continue;
            }

            String duplicate = duplicateId(content, nearby, dryRun);
            if (duplicate != null) {
                counts.duplicates.add(duplicate);
                continue;
            }
            String id = poi.externalId() + " (simulado)";
            if (!dryRun) {
                id = String.valueOf(create(city, poi, category, content, now).getIdLoc());
            }
            nearby.add(new Match(id, CatalogText.normalizeName(content.name()), content.categoryId(),
                    content.latitude(), content.longitude()));
            counts.created++;
        }
        return counts;
    }

    static String reportLine(OsmPoiClient.Result result, CatalogPlaceWriter.Counts counts, boolean dryRun) {
        return ("OSM — gastronomia: %d, hospedagem: %d (de %d encontrados); %s: %d, %s: %d, inalterados: %d, "
                + "protegidos: %d, duplicados: %d, ignorados: %d").formatted(result.food().size(),
                result.lodging().size(), result.found(), dryRun ? "criaria" : "criados", counts.created,
                dryRun ? "atualizaria" : "atualizados", counts.updated, counts.unchanged, counts.locked,
                counts.duplicates.size(), counts.rejected);
    }

    private Places create(CatalogSource.City city, OsmPoiClient.Poi poi, Categories category, Content content,
                          LocalDateTime now) {
        Places place = new Places();
        place.setCreateBy(users.findByEmailIgnoreCase(properties.getSystemUserEmail()).orElseThrow());
        place.setCity(city.name());
        place.setState(city.state());
        place.setCountry("Brasil");
        place.setOrigin(Origin.IMPORTADO);
        place.setSource(SOURCE);
        place.setExternalId(poi.externalId());
        place.setLastSyncedAt(now);
        // Importados entram públicos mesmo sem foto: a exigência de foto vale só para a aprovação manual.
        // Preço desconhecido fica nulo (nem gratuito nem pago) e sem capa: o frontend mostra o ícone da categoria.
        place.setStatus(Status.APROVADO);
        content.writeTo(place, category);
        return places.save(place);
    }

    /** Devolve o ID do local já cadastrado que representa o mesmo estabelecimento, ou null. */
    private String duplicateId(Content content, List<Match> nearby, boolean dryRun) {
        if (content.wikidataId() != null) {
            var sameItem = places.findFirstByWikidataIdOrderByIdLoc(content.wikidataId());
            if (sameItem.isPresent()) {
                if (!dryRun) {
                    fillEmptyFields(sameItem.get().getIdLoc(), content);
                }
                return String.valueOf(sameItem.get().getIdLoc());
            }
        }
        String name = CatalogText.normalizeName(content.name());
        return nearby.stream()
                .filter(place -> !name.isEmpty() && name.equals(place.name())
                        && Objects.equals(place.categoryId(), content.categoryId())
                        && place.lat() != null && place.lon() != null
                        && CatalogText.distanceMeters(place.lat(), place.lon(), content.latitude(),
                        content.longitude()) <= DUPLICATE_RADIUS_METERS)
                .map(Match::id).findFirst().orElse(null);
    }

    /** Completa só os campos vazios do local existente; locais protegidos (sync_locked) ficam intactos. */
    private void fillEmptyFields(Long idLoc, Content content) {
        Places place = places.findForUpdateByIdLoc(idLoc).orElseThrow();
        if (place.isSyncLocked()) {
            return;
        }
        if (place.getOfficialWebsite() == null) {
            place.setOfficialWebsite(content.website());
        }
        if (place.getContact() == null) {
            place.setContact(content.contact());
        }
        if (place.getPostalCode() == null) {
            place.setPostalCode(content.postalCode());
        }
        String hours = place.getBusinessHours();
        if (!NO_HOURS.equals(content.hours())
                && (hours == null || hours.equals(CatalogText.UNKNOWN) || hours.equals(NO_HOURS))) {
            place.setBusinessHours(content.hours());
        }
    }

    private record Match(String id, String name, Long categoryId, BigDecimal lat, BigDecimal lon) {}

    private record Content(String name, String description, Long categoryId, String address, String postalCode,
                           BigDecimal latitude, BigDecimal longitude, String hours, String website,
                           String contact, String wikidataId, String sourceUrl, String license,
                           String attribution) {

        static Content from(CatalogSource.City city, OsmPoiClient.Poi poi, Long categoryId) {
            Map<String, String> tags = poi.tags();
            String wikidata = tags.get("wikidata");
            String hours = tags.get("opening_hours");
            return new Content(poi.name(), describe(city, poi), categoryId, formatAddress(tags),
                    CatalogText.postalCode(tags.get("addr:postcode")), poi.latitude(), poi.longitude(),
                    hours == null || hours.length() > 150 ? NO_HOURS : hours,
                    validWebsite(CatalogText.first(tags.get("website"), tags.get("contact:website"))),
                    CatalogText.limited(CatalogText.first(tags.get("phone"), tags.get("contact:phone")), 150),
                    wikidata != null && wikidata.matches("Q[1-9][0-9]{0,18}") ? wikidata : null,
                    "https://www.openstreetmap.org/" + poi.externalId(), LICENSE, ATTRIBUTION);
        }

        static Content of(Places place) {
            return new Content(place.getName(), place.getDescription(),
                    place.getCategory() == null ? null : place.getCategory().getIdCat(), place.getAddress(),
                    place.getPostalCode(), place.getLatitude(), place.getLongitude(), place.getBusinessHours(),
                    place.getOfficialWebsite(), place.getContact(), place.getWikidataId(), place.getSourceUrl(),
                    place.getDataLicense(), place.getAttribution());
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
            place.setOfficialWebsite(website);
            place.setContact(contact);
            place.setWikidataId(wikidataId);
            place.setSourceUrl(sourceUrl);
            place.setDataLicense(license);
            place.setAttribution(attribution);
        }
    }

    /** Descrição factual, montada só com as tags do OSM. */
    private static String describe(CatalogSource.City city, OsmPoiClient.Poi poi) {
        String kind = OsmPoiClient.LODGING_KINDS.getOrDefault(poi.kind(),
                OsmPoiClient.FOOD_KINDS.getOrDefault(poi.kind(), "Estabelecimento"));
        StringBuilder text = new StringBuilder(kind + " em " + city.name() + " (" + city.state() + ").");
        String cuisine = poi.tags().get("cuisine");
        if (cuisine != null) {
            text.append(" Cozinha: ").append(Arrays.stream(cuisine.split(";"))
                    .map(value -> value.strip().toLowerCase(Locale.ROOT))
                    .filter(value -> !value.isEmpty())
                    .map(value -> CUISINES.getOrDefault(value, value.replace('_', ' ')))
                    .distinct()
                    .collect(Collectors.joining(", "))).append('.');
        }
        String stars = poi.tags().get("stars");
        if (stars != null && stars.matches("[1-7]")) {
            text.append(" Classificação: ").append(stars).append(stars.equals("1") ? " estrela." : " estrelas.");
        }
        return CatalogText.limited(text.toString(), 500 - DISCLAIMER.length()) + DISCLAIMER;
    }

    private static String formatAddress(Map<String, String> tags) {
        String street = tags.get("addr:street");
        String suburb = tags.get("addr:suburb");
        List<String> parts = new ArrayList<>();
        if (street != null) {
            parts.add(street);
            if (tags.get("addr:housenumber") != null) {
                parts.add(tags.get("addr:housenumber"));
            }
        }
        if (suburb != null) {
            parts.add(suburb);
        }
        return parts.isEmpty() ? NO_ADDRESS : CatalogText.limited(String.join(", ", parts), 150);
    }

    private static String validWebsite(String value) {
        return value != null && value.length() <= 300 && value.matches("(?i)^https?://\\S+$") ? value : null;
    }
}
