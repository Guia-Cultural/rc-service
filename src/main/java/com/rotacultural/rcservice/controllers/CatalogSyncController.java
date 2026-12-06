package com.rotacultural.rcservice.controllers;

import com.rotacultural.rcservice.dtos.catalog.CatalogRunResp;
import com.rotacultural.rcservice.entities.CatalogSyncRun.TriggerSource;
import com.rotacultural.rcservice.services.catalog.CatalogSyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/catalog/sync/runs")
@RequiredArgsConstructor
public class CatalogSyncController {
    private final CatalogSyncService catalog;

    @PostMapping
    public ResponseEntity<CatalogRunResp> start(@RequestParam(defaultValue = "false") boolean dryRun,
                                                 Authentication authentication) {
        boolean viaToken = authentication.getAuthorities().stream()
                .anyMatch(authority -> authority.getAuthority().equals("ROLE_CATALOG_SYNC"));
        var result = catalog.start(dryRun, viaToken ? TriggerSource.TOKEN : TriggerSource.ADMIN, null);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.run());
    }

    @PostMapping("/{id}/step")
    public CatalogRunResp step(@PathVariable long id) {
        return catalog.step(id);
    }

    @GetMapping
    public List<CatalogRunResp> list() {
        return catalog.list();
    }

    @GetMapping("/{id}")
    public CatalogRunResp get(@PathVariable long id) {
        return catalog.get(id);
    }
}
