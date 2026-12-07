package com.rotacultural.rcservice.dtos.trips;

import com.rotacultural.rcservice.dtos.preferences.PrefResp;
import com.rotacultural.rcservice.entities.Trips;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class TripResp {
    private Long id;
    private Long userId;
    private String destination;
    private LocalDate startDate;
    private LocalDate endDate;
    private BigDecimal budget;
    private LocalDateTime dateCreate;
    private List<PrefResp> preferences;
    private Integer itineraryCount;

    private String state;
    private String groupType;
    private String pace;
    private String budgetProfile;
    private String stayType;
    private String stayOption;
    private List<String> meals;
    private List<String> foodPreferences;
    private List<String> transports;
    private BigDecimal costLodging;
    private BigDecimal costFood;
    private BigDecimal costTickets;
    private BigDecimal costTransport;

    public TripResp(Trips trip) {
        this.id = trip.getIdTrip();
        this.userId = trip.getUser().getIdUser();
        this.destination = trip.getDestination();
        this.startDate = trip.getStartDate();
        this.endDate = trip.getEndDate();
        this.budget = trip.getBudget();
        this.dateCreate = trip.getDateCreate();
        this.state = trip.getState();
        this.groupType = trip.getGroupType();
        this.pace = trip.getPace();
        this.budgetProfile = trip.getBudgetProfile();
        this.stayType = trip.getStayType();
        this.stayOption = trip.getStayOption();
        this.meals = parseOptions(trip.getMeals());
        this.foodPreferences = parseOptions(trip.getFoodPreferences());
        this.transports = parseOptions(trip.getTransports());
        this.costLodging = trip.getCostLodging();
        this.costFood = trip.getCostFood();
        this.costTickets = trip.getCostTickets();
        this.costTransport = trip.getCostTransport();
    }

    private static List<String> parseOptions(String options) {
        if (options == null) {
            return null;
        }
        return options.isEmpty() ? List.of() : List.of(options.split(";"));
    }
}
