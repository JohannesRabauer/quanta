package dev.rabauer.quanta.backend.inbox;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

/** The mailbox to import from; import is on as soon as host, user and password are set. */
@ConfigMapping(prefix = "quanta.mail")
public interface MailConfig {

    enum Security {
        /** Encrypted from the start (port 993). */
        TLS,
        /** Starts in the clear and must switch to encryption before the login (port 143). */
        STARTTLS,
        /** No encryption: only for a mail server on the same machine. */
        NONE
    }

    Optional<String> host();

    OptionalInt port();

    Optional<String> user();

    Optional<String> password();

    @WithDefault("TLS")
    Security security();

    /** Folders to read; by default the inbox and the folder with sent mail. */
    Optional<List<String>> folders();

    /** How far the first import goes back. Afterwards everything new is taken. */
    @WithDefault("90")
    int firstDays();

    /** Leaves out mail that carries an unsubscribe header or is marked as bulk. */
    @WithDefault("true")
    boolean skipNewsletters();

    @WithDefault("25")
    int maxSizeMb();
}
