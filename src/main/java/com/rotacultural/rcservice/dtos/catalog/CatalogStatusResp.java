package com.rotacultural.rcservice.dtos.catalog;

import java.util.List;

/**
 * Situação da sincronização semanal. nextScheduledRunAt é ISO-8601 com o offset de Brasília
 * (ex.: 2026-12-13T03:00:00-03:00). pending reúne o que ainda precisa de recuperação direcionada
 * (POST /catalog/sync/recovery), considerando todas as execuções recentes.
 */
public record CatalogStatusResp(
        CatalogRunResp lastRun, CatalogRunResp lastScheduledRun, String nextScheduledRunAt, String schedule,
        List<CatalogRunResp.Pending> pending, boolean recoverable
) {}
