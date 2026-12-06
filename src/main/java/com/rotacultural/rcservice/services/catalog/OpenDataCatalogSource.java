package com.rotacultural.rcservice.services.catalog;

import com.rotacultural.rcservice.config.CatalogProperties;
import com.rotacultural.rcservice.entities.enums.Price;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class OpenDataCatalogSource implements CatalogSource {
    private final WikidataClient wikidata;
    private final MediaWikiClient wiki;
    private final OverpassClient overpass;
    private final CatalogProperties properties;

    OpenDataCatalogSource(WikidataClient wikidata, MediaWikiClient wiki,
                          OverpassClient overpass, CatalogProperties properties) {
        this.wikidata = wikidata;
        this.wiki = wiki;
        this.overpass = overpass;
        this.properties = properties;
    }

    @Override
    public CityResult fetch(City city, Runnable countApiCall) {
        List<WikidataClient.Item> found = wikidata.fetch(city, countApiCall);
        List<WikidataClient.Item> eligible = found.stream()
                .filter(item -> item.qid().matches("Q[1-9][0-9]{0,18}")
                        && item.name() != null && !item.name().isBlank()
                        && item.latitude() != null && item.longitude() != null && item.category() != null)
                .toList();
        int rejected = found.size() - eligible.size();
        List<WikidataClient.Item> selected = select(eligible);
        if (selected.isEmpty()) {
            return new CityResult(List.of(), rejected, null);
        }

        Set<String> articles = new LinkedHashSet<>();
        Set<String> files = new LinkedHashSet<>();
        for (WikidataClient.Item item : selected) {
            if (item.article() != null) {
                articles.add(item.article());
            }
            files.addAll(item.photos());
        }
        Map<String, MediaWikiClient.Extract> extracts = wiki.extracts(articles, countApiCall);
        Map<String, Photo> photos = wiki.photos(files, countApiCall);
        Map<String, Map<String, String>> osm = Map.of();
        String warning = null;
        if (properties.isOsmEnrichment()) {
            try {
                osm = overpass.fetch(selected, countApiCall);
            } catch (CatalogHttpClient.Failure ex) {
                warning = "Overpass indisponível. Enriquecimento OSM omitido (" + ex.getMessage() + ")";
            }
        }

        List<Candidate> candidates = new ArrayList<>();
        for (WikidataClient.Item item : selected) {
            MediaWikiClient.Extract extract = item.article() == null ? null : extracts.get(item.article());
            candidates.add(enrich(item, extract, item.photos().stream().map(photos::get).toList(),
                    osm.getOrDefault(item.qid(), Map.of())));
        }
        return new CityResult(candidates, rejected, warning);
    }

    /**
     * Seleciona primeiro os itens que têm imagem no Wikidata: sem foto o local não é importado por padrão,
     * então escolher itens sem imagem desperdiçaria as vagas da cidade. Itens sem imagem só completam a
     * seleção quando a política permite importar sem foto.
     */
    private List<WikidataClient.Item> select(List<WikidataClient.Item> items) {
        List<WikidataClient.Item> withPhoto = items.stream().filter(item -> !item.photos().isEmpty()).toList();
        List<WikidataClient.Item> result = new ArrayList<>(roundRobin(withPhoto, properties.getMaxPerCity()));
        if (properties.isImportWithoutPhoto() && result.size() < properties.getMaxPerCity()) {
            List<WikidataClient.Item> withoutPhoto = items.stream().filter(item -> item.photos().isEmpty()).toList();
            result.addAll(roundRobin(withoutPhoto, properties.getMaxPerCity() - result.size()));
        }
        return result;
    }

    private static List<WikidataClient.Item> roundRobin(List<WikidataClient.Item> items, int max) {
        Map<CatalogCategory, ArrayDeque<WikidataClient.Item>> categories = new EnumMap<>(CatalogCategory.class);
        items.stream().sorted(Comparator.comparingInt(WikidataClient.Item::sitelinks).reversed()
                        .thenComparing(WikidataClient.Item::qid))
                .forEach(item -> categories.computeIfAbsent(item.category(), ignored -> new ArrayDeque<>()).add(item));

        int limit = Math.min(max, items.size());
        List<WikidataClient.Item> result = new ArrayList<>();
        while (result.size() < limit) {
            for (var queue : categories.values()) {
                if (!queue.isEmpty()) {
                    result.add(queue.remove());
                    if (result.size() == limit) {
                        break;
                    }
                }
            }
        }
        return result;
    }

    private static Candidate enrich(WikidataClient.Item item, MediaWikiClient.Extract extract,
                                    List<Photo> photos, Map<String, String> osm) {
        String description = extract == null ? CatalogText.capitalize(item.description()) : extract.text();
        String address = CatalogText.limited(item.address(), 150);
        String postalCode = CatalogText.postalCode(item.postalCode());
        String website = CatalogText.limited(item.website(), 300);
        String contact = CatalogText.limited(item.contact(), 150);
        String hours = osm.get("opening_hours");
        Price price = "no".equalsIgnoreCase(osm.get("fee")) ? Price.GRATUITO : null;
        boolean usesOsm = hours != null || price != null;

        if (address == null) {
            String street = osm.get("addr:street");
            String number = osm.get("addr:housenumber");
            String suburb = osm.get("addr:suburb");
            List<String> parts = new ArrayList<>();
            if (street != null) {
                parts.add(street);
            }
            if (number != null) {
                parts.add(number);
            }
            if (suburb != null) {
                parts.add(suburb);
            }
            address = String.join(", ", parts);
            usesOsm |= !address.isEmpty();
        }
        if (postalCode == null) {
            postalCode = CatalogText.postalCode(osm.get("addr:postcode"));
            usesOsm |= postalCode != null;
        }
        if (website == null) {
            website = osm.get("website");
            usesOsm |= website != null;
        }
        if (contact == null) {
            contact = CatalogText.first(osm.get("phone"), osm.get("contact:phone"));
            usesOsm |= contact != null;
        }

        String license = "Wikidata: CC0";
        String attribution = "Wikidata";
        if (extract != null) {
            license += " | Wikipédia: CC BY-SA 4.0";
            attribution += " | Wikipédia em português (" + extract.attributionUrl() + ")";
        }
        if (usesOsm) {
            license += " | OpenStreetMap: ODbL 1.0";
            attribution += " | © colaboradores do OpenStreetMap";
        }
        return new Candidate(item.qid(), item.name(), item.category().categoryName, item.latitude(), item.longitude(),
                description, address, postalCode, hours, price, website, contact, license, attribution, photos);
    }
}
