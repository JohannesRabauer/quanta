package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.CounterpartViews.CaseDetail;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.DocumentView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.NoteView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.ObligationView;
import dev.rabauer.quanta.backend.extraction.Hashing;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** All originals of a case in order, with an index that lists dates, deadlines, notes and checksums. */
final class CaseBundle {

    private CaseBundle() {
    }

    static void write(CaseDetail c, String me, LocalDate today, OutputStream target) throws IOException {
        StringBuilder index = new StringBuilder("%s\n%s and %s\nAs of %s\n\nDOCUMENTS\n".formatted(
                c.summary().title(), me == null ? "You" : me, c.summary().organisation(), today));
        try (ZipOutputStream zip = new ZipOutputStream(target, StandardCharsets.UTF_8)) {
            int n = 0;
            for (DocumentView d : c.documents()) {
                Path file = Path.of(d.path());
                String date = d.date() == null ? "no date" : d.date().toString();
                String name = "%02d %s %s %s".formatted(++n, date, d.writtenByMe() ? "you" : "them",
                        file.getFileName().toString().replaceFirst("^" + date + " ", "")); // imported mail starts with it
                index.append("\n%s\n".formatted(name));
                if (d.matter() != null) {
                    index.append("   ").append(d.matter()).append('\n');
                }
                if (!d.available() || !Files.isRegularFile(file)) {
                    index.append("   The file is no longer there.\n");
                    continue;
                }
                index.append("   SHA-256 ").append(Hashing.sha256(file)).append('\n');
                zip.putNextEntry(new ZipEntry(name));
                Files.copy(file, zip);
                zip.closeEntry();
            }
            index.append("\n\nDEADLINES (confirmed)\n");
            for (ObligationView o : c.obligations()) {
                if (o.status() == ObligationStatus.CONFIRMED || o.status() == ObligationStatus.DONE) {
                    index.append("\n%s  %s: %s%s%s\n".formatted(o.due(), o.side() == Side.ME ? "you" : "them", o.action(),
                            o.amount() == null ? "" : " (" + o.amount() + " " + o.currency() + ")",
                            o.status() == ObligationStatus.DONE ? ", done" + (o.doneOn() == null ? "" : " " + o.doneOn()) : ", open"));
                    if (o.firstDue() != null) {
                        index.append("   first due ").append(o.firstDue()).append('\n');
                    }
                    if (o.quote() != null) {
                        index.append("   \"").append(o.quote().replaceAll("\\s+", " ")).append("\"\n");
                    }
                }
            }
            index.append("\n\nNOTES AND LETTERS SENT\n");
            for (NoteView note : c.notes()) {
                index.append("\n%s  %s\n%s\n".formatted(note.date(), note.kind(), note.text().indent(3).stripTrailing()));
            }
            zip.putNextEntry(new ZipEntry("00 index.txt"));
            zip.write(index.toString().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }
}
