package com.rotacultural.rcservice.services.catalog;

import com.rotacultural.rcservice.config.CatalogProperties;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Component
class WikidataClient {
    private static final int LATITUDE_BOUND = 90;
    private static final int LONGITUDE_BOUND = 180;
    private static final Pattern POINT = Pattern.compile("Point\\(([^\\s]+)\\s+([^\\s]+)\\)");
    private static final String QUERY = """
            PREFIX wd: <http://www.wikidata.org/entity/>
            PREFIX wdt: <http://www.wikidata.org/prop/direct/>
            PREFIX wikibase: <http://wikiba.se/ontology#>
            PREFIX schema: <http://schema.org/>
            PREFIX rdfs: <http://www.w3.org/2000/01/rdf-schema#>

            SELECT ?item (GROUP_CONCAT(DISTINCT STR(?class); SEPARATOR=" ") AS ?classes)
                (MAX(?links) AS ?sitelinks) (MIN(STR(?label)) AS ?name)
                (MIN(STR(?desc)) AS ?description) (MIN(STR(?coord)) AS ?point)
                (MIN(STR(?addr)) AS ?address) (MIN(STR(?postal)) AS ?postcode)
                (MIN(STR(?web)) AS ?website) (MIN(STR(?tel)) AS ?phone)
                (MIN(STR(?article)) AS ?wikipedia) (MIN(STR(?pic)) AS ?image)
                (MIN(STR(?inside)) AS ?interior) (MIN(STR(?night)) AS ?nightImage)
            WHERE {
              ?item wdt:P131+ wd:%s .
              VALUES ?class { %s }
              ?item wdt:P31/wdt:P279* ?class .
              FILTER NOT EXISTS { ?item wdt:P576 ?end }
              FILTER NOT EXISTS { ?item wdt:P3999 ?closed }
              FILTER NOT EXISTS { ?item wdt:P31/wdt:P279* wd:Q27686 }
              OPTIONAL { ?item rdfs:label ?label . FILTER(LANG(?label) = "pt") }
              OPTIONAL { ?item schema:description ?desc . FILTER(LANG(?desc) = "pt") }
              OPTIONAL { ?item wikibase:sitelinks ?links }
              OPTIONAL { ?item wdt:P625 ?coord }
              OPTIONAL { ?item wdt:P6375 ?addr }
              OPTIONAL { ?item wdt:P281 ?postal }
              OPTIONAL { ?item wdt:P856 ?web }
              OPTIONAL { ?item wdt:P1329 ?tel }
              OPTIONAL { ?article schema:about ?item ; schema:isPartOf <https://pt.wikipedia.org/> }
              OPTIONAL { ?item wdt:P18 ?pic }
              OPTIONAL { ?item wdt:P5775 ?inside }
              OPTIONAL { ?item wdt:P3451 ?night }
            }
            GROUP BY ?item
            """;

    private final CatalogHttpClient http;
    private final CatalogProperties properties;

    WikidataClient(CatalogHttpClient http, CatalogProperties properties) {
        this.http = http;
        this.properties = properties;
    }

    /**
     * Consulta a cidade inteira; se estourar o tempo, divide por categoria e, se uma categoria ainda estourar,
     * por classe. Cada consulta menor precisa caber nos 60 s do Wikidata Query Service.
     */
    List<Item> fetch(CatalogSource.City city, Runnable countApiCall) {
        try {
            return query(city, CatalogCategory.sparqlValues((CatalogCategory) null), countApiCall);
        } catch (CatalogHttpClient.Failure ex) {
            if (!ex.timeout) {
                throw ex;
            }
        }
        Map<String, Item> byQid = new LinkedHashMap<>();
        for (CatalogCategory category : CatalogCategory.values()) {
            // As consultas por categoria já seguem a ordem de prioridade.
            for (Item item : queryCategory(city, category, countApiCall)) {
                byQid.putIfAbsent(item.qid(), item);
            }
        }
        return List.copyOf(byQid.values());
    }

    private List<Item> queryCategory(CatalogSource.City city, CatalogCategory category, Runnable countApiCall) {
        try {
            return query(city, CatalogCategory.sparqlValues(category), countApiCall);
        } catch (CatalogHttpClient.Failure ex) {
            if (!ex.timeout || category.classes.size() == 1) {
                throw ex;
            }
        }
        List<Item> items = new ArrayList<>();
        for (String qid : category.classes.stream().sorted().toList()) {
            items.addAll(query(city, CatalogCategory.sparqlValues(Set.of(qid)), countApiCall));
        }
        return items;
    }

    private List<Item> query(CatalogSource.City city, String classes, Runnable countApiCall) {
        JsonNode rows = http.post(properties.getWikidataSparqlUrl(), "application/sparql-results+json",
                Map.of("query", QUERY.formatted(city.qid(), classes)), countApiCall)
                .path("results").path("bindings");
        if (!rows.isArray()) {
            throw new CatalogHttpClient.Failure("Wikidata retornou uma resposta inválida", false);
        }
        List<Item> items = new ArrayList<>();
        for (JsonNode row : rows) {
            items.add(toItem(row));
        }
        return items;
    }

    private static Item toItem(JsonNode row) {
        Set<String> classes = Arrays.stream(row.path("classes").path("value").asString("").split(" "))
                .map(WikidataClient::qid).collect(Collectors.toSet());
        BigDecimal latitude = null;
        BigDecimal longitude = null;
        String point = value(row, "point");
        Matcher coordinates = POINT.matcher(point == null ? "" : point);
        if (coordinates.matches()) {
            try {
                longitude = CatalogText.coordinate(new BigDecimal(coordinates.group(1)), LONGITUDE_BOUND);
                latitude = CatalogText.coordinate(new BigDecimal(coordinates.group(2)), LATITUDE_BOUND);
            } catch (NumberFormatException ex) {
                latitude = null;
                longitude = null;
            }
        }

        List<String> photos = new ArrayList<>();
        for (String property : List.of("image", "interior", "nightImage")) {
            String photo = title(value(row, property), "/wiki/Special:FilePath/");
            if (photo != null && !photos.contains(photo)) {
                photos.add(photo);
            }
        }
        return new Item(qid(value(row, "item")), value(row, "name"), CatalogCategory.forClasses(classes),
                row.path("sitelinks").path("value").asInt(0), latitude, longitude, value(row, "description"),
                value(row, "address"), value(row, "postcode"), value(row, "website"), value(row, "phone"),
                title(value(row, "wikipedia"), "/wiki/"), photos);
    }

    private static String title(String url, String prefix) {
        if (url == null) {
            return null;
        }
        try {
            String path = URI.create(url).getPath();
            if (path != null && path.startsWith(prefix) && path.length() > prefix.length()) {
                return path.substring(prefix.length()).replace('_', ' ');
            }
        } catch (IllegalArgumentException ex) {
            // Uma URL incompleta da fonte não fornece um título.
        }
        return null;
    }

    private static String value(JsonNode row, String key) {
        return row.path(key).path("value").asString(null);
    }

    private static String qid(String uri) {
        return uri == null ? "" : uri.substring(uri.lastIndexOf('/') + 1);
    }

    record Item(String qid, String name, CatalogCategory category, int sitelinks, BigDecimal latitude,
                BigDecimal longitude, String description, String address, String postalCode, String website,
                String contact, String article, List<String> photos) {}
}
