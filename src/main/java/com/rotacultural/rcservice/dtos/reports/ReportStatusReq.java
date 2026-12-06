package com.rotacultural.rcservice.dtos.reports;

import com.rotacultural.rcservice.entities.enums.ReportStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ReportStatusReq(
        @NotNull(message = "Status é obrigatório") ReportStatus status,
        @Size(max = 500, message = "A nota administrativa pode ter no máximo 500 caracteres") String adminNote
) {
}
