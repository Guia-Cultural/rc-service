package com.rotacultural.rcservice.dtos.reports;

import com.rotacultural.rcservice.entities.enums.ReportReason;
import com.rotacultural.rcservice.entities.enums.ReportStatus;

import java.time.LocalDateTime;

public record ReportResp(
        Long id,
        Long locId,
        String placeName,
        Long userId,
        String userName,
        ReportReason reason,
        String details,
        ReportStatus status,
        String adminNote,
        LocalDateTime dateCreate,
        LocalDateTime dateResolved
) {
}
