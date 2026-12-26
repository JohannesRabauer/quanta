package dev.rabauer.quanta.backend.inbox;

import dev.rabauer.quanta.backend.extraction.ExtractionRules;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Optional;

/**
 * The one folder Quanta writes documents into: imported mail and letters added in the browser. It is scanned like the
 * watched folder, which itself stays read-only.
 */
@ApplicationScoped
public class Inbox {

    private static final int MAX_NAME_CHARS = 80;

    @ConfigProperty(name = "quanta.inbox.path")
    Optional<String> path = Optional.empty();

    public Optional<Path> root() {
        return path.map(String::strip).filter(p -> !p.isEmpty()).map(p -> Path.of(p).toAbsolutePath().normalize());
    }

    Path requireRoot() {
        return root().orElseThrow(() -> new IllegalStateException("quanta.inbox.path is not set"));
    }

    /**
     * Writes a file completely or not at all: scans ignore the hidden temporary file.
     *
     * @throws FileAlreadyExistsException if there is a file of this name; it is never overwritten
     */
    Path save(String folder, String fileName, Content content, Instant modified) throws IOException {
        Path target = requireRoot().resolve(folder).resolve(fileName).normalize();
        if (!target.startsWith(requireRoot())) {
            throw new IllegalArgumentException("Not a file name: " + fileName);
        }
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), ".saving-", null);
        try {
            try (var out = Files.newOutputStream(tmp)) {
                content.writeTo(out);
            }
            if (modified != null) {
                Files.setLastModifiedTime(tmp, FileTime.from(modified));
            }
            Files.move(tmp, target); // fails if the target exists
            return target;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Like {@link #save}, but a taken name gets a number: "letter (2).jpg". */
    Path saveAsNew(String folder, String fileName, InputStream content, long maxBytes) throws IOException {
        byte[] bytes = content.readNBytes((int) Math.min(Integer.MAX_VALUE - 8L, maxBytes + 1));
        if (bytes.length > maxBytes) {
            throw new FileTooLargeException();
        }
        String extension = "." + ExtractionRules.extension(Path.of(fileName));
        String base = fileName.substring(0, fileName.length() - extension.length());
        for (int n = 1; ; n++) {
            try {
                return save(folder, n == 1 ? fileName : base + " (" + n + ")" + extension, out -> out.write(bytes), null);
            } catch (FileAlreadyExistsException e) {
                if (n == 1000) {
                    throw e;
                }
            }
        }
    }

    @FunctionalInterface
    interface Content {
        void writeTo(java.io.OutputStream out) throws IOException;
    }

    static class FileTooLargeException extends IOException {
    }

    /** Text as part of a file name on every system: no separators, control or reserved characters, not too long. */
    static String safeName(String text, String fallback) {
        String s = text == null ? "" : text.replaceAll("[\\p{Cntrl}\\p{Cf}<>:\"/\\\\|?*]+", " ").replaceAll("\\s+", " ").strip();
        s = s.replaceAll("^[. ]+", "");
        if (s.length() > MAX_NAME_CHARS) {
            s = s.substring(0, MAX_NAME_CHARS);
            if (Character.isHighSurrogate(s.charAt(s.length() - 1))) {
                s = s.substring(0, s.length() - 1);
            }
        }
        s = s.replaceAll("[. ]+$", "");
        return s.isBlank() ? fallback : s;
    }
}
