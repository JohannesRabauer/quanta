package dev.rabauer.quanta.backend.extraction;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrontMatterTest {

    private final FrontMatter frontMatter = new FrontMatter("invoices/2024/scan.pdf", "abc123", "vision",
            "qwen3-vl:4b-instruct", Instant.parse("2026-11-30T12:00:00Z"));

    @Test
    void rendersExactFormat() {
        assertEquals("""
                ---
                quanta-source: invoices/2024/scan.pdf
                quanta-source-sha256: abc123
                quanta-method: vision
                quanta-model: qwen3-vl:4b-instruct
                quanta-extracted-at: 2026-11-30T12:00:00Z
                ---
                """, frontMatter.render());
    }

    @Test
    void omitsModelWhenNull() {
        String text = new FrontMatter("a.docx", "h", "tika", null, Instant.parse("2026-11-30T12:00:00Z")).render();
        assertTrue(!text.contains("quanta-model"));
    }

    @Test
    void roundTripsWithBody() {
        String body = "<!-- page 1 -->\nHallo: Welt\n<!-- page 2 -->\n---\nnoch mehr\n";
        var parsed = FrontMatter.parse(frontMatter.render(body)).orElseThrow();
        assertEquals(frontMatter, parsed.frontMatter());
        assertEquals(body, parsed.body());
    }

    @Test
    void parsesCrLfAndEmptyBody() {
        String content = frontMatter.render().replace("\n", "\r\n");
        var parsed = FrontMatter.parse(content).orElseThrow();
        assertEquals("invoices/2024/scan.pdf", parsed.frontMatter().source());
        assertEquals("", parsed.body());
    }

    @Test
    void rejectsFilesWithoutQuantaFrontMatter() {
        assertTrue(FrontMatter.parse("just text").isEmpty());
        assertTrue(FrontMatter.parse("---\ntitle: x\n---\nbody").isEmpty());
        assertTrue(FrontMatter.parse("---\nquanta-source: x\nno closing").isEmpty());
        assertTrue(FrontMatter.parse(null).isEmpty());
    }
}
