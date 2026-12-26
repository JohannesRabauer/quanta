package dev.rabauer.quanta.backend.inbox;

import dev.rabauer.quanta.backend.extraction.Hashing;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.FetchProfile;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessageRemovedException;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.ReceivedDateTerm;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Copies new mail from an IMAP mailbox into the inbox folder as .eml files. The mailbox is only read: folders are opened
 * read-only and messages are fetched without marking them as seen.
 */
@ApplicationScoped
public class MailImportService {

    private static final Logger LOG = Logger.getLogger(MailImportService.class);
    private static final String FOLDER = "mail";
    /** Next to the files it describes; hidden, so scans ignore it. */
    private static final String STATE_FILE = ".state.properties";
    /** Used if the server does not say which folder holds sent mail. */
    private static final Set<String> SENT_NAMES = Set.of("sent", "sent items", "sent messages", "sent mail", "gesendet",
            "gesendete objekte", "gesendete elemente");

    @Inject
    MailConfig config;

    @Inject
    Inbox inbox;

    private final AtomicBoolean running = new AtomicBoolean();
    private volatile Result lastResult;

    /** @param error what went wrong, in words for the user; null if the import succeeded */
    public record Result(Instant finishedAt, int saved, int newsletters, int tooLarge, String error) {
    }

    public record Status(boolean configured, String user, boolean running, Result lastResult) {
    }

    private static final class Counter {
        int saved, newsletters, tooLarge;
    }

    /** How far a folder has been read. Message numbers (UIDs) are only valid together with {@code validity}. */
    private record Position(long validity, long lastUid, boolean firstImportDone) {
    }

    public boolean isConfigured() {
        return inbox.root().isPresent() && config.host().isPresent() && config.user().isPresent() && config.password().isPresent();
    }

    public Status status() {
        return new Status(isConfigured(), config.user().orElse(null), running.get(), lastResult);
    }

    /** Fetches what is new. Never throws: the result says what went wrong. Empty if not set up or already running. */
    public Optional<Result> run() {
        if (!isConfigured() || !running.compareAndSet(false, true)) {
            return Optional.empty();
        }
        Counter counter = new Counter();
        String error = null;
        try {
            fetch(counter);
        } catch (AuthenticationFailedException e) {
            error = "The mail server refused the login. Many providers need an app password instead of the normal one.";
            LOG.warnf("Mail import: login refused by %s: %s", config.host().get(), e.getMessage());
        } catch (MessagingException e) {
            error = "The mail server cannot be reached: " + rootMessage(e);
            LOG.warnf("Mail import from %s failed: %s", config.host().get(), rootMessage(e));
        } catch (IOException | RuntimeException e) {
            error = "Mail could not be saved: " + rootMessage(e);
            LOG.error("Mail import failed", e);
        } finally {
            lastResult = new Result(Instant.now(), counter.saved, counter.newsletters, counter.tooLarge, error);
            running.set(false);
        }
        LOG.infof("Mail import finished: %d saved, %d newsletters and %d large mails left out", counter.saved,
                counter.newsletters, counter.tooLarge);
        return Optional.of(lastResult);
    }

    private void fetch(Counter counter) throws MessagingException, IOException {
        boolean tls = config.security() == MailConfig.Security.TLS;
        String protocol = tls ? "imaps" : "imap";
        if (config.security() == MailConfig.Security.NONE) {
            LOG.warn("quanta.mail.security=NONE: the mail password is sent unencrypted");
        }
        try (Store store = Session.getInstance(sessionProperties(protocol)).getStore(protocol)) {
            store.connect(config.host().orElseThrow(), config.port().orElse(tls ? 993 : 143), config.user().orElseThrow(),
                    config.password().orElseThrow());
            for (Folder folder : folders(store)) {
                try (folder) {
                    folder.open(Folder.READ_ONLY);
                    fetch(folder, counter);
                }
            }
        }
    }

    private Properties sessionProperties(String protocol) {
        Properties p = new Properties();
        String prefix = "mail." + protocol + ".";
        p.setProperty(prefix + "peek", "true"); // do not mark messages as seen
        p.setProperty(prefix + "connectiontimeout", "15000");
        p.setProperty(prefix + "timeout", "60000");
        p.setProperty(prefix + "writetimeout", "60000");
        p.setProperty(prefix + "ssl.checkserveridentity", "true");
        if (config.security() == MailConfig.Security.STARTTLS) {
            p.setProperty(prefix + "starttls.enable", "true");
            p.setProperty(prefix + "starttls.required", "true");
        }
        return p;
    }

    private List<Folder> folders(Store store) throws MessagingException {
        List<String> names = config.folders().orElse(List.of()).stream().map(String::strip).filter(n -> !n.isEmpty()).toList();
        List<Folder> result = new ArrayList<>();
        if (names.isEmpty()) {
            result.add(store.getFolder("INBOX"));
            sentFolder(store).ifPresent(result::add);
            return result;
        }
        for (String name : names) {
            Folder folder = store.getFolder(name);
            if (!folder.exists()) {
                throw new MessagingException("there is no mail folder \"" + name + "\"");
            }
            result.add(folder);
        }
        return result;
    }

    private static Optional<Folder> sentFolder(Store store) throws MessagingException {
        Folder[] all = store.getDefaultFolder().list("*");
        for (Folder folder : all) {
            if (isSent(folder)) {
                return Optional.of(folder);
            }
        }
        return Arrays.stream(all).filter(f -> SENT_NAMES.contains(f.getName().toLowerCase(Locale.ROOT))).findFirst();
    }

    private static boolean isSent(Folder folder) throws MessagingException {
        return folder instanceof IMAPFolder imap && Arrays.stream(imap.getAttributes()).anyMatch("\\Sent"::equalsIgnoreCase);
    }

    private void fetch(Folder folder, Counter counter) throws MessagingException, IOException {
        UIDFolder uids = (UIDFolder) folder;
        Position position = position(folder.getFullName());
        if (position.validity() != uids.getUIDValidity()) {
            position = new Position(uids.getUIDValidity(), 0, false);
        }
        long newestUid = uids.getUIDNext() - 1;
        Message[] found = position.firstImportDone()
                ? uids.getMessagesByUID(position.lastUid() + 1, UIDFolder.LASTUID)
                : folder.search(new ReceivedDateTerm(ComparisonTerm.GE, Date.from(Instant.now().minus(config.firstDays(), ChronoUnit.DAYS))));

        FetchProfile profile = new FetchProfile();
        profile.add(UIDFolder.FetchProfileItem.UID);
        profile.add(FetchProfile.Item.ENVELOPE);
        profile.add(FetchProfile.Item.SIZE);
        profile.add("List-Unsubscribe");
        profile.add("Precedence");
        folder.fetch(found, profile);

        record Numbered(long uid, Message message) {
        }
        List<Numbered> messages = new ArrayList<>();
        for (Message m : found) {
            long uid = uids.getUID(m);
            if (uid > position.lastUid()) { // a server answers "from 8 on" with message 7 if there is no 8
                messages.add(new Numbered(uid, m));
            }
        }
        messages.sort(Comparator.comparingLong(Numbered::uid));
        boolean sent = isSent(folder) || SENT_NAMES.contains(folder.getName().toLowerCase(Locale.ROOT));
        for (Numbered n : messages) {
            try {
                save((MimeMessage) n.message(), sent, counter);
            } catch (MessagingException | IOException e) {
                if (!(e instanceof MessageRemovedException) && !(e.getCause() instanceof MessageRemovedException)) {
                    throw e;
                }
                LOG.debugf("Message %d was deleted meanwhile", n.uid());
            }
            position = new Position(position.validity(), n.uid(), position.firstImportDone());
            remember(folder.getFullName(), position); // an interrupted import goes on from here
        }
        remember(folder.getFullName(), new Position(position.validity(), Math.max(position.lastUid(), newestUid), true));
    }

    private void save(MimeMessage message, boolean sent, Counter counter) throws MessagingException, IOException {
        if (config.skipNewsletters() && !sent && isNewsletter(message)) {
            counter.newsletters++;
            return;
        }
        if (message.getSize() > config.maxSizeMb() * 1024L * 1024L) {
            counter.tooLarge++;
            return;
        }
        Date date = message.getSentDate() != null ? message.getSentDate() : message.getReceivedDate();
        Instant when = date == null ? Instant.now() : date.toInstant();
        LocalDate day = LocalDate.ofInstant(when, ZoneId.systemDefault());
        String id = message.getMessageID() != null ? message.getMessageID() : day + message.getSubject() + message.getSize();
        String name = "%s %s [%s].eml".formatted(day, Inbox.safeName(message.getSubject(), "no subject"),
                Hashing.sha256(id.getBytes(StandardCharsets.UTF_8)).substring(0, 8));
        try {
            inbox.save(FOLDER + "/" + day.getYear(), name, out -> {
                try {
                    message.writeTo(out);
                } catch (MessagingException e) {
                    throw new IOException(e);
                }
            }, when);
            counter.saved++;
        } catch (FileAlreadyExistsException e) {
            LOG.debugf("Already imported: %s", name);
        }
    }

    static boolean isNewsletter(MimeMessage message) throws MessagingException {
        String precedence = message.getHeader("Precedence", null);
        return message.getHeader("List-Unsubscribe") != null
                || (precedence != null && Set.of("bulk", "list", "junk").contains(precedence.strip().toLowerCase(Locale.ROOT)));
    }

    // ---------------------------------------------------------------- how far each folder was read

    private Path stateFile() {
        return inbox.requireRoot().resolve(FOLDER).resolve(STATE_FILE);
    }

    private Properties state() throws IOException {
        Properties p = new Properties();
        if (Files.exists(stateFile())) {
            try (var in = Files.newBufferedReader(stateFile())) {
                p.load(in);
            }
        }
        return p;
    }

    private String key(String folder) {
        return config.user().orElseThrow() + "@" + config.host().orElseThrow() + "/" + folder;
    }

    private Position position(String folder) throws IOException {
        String value = state().getProperty(key(folder));
        if (value == null) {
            return new Position(-1, 0, false);
        }
        String[] parts = value.split(",");
        return new Position(Long.parseLong(parts[0]), Long.parseLong(parts[1]), Boolean.parseBoolean(parts[2]));
    }

    private void remember(String folder, Position position) throws IOException {
        Properties p = state();
        p.setProperty(key(folder), position.validity() + "," + position.lastUid() + "," + position.firstImportDone());
        Files.createDirectories(stateFile().getParent());
        Path tmp = stateFile().resolveSibling(STATE_FILE + ".tmp");
        try (var out = Files.newBufferedWriter(tmp)) {
            p.store(out, "How far Quanta has read each mail folder; delete it to import again");
        }
        Files.move(tmp, stateFile(), StandardCopyOption.REPLACE_EXISTING);
    }

    private static String rootMessage(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }
}
