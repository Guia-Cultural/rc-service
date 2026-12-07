package com.rotacultural.rcservice.entities;

import com.rotacultural.rcservice.entities.enums.ReportReason;
import com.rotacultural.rcservice.entities.enums.ReportStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;

@Entity
@Table(name = "place_reports")
@Getter
@Setter
public class PlaceReport {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long idReport;

    @ManyToOne(optional = false)
    @JoinColumn(name = "id_loc", nullable = false)
    private Places place;

    @ManyToOne(optional = false)
    @JoinColumn(name = "id_user", nullable = false)
    private Users user;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 40)
    private ReportReason reason;

    @Column(length = 500)
    private String details;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private ReportStatus status = ReportStatus.ABERTA;

    @Column(length = 500)
    private String adminNote;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private LocalDateTime dateCreate;

    private LocalDateTime dateResolved;
}
