package com.rotacultural.rcservice.entities;

import com.rotacultural.rcservice.entities.enums.Origin;
import com.rotacultural.rcservice.entities.enums.Price;
import com.rotacultural.rcservice.entities.enums.Status;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "places",
        uniqueConstraints = @UniqueConstraint(name = "uk_places_source_external", columnNames = {"source", "external_id"}),
        indexes = {
                @Index(name = "idx_places_wikidata", columnList = "wikidata_id"),
                @Index(name = "idx_places_city_state", columnList = "city, state"),
                @Index(name = "idx_places_status_date_create", columnList = "status, date_create"),
                @Index(name = "idx_places_pending_submitted_at", columnList = "pending_submitted_at")
        })
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
public class Places {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long idLoc;

    @NotBlank
    @Size(max = 150)
    private String name;

    @NotBlank
    @Size(max = 500)
    private String description;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "idCat")
    private Categories category;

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

    @Column(precision = 10, scale = 8)
    private BigDecimal latitude;

    @Column(precision = 11, scale = 8)
    private BigDecimal longitude;

    @NotBlank
    @Size(max = 150)
    private String businessHours;

    @Enumerated(EnumType.STRING)
    private Price price;

    @Column(name = "estimated_cost", precision = 10, scale = 2)
    private BigDecimal estimatedCost;

    @Size(max = 500)
    @Column(name = "cover_image", length = 500)
    private String coverImage;

    @Size(max = 300)
    @Column(name = "official_website", length = 300)
    private String officialWebsite;

    @Size(max = 300)
    @Column(name = "ticket_link", length = 300)
    private String ticketLink;

    @Size(max = 150)
    @Column(name = "contact", length = 150)
    private String contact;

    @ManyToOne(optional = false)
    @JoinColumn(name = "create_by", nullable = false)
    private Users createBy;

    @Enumerated(EnumType.STRING)
    private Status status;

    @Size(max = 500)
    @Column(name = "rejection_reason", length = 500)
    private String rejectionReason;

    @CreationTimestamp
    @Column(name = "date_create", nullable = false, updatable = false)
    private LocalDateTime dateCreate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @ColumnDefault("'MANUAL'")
    private Origin origin = Origin.MANUAL;

    @Column(length = 30)
    private String source;

    @Column(name = "external_id", length = 100)
    private String externalId;

    @Column(name = "wikidata_id", length = 20)
    private String wikidataId;

    @Column(length = 9)
    private String postalCode;

    @Column(length = 300)
    private String sourceUrl;

    @Column(length = 200)
    private String dataLicense;

    @Column(length = 300)
    private String attribution;

    private LocalDateTime lastSyncedAt;

    @Column(nullable = false, columnDefinition = "BIT(1)")
    @ColumnDefault("b'0'")
    private boolean syncLocked;

    // Moderação: proposta do dono para um local APROVADO. A versão pública continua nos campos acima.
    @Column(name = "pending_changes", columnDefinition = "TEXT")
    private String pendingChanges;

    @Column(name = "pending_submitted_at")
    private LocalDateTime pendingSubmittedAt;

    @Size(max = 500)
    @Column(name = "pending_rejection_reason", length = 500)
    private String pendingRejectionReason;

    @OneToMany(mappedBy = "place", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<PlaceImage> images = new ArrayList<>();
}
