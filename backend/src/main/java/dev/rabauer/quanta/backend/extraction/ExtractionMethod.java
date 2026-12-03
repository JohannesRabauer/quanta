package dev.rabauer.quanta.backend.extraction;

public enum ExtractionMethod {
    VISION("vision"),
    PDF_TEXT("pdf-text"),
    MIXED("mixed"),
    TIKA("tika"),
    IMAGE_DESCRIPTION("image-description"),
    ARCHIVE_LISTING("archive-listing");

    private final String label;

    ExtractionMethod(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
