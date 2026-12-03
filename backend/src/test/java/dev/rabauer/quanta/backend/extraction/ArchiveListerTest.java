package dev.rabauer.quanta.backend.extraction;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.Charset;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArchiveListerTest {

    @TempDir
    Path tmp;

    private Path zip(String name, Charset charset, String... entries) throws Exception {
        Path zip = tmp.resolve(name);
        try (OutputStream out = Files.newOutputStream(zip); ZipOutputStream z = new ZipOutputStream(out, charset)) {
            for (String entry : entries) {
                z.putNextEntry(new ZipEntry(entry));
                if (!entry.endsWith("/")) {
                    z.write("hello world".getBytes());
                }
                z.closeEntry();
            }
        }
        return zip;
    }

    @Test
    void listsFilesWithSizesButNothingElse() throws Exception {
        Path zip = zip("scans.zip", java.nio.charset.StandardCharsets.UTF_8,
                "rechnung/", "rechnung/Steuerbescheid 2019.pdf", "foto.jpg");

        ExtractedDocument doc = new ArchiveLister().list(zip);

        assertEquals(ExtractionMethod.ARCHIVE_LISTING, doc.method());
        assertEquals("archive-listing", doc.method().label());
        String body = doc.body();
        assertTrue(body.contains("with 2 files"), body);
        assertTrue(body.contains("- rechnung/Steuerbescheid 2019.pdf (11 B)"), body);
        assertTrue(body.contains("- foto.jpg"), body);
        assertFalse(body.contains("hello world"), "contents must not be extracted");
        assertFalse(body.contains("- rechnung/\n"), "directories are not listed on their own");
    }

    @Test
    void readsLegacyCodePageNames() throws Exception {
        Path zip = zip("alt.zip", Charset.forName("windows-1252"), "Gutschrift Müller.txt");

        String body = new ArchiveLister().list(zip).body();

        assertTrue(body.contains("Gutschrift Müller.txt"), body);
    }

    @Test
    void capsVeryLargeListings() throws Exception {
        String[] names = new String[ArchiveLister.MAX_ENTRIES + 5];
        for (int i = 0; i < names.length; i++) {
            names[i] = "f" + i + ".txt";
        }
        String body = new ArchiveLister().list(zip("big.zip", java.nio.charset.StandardCharsets.UTF_8, names)).body();

        assertTrue(body.contains("… and 5 more files"), body);
    }

    @Test
    void rejectsFilesThatAreNotZip() throws Exception {
        Path notZip = Files.writeString(tmp.resolve("fake.zip"), "this is not a zip");
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class, () -> new ArchiveLister().list(notZip));
    }
}
