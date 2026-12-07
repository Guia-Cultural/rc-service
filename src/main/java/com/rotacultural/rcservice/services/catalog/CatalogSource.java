package com.rotacultural.rcservice.services.catalog;

import com.rotacultural.rcservice.entities.enums.Price;

import java.math.BigDecimal;
import java.util.List;

public interface CatalogSource {

    CityResult fetch(City city, Runnable countApiCall);

    record City(String qid, String name, String state) {}

    record CityResult(List<Candidate> candidates, int rejectedCount, String warning) {}

    record Candidate(
            String qid, String name, String category, BigDecimal latitude, BigDecimal longitude,
            String description, String address, String postalCode, String businessHours, Price price,
            String website, String contact, String dataLicense, String attribution, List<Photo> photos
    ) {}

    record Photo(String title, String url, String mime, String sourceUrl,
                 String author, String license, String licenseUrl) {}
}
