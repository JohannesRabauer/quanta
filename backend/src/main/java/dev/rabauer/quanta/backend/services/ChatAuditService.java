package dev.rabauer.quanta.backend.services;

import dev.rabauer.quanta.backend.resources.SourceDto;
import jakarta.enterprise.context.ApplicationScoped;
import org.jboss.logging.Logger;

import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/**
 * Writes a lightweight, append-only audit trail of chat interactions (question, answer and the
 * sources that grounded it) so users can later inspect what the assistant based its answers on.
 */
@ApplicationScoped
public class ChatAuditService {

    private static final Logger LOG = Logger.getLogger(ChatAuditService.class);
    private static final Path LOG_FILE = Path.of("chat-audit.log");

    public void logInteraction(String question, String answer, List<SourceDto> sources) {
        try {
            FileWriter writer = new FileWriter(LOG_FILE.toFile(), true);
            writer.write(Instant.now() + " | Q: " + question
                    + " | A: " + answer
                    + " | sources: " + sources.size()
                    + System.lineSeparator());
        } catch (IOException e) {
            LOG.warn("Could not write chat audit log entry", e);
        }
    }
}
