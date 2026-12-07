package com.rotacultural.rcservice.entities;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
public class Trips {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long idTrip;

    @ManyToOne(optional = false)
    @JoinColumn(name = "idUser", nullable = false)
    private Users user;

    @NotBlank
    @Size(max = 150)
    private String destination;

    private LocalDate startDate;

    private LocalDate endDate;

    @Column(precision = 10, scale = 2)
    private BigDecimal budget;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(length = 2)
    private String state;

    @Column(length = 20)
    private String groupType;

    @Column(length = 20)
    private String pace;

    @Column(length = 30)
    private String budgetProfile;

    @Column(length = 20)
    private String stayType;

    @Column(length = 80)
    private String stayOption;

    @Column(length = 120)
    private String meals;

    @Column(length = 300)
    private String foodPreferences;

    @Column(length = 200)
    private String transports;

    @Column(precision = 10, scale = 2)
    private BigDecimal costLodging;

    @Column(precision = 10, scale = 2)
    private BigDecimal costFood;

    @Column(precision = 10, scale = 2)
    private BigDecimal costTickets;

    @Column(precision = 10, scale = 2)
    private BigDecimal costTransport;

    @CreationTimestamp
    @Column(name = "date_create", nullable = false, updatable = false)
    private LocalDateTime dateCreate;

}
