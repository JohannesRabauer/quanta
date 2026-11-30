package dev.rabauer.quanta.backend.extraction;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cleaned answer of the vision model for one image.
 *
 * @param text   transcription, or the description when {@code noText} is set
 * @param noText true if the model reported that the image contains no meaningful text
 */
public record VisionResult(String text, boolean noText) {

    private static final Pattern THINK = Pattern.compile("(?s)<think>.*?</think>");
    private static final Pattern FENCE = Pattern.compile("(?s)```[a-zA-Z]*[ \\t]*\\r?\\n(.*?)(\\r?\\n)?```");
    private static final Pattern PREAMBLE = Pattern.compile(
            "(?i)^(here is|here's|here are|sure|certainly|of course|hier ist|hier sind|the (extracted |transcribed )?text)[^\\n]*:\\s*$");
    private static final Pattern NO_TEXT = Pattern.compile("(?is)^NO_TEXT\\s*:?\\s*(.*)$");

    /** Parses the raw model answer defensively (fences, preambles, think blocks, NO_TEXT marker). */
    public static VisionResult parse(String raw) {
        if (raw == null) {
            return new VisionResult("", false);
        }
        String text = THINK.matcher(raw).replaceAll("").strip();
        text = stripPreambleAndFences(text);

        Matcher noText = NO_TEXT.matcher(text);
        if (noText.matches()) {
            return new VisionResult(stripPreambleAndFences(noText.group(1).strip()), true);
        }
        return new VisionResult(text, false);
    }

    private static String stripPreambleAndFences(String text) {
        int firstNewline = text.indexOf('\n');
        if (firstNewline > 0 && PREAMBLE.matcher(text.substring(0, firstNewline).strip()).matches()) {
            text = text.substring(firstNewline + 1).strip();
        }
        if (text.startsWith("```")) {
            Matcher fence = FENCE.matcher(text);
            if (fence.find() && fence.start() == 0) {
                return fence.group(1).strip();
            }
        }
        return text;
    }
}
