package dev.rabauer.quanta.backend.services;

import dev.rabauer.quanta.backend.extraction.ExtractionRunFinished;
import dev.rabauer.quanta.backend.extraction.ExtractionService;
import dev.rabauer.quanta.backend.inbox.MailImportService;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * Pipeline scheduler: fetch mail, extract, then index. Every tick runs the extraction stage (if enabled); indexing
 * is triggered by the {@link ExtractionRunFinished} event that every completed extraction run fires, so
 * it also follows a manual {@code POST /extraction/run} and never runs twice for one extraction run.
 * Only if extraction is disabled does the tick run indexing directly.
 */
@ApplicationScoped
public class FileWatcherService {

    private static final Logger LOG = Logger.getLogger(FileWatcherService.class);

    @Inject
    ExtractionService extractionService;

    @Inject
    IndexingService indexingService;

    @Inject
    MailImportService mailImport;

    @ConfigProperty(name = "quanta.indexing.enabled", defaultValue = "true")
    boolean indexingEnabled;

    void onStart(@Observes StartupEvent event) {
        if (indexingEnabled && !extractionService.isEnabled()) {
            LOG.warn("quanta.indexing.enabled=true but quanta.extraction.enabled=false: indexing only works on "
                    + "already extracted text (extraction table); new files are not picked up");
        }
    }

    @Scheduled(every = "${quanta.scan.every:600s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void tick() {
        mailImport.run();
        if (extractionService.isEnabled()) {
            // Fires ExtractionRunFinished synchronously, whose observer runs the indexing stage.
            extractionService.run();
        } else if (indexingEnabled) {
            runIndexing();
        }
    }

    void onExtractionFinished(@Observes ExtractionRunFinished event) {
        if (indexingEnabled) {
            runIndexing();
        }
    }

    private void runIndexing() {
        try {
            indexingService.run();
        } catch (Exception e) {
            LOG.error("Indexing run failed", e);
        }
    }
}
