package com.rotacultural.rcservice.dtos.feedbacks;

import com.rotacultural.rcservice.entities.enums.Role;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class FeedbacksResp {
    private long id;
    private long userId;
    private String userName;
    private long locId;
    private String placeName;
    private Double assessment;
    private String commentary;
    private LocalDateTime dateCreate;
    // Identificação do autor: "Nativo de {cidade}" só quando o NATIVO é da cidade do local.
    private Role authorRole;
    private String authorCity;
    private String authorState;
    private boolean authorLocalNative;
}
