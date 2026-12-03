package dev.rabauer.quanta.backend.extraction;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

/** Which files are looked at, and how they are extracted. */
public final class ExtractionRules {

    public static final String OUTPUT_SUFFIX = ".quanta.txt";

    /** ARCHIVE: ZIP files are not unpacked; only the list of their entries is made searchable. */
    public enum Kind {IMAGE, PDF, TIKA, ARCHIVE, UNSUPPORTED}

    private static final Set<String> IMAGES = Set.of("jpg", "jpeg", "png", "tif", "tiff", "bmp", "gif", "webp");
    private static final Set<String> TIKA = Set.of("doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp",
            "rtf", "txt", "md", "csv", "html", "htm", "xml", "json", "eml", "msg", "epub",
            // more Office / OpenDocument variants and plain-text formats
            "ppsx", "pps", "docm", "xlsm", "pptm", "dotx", "xltx", "potx", "ott", "ots", "otp", "odg",
            "tex", "tsv", "yaml", "yml", "bib", "ics", "vcf");
    /** PDF-compatible: Illustrator saves a PDF stream inside .ai files by default. */
    private static final Set<String> PDF_LIKE = Set.of("pdf", "ai");

    private ExtractionRules() {
    }

    public static Kind kindOf(Path file) {
        String ext = extension(file);
        if (PDF_LIKE.contains(ext)) {
            return Kind.PDF;
        }
        if (IMAGES.contains(ext)) {
            return Kind.IMAGE;
        }
        if (TIKA.contains(ext)) {
            return Kind.TIKA;
        }
        if (ext.equals("zip")) {
            return Kind.ARCHIVE;
        }
        // Files without any extension (e.g. downloads named by a hash) are recognised by their first bytes.
        return ext.isEmpty() ? sniff(file) : Kind.UNSUPPORTED;
    }

    /** Recognises PDF and the supported image formats by magic number; everything else is unsupported. */
    static Kind sniff(Path file) {
        byte[] head = new byte[12];
        int n;
        try (java.io.InputStream in = java.nio.file.Files.newInputStream(file)) {
            n = in.readNBytes(head, 0, head.length);
        } catch (java.io.IOException e) {
            return Kind.UNSUPPORTED;
        }
        return sniff(head, n);
    }

    static Kind sniff(byte[] h, int n) {
        if (n >= 5 && h[0] == '%' && h[1] == 'P' && h[2] == 'D' && h[3] == 'F' && h[4] == '-') {
            return Kind.PDF;
        }
        boolean jpeg = n >= 3 && (h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8 && (h[2] & 0xFF) == 0xFF;
        boolean png = n >= 4 && (h[0] & 0xFF) == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G';
        boolean gif = n >= 4 && h[0] == 'G' && h[1] == 'I' && h[2] == 'F' && h[3] == '8';
        boolean tiff = n >= 4 && ((h[0] == 'I' && h[1] == 'I' && h[2] == 42 && h[3] == 0)
                || (h[0] == 'M' && h[1] == 'M' && h[2] == 0 && h[3] == 42));
        boolean bmp = n >= 2 && h[0] == 'B' && h[1] == 'M';
        boolean webp = n >= 12 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F'
                && h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P';
        return jpeg || png || gif || tiff || bmp || webp ? Kind.IMAGE : Kind.UNSUPPORTED;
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
