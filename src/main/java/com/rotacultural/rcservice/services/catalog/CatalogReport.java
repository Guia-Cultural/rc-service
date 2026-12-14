package com.rotacultural.rcservice.services.catalog;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lê e escreve as linhas do relatório de uma execução. Cada cidade termina com um marcador legível por máquina:
 * {@code {rc:fontes=WIKIDATA,OSM;pendentes=OSM;retentativas=2}}. As linhas gravadas antes do marcador existir
 * ("Cidade/UF — erro: ..." e "... | OSM — erro: ...") continuam sendo entendidas, então execuções antigas
 * também podem ser recuperadas sem migração de dados.
 */
final class CatalogReport {
    static final String WIKIDATA = "WIKIDATA";
    static final String OSM = "OSM";
    static final Set<String> ALL_SOURCES = Set.of(WIKIDATA, OSM);

    private static final Pattern MARKER =
            Pattern.compile(" \\{rc:fontes=([A-Z,]*);pendentes=([A-Z,]*);retentativas=(\\d+)}$");
    private static final Pattern CITY_LINE = Pattern.compile("^(.+?)/([A-Z]{2}) — (.*)$", Pattern.DOTALL);

    private CatalogReport() {}

    /** Resultado de uma cidade: fontes tentadas, fontes que ficaram pendentes e o texto original da linha. */
    record Entry(String city, String state, Set<String> attempted, Set<String> pending, int retries, String detail) {}

    static String marker(Set<String> attempted, Set<String> pending, int retries) {
        return " {rc:fontes=%s;pendentes=%s;retentativas=%d}".formatted(
                String.join(",", attempted), String.join(",", pending), retries);
    }

    /** Linha sem o marcador, para exibir ao usuário. */
    static String withoutMarker(String line) {
        return MARKER.matcher(line).replaceFirst("");
    }

    static List<Entry> entries(String report) {
        List<Entry> entries = new ArrayList<>();
        if (report == null) {
            return entries;
        }
        for (String line : report.lines().toList()) {
            Matcher city = CITY_LINE.matcher(line);
            if (line.startsWith("@") || !city.matches()) {
                continue;
            }
            Matcher marker = MARKER.matcher(line);
            String detail = withoutMarker(city.group(3));
            if (marker.find()) {
                detail = withoutMarker(city.group(3)).strip();
                entries.add(new Entry(city.group(1), city.group(2), split(marker.group(1)), split(marker.group(2)),
                        Integer.parseInt(marker.group(3)), detail));
            } else {
                entries.add(legacy(city.group(1), city.group(2), detail));
            }
        }
        return entries;
    }

    private static Entry legacy(String city, String state, String detail) {
        Set<String> attempted = new LinkedHashSet<>(Set.of(WIKIDATA));
        Set<String> pending = new LinkedHashSet<>();
        if (detail.contains("OSM — ")) {
            attempted.add(OSM);
        }
        if (detail.startsWith("erro:")) {
            pending.add(WIKIDATA);
        }
        if (detail.contains("OSM — erro:")) {
            pending.add(OSM);
        }
        return new Entry(city, state, attempted, pending, 0, detail);
    }

    private static Set<String> split(String value) {
        return value.isEmpty() ? new LinkedHashSet<>() : new LinkedHashSet<>(Arrays.asList(value.split(",")));
    }
}
