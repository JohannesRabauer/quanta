package dev.rabauer.quanta.backend.storage;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class TagListsTest {

    @Test
    void parse_splitsTrimsAndDropsEmptyItems() {
        assertEquals(List.of("a", "b"), TagLists.parse(" a , b ,, "));
        assertEquals(List.of(), TagLists.parse(null));
        assertEquals(List.of(), TagLists.parse("  "));
    }

    @Test
    void normalize_dedupesAndReturnsNullWhenEmpty() {
        assertEquals("a, b", TagLists.normalize("a, b, a"));
        assertNull(TagLists.normalize(" , "));
    }

    @Test
    void clean_lowerCasesDedupesStripsDecorationAndLimits() {
        List<String> cleaned = TagLists.clean(
                java.util.Arrays.asList("#Starship", "starship", " \"Crew, Size\" ", null, "", "Engines", "Hull", "Drive"), 4, true);

        assertEquals(List.of("starship", "crew size", "engines", "hull"), cleaned);
    }

    @Test
    void clean_canKeepCase() {
        assertEquals(List.of("Space Law", "Ship Design"), TagLists.clean(List.of("Space Law", "space law", "Ship Design"), 5, false));
    }

    @Test
    void fileNames() {
        assertEquals("a.pdf", FileNames.of("/x/y/a.pdf"));
        assertEquals("", FileNames.of(null));
        assertEquals("pdf", FileNames.extension("/x/a.PDF".toLowerCase()));
        assertEquals("", FileNames.extension("/x/noext"));
    }
}
