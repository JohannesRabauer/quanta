package dev.rabauer.quanta.backend.services;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Splits extracted document text into overlapping chunks for embedding. Chunks end at paragraph, line, sentence
 * or word boundaries where possible. The {@code <!-- page N -->} markers written by the extraction stage are
 * removed from the chunk text and turned into the chunk's page number.
 */
public final class Chunker {

    /** One chunk; {@code page} is null when the source text has no page markers. */
    public record Chunk(int index, Integer page, String text) {
    }

    private static final Pattern PAGE_MARKER = Pattern.compile("<!--\\s*page\\s+(\\d+)\\s*-->\\n?");
    private static final String[] BREAKS = {"\n\n", "\n", ". ", " "};

    private Chunker() {
    }

    /** Text without page markers. */
    public static String stripPageMarkers(String text) {
        return PAGE_MARKER.matcher(text).replaceAll("");
    }

    public static List<Chunk> chunk(String text, int maxChars, int overlapChars) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        if (maxChars < 20) {
            throw new IllegalArgumentException("maxChars must be at least 20");
        }
        int overlap = Math.max(0, Math.min(overlapChars, maxChars / 2));

        StringBuilder clean = new StringBuilder(text.length());
        List<int[]> marks = new ArrayList<>(); // {offset in clean text, page}
        Matcher m = PAGE_MARKER.matcher(text);
        int last = 0;
        while (m.find()) {
            clean.append(text, last, m.start());
            marks.add(new int[]{clean.length(), Integer.parseInt(m.group(1))});
            last = m.end();
        }
        clean.append(text, last, text.length());
        String body = clean.toString();

        List<Chunk> chunks = new ArrayList<>();
        int n = body.length();
        int start = 0;
        while (start < n) {
            while (start < n && Character.isWhitespace(body.charAt(start))) {
                start++;
            }
            if (start >= n) {
                break;
            }
            int end = Math.min(n, start + maxChars);
            if (end < n) {
                end = breakPoint(body, start, end, maxChars / 2);
            }
            String piece = body.substring(start, end).strip();
            if (!piece.isEmpty()) {
                chunks.add(new Chunk(chunks.size(), pageAt(marks, start + (end - start) / 2), piece));
            }
            if (end >= n) {
                break;
            }
            start = nextStart(body, start, end, overlap);
        }
        return chunks;
    }

    private static int breakPoint(String body, int start, int end, int minLength) {
        int min = start + minLength;
        for (String delimiter : BREAKS) {
            int p = body.lastIndexOf(delimiter, end - delimiter.length());
            if (p >= min) {
                return p + (". ".equals(delimiter) ? 1 : 0);
            }
        }
        return end;
    }

    /** Start of the next chunk: {@code overlap} chars before {@code end}, moved forward to a word boundary. */
    private static int nextStart(String body, int start, int end, int overlap) {
        int candidate = end - overlap;
        if (overlap == 0 || candidate <= start) {
            return end;
        }
        for (int i = candidate; i < end; i++) {
            if (Character.isWhitespace(body.charAt(i))) {
                return i + 1;
            }
        }
        return end;
    }

    private static Integer pageAt(List<int[]> marks, int offset) {
        Integer page = null;
        for (int[] mark : marks) {
            if (mark[0] > offset) {
                break;
            }
            page = mark[1];
        }
        return page;
    }
}
