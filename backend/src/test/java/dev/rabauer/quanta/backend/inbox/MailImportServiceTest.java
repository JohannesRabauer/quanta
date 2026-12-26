package dev.rabauer.quanta.backend.inbox;

import com.icegreen.greenmail.store.MailFolder;
import com.icegreen.greenmail.user.GreenMailUser;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import dev.rabauer.quanta.backend.services.TextExtractorService;
import jakarta.mail.Flags;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Properties;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Against a real IMAP server in this process. */
class MailImportServiceTest {

    private static final String USER = "anna@example.test";
    private static final String TEST_PASSWORD = "test-only";

    @TempDir
    Path dir;

    private GreenMail server;
    private GreenMailUser user;
    private MailConfig config;

    @BeforeEach
    void start() {
        server = new GreenMail(new ServerSetup[]{
                new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_IMAP), new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_IMAPS)});
        server.start();
        user = server.setUser(USER, USER, TEST_PASSWORD);
        config = mock(MailConfig.class);
        when(config.host()).thenReturn(Optional.of("127.0.0.1"));
        when(config.port()).thenReturn(OptionalInt.of(server.getImap().getPort()));
        when(config.user()).thenReturn(Optional.of(USER));
        when(config.password()).thenReturn(Optional.of(TEST_PASSWORD));
        when(config.security()).thenReturn(MailConfig.Security.NONE);
        when(config.folders()).thenReturn(Optional.empty());
        when(config.firstDays()).thenReturn(90);
        when(config.skipNewsletters()).thenReturn(true);
        when(config.maxSizeMb()).thenReturn(25);
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private MailImportService service() {
        MailImportService service = new MailImportService();
        service.config = config;
        service.inbox = new Inbox();
        service.inbox.path = Optional.of(dir.toString());
        return service;
    }

    private MailImportService.Result run() {
        return service().run().orElseThrow();
    }

    private MailFolder folder(String name) throws Exception {
        var store = server.getManagers().getImapHostManager();
        return name.equals("INBOX") ? store.getInbox(user) : store.getFolder(user, name) != null
                ? store.getFolder(user, name) : store.createMailbox(user, name);
    }

    private void deliver(String folder, String subject, int daysAgo, String extraHeader) throws Exception {
        Instant when = Instant.now().minus(daysAgo, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        String mail = "From: Service <service@lindner.example>\r\nTo: " + USER + "\r\nSubject: " + subject
                + "\r\nDate: " + DateTimeFormatter.RFC_1123_DATE_TIME.format(when.atOffset(ZoneOffset.UTC))
                + "\r\nMessage-ID: <" + Math.abs(subject.hashCode()) + "@lindner.example>\r\n" + extraHeader
                + "Content-Type: text/plain; charset=UTF-8\r\n\r\nBitte zahlen Sie bis zum 31.07.2026.\r\n";
        folder(folder).appendMessage(new MimeMessage(Session.getInstance(new Properties()),
                new ByteArrayInputStream(mail.getBytes(StandardCharsets.UTF_8))), new Flags(), Date.from(when));
    }

    private List<Path> files() throws Exception {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile).filter(f -> f.toString().endsWith(".eml")).sorted().toList();
        }
    }

    @Test
    void importsInboxAndSentMailOnceAndLeavesTheMailboxAsItWas() throws Exception {
        deliver("INBOX", "Kaution: Abrechnung 1/2", 3, "");
        deliver("INBOX", "Sommerangebot", 2, "List-Unsubscribe: <https://shop.example/x>\r\n");
        deliver("INBOX", "Uralt", 200, "");
        deliver("Sent", "Meine Frage", 1, "");

        MailImportService.Result first = run();
        assertNull(first.error());
        assertEquals(2, first.saved());
        assertEquals(1, first.newsletters());
        assertEquals(2, files().size());

        Path letter = files().stream().filter(f -> f.toString().contains("Kaution")).findFirst().orElseThrow();
        assertTrue(letter.getFileName().toString().matches("\\d{4}-\\d\\d-\\d\\d Kaution Abrechnung 1 2 \\[[0-9a-f]{8}]\\.eml"),
                letter.getFileName().toString());
        assertEquals(3, ChronoUnit.DAYS.between(Files.getLastModifiedTime(letter).toInstant(), Instant.now()));
        String text = new TextExtractorService().extractFromFile(letter);
        assertTrue(text.contains("service@lindner.example") && text.contains("31.07.2026"), text);

        assertEquals(3, folder("INBOX").getMessageCount());
        assertEquals(3, folder("INBOX").getUnseenCount(), "importing must not mark mail as read");

        assertEquals(0, run().saved(), "a new process goes on where the last one stopped");
        deliver("INBOX", "Mahnung", 0, "");
        assertEquals(1, run().saved());
        assertEquals(3, files().size());
    }

    @Test
    void aDeletedFileStaysDeleted() throws Exception {
        deliver("INBOX", "Kaution", 3, "");
        run();
        Files.delete(files().getFirst());
        assertEquals(0, run().saved());
        assertTrue(files().isEmpty());
    }

    @Test
    void saysWhatIsWrongWithoutThePassword() {
        when(config.password()).thenReturn(Optional.of("wrong-secret"));
        MailImportService.Result refused = run();
        assertTrue(refused.error().contains("refused the login"), refused.error());
        assertFalse(refused.error().contains("wrong-secret"));

        when(config.password()).thenReturn(Optional.of(TEST_PASSWORD));
        when(config.folders()).thenReturn(Optional.of(List.of("Verträge")));
        assertTrue(run().error().contains("Verträge"));
    }

    @Test
    void refusesAServerWhoseCertificateCannotBeChecked() throws Exception {
        deliver("INBOX", "Kaution", 3, "");
        when(config.security()).thenReturn(MailConfig.Security.TLS);
        when(config.port()).thenReturn(OptionalInt.of(server.getImaps().getPort()));
        assertNotNull(run().error());
        when(config.security()).thenReturn(MailConfig.Security.STARTTLS); // GreenMail does not offer it
        when(config.port()).thenReturn(OptionalInt.of(server.getImap().getPort()));
        assertNotNull(run().error());
        assertTrue(files().isEmpty());
    }

    @Test
    void doesNothingUntilItIsSetUp() {
        when(config.password()).thenReturn(Optional.empty());
        assertTrue(service().run().isEmpty());
    }
}
