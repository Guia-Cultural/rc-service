package com.rotacultural.rcservice.services.catalog;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

enum CatalogCategory {
    GASTRONOMIA("Gastronomia & Sabores", "Q11707", "Q30022", "Q330284"),
    PRAIAS("Praias & Litoral", "Q40080"),
    AVENTURA("Aventura & Trilhas", "Q34038", "Q35509", "Q8502", "Q2143825"),
    NATUREZA("Natureza & Ecoturismo", "Q22698", "Q167346", "Q43501", "Q473972"),
    ARTE("Arte & Museus", "Q33506", "Q1007870"),
    VIDA_URBANA("Vida Urbana & Cultura", "Q24354", "Q11635", "Q1329623", "Q7075"),
    HISTORIA("História & Patrimônio", "Q57821", "Q16970", "Q16560", "Q4989906", "Q39715");

    final String categoryName;
    final Set<String> classes;

    CatalogCategory(String categoryName, String... classes) {
        this.categoryName = categoryName;
        this.classes = Set.of(classes);
    }

    static CatalogCategory forClasses(Set<String> classes) {
        for (CatalogCategory category : values()) {
            if (category.classes.stream().anyMatch(classes::contains)) {
                return category;
            }
        }
        return null;
    }

    /** Lista de classes para o VALUES do SPARQL (por exemplo, uma única classe quando a categoria estoura o tempo). */
    static String sparqlValues(Set<String> classes) {
        return classes.stream().sorted().map(qid -> "wd:" + qid).collect(Collectors.joining(" "));
    }

    static String sparqlValues(CatalogCategory category) {
        return Arrays.stream(category == null ? values() : new CatalogCategory[]{category})
                .flatMap(value -> value.classes.stream().sorted())
                .map(qid -> "wd:" + qid)
                .collect(Collectors.joining(" "));
    }
}
