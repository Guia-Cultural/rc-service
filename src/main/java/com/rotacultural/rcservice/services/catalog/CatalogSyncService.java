package com.rotacultural.rcservice.services.catalog;

import com.rotacultural.rcservice.config.CatalogProperties;
import com.rotacultural.rcservice.dtos.catalog.CatalogRunResp;
import com.rotacultural.rcservice.dtos.catalog.CatalogStatusResp;
import com.rotacultural.rcservice.entities.CatalogSyncRun;
import com.rotacultural.rcservice.entities.CatalogSyncRun.Status;
import com.rotacultural.rcservice.entities.CatalogSyncRun.TriggerSource;
import com.rotacultural.rcservice.repositories.CatalogSyncRunRepository;
import jakarta.persistence.EntityManager;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

@Service
public class CatalogSyncService {
    private static final String START_LOCK = "CONCAT('rc-catalog:', SHA1(DATABASE()))";
    // O agendamento real fica no GitHub Actions (catalog-sync.yml); catalog.schedule-cron só calcula a próxima data.
    private static final ZoneId SCHEDULE_ZONE = ZoneId.of("America/Sao_Paulo");
    private static final String SCHEDULE_LABEL = "Domingos às 03:00 (horário de Brasília)";
    private static final int START_TIMEOUT_SECONDS = 30;
    private static final int LEASE_MINUTES = 10;
    private static final int RETRY_AFTER_MIN = 5;
    private static final int RETRY_AFTER_MAX = 60;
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
    // start/recovery só criam uma linha: se o banco não responder em 30 s, falha logo em vez de segurar o ingress.
    private final TransactionTemplate startTransaction;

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
        this.startTransaction = new TransactionTemplate(transactionManager);
        this.startTransaction.setTimeout(START_TIMEOUT_SECONDS);
    }

    public StartResult start(boolean dryRun, TriggerSource trigger, String cityFilter) {
        List<CatalogSource.City> selected = cities.select(cityFilter);
        return withStartLock(() -> startTransaction.execute(ignored -> {
            LocalDateTime now = now();
            var running = runs.findFirstByStatusOrderByIdRunDesc(Status.RUNNING);
            if (running.isPresent()) {
                CatalogSyncRun run = running.get();
                rejectIfLeaseActive(run, now);
                if (cityFilter != null && !cityFilter.isBlank() && !selected.equals(cities.forRun(run.getReport()))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "A execução em aberto usa outro filtro de cidades");
                }
                return new StartResult(false, response(run));
            }

            if (!dryRun) {
                writer.ensureSystemUser();
            }
            return new StartResult(true, response(runs.save(newRun(dryRun, trigger, now, selected.size(),
                    cities.plan(selected)))));
        }));
    }

    /**
     * Recuperação direcionada: cria (ou retoma) uma execução só com as cidades e fontes que ficaram pendentes nas
     * execuções recentes. Sem pendências, devolve um resultado sem execução (HTTP 204 no controller).
     */
    public StartResult recover() {
        return withStartLock(() -> startTransaction.execute(ignored -> {
            LocalDateTime now = now();
            var running = runs.findFirstByStatusOrderByIdRunDesc(Status.RUNNING);
            if (running.isPresent()) {
                rejectIfLeaseActive(running.get(), now);
                return new StartResult(false, response(running.get()));
            }
            Map<CatalogSource.City, Set<String>> pending = outstanding();
            if (pending.isEmpty()) {
                return new StartResult(false, null);
            }
            writer.ensureSystemUser();
            return new StartResult(true, response(runs.save(newRun(false, TriggerSource.RECOVERY, now,
                    pending.size(), cities.planRecovery(pending)))));
        }));
    }

    private static CatalogSyncRun newRun(boolean dryRun, TriggerSource trigger, LocalDateTime now, int total,
                                         String plan) {
        CatalogSyncRun run = new CatalogSyncRun();
        run.setDryRun(dryRun);
        run.setTriggerSource(trigger.name());
        run.setStartedAt(now);
        run.setTotalCities(total);
        run.setReport(plan);
        return run;
    }

    private void rejectIfLeaseActive(CatalogSyncRun run, LocalDateTime now) {
        if (run.getLeaseUntil() != null && !run.getLeaseUntil().isBefore(now)) {
            throw busy(run.getLeaseUntil());
        }
    }

    /**
     * Processa uma cidade: pontos turísticos do Wikidata e restaurantes/hospedagens do OpenStreetMap.
     * A falha de uma fonte fica registrada no relatório sem impedir a outra nem o avanço do checkpoint.
     */
    public CatalogRunResp step(long id) {
        Step step = transaction.execute(ignored -> acquire(id));
        Calls calls = new Calls(step, properties.getStepDeadlineSeconds());
        Fetch fetch = new Fetch();
        try {
            if (step.sources().contains(CatalogReport.WIKIDATA)) {
                try {
                    fetch.wikidata = source.fetch(step.city(), calls);
                } catch (BudgetReached | ResponseStatusException ex) {
                    throw ex;
                } catch (RuntimeException ex) {
                    fetch.wikidataError = failureMessage(ex);
                }
            }
            if (properties.isOsmPois() && step.sources().contains(CatalogReport.OSM)) {
                try {
                    fetch.osm = osmPois.fetch(step.city(), calls);
                } catch (BudgetReached | ResponseStatusException ex) {
                    throw ex;
                } catch (RuntimeException ex) {
                    fetch.osmError = failureMessage(ex);
                }
            }
        } catch (BudgetReached ex) {
            return transaction.execute(ignored -> pause(step));
        }
        try {
            return transaction.execute(ignored -> finish(step, fetch, calls.retries));
        } catch (RuntimeException ex) {
            // Falha de banco ou de integridade nunca vira sucesso: o passo é desfeito, o erro sobe (HTTP 5xx)
            // e o lease é devolvido para o próximo passo repetir a cidade sem esperar o lease vencer.
            if (!(ex instanceof ResponseStatusException)) {
                runs.releaseLease(step.id(), step.lease());
            }
            throw ex;
        }
    }

    public CatalogStatusResp status() {
        ZonedDateTime next = CronExpression.parse(properties.getScheduleCron()).next(ZonedDateTime.now(SCHEDULE_ZONE));
        var pending = pendingList(outstandingEntries());
        return new CatalogStatusResp(
                runs.findFirstByOrderByIdRunDesc().map(this::response).orElse(null),
                runs.findFirstByTriggerSourceOrderByIdRunDesc(TriggerSource.SCHEDULE.name())
                        .map(this::response).orElse(null),
                next == null ? null : next.toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                SCHEDULE_LABEL, pending, !pending.isEmpty());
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

    /**
     * Garante uma única criação de execução por vez (GET_LOCK do MySQL). O lock é pedido e devolvido na mesma
     * conexão dedicada, em try/finally: o Hibernate pode trocar a conexão da transação depois do commit, e um
     * RELEASE_LOCK em outra conexão deixaria o lock preso no pool (409 em todos os starts seguintes).
     */
    private <T> T withStartLock(Supplier<T> action) {
        try (Connection connection = jdbc.getDataSource().getConnection()) {
            if (!lockQuery(connection, "SELECT GET_LOCK(" + START_LOCK + ", 0)")) {
                throw busy(null);
            }
            try {
                return action.get();
            } finally {
                releaseStartLock(connection);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Não foi possível obter o lock da sincronização", ex);
        }
    }

    private static void releaseStartLock(Connection connection) {
        boolean released = false;
        try {
            released = lockQuery(connection, "SELECT RELEASE_LOCK(" + START_LOCK + ")");
        } catch (SQLException ex) {
            // A conexão é descartada logo abaixo.
        }
        if (!released) {
            try {
                connection.abort(Runnable::run); // encerra a sessão MySQL e, com ela, o lock
            } catch (SQLException ex) {
                // Sem mais o que fazer: o lock expira com a sessão.
            }
        }
    }

    private static boolean lockQuery(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            return result.next() && result.getInt(1) == 1;
        }
    }

    private Step acquire(long id) {
        LocalDateTime now = now();
        LocalDateTime lease = now.plusMinutes(LEASE_MINUTES);
        int acquired = runs.acquireLease(id, now, lease);
        CatalogSyncRun run = runs.findById(id).orElseThrow(CatalogSyncService::notFound);
        if (run.getStatus() != Status.RUNNING) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sincronização já encerrada");
        }
        if (acquired == 0) {
            throw busy(run.getLeaseUntil());
        }
        List<CatalogSource.City> plan = cities.forRun(run.getReport());
        if (plan.size() != run.getTotalCities()) {
            throw new IllegalStateException("A lista de cidades mudou desde o início da execução");
        }
        CatalogSource.City city = plan.get(run.getNextCityIndex());
        var step = new Step(id, run.getNextCityIndex(), lease, city, cities.sourcesFor(run.getReport(), city));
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

    private CatalogRunResp finish(Step step, Fetch fetch, int retries) {
        CatalogSyncRun run = ownRun(step);
        LocalDateTime now = now();
        if (BUDGET_ERROR.equals(run.getLastError())) {
            run.setLastError(null);
        }
        List<String> parts = new ArrayList<>();
        Set<String> attempted = new LinkedHashSet<>();
        Set<String> pending = new LinkedHashSet<>();
        if (step.sources().contains(CatalogReport.WIKIDATA)) {
            attempted.add(CatalogReport.WIKIDATA);
            if (fetch.wikidataError != null) {
                pending.add(CatalogReport.WIKIDATA);
                run.setErrorCount(run.getErrorCount() + 1);
                run.setLastError(CatalogText.limited(fetch.wikidataError, 500));
                parts.add("erro: " + run.getLastError());
            } else {
                CatalogSource.CityResult result = fetch.wikidata;
                CatalogPlaceWriter.Counts counts = writer.apply(step.city(), result, run.isDryRun(), now);
                counts.addTo(run);
                String part = counts.reportLine(run.isDryRun());
                if (result.warning() != null) {
                    part += " | " + result.warning();
                }
                parts.add(part);
            }
        }
        if (fetch.osm != null) {
            attempted.add(CatalogReport.OSM);
            CatalogPlaceWriter.Counts counts = osmWriter.apply(step.city(), fetch.osm, run.isDryRun(), now);
            counts.addTo(run);
            parts.add(OsmPlaceWriter.reportLine(fetch.osm, counts, run.isDryRun()));
        } else if (fetch.osmError != null) {
            attempted.add(CatalogReport.OSM);
            pending.add(CatalogReport.OSM);
            run.setErrorCount(run.getErrorCount() + 1);
            run.setLastError(CatalogText.limited("OpenStreetMap: " + fetch.osmError, 500));
            parts.add("OSM — erro: " + fetch.osmError);
        }

        String line = step.city().name() + "/" + step.city().state() + " — " + String.join(" | ", parts)
                + CatalogReport.marker(attempted, pending, retries);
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
            throw busy(run.getLeaseUntil());
        }
        return run;
    }

    private CatalogRunResp response(CatalogSyncRun run) {
        LocalDateTime now = now();
        boolean running = run.getStatus() == Status.RUNNING;
        boolean expired = running && run.getLeaseUntil() != null && run.getLeaseUntil().isBefore(now);
        String state = !running ? run.getStatus().name()
                : expired ? "INTERRUPTED"
                : BUDGET_ERROR.equals(run.getLastError()) ? "PAUSED_BUDGET" : "RUNNING";
        List<CatalogReport.Entry> failed = CatalogReport.entries(run.getReport()).stream()
                .filter(entry -> !entry.pending().isEmpty()).toList();
        var summary = new CatalogRunResp.Summary(run.getNextCityIndex(), failed.size(),
                failed.stream().flatMap(entry -> entry.pending().stream()).distinct().sorted().toList(),
                CatalogReport.entries(run.getReport()).stream().mapToInt(CatalogReport.Entry::retries).sum());
        return new CatalogRunResp(run.getIdRun(), run.getStatus(), run.isDryRun(), run.getTriggerSource(),
                run.getStartedAt(), run.getFinishedAt(), run.getLeaseUntil(), run.getNextCityIndex(),
                run.getTotalCities(), !running, run.getCreatedCount(), run.getUpdatedCount(),
                run.getUnchangedCount(), run.getLockedCount(), run.getDuplicateCount(), run.getWithoutPhotoCount(),
                run.getRejectedCount(), run.getErrorCount(), run.getApiCalls(), run.getLastError(),
                CatalogCities.reportLines(run.getReport()), state,
                running && (run.getLeaseUntil() == null || expired), pendingList(failed), summary);
    }

    private static List<CatalogRunResp.Pending> pendingList(List<CatalogReport.Entry> entries) {
        return entries.stream().filter(entry -> !entry.pending().isEmpty())
                .map(entry -> new CatalogRunResp.Pending(entry.city(), entry.state(),
                        entry.pending().stream().sorted().toList(), CatalogText.limited(entry.detail(), 300)))
                .toList();
    }

    /**
     * Pendências acumuladas das execuções recentes (da mais antiga para a mais nova): cada linha de cidade
     * substitui o que se sabia das fontes que ela tentou. Assim uma recuperação bem-sucedida limpa a pendência
     * da execução original sem alterar o histórico.
     */
    private List<CatalogReport.Entry> outstandingEntries() {
        Map<String, CatalogReport.Entry> byCity = new LinkedHashMap<>();
        List<CatalogSyncRun> recent = new ArrayList<>(runs.findTop20ByOrderByIdRunDesc());
        java.util.Collections.reverse(recent);
        for (CatalogSyncRun run : recent) {
            if (run.isDryRun() || run.getStatus() == Status.RUNNING) {
                continue;
            }
            for (CatalogReport.Entry entry : CatalogReport.entries(run.getReport())) {
                String key = entry.city() + "/" + entry.state();
                Set<String> sources = new LinkedHashSet<>();
                if (byCity.containsKey(key)) {
                    sources.addAll(byCity.get(key).pending());
                }
                sources.removeAll(entry.attempted());
                sources.addAll(entry.pending());
                if (sources.isEmpty()) {
                    byCity.remove(key);
                } else {
                    byCity.put(key, new CatalogReport.Entry(entry.city(), entry.state(), entry.attempted(), sources,
                            entry.retries(), entry.detail()));
                }
            }
        }
        return List.copyOf(byCity.values());
    }

    /** Pendências na ordem do CSV, prontas para virar o plano de uma execução de recuperação. */
    private Map<CatalogSource.City, Set<String>> outstanding() {
        Map<CatalogSource.City, Set<String>> pending = new LinkedHashMap<>();
        for (CatalogReport.Entry entry : outstandingEntries()) {
            cities.find(entry.city(), entry.state()).ifPresent(city -> pending.put(city, entry.pending()));
        }
        return pending;
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    /** 409 com Retry-After: segundos até o lease vencer (entre 5 e 60) para o cliente esperar do jeito certo. */
    private static ResponseStatusException busy(LocalDateTime leaseUntil) {
        long seconds = leaseUntil == null ? RETRY_AFTER_MIN : ChronoUnit.SECONDS.between(now(), leaseUntil);
        return new Busy(Math.clamp(seconds, RETRY_AFTER_MIN, RETRY_AFTER_MAX));
    }

    private static class Busy extends ResponseStatusException {
        private final long retryAfterSeconds;

        Busy(long retryAfterSeconds) {
            super(HttpStatus.CONFLICT, "Sincronização em andamento");
            this.retryAfterSeconds = retryAfterSeconds;
        }

        @Override
        public HttpHeaders getHeaders() {
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
            return headers;
        }
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Sincronização não encontrada");
    }

    private record Step(long id, int cityIndex, LocalDateTime lease, CatalogSource.City city, Set<String> sources) {}

    /**
     * Conta cada chamada externa no orçamento da execução e controla o tempo do passo: passado o prazo, novas
     * chamadas falham como "fonte pendente" para a resposta voltar antes do timeout do ingress (240 s).
     */
    private class Calls implements CatalogHttpClient.ApiCallCounter {
        private final Step step;
        private final long deadline;
        int retries;

        Calls(Step step, int deadlineSeconds) {
            this.step = step;
            this.deadline = System.nanoTime() + deadlineSeconds * 1_000_000_000L;
        }

        @Override
        public void run() {
            if (secondsLeft() <= 0) {
                throw new CatalogHttpClient.Failure("Tempo máximo do passo atingido; fonte pendente para recuperação",
                        false, true, -1);
            }
            countCall(step);
        }

        @Override
        public void retried() {
            retries++;
        }

        @Override
        public long secondsLeft() {
            return (deadline - System.nanoTime()) / 1_000_000_000L;
        }
    }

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
