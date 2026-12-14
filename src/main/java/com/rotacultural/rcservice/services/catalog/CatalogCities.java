package com.rotacultural.rcservice.services.catalog;

import com.rotacultural.rcservice.config.CatalogProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Component
class CatalogCities {
    private static final String PLAN_PREFIX = "@cities ";
    private static final String SOURCES_PREFIX = "@sources ";
    private final List<CatalogSource.City> cities;

    CatalogCities(CatalogProperties properties) throws IOException {
        try (var reader = new BufferedReader(new InputStreamReader(
                properties.getCitiesFile().getInputStream(), StandardCharsets.UTF_8))) {
            String header = reader.readLine();
            if (header == null || !header.replace("\uFEFF", "").equals("qid;name;uf;region;ibge")) {
                throw new IllegalStateException("Cabeçalho inválido no CSV do catálogo");
            }
            List<CatalogSource.City> loaded = new ArrayList<>();
            Set<String> qids = new HashSet<>();
            for (String line; (line = reader.readLine()) != null;) {
                if (line.isBlank()) {
                    continue;
                }
                String[] fields = line.split(";", -1);
                if (fields.length != 5 || !fields[0].matches("Q[1-9][0-9]*")
                        || fields[1].isBlank() || !fields[2].matches("[A-Z]{2}") || !qids.add(fields[0])) {
                    throw new IllegalStateException("Cidade inválida ou repetida no CSV do catálogo");
                }
                loaded.add(new CatalogSource.City(fields[0], fields[1], fields[2]));
            }
            cities = List.copyOf(loaded);
        }
        if (cities.isEmpty()) {
            throw new IllegalStateException("O CSV do catálogo precisa ter pelo menos uma cidade");
        }
    }

    List<CatalogSource.City> select(String filter) {
        if (filter == null || filter.isBlank()) {
            return cities;
        }
        Set<String> requested = Arrays.stream(filter.split(","))
                .map(CatalogText::normalizeName)
                .filter(name -> !name.isEmpty())
                .collect(Collectors.toSet());
        List<CatalogSource.City> selected = cities.stream()
                .filter(city -> requested.contains(CatalogText.normalizeName(city.name())))
                .toList();
        if (selected.isEmpty() || selected.stream().map(city -> CatalogText.normalizeName(city.name()))
                .distinct().count() != requested.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Filtro contém cidade fora do catálogo");
        }
        return selected;
    }

    String plan(List<CatalogSource.City> selected) {
        // O checkpoint de um run filtrado também precisa funcionar depois de um reinício.
        return cities.equals(selected) ? null : PLAN_PREFIX
                + selected.stream().map(CatalogSource.City::qid).collect(Collectors.joining(","));
    }

    List<CatalogSource.City> forRun(String report) {
        if (report == null || !report.startsWith(PLAN_PREFIX)) {
            return cities;
        }
        String plan = report.lines().findFirst().orElseThrow().substring(PLAN_PREFIX.length());
        return Arrays.stream(plan.split(","))
                .map(qid -> cities.stream().filter(city -> city.qid().equals(qid)).findFirst()
                        .orElseThrow(() -> new IllegalStateException("Cidade da execução ausente no CSV")))
                .toList();
    }

    /** Cidade do catálogo pelo nome e UF registrados no relatório. */
    Optional<CatalogSource.City> find(String name, String state) {
        return cities.stream().filter(city -> city.name().equals(name) && city.state().equals(state)).findFirst();
    }

    /** Plano de uma execução de recuperação: só as cidades pendentes e, para cada uma, as fontes a refazer. */
    String planRecovery(Map<CatalogSource.City, Set<String>> pending) {
        String plan = PLAN_PREFIX + pending.keySet().stream().map(CatalogSource.City::qid)
                .collect(Collectors.joining(","));
        return plan + "\n" + SOURCES_PREFIX + pending.entrySet().stream()
                .map(entry -> entry.getKey().qid() + "=" + String.join(",", entry.getValue()))
                .collect(Collectors.joining(";"));
    }

    /** Fontes a processar por cidade; sem a linha @sources (execução completa), todas as fontes. */
    Set<String> sourcesFor(String report, CatalogSource.City city) {
        if (report == null) {
            return CatalogReport.ALL_SOURCES;
        }
        return report.lines().filter(line -> line.startsWith(SOURCES_PREFIX)).findFirst()
                .map(line -> Arrays.stream(line.substring(SOURCES_PREFIX.length()).split(";"))
                        .filter(item -> item.startsWith(city.qid() + "="))
                        .findFirst()
                        .map(item -> Set.copyOf(Arrays.asList(item.substring(item.indexOf('=') + 1).split(","))))
                        .orElse(CatalogReport.ALL_SOURCES))
                .orElse(CatalogReport.ALL_SOURCES);
    }

    static List<String> reportLines(String report) {
        if (report == null) {
            return List.of();
        }
        return report.lines().filter(line -> !line.startsWith("@")).map(CatalogReport::withoutMarker).toList();
    }
}
