package com.rotacultural.rcservice.dtos.catalog;

import com.rotacultural.rcservice.entities.CatalogSyncRun.Status;

import java.time.LocalDateTime;
import java.util.List;

/**
 * state: COMPLETED, COMPLETED_WITH_ERRORS, FAILED, RUNNING, INTERRUPTED (lease vencido no meio de um passo)
 * ou PAUSED_BUDGET (limite de chamadas externas). resumable indica que um novo passo retoma a execução.
 * pending lista as cidades/fontes que falharam nesta execução e summary resume o resultado.
 */
public record CatalogRunResp(
        Long id, Status status, boolean dryRun, String triggerSource, LocalDateTime startedAt,
        LocalDateTime finishedAt, LocalDateTime leaseUntil, int nextCityIndex, int totalCities, boolean done,
        int createdCount, int updatedCount, int unchangedCount, int lockedCount, int duplicateCount,
        int withoutPhotoCount, int rejectedCount, int errorCount, int apiCalls, String lastError, List<String> report,
        String state, boolean resumable, List<Pending> pending, Summary summary
) {
    /** Cidade com fonte(s) pendente(s): sources contém WIKIDATA e/ou OSM. */
    public record Pending(String city, String state, List<String> sources, String detail) {}

    public record Summary(int processedCities, int failedCities, List<String> affectedSources, int retries) {}
}
