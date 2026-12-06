package com.rotacultural.rcservice.services.catalog;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class CatalogMappingTests {
    @Test
    void mapsKnownClassesWithTheContractPriority() {
        assertThat(CatalogCategory.forClasses(Set.of("Q33506")).categoryName).isEqualTo("Arte & Museus");
        assertThat(CatalogCategory.forClasses(Set.of("Q57821", "Q7075", "Q33506")))
                .isEqualTo(CatalogCategory.ARTE);
        assertThat(CatalogCategory.forClasses(Set.of("Q43501", "Q34038", "Q40080", "Q11707")))
                .isEqualTo(CatalogCategory.GASTRONOMIA);
        assertThat(CatalogCategory.forClasses(Set.of("Q43501", "Q34038", "Q40080")))
                .isEqualTo(CatalogCategory.PRAIAS);
        assertThat(CatalogCategory.forClasses(Set.of("Q43501", "Q34038"))).isEqualTo(CatalogCategory.AVENTURA);
        assertThat(CatalogCategory.forClasses(Set.of("Q27686", "Q1"))).isNull();
    }

    @Test
    void normalizesPostalCodeOnlyFromEightDigits() {
        assertThat(CatalogText.postalCode("01310100")).isEqualTo("01310-100");
        assertThat(CatalogText.postalCode(" 01.310-100 ")).isEqualTo("01310-100");
        assertThat(CatalogText.postalCode("1310-100")).isNull();
        assertThat(CatalogText.postalCode("CEP-01310100")).isNull();
        assertThat(CatalogText.postalCode(null)).isNull();
    }

    @Test
    void stripsHtmlAndDecodesEntitiesFromAuthor() {
        assertThat(CatalogText.plainAuthor("<a href='/wiki/User:A'>Antônio</a>&nbsp;&amp; <b>Joana</b>"))
                .isEqualTo("Antônio & Joana");
        assertThat(CatalogText.plainAuthor("<style>p { color: red }</style><span>Autor</span>"))
                .isEqualTo("Autor");
        assertThat(CatalogText.plainAuthor("A".repeat(301))).hasSize(300);
    }

    @Test
    void acceptsOnlyWikimediaImageHostsAndOpenLicenses() {
        String page = "https://commons.wikimedia.org/wiki/File:Farol.jpg";
        CatalogSource.Photo thumb = new CatalogSource.Photo("File:Farol.jpg",
                "https://thumb.wikimedia.org/wikipedia/commons/thumb/a/ab/Farol.jpg/1280px-Farol.jpg",
                "image/jpeg", page, "Autor", "CC BY-SA 4.0", null);
        CatalogSource.Photo upload = new CatalogSource.Photo("File:Farol.jpg",
                "https://upload.wikimedia.org/wikipedia/commons/a/ab/Farol.jpg",
                "image/jpeg", page, "Autor", "Public domain", null);
        CatalogSource.Photo otherHost = new CatalogSource.Photo("File:Farol.jpg",
                "https://example.org/Farol.jpg", "image/jpeg", page, "Autor", "CC0", null);
        CatalogSource.Photo nonCommercial = new CatalogSource.Photo("File:Farol.jpg",
                "https://thumb.wikimedia.org/x.jpg", "image/jpeg", page, "Autor", "CC BY-NC 4.0", null);

        assertThat(CatalogText.validPhoto(thumb)).isNotNull();
        assertThat(CatalogText.validPhoto(upload)).isNotNull();
        assertThat(CatalogText.validPhoto(otherHost)).isNull();
        assertThat(CatalogText.validPhoto(nonCommercial)).isNull();
    }

    @Test
    void alwaysStoresACommonsThumbnailWithoutTrackingParameters() {
        assertThat(CatalogText.thumbnail(
                "https://thumb.wikimedia.org/wikipedia/commons/thumb/8/8c/A.jpg/1280px-A.jpg?utm_source=x", 4000))
                .isEqualTo("https://thumb.wikimedia.org/wikipedia/commons/thumb/8/8c/A.jpg/1280px-A.jpg");
        assertThat(CatalogText.thumbnail(
                "https://upload.wikimedia.org/wikipedia/commons/7/79/Forte.jpg?utm_source=x", 1024))
                .isEqualTo("https://thumb.wikimedia.org/wikipedia/commons/thumb/7/79/Forte.jpg/960px-Forte.jpg");
        assertThat(CatalogText.thumbnail("https://upload.wikimedia.org/wikipedia/commons/7/79/Mini.jpg", 300))
                .isNull();
        assertThat(CatalogText.thumbnail("https://example.org/a.jpg", 2000)).isNull();
    }

    @Test
    void removesAccentsAndPunctuationFromNames() {
        assertThat(CatalogText.normalizeName("  MUSEU, de São-Paulo!  ")).isEqualTo("museu de saopaulo");
        assertThat(CatalogText.normalizeName("Pôrto  Alegre")).isEqualTo("porto alegre");
    }
}
