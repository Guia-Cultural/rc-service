package com.rotacultural.rcservice.services.catalog;

import org.springframework.web.util.HtmlUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.text.BreakIterator;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

final class CatalogText {
    static final String UNKNOWN = "Não informado";
    private static final Locale PT_BR = Locale.forLanguageTag("pt-BR");
    private static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/webp");
    // O Commons entrega miniaturas por thumb.wikimedia.org; arquivos pequenos seguem em upload.wikimedia.org.
    // Larguras padrão de miniatura do Commons (abaixo de 330 px a foto é pequena demais para a galeria).
    private static final int[] THUMB_WIDTHS = {960, 500, 330};
    private static final Set<String> IMAGE_HOSTS =Set.of("upload.wikimedia.org", "thumb.wikimedia.org");
    private static final Pattern LICENSE = Pattern.compile(
            "(?:CC0|CC BY(?:-SA)?)(?: \\d+(?:\\.\\d+)?(?: [\\p{L} ]+)?)?"
                    + "|Public domain(?: Mark(?: 1\\.0)?| \\([^)]*\\))?|PD(?:M|[- ][\\p{L}\\d ()-]+)?",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern RESTRICTED_LICENSE = Pattern.compile(
            "\\b(?:NC|ND|non[ -]?commercial|no[ -]?derivatives)\\b", Pattern.CASE_INSENSITIVE);

    private CatalogText() {}

    static String normalizeName(String value) {
        if (value == null) {
            return "";
        }
        return Normalizer.normalize(value, Normalizer.Form.NFD)
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\p{M}+", "")
                .replaceAll("\\p{P}+", "")
                .replaceAll("\\s+", " ")
                .trim();
    }

    static String postalCode(String value) {
        if (value == null || !value.trim().matches("[0-9.\\s-]+")) {
            return null;
        }
        String digits = value.replaceAll("\\D", "");
        return digits.length() == 8 ? digits.substring(0, 5) + "-" + digits.substring(5) : null;
    }

    static String plainAuthor(String html) {
        if (html == null) {
            return null;
        }
        String plain = HtmlUtils.htmlUnescape(html)
                .replaceAll("(?is)<(script|style)\\b[^>]*>.*?</\\1\\s*>", " ")
                .replaceAll("(?i)<br\\b[^>]*>|</(?:p|div|li)\\s*>", " ")
                .replaceAll("(?s)<!--.*?-->|</?[A-Za-z](?:[^<>\"']|\"[^\"]*\"|'[^']*')*>", "")
                .replaceAll("[\\s\\p{Z}]+", " ");
        return limited(plain, 300);
    }

    static String wikiDescription(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.replaceAll("\\s+", " ").strip();
        BreakIterator sentences = BreakIterator.getSentenceInstance(PT_BR);
        sentences.setText(text);
        int lastComplete = 0;
        for (int end = sentences.next(); end != BreakIterator.DONE && end <= 480; end = sentences.next()) {
            String prefix = text.substring(0, end).stripTrailing();
            if (prefix.matches("(?s).*[.!?][\")\\]»”]*$")) {
                lastComplete = end;
            }
        }
        return limited(lastComplete == 0 ? text : text.substring(0, lastComplete), 480);
    }

    static String capitalize(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.strip();
        int firstLength = Character.charCount(text.codePointAt(0));
        return text.substring(0, firstLength).toUpperCase(PT_BR) + text.substring(firstLength);
    }

    /**
     * Devolve sempre uma miniatura do Commons, sem parâmetros de rastreio. Quando o original é mais estreito
     * que a largura pedida, a API devolve o próprio original (upload.wikimedia.org), que a Wikimedia limita
     * para hotlink; nesse caso monta a miniatura na maior largura padrão menor que o original.
     */
    static String thumbnail(String thumbUrl, int originalWidth) {
        if (thumbUrl == null) {
            return null;
        }
        String clean = thumbUrl.indexOf('?') < 0 ? thumbUrl : thumbUrl.substring(0, thumbUrl.indexOf('?'));
        if (clean.contains("/wikipedia/commons/thumb/")) {
            return clean;
        }
        String prefix = "https://upload.wikimedia.org/wikipedia/commons/";
        if (!clean.startsWith(prefix)) {
            return null;
        }
        String path = clean.substring(prefix.length());
        String name = path.substring(path.lastIndexOf('/') + 1);
        for (int width : THUMB_WIDTHS) {
            if (width < originalWidth) {
                return "https://thumb.wikimedia.org/wikipedia/commons/thumb/" + path + "/" + width + "px-" + name;
            }
        }
        return null;
    }

    static String limited(String value, int limit) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.strip();
        int end = Math.min(text.length(), limit);
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end).stripTrailing();
    }

    static String first(String preferred, String fallback) {
        return preferred == null || preferred.isBlank() ? fallback : preferred;
    }

    static BigDecimal coordinate(BigDecimal value, int bound) {
        return value != null && value.abs().compareTo(BigDecimal.valueOf(bound)) <= 0
                ? value.setScale(8, RoundingMode.HALF_UP) : null;
    }

    /** Distância em metros entre dois pontos (fórmula de haversine). */
    static double distanceMeters(BigDecimal lat1, BigDecimal lon1, BigDecimal lat2, BigDecimal lon2) {
        double firstLat = Math.toRadians(lat1.doubleValue());
        double secondLat = Math.toRadians(lat2.doubleValue());
        double deltaLat = secondLat - firstLat;
        double deltaLon = Math.toRadians(lon2.subtract(lon1).doubleValue());
        double a = Math.pow(Math.sin(deltaLat / 2), 2)
                + Math.cos(firstLat) * Math.cos(secondLat) * Math.pow(Math.sin(deltaLon / 2), 2);
        return 12_742_000 * Math.asin(Math.sqrt(Math.min(a, 1)));
    }

    static CatalogSource.Photo validPhoto(CatalogSource.Photo photo) {
        String mime = photo.mime();
        String license = photo.license() == null ? null : photo.license().strip();
        if (mime == null || !IMAGE_TYPES.contains(mime)
                || license == null || license.length() > 120 || !LICENSE.matcher(license).matches()
                || RESTRICTED_LICENSE.matcher(license).find()
                || !httpsUrl(photo.url(), IMAGE_HOSTS, 500)
                || !httpsUrl(photo.sourceUrl(), Set.of("commons.wikimedia.org"), 500)) {
            return null;
        }
        return new CatalogSource.Photo(limited(photo.title(), 255), photo.url(), mime, photo.sourceUrl(),
                plainAuthor(photo.author()), license, limited(photo.licenseUrl(), 300));
    }

    private static boolean httpsUrl(String value, Set<String> hosts, int maxLength) {
        if (value == null || value.length() > maxLength) {
            return false;
        }
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && hosts.contains(uri.getHost().toLowerCase(Locale.ROOT))
                    && uri.getUserInfo() == null;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
