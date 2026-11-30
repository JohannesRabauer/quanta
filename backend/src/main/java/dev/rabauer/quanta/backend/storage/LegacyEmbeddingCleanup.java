package dev.rabauer.quanta.backend.storage;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;
import org.jooq.DSLContext;

/**
 * Drops the table of the former one-vector-per-file index ({@code embeddings}); the chunk index lives in
 * {@code embedding_chunks}. Files indexed before are re-indexed because their index version is outdated.
 */
@ApplicationScoped
public class LegacyEmbeddingCleanup {

    private static final Logger LOG = Logger.getLogger(LegacyEmbeddingCleanup.class);

    @Inject
    DSLContext dsl;

    void onStart(@Observes StartupEvent event) {
        try {
            QuarkusTransaction.requiringNew().run(() -> dsl.execute("DROP TABLE IF EXISTS embeddings"));
        } catch (RuntimeException e) {
            LOG.warn("Could not drop the legacy embeddings table", e);
        }
    }
}
