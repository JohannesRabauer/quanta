package dev.rabauer.quanta.backend.extraction;

import jakarta.enterprise.context.ApplicationScoped;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/** Reads and writes .quanta.txt files; never touches files that do not carry Quanta front matter. */
@ApplicationScoped
public class OutputWriter {

    public enum State {
        /** No file on disk. */
        ABSENT,
        /** A file without Quanta front matter: must never be overwritten or deleted. */
        FOREIGN,
        /** Quanta file, hash equals the hash recorded when it was written. */
        UNMODIFIED,
        /** Quanta file whose hash differs from the recorded one: edited by hand. */
        EDITED,
        /** Quanta file, but no recorded hash to compare with (e.g. the database was reset). */
        UNTRACKED
    }

    /** Result of {@link #inspect}; {@code parsed} is set for every state except ABSENT and FOREIGN. */
    public record Inspection(State state, FrontMatter.Parsed parsed, String sha256) {
    }

    /** Writes the file (atomically) and returns the SHA-256 of the bytes written. */
    public String write(Path output, FrontMatter frontMatter, String body) throws IOException {
        byte[] bytes = frontMatter.render(body).getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(output.getParent());
        Path tmp = output.resolveSibling(output.getFileName() + ".tmp");
        Files.write(tmp, bytes);
        Files.move(tmp, output, StandardCopyOption.REPLACE_EXISTING);
        return Hashing.sha256(bytes);
    }

    public Inspection inspect(Path output, String writtenSha256) throws IOException {
        if (!Files.isRegularFile(output)) {
            return new Inspection(State.ABSENT, null, null);
        }
        byte[] bytes = Files.readAllBytes(output);
        Optional<FrontMatter.Parsed> parsed = FrontMatter.parse(new String(bytes, StandardCharsets.UTF_8));
        if (parsed.isEmpty()) {
            return new Inspection(State.FOREIGN, null, null);
        }
        String hash = Hashing.sha256(bytes);
        State state;
        if (writtenSha256 == null) {
            state = State.UNTRACKED;
        } else {
            state = hash.equals(writtenSha256) ? State.UNMODIFIED : State.EDITED;
        }
        return new Inspection(state, parsed.get(), hash);
    }

    /** Deletes the file only if it carries Quanta front matter. */
    public boolean deleteIfOurs(Path output) throws IOException {
        if (!Files.isRegularFile(output)) {
            return false;
        }
        if (FrontMatter.parse(Files.readString(output, StandardCharsets.UTF_8)).isEmpty()) {
            return false;
        }
        return Files.deleteIfExists(output);
    }
}
