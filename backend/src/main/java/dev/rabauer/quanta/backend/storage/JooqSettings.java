package dev.rabauer.quanta.backend.storage;

import io.quarkiverse.jooq.runtime.JooqCustomContext;
import org.jooq.Configuration;
import org.jooq.conf.RenderNameCase;
import org.jooq.conf.RenderQuotedNames;

/**
 * jOOQ settings of the application's {@code DSLContext} (wired via {@code quarkus.jooq.configuration}; the
 * Quarkiverse extension instantiates it reflectively, so it needs a public no-arg constructor).
 */
public class JooqSettings implements JooqCustomContext {

    @Override
    public void apply(Configuration configuration) {
        configuration.settings()
                // single schema (public): render "extraction" instead of "public"."extraction"
                .withRenderSchema(false)
                // quote only where needed; every generated name is lower case, as in the Flyway scripts
                .withRenderQuotedNames(RenderQuotedNames.EXPLICIT_DEFAULT_UNQUOTED)
                .withRenderNameCase(RenderNameCase.LOWER)
                // SQL goes to the org.jooq.tools.LoggerListener, i.e. it only shows with DEBUG on that logger
                .withExecuteLogging(true);
    }
}
