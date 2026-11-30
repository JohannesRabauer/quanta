package dev.rabauer.quanta.backend.storage;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/** Helpers for file names derived from stored path strings. */
public final class FileNames {

    private FileNames() {
    }

    /** Last path segment; the input itself if it has none or is not a valid path; empty for null/blank. */
    public static String of(String path) {
        if (path == null || path.isBlank()) {
            return "";
        }
        try {
            Path fileName = Path.of(path).getFileName();
            return fileName != null ? fileName.toString() : path;
        } catch (InvalidPathException ignored) {
            return path;
        }
    }

    /** Extension without the dot, or an empty string. */
    public static String extension(String path) {
        String name = of(path);
        int dot = name.lastIndexOf('.');
        return (dot >= 0 && dot < name.length() - 1) ? name.substring(dot + 1) : "";
    }
}
