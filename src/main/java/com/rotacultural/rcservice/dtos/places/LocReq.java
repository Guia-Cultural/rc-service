package com.rotacultural.rcservice.dtos.places;

import com.rotacultural.rcservice.entities.enums.Price;
import com.rotacultural.rcservice.entities.enums.Status;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class LocReq {
    @NotBlank
    @Size(max = 150)
    private String name;

    @NotBlank
    @Size(max = 500)
    private String description;

    @NotNull
    @Positive
    private Long catId;

    @NotBlank
    @Size(max = 150)
    private String address;

    @NotBlank
    @Size(max = 100)
    private String city;

    @NotBlank
    @Size(max = 150)
    private String state;

    @NotBlank
    @Size(max = 100)
    private String country;

    private BigDecimal latitude;

    private BigDecimal longitude;

    @NotBlank
    @Size(max = 150)
    private String businessHours;

    @NotNull
    private Price price;

    @PositiveOrZero(message = "O custo estimado não pode ser negativo")
    @Digits(integer = 8, fraction = 2, message = "O custo deve ter até 8 dígitos inteiros e 2 casas decimais")
    private BigDecimal estimatedCost;

    @Size(max = 500)
    private String coverImage;

    @Size(max = 300)
    @Pattern(regexp = "^$|^https?://[^ ]+$", message = "O site oficial deve começar com http:// ou https://")
    private String officialWebsite;

    @Size(max = 300)
    @Pattern(regexp = "^$|^https?://[^ ]+$", message = "O link de ingressos deve começar com http:// ou https://")
    private String ticketLink;

    @Size(max = 150)
    private String contact;

    // Ignorados na criação/edição comum; mantidos por compatibilidade com clientes legados
    private Long userId;

    private Status status;
}
