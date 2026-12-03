package dev.rabauer.quanta.backend.extraction;

import jakarta.enterprise.context.ApplicationScoped;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Makes a ZIP archive searchable by what it contains: the text is a Markdown list of the entries (path and size).
 * Only the table of contents is read; nothing is unpacked, so no content of the archive is ever extracted.
 */
@ApplicationScoped
public class ArchiveLister {

    /** Entries listed at most; the rest is summarised. */
    static final int MAX_ENTRIES = 1000;

    public ExtractedDocument list(Path zip) throws IOException {
        List<ZipEntry> entries = readEntries(zip);
        return new ExtractedDocument(List.of(render(zip.getFileName().toString(), entries)),
                ExtractionMethod.ARCHIVE_LISTING, null);
    }

    private static List<ZipEntry> readEntries(Path zip) throws IOException {
        // Old tools write names in the local code page: fall back when the names are not valid UTF-8.
        for (Charset charset : new Charset[]{StandardCharsets.UTF_8, Charset.forName("windows-1252")}) {
            try (ZipFile file = new ZipFile(zip.toFile(), charset)) {
                List<ZipEntry> entries = new ArrayList<>();
                Collections.list(file.entries()).forEach(entries::add);
                return entries;
            } catch (IllegalArgumentException | ZipException e) {
                if (charset != StandardCharsets.UTF_8) {
                    throw e instanceof IOException io ? io : new IOException(e);
                }
            }
        }
        throw new IOException("Not a readable ZIP archive");
    }

    static String render(String archiveName, List<ZipEntry> entries) {
        long files = entries.stream().filter(e -> !e.isDirectory()).count();
        StringBuilder sb = new StringBuilder();
        sb.append("Archive ").append(archiveName).append(" with ").append(files).append(files == 1 ? " file" : " files")
                .append(" (contents are not extracted, only listed):\n\n");
        int shown = 0;
        for (ZipEntry entry : entries) {
            if (entry.isDirectory()) {
                continue;
            }
            if (shown++ >= MAX_ENTRIES) {
                sb.append("- … and ").append(files - MAX_ENTRIES).append(" more files\n");
                break;
            }
            sb.append("- ").append(entry.getName());
            if (entry.getSize() >= 0) {
                sb.append(" (").append(humanSize(entry.getSize())).append(')');
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    static String humanSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(java.util.Locale.ROOT, "%.0f KB", kb);
        }
        return String.format(java.util.Locale.ROOT, "%.1f MB", kb / 1024.0);
    }
}
