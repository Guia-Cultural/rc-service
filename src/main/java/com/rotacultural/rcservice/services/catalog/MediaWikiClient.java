package com.rotacultural.rcservice.services.catalog;

import com.rotacultural.rcservice.config.CatalogProperties;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
class MediaWikiClient {
    private final CatalogHttpClient http;
    private final CatalogProperties properties;

    MediaWikiClient(CatalogHttpClient http, CatalogProperties properties) {
        this.http = http;
        this.properties = properties;
    }

    Map<String, Extract> extracts(Collection<String> titles, Runnable countApiCall) {
        List<String> requested = new ArrayList<>(titles);
        Map<String, Extract> extracts = new HashMap<>();
        for (int from = 0; from < requested.size(); from += 20) {
            List<String> batch = requested.subList(from, Math.min(from + 20, requested.size()));
            Map<String, JsonNode> pages = query(properties.getWikipediaApiUrl(), batch,
                    Map.of("prop", "extracts", "exintro", "1", "explaintext", "1",
                            "exchars", "480", "exlimit", "20"), countApiCall);
            for (String title : batch) {
                JsonNode page = pages.get(title);
                if (page != null) {
                    String text = CatalogText.wikiDescription(page.path("extract").asString(null));
                    long pageId = page.path("pageid").asLong(0);
                    if (text != null && pageId > 0) {
                        extracts.put(title, new Extract(text, "https://pt.wikipedia.org/?curid=" + pageId));
                    }
                }
            }
        }
        return extracts;
    }

    Map<String, CatalogSource.Photo> photos(Collection<String> titles, Runnable countApiCall) {
        List<String> requested = titles.stream().map(title -> "File:" + title).toList();
        Map<String, CatalogSource.Photo> photos = new HashMap<>();
        for (int from = 0; from < requested.size(); from += 50) {
            List<String> batch = requested.subList(from, Math.min(from + 50, requested.size()));
            Map<String, JsonNode> pages = query(properties.getCommonsApiUrl(), batch,
                    Map.of("prop", "imageinfo", "iiprop", "url|size|extmetadata|mime", "iiurlwidth", "1280"),
                    countApiCall);
            for (String title : batch) {
                JsonNode page = pages.get(title);
                JsonNode info = page == null ? null : page.path("imageinfo").path(0);
                CatalogSource.Photo photo = info == null || info.isMissingNode()
                        ? new CatalogSource.Photo(title, null, null, null, null, null, null)
                        : new CatalogSource.Photo(page.path("title").asString(title),
                                CatalogText.thumbnail(info.path("thumburl").asString(null), info.path("width").asInt(0)),
                                info.path("mime").asString(null),
                                info.path("descriptionurl").asString(null), metadata(info, "Artist"),
                                metadata(info, "LicenseShortName"), metadata(info, "LicenseUrl"));
                photos.put(title.substring("File:".length()), photo);
            }
        }
        return photos;
    }

    private Map<String, JsonNode> query(String url, List<String> titles, Map<String, String> options,
                                      Runnable countApiCall) {
        Map<String, String> params = new LinkedHashMap<>(options);
        params.put("action", "query");
        params.put("format", "json");
        params.put("formatversion", "2");
        params.put("redirects", "1");
        params.put("titles", String.join("|", titles));
        JsonNode result = http.post(url, "application/json", params, countApiCall).path("query");
        if (!result.path("pages").isArray()) {
            throw new CatalogHttpClient.Failure("MediaWiki retornou uma resposta inválida", false);
        }

        Map<String, String> aliases = new HashMap<>();
        for (String key : List.of("normalized", "redirects")) {
            for (JsonNode alias : result.path(key)) {
                aliases.put(alias.path("from").asString(), alias.path("to").asString());
            }
        }
        Map<String, JsonNode> byTitle = new HashMap<>();
        for (JsonNode page : result.path("pages")) {
            byTitle.put(page.path("title").asString(), page);
        }
        Map<String, JsonNode> pages = new HashMap<>();
        for (String requested : titles) {
            String title = requested;
            for (int i = 0; i < aliases.size() && aliases.containsKey(title); i++) {
                title = aliases.get(title);
            }
            if (byTitle.containsKey(title)) {
                pages.put(requested, byTitle.get(title));
            }
        }
        return pages;
    }

    private static String metadata(JsonNode image, String key) {
        return image.path("extmetadata").path(key).path("value").asString(null);
    }

    record Extract(String text, String attributionUrl) {}
}
