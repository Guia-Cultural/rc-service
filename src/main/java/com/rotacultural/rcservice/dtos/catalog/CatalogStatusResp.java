package com.rotacultural.rcservice.dtos.catalog;

/**
 * Situação da sincronização semanal. nextScheduledRunAt é ISO-8601 com o offset de Brasília
 * (ex.: 2026-12-13T03:00:00-03:00).
 */
public record CatalogStatusResp(
        CatalogRunResp lastRun, CatalogRunResp lastScheduledRun, String nextScheduledRunAt, String schedule
) {}
