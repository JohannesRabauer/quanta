package dev.rabauer.quanta.backend.storage;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Parsing and normalisation of the comma-separated tag/relation lists stored on {@link FileMetadata}. */
public final class TagLists {

    private TagLists() {
    }

    /** Splits a comma-separated list; trims and drops empty items, keeps order and duplicates. */
    public static List<String> parse(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .toList();
    }

    /** Parses and de-duplicates (case-sensitive, order kept); null if nothing is left. */
    public static String normalize(String value) {
        List<String> items = parse(value);
        return items.isEmpty() ? null : String.join(", ", new LinkedHashSet<>(items));
    }

    /**
     * Cleans items coming from an LLM: strips quotes, hashes and commas, optionally lower-cases, drops empties and
     * case-insensitive duplicates and keeps at most {@code max} entries.
     */
    public static List<String> clean(Collection<String> items, int max, boolean lowerCase) {
        if (items == null) {
            return List.of();
        }
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        for (String raw : items) {
            if (raw == null) {
                continue;
            }
            String item = raw.replace(',', ' ').replaceAll("^[#\\s\"'`*-]+|[\\s\"'`*]+$", "")
                    .replaceAll("\\s+", " ");
            if (lowerCase) {
                item = item.toLowerCase(Locale.ROOT);
            }
            if (!item.isEmpty() && seen.add(item.toLowerCase(Locale.ROOT))) {
                out.add(item);
                if (out.size() >= max) {
                    break;
                }
            }
        }
        return out;
    }

    public static String join(List<String> items) {
        return items.isEmpty() ? null : String.join(", ", items);
    }
}
