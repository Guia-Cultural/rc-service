package com.rotacultural.rcservice.entities;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;

import java.time.LocalDateTime;

@Entity
@Table(name = "catalog_sync_runs")
@Getter
@Setter
@NoArgsConstructor
public class CatalogSyncRun {

    public enum Status { RUNNING, COMPLETED, COMPLETED_WITH_ERRORS, FAILED }
    // SCHEDULE e MANUAL vêm do token do GitHub Actions; ADMIN do painel; CLI do CatalogImportRunner;
    // RECOVERY é a execução direcionada às cidades/fontes pendentes.
    // Execuções antigas podem ter "TOKEN" gravado (a coluna é texto).
    public enum TriggerSource { ADMIN, SCHEDULE, MANUAL, CLI, RECOVERY }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long idRun;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status = Status.RUNNING;

    @Column(nullable = false, columnDefinition = "BIT(1)")
    @ColumnDefault("b'0'")
    private boolean dryRun;

    @Column(nullable = false, length = 20)
    private String triggerSource;

    @Column(nullable = false)
    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;
    private LocalDateTime leaseUntil;

    @Column(nullable = false)
    @ColumnDefault("0")
    private int nextCityIndex;

    @Column(nullable = false)
    private int totalCities;

    @Column(nullable = false)
    @ColumnDefault("0")
    private int createdCount;

    @Column(nullable = false)
    @ColumnDefault("0")
    private int updatedCount;

    @Column(nullable = false)
    @ColumnDefault("0")
    private int unchangedCount;

    @Column(nullable = false)
    @ColumnDefault("0")
    private int lockedCount;

    @Column(nullable = false)
    @ColumnDefault("0")
    private int duplicateCount;

    @Column(nullable = false)
    @ColumnDefault("0")
    private int withoutPhotoCount;

    @Column(nullable = false)
    @ColumnDefault("0")
    private int rejectedCount;

    @Column(nullable = false)
    @ColumnDefault("0")
    private int errorCount;

    @Column(nullable = false)
    @ColumnDefault("0")
    private int apiCalls;

    @Column(length = 500)
    private String lastError;

    @Column(columnDefinition = "TEXT")
    private String report;
}
