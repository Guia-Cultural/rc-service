package com.rotacultural.rcservice.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties("catalog")
public class CatalogProperties {
    private String userAgent;
    private Resource citiesFile;
    private int maxPerCity;
    private boolean importWithoutPhoto;
    private long requestDelayMs;
    private int httpTimeoutSeconds;
    private int maxRetries;
    private int maxApiCallsPerRun;
    private boolean osmEnrichment;
    private String systemUserEmail;
    private String wikidataSparqlUrl;
    private String commonsApiUrl;
    private String wikipediaApiUrl;
    private String overpassUrl;
}
