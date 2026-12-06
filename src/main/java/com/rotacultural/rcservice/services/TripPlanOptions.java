package com.rotacultural.rcservice.services;

import java.util.Set;

final class TripPlanOptions {
    static final Set<String> STATES = Set.of(
            "AC", "AL", "AP", "AM", "BA", "CE", "DF", "ES", "GO",
            "MA", "MT", "MS", "MG", "PA", "PB", "PR", "PE", "PI",
            "RJ", "RN", "RS", "RO", "RR", "SC", "SP", "SE", "TO"
    );
    static final Set<String> GROUP_TYPES = Set.of("Solo", "Casal", "Amigos", "Família");
    static final Set<String> PACES = Set.of("Tranquilo", "Equilibrado", "Intenso");
    static final Set<String> BUDGET_PROFILES = Set.of("Econômico", "Moderado", "Sem preocupações");
    static final Set<String> STAY_TYPES = Set.of("hotel", "pousada", "casa", "apartamento", "camping");
    static final Set<String> MEALS = Set.of("Café da manhã", "Almoço", "Café da tarde", "Janta");
    static final Set<String> FOOD_PREFERENCES = Set.of(
            "Comida local", "Comida de rua", "Cafeterias", "Lanchonetes", "Bares", "Restaurantes", "Comida típica"
    );
    static final Set<String> TRANSPORTS = Set.of(
            "A pé", "Bicicleta", "Ônibus", "Metrô", "Trem", "Carro próprio", "Aplicativo"
    );

    private TripPlanOptions() {
    }
}
