package dev.rabauer.quanta.backend.extraction;

import java.nio.file.Path;
import java.util.List;

/** Resolves where the .quanta.txt for a source lives (MIRROR vs SIDECAR) and back. */
public final class OutputLocator {

    /** Where the inbox appears in the mirror folder and in relative paths. */
    static final String INBOX_PREFIX = "quanta-inbox";

    private final Path root;
    private final Path inbox;
    private final OutputMode mode;
    private final Path mirrorRoot;

    public OutputLocator(Path root, OutputMode mode, Path mirrorRoot) {
        this(root, mode, mirrorRoot, null);
    }

    /** @param inbox a second folder with sources, outside {@code root}, or null */
    public OutputLocator(Path root, OutputMode mode, Path mirrorRoot, Path inbox) {
        if (mode == OutputMode.MIRROR && mirrorRoot == null) {
            throw new IllegalArgumentException("mirror-path is required in MIRROR mode");
        }
        this.root = root.toAbsolutePath().normalize();
        this.inbox = inbox == null ? null : inbox.toAbsolutePath().normalize();
        this.mode = mode;
        this.mirrorRoot = mirrorRoot == null ? null : mirrorRoot.toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    /** The folders with sources: the watched one, and the inbox if there is one. */
    public List<Path> sourceRoots() {
        return inbox == null ? List.of(root) : List.of(root, inbox);
    }

    /** The mirror folder, or null in SIDECAR mode. */
    public Path mirrorRoot() {
        return mode == OutputMode.MIRROR ? mirrorRoot : null;
    }

    /** Folder trees that may contain outputs. */
    public List<Path> outputBases() {
        return mode == OutputMode.MIRROR ? List.of(mirrorRoot) : sourceRoots();
    }

    public Path outputFor(Path source) {
        Path absolute = source.toAbsolutePath().normalize();
        String fileName = absolute.getFileName() + ExtractionRules.OUTPUT_SUFFIX;
        if (mode == OutputMode.SIDECAR) {
            return absolute.resolveSibling(fileName);
        }
        return mirrorRoot.resolve(relativeSource(absolute)).resolveSibling(fileName);
    }

    /** Inverse of {@link #outputFor(Path)}. */
    public Path sourceFor(Path output) {
        Path absolute = output.toAbsolutePath().normalize();
        String name = absolute.getFileName().toString();
        String sourceName = name.substring(0, name.length() - ExtractionRules.OUTPUT_SUFFIX.length());
        if (mode == OutputMode.SIDECAR) {
            return absolute.resolveSibling(sourceName);
        }
        Path relative = mirrorRoot.relativize(absolute);
        if (inbox != null && relative.getNameCount() > 1 && relative.startsWith(INBOX_PREFIX)) {
            return inbox.resolve(relative.subpath(1, relative.getNameCount())).resolveSibling(sourceName);
        }
        return root.resolve(relative).resolveSibling(sourceName);
    }

    /** Path relative to the watched root (or to the inbox, with a prefix), with forward slashes (as written to the front matter). */
    public String relativeSource(Path source) {
        Path absolute = source.toAbsolutePath().normalize();
        if (inbox != null && absolute.startsWith(inbox)) {
            return INBOX_PREFIX + "/" + inbox.relativize(absolute).toString().replace('\\', '/');
        }
        return root.relativize(absolute).toString().replace('\\', '/');
    }
}
