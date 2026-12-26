package dev.rabauer.quanta.backend.counterpart;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The header lines {@code TextExtractorService} writes in front of an e-mail's text. */
public record MailHeader(String from, LocalDate date, String subject) {

    private static final Pattern ADDRESS = Pattern.compile("[^\\s<>\"',;]+@[^\\s<>\"',;]+");
    private static final Pattern REPLY_PREFIX = Pattern.compile("^(?:(?:re|aw|antwort|wg|fwd?|fw)(?:\\[\\d+])?\\s*:\\s*)+",
            Pattern.CASE_INSENSITIVE);
    /** Where the mail being answered starts: "Am ... schrieb ...:", "On ... wrote:", or an Outlook separator. */
    private static final Pattern QUOTED_PART = Pattern.compile(
            "(?m)^(?:>.*|(?:Am|On)\\s[^\\n]{6,120}(?:\\n[^\\n]{0,80})?(?:schrieb|wrote)[^\\n]{0,80}:|-{3,}\\s*(?:Original|Urspr|Weitergeleitete|Forwarded)[^\\n]*)\\s*$");

    public static Optional<MailHeader> parse(String text) {
        if (text == null || !text.startsWith("From: ")) {
            return Optional.empty();
        }
        String from = null;
        String subject = null;
        LocalDate date = null;
        for (String line : text.split("\\R", 12)) {
            if (line.isBlank()) {
                break;
            }
            if (line.startsWith("From: ")) {
                from = line.substring(6).strip();
            } else if (line.startsWith("Subject: ")) {
                subject = line.substring(9).strip();
            } else if (line.startsWith("Date: ")) {
                try {
                    date = LocalDate.ofInstant(Instant.parse(line.substring(6).strip()), ZoneId.systemDefault());
                } catch (DateTimeParseException e) {
                    // a mail without a usable date
                }
            }
        }
        return Optional.of(new MailHeader(from, date, subject));
    }

    /** Whether the sender is one of the user's own names or addresses. */
    public boolean isFromAny(Collection<String> names) {
        String sender = from.toLowerCase(Locale.ROOT);
        return names.stream().map(n -> n.strip().toLowerCase(Locale.ROOT)).anyMatch(n -> !n.isEmpty() && sender.contains(n));
    }

    public Optional<String> address() {
        Matcher m = ADDRESS.matcher(from);
        return m.find() ? Optional.of(m.group()) : Optional.empty();
    }

    public boolean isReply() {
        return subject != null && REPLY_PREFIX.matcher(subject).find();
    }

    /** The subject without "Re:" and "AW:", in lower case, or null; mails with the same one belong together. */
    public String thread() {
        String s = subject == null ? "" : REPLY_PREFIX.matcher(subject).replaceFirst("").strip().toLowerCase(Locale.ROOT);
        return s.length() < 5 ? null : s;
    }

    /** What the sender wrote, without the mail they answer: an old deadline in it is not a new one. */
    static String ownWords(String text) {
        if (parse(text).isEmpty()) {
            return text;
        }
        Matcher m = QUOTED_PART.matcher(text);
        if (!m.find()) {
            return text;
        }
        String own = text.substring(0, m.start()).strip();
        if (own.lines().dropWhile(line -> !line.isBlank()).anyMatch(line -> !line.isBlank())) {
            return own;
        }
        // answered below the quoted lines
        return text.lines().filter(line -> !line.startsWith(">")).collect(java.util.stream.Collectors.joining("\n"));
    }
}
