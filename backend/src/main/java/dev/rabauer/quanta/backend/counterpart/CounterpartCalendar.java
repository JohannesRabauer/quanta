package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.CounterpartViews.ObligationView;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Confirmed deadlines as an iCalendar feed (RFC 5545): all-day events with a reminder two days before. */
final class CounterpartCalendar {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final int MAX_LINE_BYTES = 75;

    private CounterpartCalendar() {
    }

    static String of(List<ObligationView> obligations, Instant now) {
        StringBuilder out = new StringBuilder();
        line(out, "BEGIN:VCALENDAR");
        line(out, "VERSION:2.0");
        line(out, "PRODID:-//Quanta//Counterpart//EN");
        line(out, "X-WR-CALNAME:Counterpart");
        for (ObligationView o : obligations) {
            String who = o.side() == Side.ME ? "You" : o.organisation() == null ? "They" : o.organisation();
            line(out, "BEGIN:VEVENT");
            line(out, "UID:counterpart-" + o.id() + "@quanta");
            line(out, "DTSTAMP:" + STAMP.format(now));
            line(out, "DTSTART;VALUE=DATE:" + o.due().format(DateTimeFormatter.BASIC_ISO_DATE));
            line(out, "DTEND;VALUE=DATE:" + o.due().plusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE));
            line(out, "SUMMARY:" + escape(who + ": " + o.action()));
            line(out, "DESCRIPTION:" + escape((o.caseTitle() == null ? "" : o.organisation() + " - " + o.caseTitle())
                    + (o.quote() == null ? "" : "\n\"" + o.quote() + "\"")));
            line(out, "TRANSP:TRANSPARENT");
            line(out, "BEGIN:VALARM");
            line(out, "ACTION:DISPLAY");
            line(out, "DESCRIPTION:" + escape(o.action()));
            line(out, "TRIGGER:-P2D");
            line(out, "END:VALARM");
            line(out, "END:VEVENT");
        }
        line(out, "END:VCALENDAR");
        return out.toString();
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replaceAll("\\R", "\\\\n");
    }

    /** Lines longer than 75 bytes continue on the next one after a space; characters are never cut in half. */
    private static void line(StringBuilder out, String content) {
        int bytes = 0;
        for (int i = 0; i < content.length(); ) {
            int c = content.codePointAt(i);
            String character = Character.toString(c);
            int size = character.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + size > MAX_LINE_BYTES) {
                out.append("\r\n ");
                bytes = 1;
            }
            out.append(character);
            bytes += size;
            i += Character.charCount(c);
        }
        out.append("\r\n");
    }
}
