package com.rotacultural.rcservice.dtos.catalog;

import com.rotacultural.rcservice.entities.CatalogSyncRun.Status;

import java.time.LocalDateTime;
import java.util.List;

public record CatalogRunResp(
        Long id, Status status, boolean dryRun, String triggerSource, LocalDateTime startedAt,
        LocalDateTime finishedAt, LocalDateTime leaseUntil, int nextCityIndex, int totalCities, boolean done,
        int createdCount, int updatedCount, int unchangedCount, int lockedCount, int duplicateCount,
        int withoutPhotoCount, int rejectedCount, int errorCount, int apiCalls, String lastError, List<String> report
) {}
