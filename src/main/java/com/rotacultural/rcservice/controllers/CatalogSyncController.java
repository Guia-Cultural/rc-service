package com.rotacultural.rcservice.controllers;

import com.rotacultural.rcservice.dtos.catalog.CatalogRunResp;
import com.rotacultural.rcservice.dtos.catalog.CatalogStatusResp;
import com.rotacultural.rcservice.entities.CatalogSyncRun.TriggerSource;
import com.rotacultural.rcservice.services.catalog.CatalogSyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@RequestMapping("/catalog/sync")
@RequiredArgsConstructor
public class CatalogSyncController {
    private final CatalogSyncService catalog;

    /**
     * trigger (SCHEDULE ou MANUAL) só vale para o token do GitHub Actions; um ADMIN logado grava sempre ADMIN.
     */
    @PostMapping("/runs")
    public ResponseEntity<CatalogRunResp> start(@RequestParam(defaultValue = "false") boolean dryRun,
                                                 @RequestParam(defaultValue = "MANUAL") String trigger,
                                                 Authentication authentication) {
        boolean viaToken = authentication.getAuthorities().stream()
                .anyMatch(authority -> authority.getAuthority().equals("ROLE_CATALOG_SYNC"));
        TriggerSource source = TriggerSource.ADMIN;
        if (viaToken) {
            if (!trigger.equals("SCHEDULE") && !trigger.equals("MANUAL")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "trigger deve ser SCHEDULE ou MANUAL");
            }
            source = TriggerSource.valueOf(trigger);
        }
        var result = catalog.start(dryRun, source, null);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.run());
    }

    /**
     * Recuperação direcionada: cria (201) ou retoma (200) uma execução só com as cidades/fontes pendentes.
     * Sem pendências responde 204. Com um passo em andamento responde 409 com Retry-After.
     */
    @PostMapping("/recovery")
    public ResponseEntity<CatalogRunResp> recover() {
        var result = catalog.recover();
        if (result.run() == null) {
            return ResponseEntity.noContent().build();
        }
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.run());
    }

    @PostMapping("/runs/{id}/step")
    public CatalogRunResp step(@PathVariable long id) {
        return catalog.step(id);
    }

    @GetMapping("/runs")
    public List<CatalogRunResp> list() {
        return catalog.list();
    }

    @GetMapping("/runs/{id}")
    public CatalogRunResp get(@PathVariable long id) {
        return catalog.get(id);
    }

    @GetMapping("/status")
    public CatalogStatusResp status() {
        return catalog.status();
    }
}
