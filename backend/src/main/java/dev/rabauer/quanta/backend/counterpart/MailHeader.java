package dev.rabauer.quanta.backend.counterpart;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.Locale;
import java.util.Optional;

/** The header lines {@code TextExtractorService} writes in front of an e-mail's text. */
public record MailHeader(String from, LocalDate date) {

    public static Optional<MailHeader> parse(String text) {
        if (text == null || !text.startsWith("From: ")) {
            return Optional.empty();
        }
        String from = null;
        LocalDate date = null;
        for (String line : text.split("\\R", 12)) {
            if (line.isBlank()) {
                break;
            }
            if (line.startsWith("From: ")) {
                from = line.substring(6).strip();
            } else if (line.startsWith("Date: ")) {
                try {
                    date = LocalDate.ofInstant(Instant.parse(line.substring(6).strip()), ZoneId.systemDefault());
                } catch (DateTimeParseException e) {
                    // a mail without a usable date
                }
            }
        }
        return Optional.of(new MailHeader(from, date));
    }

    /** Whether the sender is one of the user's own names or addresses. */
    public boolean isFromAny(Collection<String> names) {
        String sender = from.toLowerCase(Locale.ROOT);
        return names.stream().map(n -> n.strip().toLowerCase(Locale.ROOT)).anyMatch(n -> !n.isEmpty() && sender.contains(n));
    }
}
