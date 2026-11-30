package dev.rabauer.quanta.backend.extraction;

import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ExtractionResourceTest {

    @Test
    void parseStatuses_acceptsCommaSeparatedCaseInsensitiveList() {
        assertEquals(EnumSet.of(ExtractionStatus.FAILED, ExtractionStatus.CONFLICT),
                ExtractionResource.parseStatuses(" failed , CONFLICT,,"));
    }

    @Test
    void parseStatuses_rejectsUnknownOrEmpty() {
        assertThrows(BadRequestException.class, () -> ExtractionResource.parseStatuses("DONE,NOPE"));
        assertThrows(BadRequestException.class, () -> ExtractionResource.parseStatuses(" , "));
    }
}
