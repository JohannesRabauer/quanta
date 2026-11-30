package dev.rabauer.quanta.backend.extraction;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** The YAML front matter of a .quanta.txt file. */
public record FrontMatter(String source, String sourceSha256, String method, String model, Instant extractedAt) {

    public static final String SOURCE_KEY = "quanta-source";

    /** A parsed output file: front matter plus the body exactly as found on disk. */
    public record Parsed(FrontMatter frontMatter, String body) {
    }

    public String render() {
        StringBuilder sb = new StringBuilder("---\n");
        sb.append(SOURCE_KEY).append(": ").append(source).append('\n');
        sb.append("quanta-source-sha256: ").append(sourceSha256).append('\n');
        sb.append("quanta-method: ").append(method).append('\n');
        if (model != null && !model.isBlank()) {
            sb.append("quanta-model: ").append(model).append('\n');
        }
        sb.append("quanta-extracted-at: ").append(extractedAt.truncatedTo(ChronoUnit.SECONDS)).append('\n');
        return sb.append("---\n").toString();
    }

    public String render(String body) {
        return render() + body;
    }

    public FrontMatter withSource(String newSource) {
        return new FrontMatter(newSource, sourceSha256, method, model, extractedAt);
    }

    /** Returns empty unless the content starts with a front matter block containing {@code quanta-source:}. */
    public static Optional<Parsed> parse(String content) {
        if (content == null) {
            return Optional.empty();
        }
        if (content.startsWith("﻿")) {
            content = content.substring(1);
        }
        int firstEnd = content.indexOf('\n');
        if (firstEnd < 0 || !content.substring(0, firstEnd).strip().equals("---")) {
            return Optional.empty();
        }
        Map<String, String> values = new LinkedHashMap<>();
        int lineStart = firstEnd + 1;
        while (lineStart < content.length()) {
            int end = content.indexOf('\n', lineStart);
            String line = content.substring(lineStart, end < 0 ? content.length() : end);
            if (line.strip().equals("---")) {
                String body = end < 0 ? "" : content.substring(end + 1);
                return build(values, body);
            }
            int colon = line.indexOf(':');
            if (colon > 0) {
                values.put(line.substring(0, colon).strip(), line.substring(colon + 1).strip());
            }
            if (end < 0) {
                break;
            }
            lineStart = end + 1;
        }
        return Optional.empty();
    }

    private static Optional<Parsed> build(Map<String, String> values, String body) {
        String source = values.get(SOURCE_KEY);
        if (source == null) {
            return Optional.empty();
        }
        Instant at = null;
        try {
            String raw = values.get("quanta-extracted-at");
            at = raw == null ? null : Instant.parse(raw);
        } catch (RuntimeException ignored) {
            // not essential
        }
        return Optional.of(new Parsed(new FrontMatter(source, values.get("quanta-source-sha256"),
                values.get("quanta-method"), values.get("quanta-model"), at), body));
    }
}
