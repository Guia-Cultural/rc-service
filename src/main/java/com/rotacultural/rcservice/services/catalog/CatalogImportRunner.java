package com.rotacultural.rcservice.services.catalog;

import com.rotacultural.rcservice.entities.CatalogSyncRun.Status;
import com.rotacultural.rcservice.entities.CatalogSyncRun.TriggerSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnProperty(name = "catalog.import.run", havingValue = "true")
public class CatalogImportRunner implements CommandLineRunner {
    private static final Logger log = LoggerFactory.getLogger(CatalogImportRunner.class);

    private final CatalogSyncService catalog;
    private final ConfigurableApplicationContext context;
    private final boolean dryRun;
    private final String cities;

    public CatalogImportRunner(CatalogSyncService catalog, ConfigurableApplicationContext context,
                               @Value("${catalog.import.dry-run:false}") boolean dryRun,
                               @Value("${catalog.import.cities:}") String cities) {
        this.catalog = catalog;
        this.context = context;
        this.dryRun = dryRun;
        this.cities = cities;
    }

    @Override
    public void run(String... args) {
        var run = catalog.start(dryRun, TriggerSource.CLI, cities).run();
        if (run.dryRun() != dryRun) {
            throw new IllegalStateException("A execução em aberto usa outro valor para dry-run");
        }
        while (!run.done()) {
            int checkpoint = run.nextCityIndex();
            run = catalog.step(run.id());
            if (run.nextCityIndex() == checkpoint) {
                break;
            }
        }
        run.report().forEach(line -> log.info("{}", line));
        if (run.lastError() != null) {
            log.warn("{}", run.lastError());
        }
        int exitCode = run.status() == Status.COMPLETED ? 0 : 1;
        System.exit(SpringApplication.exit(context, () -> exitCode));
    }
}
