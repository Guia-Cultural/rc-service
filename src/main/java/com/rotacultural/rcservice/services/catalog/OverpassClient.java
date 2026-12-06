package com.rotacultural.rcservice.services.catalog;

import com.rotacultural.rcservice.config.CatalogProperties;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
class OverpassClient {
    private static final BigDecimal PADDING = new BigDecimal("0.001");
    private static final List<String> TAGS = List.of("opening_hours", "addr:street", "addr:housenumber",
            "addr:suburb", "addr:postcode", "website", "phone", "contact:phone", "fee");

    private final CatalogHttpClient http;
    private final CatalogProperties properties;

    OverpassClient(CatalogHttpClient http, CatalogProperties properties) {
        this.http = http;
        this.properties = properties;
    }

    Map<String, Map<String, String>> fetch(List<WikidataClient.Item> items, Runnable countApiCall) {
        String qids = items.stream().map(WikidataClient.Item::qid).collect(Collectors.joining("|"));
        String query = """
                [out:json][timeout:%d];
                nwr["wikidata"~"^(%s)$"](%s,%s,%s,%s);
                out tags;
                """.formatted(properties.getHttpTimeoutSeconds(), qids,
                limit(items, WikidataClient.Item::latitude, 90, true),
                limit(items, WikidataClient.Item::longitude, 180, true),
                limit(items, WikidataClient.Item::latitude, 90, false),
                limit(items, WikidataClient.Item::longitude, 180, false));
        JsonNode result = http.post(properties.getOverpassUrl(), "application/json",
                Map.of("data", query), countApiCall);
        if (!result.path("elements").isArray() || result.hasNonNull("remark")) {
            throw new CatalogHttpClient.Failure("Overpass retornou uma resposta incompleta", false);
        }

        Map<String, Map<String, String>> byQid = new HashMap<>();
        for (JsonNode element : result.path("elements")) {
            JsonNode tags = element.path("tags");
            String qid = tags.path("wikidata").asString(null);
            if (qid == null) {
                continue;
            }
            Map<String, String> values = byQid.computeIfAbsent(qid, ignored -> new HashMap<>());
            for (String tag : TAGS) {
                String value = tags.path(tag).asString(null);
                if (value != null && !value.isBlank()) {
                    values.putIfAbsent(tag, value);
                }
            }
        }
        return byQid;
    }

    private static String limit(List<WikidataClient.Item> items, Function<WikidataClient.Item, BigDecimal> coordinate,
                                int bound, boolean minimum) {
        var values = items.stream().map(coordinate);
        BigDecimal edge = (minimum ? values.min(BigDecimal::compareTo) : values.max(BigDecimal::compareTo))
                .orElseThrow();
        return (minimum ? edge.subtract(PADDING).max(BigDecimal.valueOf(-bound))
                : edge.add(PADDING).min(BigDecimal.valueOf(bound))).toPlainString();
    }
}
