package com.rotacultural.rcservice.dtos.trips;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class TripReq {
    private Long userId;

    @NotBlank(message = "Destino é obrigatório")
    @Size(max = 150)
    private String destination;

    @NotNull(message = "Data inicial é obrigatória")
    private LocalDate startDate;

    @NotNull(message = "Data final é obrigatória")
    private LocalDate endDate;

    @NotNull(message = "Orçamento é obrigatório")
    @PositiveOrZero(message = "Orçamento não pode ser negativo")
    @Digits(integer = 8, fraction = 2, message = "O orçamento deve ter até 8 dígitos inteiros e 2 casas decimais")
    private BigDecimal budget;

    private List<Long> categoryIds;

    private String state;
    private String groupType;
    private String pace;
    private String budgetProfile;
    private String stayType;
    @Size(max = 80, message = "A opção de hospedagem pode ter no máximo 80 caracteres")
    private String stayOption;
    private List<String> meals;
    private List<String> foodPreferences;
    private List<String> transports;

    @PositiveOrZero(message = "O custo de hospedagem não pode ser negativo")
    @Digits(integer = 8, fraction = 2, message = "O custo deve ter até 8 dígitos inteiros e 2 casas decimais")
    private BigDecimal costLodging;

    @PositiveOrZero(message = "O custo de alimentação não pode ser negativo")
    @Digits(integer = 8, fraction = 2, message = "O custo deve ter até 8 dígitos inteiros e 2 casas decimais")
    private BigDecimal costFood;

    @PositiveOrZero(message = "O custo de ingressos não pode ser negativo")
    @Digits(integer = 8, fraction = 2, message = "O custo deve ter até 8 dígitos inteiros e 2 casas decimais")
    private BigDecimal costTickets;

    @PositiveOrZero(message = "O custo de transporte não pode ser negativo")
    @Digits(integer = 8, fraction = 2, message = "O custo deve ter até 8 dígitos inteiros e 2 casas decimais")
    private BigDecimal costTransport;
}
