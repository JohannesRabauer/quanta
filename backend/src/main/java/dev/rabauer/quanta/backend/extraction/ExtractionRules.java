package dev.rabauer.quanta.backend.extraction;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

/** Which files are looked at, and how they are extracted. */
public final class ExtractionRules {

    public static final String OUTPUT_SUFFIX = ".quanta.txt";

    public enum Kind {IMAGE, PDF, TIKA, UNSUPPORTED}

    private static final Set<String> IMAGES = Set.of("jpg", "jpeg", "png", "tif", "tiff", "bmp", "gif", "webp");
    private static final Set<String> TIKA = Set.of("doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp",
            "rtf", "txt", "md", "csv", "html", "htm", "xml", "json", "eml", "msg", "epub");

    private ExtractionRules() {
    }

    public static Kind kindOf(Path file) {
        String ext = extension(file);
        if (ext.equals("pdf")) {
            return Kind.PDF;
        }
        if (IMAGES.contains(ext)) {
            return Kind.IMAGE;
        }
        if (TIKA.contains(ext)) {
            return Kind.TIKA;
        }
        return Kind.UNSUPPORTED;
    }

    public static String extension(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static boolean isHidden(Path path) {
        Path name = path.getFileName();
        return name != null && name.toString().startsWith(".");
    }

    public static boolean isOutputFile(Path file) {
        return file.getFileName().toString().endsWith(OUTPUT_SUFFIX);
    }

    /** Hidden files and the extraction outputs themselves are never extracted. */
    public static boolean isIgnoredFile(Path file) {
        return isHidden(file) || isOutputFile(file);
    }

    /** Hidden directories and the mirror folder are not descended into. */
    public static boolean isIgnoredDirectory(Path dir, Path watchedRoot, Path mirrorRoot) {
        if (dir.equals(watchedRoot)) {
            return false;
        }
        return isHidden(dir) || (mirrorRoot != null && dir.equals(mirrorRoot));
    }

    public static boolean isTooLarge(long sizeBytes, long maxFileSizeMb) {
        return sizeBytes > maxFileSizeMb * 1024 * 1024;
    }
}
