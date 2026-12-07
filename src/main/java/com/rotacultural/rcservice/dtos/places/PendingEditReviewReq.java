package com.rotacultural.rcservice.dtos.places;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class PendingEditReviewReq {
    @NotNull(message = "Informe se a alteração foi aprovada")
    private Boolean approve;

    @Size(max = 500, message = "O motivo deve ter até 500 caracteres")
    private String rejectionReason;
}
