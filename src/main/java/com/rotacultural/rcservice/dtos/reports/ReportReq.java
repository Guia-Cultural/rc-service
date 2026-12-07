package com.rotacultural.rcservice.dtos.reports;

import com.rotacultural.rcservice.entities.enums.ReportReason;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ReportReq(
        @NotNull(message = "Local é obrigatório") Long locId,
        @NotNull(message = "Motivo é obrigatório") ReportReason reason,
        @Size(max = 500, message = "Os detalhes podem ter no máximo 500 caracteres") String details
) {
}
