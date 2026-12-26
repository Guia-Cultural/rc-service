package com.rotacultural.rcservice.services.catalog;

import com.rotacultural.rcservice.config.CatalogProperties;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Busca restaurantes, cafés e hospedagens de uma cidade no OpenStreetMap (Overpass API).
 * Roda só dentro da sincronização semanal: uma consulta por cidade, nunca durante requisições de usuários.
 */
@Component
class OsmPoiClient {
    private static final int MIRROR_ROUNDS = 2;

    static final String GASTRONOMIA = "Gastronomia & Sabores";
    static final String HOSPEDAGEM = "Hospedagem";

    static final Map<String, String> FOOD_KINDS = Map.of(
            "restaurant", "Restaurante", "cafe", "Café", "fast_food", "Lanchonete",
            "food_court", "Praça de alimentação", "ice_cream", "Sorveteria");
    static final Map<String, String> LODGING_KINDS = Map.of(
            "hotel", "Hotel", "hostel", "Hostel", "guest_house", "Pousada",
            "motel", "Motel", "apartment", "Apartamento de temporada");

    // Cada tag presente soma um ponto: quanto mais completo o cadastro, melhor a posição na cidade.
    private static final List<List<String>> QUALITY_TAGS = List.of(
            List.of("website", "contact:website"), List.of("phone", "contact:phone"),
            List.of("opening_hours"), List.of("addr:street"), List.of("cuisine"), List.of("stars"));

    private static final String QUERY = """
            [out:json][timeout:%d];
            area["boundary"="administrative"]["wikidata"="%s"]->.city;
            (
              nwr["amenity"~"^(restaurant|cafe|fast_food|food_court|ice_cream)$"]["name"](area.city);
              nwr["tourism"~"^(hotel|hostel|guest_house|motel|apartment)$"]["name"](area.city);
            );
            out center tags;
            """;

    private final CatalogHttpClient http;
    private final CatalogProperties properties;

    OsmPoiClient(CatalogHttpClient http, CatalogProperties properties) {
        this.http = http;
        this.properties = properties;
    }

    record Poi(String externalId, String name, String category, String kind, BigDecimal latitude,
               BigDecimal longitude, int score, Map<String, String> tags) {}

    record Result(List<Poi> food, List<Poi> lodging, int found, int rejected) {}

    /**
     * Alterna entre o espelho principal e o secundário do Overpass (serviços gratuitos diferentes). Cada tentativa
     * conta uma chamada do orçamento. Só repete a rodada se a falha for transitória (5xx, 429, timeout) e respeita
     * o Retry-After do provedor e o tempo restante do passo.
     */
    Result fetch(CatalogSource.City city, Runnable countApiCall) {
        String query = QUERY.formatted(properties.getOsmTimeoutSeconds(), city.qid());
        List<String> mirrors = new ArrayList<>(List.of(properties.getOverpassUrl()));
        String fallback = properties.getOverpassFallbackUrl();
        if (fallback != null && !fallback.isBlank()) {
            mirrors.add(fallback);
        }
        CatalogHttpClient.Failure last = null;
        for (int round = 0; round < MIRROR_ROUNDS; round++) {
            boolean transientFailure = false;
            long retryAfter = -1;
            for (String url : mirrors) {
                try {
                    return select(query(url, query, countApiCall, 0).path("elements"));
                } catch (CatalogHttpClient.Failure ex) {
                    last = ex;
                    transientFailure |= !ex.permanent;
                    retryAfter = Math.max(retryAfter, ex.retryAfter);
                }
            }
            if (!transientFailure || round == MIRROR_ROUNDS - 1) {
                break;
            }
            waitBeforeNextRound(round, retryAfter, last, countApiCall);
        }
        throw last;
    }

    private void waitBeforeNextRound(int round, long retryAfter, CatalogHttpClient.Failure last,
                                     Runnable countApiCall) {
        long delayMs = http.backoffMillis(round + 1);
        if (retryAfter >= 0) {
            delayMs = Math.max(delayMs, retryAfter * 1000);
        }
        if (countApiCall instanceof CatalogHttpClient.ApiCallCounter counter) {
            if (counter.secondsLeft() <= delayMs / 1000) {
                throw last;
            }
            counter.retried();
        }
        CatalogHttpClient.pause(Duration.ofMillis(delayMs));
    }

    private JsonNode query(String url, String query, Runnable countApiCall, int maxRetries) {
        // O tempo limite HTTP fica um pouco acima do [timeout] da consulta, para receber o erro do próprio Overpass.
        JsonNode result = http.post(url, "application/json", Map.of("data", query), countApiCall,
                properties.getOsmTimeoutSeconds() + 15, maxRetries);
        // O Overpass devolve HTTP 200 com "remark" quando a consulta estoura tempo ou memória.
        if (!result.path("elements").isArray() || result.hasNonNull("remark")) {
            throw new CatalogHttpClient.Failure("Overpass retornou uma resposta incompleta", true);
        }
        return result;
    }

    private Result select(JsonNode elements) {
        List<Poi> food = new ArrayList<>();
        List<Poi> lodging = new ArrayList<>();
        int found = 0;
        int rejected = 0;
        for (JsonNode element : elements) {
            found++;
            Poi poi = toPoi(element);
            if (poi == null) {
                rejected++;
            } else if (HOSPEDAGEM.equals(poi.category())) {
                lodging.add(poi);
            } else {
                food.add(poi);
            }
        }
        return new Result(best(food, properties.getOsmMaxFood()), best(lodging, properties.getOsmMaxLodging()),
                found, rejected);
    }

    /** Aplica o filtro de qualidade; devolve null quando o elemento não deve ser importado. */
    private static Poi toPoi(JsonNode element) {
        Map<String, String> tags = new HashMap<>();
        element.path("tags").properties().forEach(entry -> {
            String value = entry.getValue().asString(null);
            if (value != null && !value.isBlank()) {
                tags.put(entry.getKey(), value.strip());
            }
        });
        String type = element.path("type").asString("");
        long id = element.path("id").asLong(0);
        JsonNode point = element.has("center") ? element.path("center") : element;
        BigDecimal latitude = point.path("lat").isNumber()
                ? CatalogText.coordinate(point.path("lat").decimalValue(), 90) : null;
        BigDecimal longitude = point.path("lon").isNumber()
                ? CatalogText.coordinate(point.path("lon").decimalValue(), 180) : null;
        String name = CatalogText.limited(tags.get("name"), 150);
        if (!type.matches("node|way|relation") || id <= 0 || name == null || latitude == null || longitude == null
                || "yes".equals(tags.get("disused")) || "yes".equals(tags.get("abandoned"))
                || "private".equals(tags.get("access"))) {
            return null;
        }

        // Um hotel com restaurante aparece como hospedagem.
        String kind = tags.get("tourism");
        String category = HOSPEDAGEM;
        if (kind == null || !LODGING_KINDS.containsKey(kind)) {
            kind = tags.get("amenity");
            category = GASTRONOMIA;
            if (kind == null || !FOOD_KINDS.containsKey(kind)) {
                return null;
            }
        }
        int score = 0;
        for (List<String> keys : QUALITY_TAGS) {
            if (keys.stream().anyMatch(tags::containsKey)) {
                score++;
            }
        }
        return new Poi(type + "/" + id, name, category, kind, latitude, longitude, score, tags);
    }

    /**
     * Ordena do cadastro mais completo para o menos completo e limita cada tipo (ex.: lanchonete)
     * a metade das vagas, para a cidade não ficar só com um tipo de estabelecimento.
     */
    private static List<Poi> best(List<Poi> pois, int max) {
        List<Poi> sorted = pois.stream()
                .sorted(Comparator.comparingInt(Poi::score).reversed().thenComparing(Poi::externalId))
                .toList();
        int perKind = Math.max(1, (max + 1) / 2);
        Map<String, Integer> byKind = new LinkedHashMap<>();
        List<Poi> selected = new ArrayList<>();
        List<Poi> leftovers = new ArrayList<>();
        for (Poi poi : sorted) {
            if (selected.size() == max) {
                break;
            }
            if (byKind.merge(poi.kind(), 1, Integer::sum) <= perKind) {
                selected.add(poi);
            } else {
                leftovers.add(poi);
            }
        }
        // Sem variedade suficiente, completa as vagas com os melhores que sobraram.
        for (Poi poi : leftovers) {
            if (selected.size() == max) {
                break;
            }
            selected.add(poi);
        }
        selected.sort(Comparator.comparingInt(Poi::score).reversed().thenComparing(Poi::externalId));
        return selected;
    }
}
