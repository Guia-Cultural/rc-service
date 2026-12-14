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
    // Segunda instância pública do Overpass, usada só quando a principal falha.
    private String overpassFallbackUrl;
    // Restaurantes, cafés e hospedagens do OpenStreetMap, por cidade.
    private boolean osmPois = true;
    private int osmMaxFood = 25;
    private int osmMaxLodging = 12;
    private int osmTimeoutSeconds = 90;
    // Base da espera entre retentativas (dobra a cada tentativa, até 90 s); Retry-After do provedor tem prioridade.
    private long retryBaseDelayMs = 2000;
    // Cada passo precisa terminar antes dos 240 s do ingress da Azure: ao passar disso, as fontes que faltam
    // ficam pendentes para a recuperação direcionada em vez de segurar a requisição.
    private int stepDeadlineSeconds = 150;
    // Mantenha igual ao cron do .github/workflows/catalog-sync.yml (domingo 03:00 de Brasília = 06:00 UTC).
    private String scheduleCron = "0 0 3 * * SUN";
}
