package dev.rabauer.quanta.backend.extraction;

import java.util.List;

/**
 * Result of extracting one source file.
 *
 * @param pages  text per page (a single entry for single-page sources)
 * @param method how the text was obtained
 * @param model  vision model used, or null if none was needed
 */
public record ExtractedDocument(List<String> pages, ExtractionMethod method, String model) {

    /** Markdown body; page markers only for multi-page sources. */
    public String body() {
        StringBuilder sb = new StringBuilder();
        boolean multi = pages.size() > 1;
        for (int i = 0; i < pages.size(); i++) {
            if (multi) {
                sb.append("<!-- page ").append(i + 1).append(" -->\n");
            }
            String text = pages.get(i).strip();
            if (!text.isEmpty()) {
                sb.append(text).append('\n');
            }
        }
        return sb.toString();
    }
}
