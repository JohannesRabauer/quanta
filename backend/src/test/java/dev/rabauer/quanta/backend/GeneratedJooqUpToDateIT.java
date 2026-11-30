package dev.rabauer.quanta.backend;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Guards against stale jOOQ sources: the build regenerates the classes from the Flyway migrations (real Postgres in
 * Testcontainers, execution {@code jooq-check} into {@code target/jooq-check}) and this test compares the result with
 * the committed {@code src/main/jooq-generated}. If it fails, a migration or the codegen configuration changed:
 * run {@code ./mvnw -Pjooq-regenerate generate-sources} and commit the result.
 * Skipped when the codegen was skipped ({@code -Djooq.codegen.skip=true}, e.g. in the Docker build).
 */
class GeneratedJooqUpToDateIT {

    private static final Path COMMITTED = Path.of("src/main/jooq-generated");
    private static final Path FRESH = Path.of("target/jooq-check");

    @Test
    void committedJooqSourcesMatchTheFlywayMigrations() throws IOException {
        assumeTrue(Files.isDirectory(FRESH), "jOOQ codegen was skipped (-Djooq.codegen.skip=true)");

        List<String> committed = javaFiles(COMMITTED);
        List<String> fresh = javaFiles(FRESH);
        String hint = " - run './mvnw -Pjooq-regenerate generate-sources' and commit src/main/jooq-generated";
        assertEquals(fresh, committed, "set of generated files differs" + hint);
        for (String file : fresh) {
            assertEquals(read(FRESH.resolve(file)), read(COMMITTED.resolve(file)),
                    file + " is out of date" + hint);
        }
    }

    private static List<String> javaFiles(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(p -> p.toString().endsWith(".java"))
                    .map(p -> root.relativize(p).toString().replace('\\', '/'))
                    .sorted()
                    .collect(Collectors.toList());
        }
    }

    /** Line endings are normalised: a Windows checkout may have converted them. */
    private static String read(Path file) throws IOException {
        return Files.readString(file).replace("\r\n", "\n");
    }
}
