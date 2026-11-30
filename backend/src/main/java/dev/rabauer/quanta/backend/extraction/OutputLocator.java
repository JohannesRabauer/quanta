package dev.rabauer.quanta.backend.extraction;

import java.nio.file.Path;

/** Resolves where the .quanta.txt for a source lives (MIRROR vs SIDECAR) and back. */
public final class OutputLocator {

    private final Path root;
    private final OutputMode mode;
    private final Path mirrorRoot;

    public OutputLocator(Path root, OutputMode mode, Path mirrorRoot) {
        if (mode == OutputMode.MIRROR && mirrorRoot == null) {
            throw new IllegalArgumentException("mirror-path is required in MIRROR mode");
        }
        this.root = root.toAbsolutePath().normalize();
        this.mode = mode;
        this.mirrorRoot = mirrorRoot == null ? null : mirrorRoot.toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    /** The mirror folder, or null in SIDECAR mode. */
    public Path mirrorRoot() {
        return mode == OutputMode.MIRROR ? mirrorRoot : null;
    }

    /** Folder tree that may contain outputs. */
    public Path outputBase() {
        return mode == OutputMode.MIRROR ? mirrorRoot : root;
    }

    public Path outputFor(Path source) {
        Path absolute = source.toAbsolutePath().normalize();
        String fileName = absolute.getFileName() + ExtractionRules.OUTPUT_SUFFIX;
        if (mode == OutputMode.SIDECAR) {
            return absolute.resolveSibling(fileName);
        }
        return mirrorRoot.resolve(root.relativize(absolute)).resolveSibling(fileName);
    }

    /** Inverse of {@link #outputFor(Path)}. */
    public Path sourceFor(Path output) {
        Path absolute = output.toAbsolutePath().normalize();
        String name = absolute.getFileName().toString();
        String sourceName = name.substring(0, name.length() - ExtractionRules.OUTPUT_SUFFIX.length());
        if (mode == OutputMode.SIDECAR) {
            return absolute.resolveSibling(sourceName);
        }
        return root.resolve(mirrorRoot.relativize(absolute)).resolveSibling(sourceName);
    }

    /** Path relative to the watched root, with forward slashes (as written to the front matter). */
    public String relativeSource(Path source) {
        return root.relativize(source.toAbsolutePath().normalize()).toString().replace('\\', '/');
    }
}
