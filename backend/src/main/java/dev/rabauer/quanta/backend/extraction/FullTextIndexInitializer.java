package dev.rabauer.quanta.backend.extraction;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.jboss.logging.Logger;

/** Creates the full-text GIN index on extraction.text once Hibernate has created the table. */
@ApplicationScoped
public class FullTextIndexInitializer {

    private static final Logger LOG = Logger.getLogger(FullTextIndexInitializer.class);

    static final String CREATE_INDEX = "CREATE INDEX IF NOT EXISTS extraction_text_fts ON extraction USING gin "
            + "((to_tsvector('german', coalesce(text,'')) || to_tsvector('english', coalesce(text,''))))";

    @Inject
    EntityManager entityManager;

    void onStart(@Observes StartupEvent event) {
        try {
            QuarkusTransaction.requiringNew().run(() -> entityManager.createNativeQuery(CREATE_INDEX).executeUpdate());
            LOG.info("Full-text index extraction_text_fts is in place");
        } catch (RuntimeException e) {
            LOG.error("Could not create full-text index extraction_text_fts", e);
        }
    }
}
