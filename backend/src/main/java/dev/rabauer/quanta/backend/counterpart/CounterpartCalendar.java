package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.ContractRepository.Contract;
import dev.rabauer.quanta.backend.counterpart.ContractTerms.Outlook;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.ObligationView;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Confirmed deadlines as an iCalendar feed (RFC 5545): all-day events with a reminder two days before, contracts three weeks before. */
final class CounterpartCalendar {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final int MAX_LINE_BYTES = 75;

    private CounterpartCalendar() {
    }

    static String of(List<ObligationView> obligations, List<Contract> contracts, LocalDate today, Instant now) {
        StringBuilder out = new StringBuilder();
        line(out, "BEGIN:VCALENDAR");
        line(out, "VERSION:2.0");
        line(out, "PRODID:-//Quanta//Counterpart//EN");
        line(out, "X-WR-CALNAME:Counterpart");
        for (ObligationView o : obligations) {
            String who = o.side() == Side.ME ? "You" : o.organisation() == null ? "They" : o.organisation();
            event(out, "counterpart-" + o.id(), o.due(), who + ": " + o.action(),
                    (o.caseTitle() == null ? "" : o.organisation() + " - " + o.caseTitle())
                            + (o.quote() == null ? "" : "\n\"" + o.quote() + "\""), "-P2D", now);
        }
        for (Contract c : contracts) {
            Outlook outlook = c.terms().outlook(today);
            if (c.status() == ContractStatus.CONFIRMED && outlook.cancelBy() != null) {
                // the date is part of the id: next year's last day is an event of its own
                event(out, "contract-" + c.id() + "-" + outlook.cancelBy(), outlook.cancelBy(),
                        "Last day to cancel: " + c.organisation() + ", " + c.name(),
                        "The cancellation must have arrived by this day. The contract then ends on " + outlook.endsOn() + ".", "-P21D", now);
            }
        }
        line(out, "END:VCALENDAR");
        return out.toString();
    }

    private static void event(StringBuilder out, String uid, LocalDate day, String summary, String description, String alarm, Instant now) {
        line(out, "BEGIN:VEVENT");
        line(out, "UID:" + uid + "@quanta");
        line(out, "DTSTAMP:" + STAMP.format(now));
        line(out, "DTSTART;VALUE=DATE:" + day.format(DateTimeFormatter.BASIC_ISO_DATE));
        line(out, "DTEND;VALUE=DATE:" + day.plusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE));
        line(out, "SUMMARY:" + escape(summary));
        line(out, "DESCRIPTION:" + escape(description));
        line(out, "TRANSP:TRANSPARENT");
        line(out, "BEGIN:VALARM");
        line(out, "ACTION:DISPLAY");
        line(out, "DESCRIPTION:" + escape(summary));
        line(out, "TRIGGER:" + alarm);
        line(out, "END:VALARM");
        line(out, "END:VEVENT");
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
