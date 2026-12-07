package com.rotacultural.rcservice.dtos.itineraries;

import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class GenerateItineraryReq {
    @Size(max = 150, message = "Selecione no máximo 150 locais")
    private List<Long> placeIds;
    private Integer maxPerDay;
}
