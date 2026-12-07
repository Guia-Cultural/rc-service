package com.rotacultural.rcservice.services.catalog;

import com.rotacultural.rcservice.config.CatalogProperties;
import com.rotacultural.rcservice.dtos.catalog.CatalogRunResp;
import com.rotacultural.rcservice.dtos.catalog.CatalogStatusResp;
import com.rotacultural.rcservice.entities.CatalogSyncRun;
import com.rotacultural.rcservice.entities.CatalogSyncRun.Status;
import com.rotacultural.rcservice.entities.CatalogSyncRun.TriggerSource;
import com.rotacultural.rcservice.repositories.CatalogSyncRunRepository;
import jakarta.persistence.EntityManager;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Service
public class CatalogSyncService {
    private static final String START_LOCK = "CONCAT('rc-catalog:', SHA1(DATABASE()))";
    // O agendamento real fica no GitHub Actions (catalog-sync.yml); catalog.schedule-cron só calcula a próxima data.
    private static final ZoneId SCHEDULE_ZONE = ZoneId.of("America/Sao_Paulo");
    private static final String SCHEDULE_LABEL = "Domingos às 03:00 (horário de Brasília)";
    static final String BUDGET_ERROR =
            "Limite de chamadas externas atingido. Aumente catalog.max-api-calls-per-run para retomar.";

    private final CatalogSyncRunRepository runs;
    private final CatalogPlaceWriter writer;
    private final CatalogSource source;
    private final OsmPoiClient osmPois;
    private final OsmPlaceWriter osmWriter;
    private final CatalogCities cities;
    private final CatalogProperties properties;
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;
    private final TransactionTemplate transaction;

    public CatalogSyncService(CatalogSyncRunRepository runs, CatalogPlaceWriter writer, CatalogSource source,
                              OsmPoiClient osmPois, OsmPlaceWriter osmWriter, CatalogCities cities,
                              CatalogProperties properties, JdbcTemplate jdbc,
                              EntityManager entityManager, PlatformTransactionManager transactionManager) {
        this.runs = runs;
        this.writer = writer;
        this.source = source;
        this.osmPois = osmPois;
        this.osmWriter = osmWriter;
        this.cities = cities;
        this.properties = properties;
        this.jdbc = jdbc;
        this.entityManager = entityManager;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public StartResult start(boolean dryRun, TriggerSource trigger, String cityFilter) {
        List<CatalogSource.City> selected = cities.select(cityFilter);
        return transaction.execute(ignored -> {
            lockStart();
            LocalDateTime now = now();
            var running = runs.findFirstByStatusOrderByIdRunDesc(Status.RUNNING);
            if (running.isPresent()) {
                CatalogSyncRun run = running.get();
                if (run.getLeaseUntil() != null && !run.getLeaseUntil().isBefore(now)) {
                    throw busy();
                }
                if (cityFilter != null && !cityFilter.isBlank() && !selected.equals(cities.forRun(run.getReport()))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "A execução em aberto usa outro filtro de cidades");
                }
                return new StartResult(false, response(run));
            }

            if (!dryRun) {
                writer.ensureSystemUser();
            }
            CatalogSyncRun run = new CatalogSyncRun();
            run.setDryRun(dryRun);
            run.setTriggerSource(trigger.name());
            run.setStartedAt(now);
            run.setTotalCities(selected.size());
            run.setReport(cities.plan(selected));
            return new StartResult(true, response(runs.save(run)));
        });
    }

    /**
     * Processa uma cidade: pontos turísticos do Wikidata e restaurantes/hospedagens do OpenStreetMap.
     * A falha de uma fonte fica registrada no relatório sem impedir a outra nem o avanço do checkpoint.
     */
    public CatalogRunResp step(long id) {
        Step step = transaction.execute(ignored -> acquire(id));
        Fetch fetch = new Fetch();
        try {
            try {
                fetch.wikidata = source.fetch(step.city(), () -> countCall(step));
            } catch (BudgetReached | ResponseStatusException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                fetch.wikidataError = failureMessage(ex);
            }
            if (properties.isOsmPois()) {
                try {
                    fetch.osm = osmPois.fetch(step.city(), () -> countCall(step));
                } catch (BudgetReached | ResponseStatusException ex) {
                    throw ex;
                } catch (RuntimeException ex) {
                    fetch.osmError = failureMessage(ex);
                }
            }
        } catch (BudgetReached ex) {
            return transaction.execute(ignored -> pause(step));
        }
        return transaction.execute(ignored -> finish(step, fetch));
    }

    public CatalogStatusResp status() {
        ZonedDateTime next = CronExpression.parse(properties.getScheduleCron()).next(ZonedDateTime.now(SCHEDULE_ZONE));
        return new CatalogStatusResp(
                runs.findFirstByOrderByIdRunDesc().map(this::response).orElse(null),
                runs.findFirstByTriggerSourceOrderByIdRunDesc(TriggerSource.SCHEDULE.name())
                        .map(this::response).orElse(null),
                next == null ? null : next.toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                SCHEDULE_LABEL);
    }

    private static String failureMessage(RuntimeException ex) {
        if (Thread.currentThread().isInterrupted()) {
            throw ex;
        }
        return ex instanceof CatalogHttpClient.Failure ? ex.getMessage()
                : "Falha ao processar a cidade (" + ex.getClass().getSimpleName() + ")";
    }

    public List<CatalogRunResp> list() {
        return runs.findTop20ByOrderByIdRunDesc().stream().map(this::response).toList();
    }

    public CatalogRunResp get(long id) {
        return response(runs.findById(id).orElseThrow(CatalogSyncService::notFound));
    }

    private void lockStart() {
        Integer locked = jdbc.queryForObject("SELECT GET_LOCK(" + START_LOCK + ", 0)", Integer.class);
        if (!Integer.valueOf(1).equals(locked)) {
            throw busy();
        }
        // O lock de sessão cobre inclusive o commit do INSERT, quando a tabela está vazia.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                jdbc.queryForObject("SELECT RELEASE_LOCK(" + START_LOCK + ")", Integer.class);
            }
        });
    }

    private Step acquire(long id) {
        LocalDateTime now = now();
        LocalDateTime lease = now.plusMinutes(10);
        int acquired = runs.acquireLease(id, now, lease);
        CatalogSyncRun run = runs.findById(id).orElseThrow(CatalogSyncService::notFound);
        if (run.getStatus() != Status.RUNNING) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sincronização já encerrada");
        }
        if (acquired == 0) {
            throw busy();
        }
        List<CatalogSource.City> plan = cities.forRun(run.getReport());
        if (plan.size() != run.getTotalCities()) {
            throw new IllegalStateException("A lista de cidades mudou desde o início da execução");
        }
        var step = new Step(id, run.getNextCityIndex(), lease, plan.get(run.getNextCityIndex()));
        entityManager.detach(run);
        return step;
    }

    private void countCall(Step step) {
        if (runs.countApiCall(step.id(), step.lease(), properties.getMaxApiCallsPerRun()) == 0) {
            throw new BudgetReached();
        }
    }

    private CatalogRunResp pause(Step step) {
        CatalogSyncRun run = ownRun(step);
        run.setLastError(BUDGET_ERROR);
        run.setLeaseUntil(null);
        return response(run);
    }

    private CatalogRunResp finish(Step step, Fetch fetch) {
        CatalogSyncRun run = ownRun(step);
        LocalDateTime now = now();
        if (BUDGET_ERROR.equals(run.getLastError())) {
            run.setLastError(null);
        }
        String line = step.city().name() + "/" + step.city().state() + " — ";
        if (fetch.wikidataError != null) {
            run.setErrorCount(run.getErrorCount() + 1);
            run.setLastError(CatalogText.limited(fetch.wikidataError, 500));
            line += "erro: " + run.getLastError();
        } else {
            CatalogSource.CityResult result = fetch.wikidata;
            CatalogPlaceWriter.Counts counts = writer.apply(step.city(), result, run.isDryRun(), now);
            counts.addTo(run);
            line += counts.reportLine(run.isDryRun());
            if (result.warning() != null) {
                line += " | " + result.warning();
            }
        }
        if (fetch.osm != null) {
            CatalogPlaceWriter.Counts counts = osmWriter.apply(step.city(), fetch.osm, run.isDryRun(), now);
            counts.addTo(run);
            line += " | " + OsmPlaceWriter.reportLine(fetch.osm, counts, run.isDryRun());
        } else if (fetch.osmError != null) {
            run.setErrorCount(run.getErrorCount() + 1);
            run.setLastError(CatalogText.limited("OpenStreetMap: " + fetch.osmError, 500));
            line += " | OSM — erro: " + fetch.osmError;
        }

        run.setReport(run.getReport() == null ? line : run.getReport() + "\n" + line);
        run.setNextCityIndex(step.cityIndex() + 1);
        run.setLeaseUntil(null);
        if (run.getNextCityIndex() == run.getTotalCities()) {
            run.setStatus(run.getErrorCount() == 0 ? Status.COMPLETED : Status.COMPLETED_WITH_ERRORS);
            run.setFinishedAt(now);
        }
        return response(run);
    }

    private CatalogSyncRun ownRun(Step step) {
        CatalogSyncRun run = runs.findForUpdateByIdRun(step.id()).orElseThrow(CatalogSyncService::notFound);
        if (run.getStatus() != Status.RUNNING || run.getNextCityIndex() != step.cityIndex()
                || !step.lease().equals(run.getLeaseUntil())) {
            throw busy();
        }
        return run;
    }

    private CatalogRunResp response(CatalogSyncRun run) {
        return new CatalogRunResp(run.getIdRun(), run.getStatus(), run.isDryRun(), run.getTriggerSource(),
                run.getStartedAt(), run.getFinishedAt(), run.getLeaseUntil(), run.getNextCityIndex(),
                run.getTotalCities(), run.getStatus() != Status.RUNNING, run.getCreatedCount(), run.getUpdatedCount(),
                run.getUnchangedCount(), run.getLockedCount(), run.getDuplicateCount(), run.getWithoutPhotoCount(),
                run.getRejectedCount(), run.getErrorCount(), run.getApiCalls(), run.getLastError(),
                CatalogCities.reportLines(run.getReport()));
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    private static ResponseStatusException busy() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Sincronização em andamento");
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Sincronização não encontrada");
    }

    private record Step(long id, int cityIndex, LocalDateTime lease, CatalogSource.City city) {}

    /** Resultado (ou mensagem de erro) de cada fonte para a cidade do passo. */
    private static class Fetch {
        CatalogSource.CityResult wikidata;
        String wikidataError;
        OsmPoiClient.Result osm;
        String osmError;
    }
    private static class BudgetReached extends RuntimeException {}

    public record StartResult(boolean created, CatalogRunResp run) {}
}
