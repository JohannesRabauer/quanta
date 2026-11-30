package dev.rabauer.quanta.backend.storage;

import java.util.regex.Pattern;

/** Turns the Markdown of extracted text into plain text for short excerpts (search snippets). */
public final class MarkdownText {

    private static final Pattern PAGE_MARKER = Pattern.compile("<!--\\s*page\\s+\\d+\\s*-->");
    private static final Pattern HEADING = Pattern.compile("(?<=^|\\s)#{1,6}\\s+");
    private static final Pattern BLOCKQUOTE = Pattern.compile("(?m)^\\s*>\\s?");
    private static final Pattern LIST_MARKER = Pattern.compile("(?m)^\\s*(?:[-*+]|\\d{1,3}[.)])\\s+");
    /** Horizontal rules, table separator rows and box-drawing lines. */
    private static final Pattern RULE = Pattern.compile("[-=_*~═─━]{3,}");
    private static final Pattern BOLD_OR_CODE = Pattern.compile("\\*\\*|__|`");
    private static final Pattern ITALIC = Pattern.compile("(?<![\\w*])\\*(?=\\S)([^*\\n]+?)(?<=\\S)\\*(?![\\w*])");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private MarkdownText() {
    }

    /**
     * Removes page markers, heading/list/quote markers, rules, table pipes and emphasis, then collapses whitespace.
     * Line-based markers are matched before whitespace is collapsed. HTML such as {@code <mark>} is kept.
     */
    public static String toPlainText(String text) {
        if (text == null) {
            return null;
        }
        String s = PAGE_MARKER.matcher(text).replaceAll(" ");
        s = BLOCKQUOTE.matcher(s).replaceAll("");
        s = LIST_MARKER.matcher(s).replaceAll("");
        s = RULE.matcher(s).replaceAll(" ");
        s = HEADING.matcher(s).replaceAll("");
        s = BOLD_OR_CODE.matcher(s).replaceAll("");
        s = ITALIC.matcher(s).replaceAll("$1");
        s = s.replace('|', ' ');
        return WHITESPACE.matcher(s).replaceAll(" ").strip();
    }
}
