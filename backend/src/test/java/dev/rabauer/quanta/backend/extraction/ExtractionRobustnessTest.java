package dev.rabauer.quanta.backend.extraction;

import jakarta.enterprise.event.Event;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ExtractionRobustnessTest {

    private static final String LOOP = "vision model failed on this page: prediction aborted, token repeat limit reached";

    @SuppressWarnings("unchecked")
    private static ExtractionService service(Path dir, int maxFailures) throws IOException {
        ExtractionService service = new ExtractionService();
        service.config = mock(ExtractionConfig.class);
        when(service.config.enabled()).thenReturn(true);
        when(service.config.outputMode()).thenReturn(OutputMode.SIDECAR);
        when(service.config.mirrorPath()).thenReturn(Optional.empty());
        when(service.config.maxFileSizeMb()).thenReturn(200L);
        when(service.config.maxDeletionRatio()).thenReturn(0.5);
        when(service.config.visionMaxConsecutiveFailures()).thenReturn(maxFailures);
        service.repository = mock(ExtractionRepository.class);
        when(service.repository.listRefs()).thenReturn(List.of());
        service.writer = mock(OutputWriter.class);
        when(service.writer.inspect(any(), any()))
                .thenReturn(new OutputWriter.Inspection(OutputWriter.State.ABSENT, null, null));
        when(service.writer.write(any(), any(), any())).thenReturn("sha");
        service.extractor = mock(DocumentExtractor.class);
        service.runFinished = mock(Event.class);
        service.filesystemPathToWatch = dir.toString();
        return service;
    }

    private static void images(Path dir, int count) throws IOException {
        long ts = 5_000_000_000L;
        for (int i = 0; i < count; i++) {
            Path f = Files.writeString(dir.resolve("img" + i + ".png"), "content" + i);
            f.toFile().setLastModified(ts);
            ts -= 100_000_000L;
        }
    }

    private static ExtractedDocument ok() {
        return new ExtractedDocument(List.of("ok"), ExtractionMethod.VISION, "m");
    }

    @Test
    void singleLoopingFileIsFailedAndDoesNotPostponeTheRest(@TempDir Path dir) throws Exception {
        images(dir, 4);
        ExtractionService service = service(dir, 5);
        when(service.extractor.extract(any(), eq(ExtractionRules.Kind.IMAGE)))
                .thenReturn(ok())
                .thenThrow(new VisionModelErrorException(LOOP, null))
                .thenReturn(ok())
                .thenReturn(ok());

        RunSummary summary = service.run().orElseThrow();

        assertEquals(3, summary.extracted());
        assertEquals(1, summary.failed());
        assertEquals(0, summary.postponed());
        verify(service.repository, times(1)).save(argThat(
                e -> e.status == ExtractionStatus.FAILED && LOOP.equals(e.error)));
    }

    @Test
    void failuresInARowPostponeAfterThresholdButSuccessResetsTheCounter(@TempDir Path dir) throws Exception {
        images(dir, 8);
        ExtractionService service = service(dir, 3);
        VisionModelErrorException err = new VisionModelErrorException(LOOP, null);
        when(service.extractor.extract(any(), eq(ExtractionRules.Kind.IMAGE)))
                .thenThrow(err).thenThrow(err)   // 2 failures
                .thenReturn(ok())                // success resets the counter
                .thenThrow(err).thenThrow(err).thenThrow(err); // 3 in a row -> postpone the rest

        RunSummary summary = service.run().orElseThrow();

        assertEquals(1, summary.extracted());
        assertEquals(5, summary.failed());
        assertEquals(2, summary.postponed());
        verify(service.extractor, times(6)).extract(any(), eq(ExtractionRules.Kind.IMAGE));
    }

    @Test
    void thresholdZeroNeverPostpones(@TempDir Path dir) throws Exception {
        images(dir, 4);
        ExtractionService service = service(dir, 0);
        when(service.extractor.extract(any(), eq(ExtractionRules.Kind.IMAGE)))
                .thenThrow(new VisionModelErrorException(LOOP, null));

        RunSummary summary = service.run().orElseThrow();

        assertEquals(4, summary.failed());
        assertEquals(0, summary.postponed());
    }

    @Test
    void parallelRunExtractsOverlappingWithExactCounts(@TempDir Path dir) throws Exception {
        images(dir, 12);
        ExtractionService service = service(dir, 0);
        when(service.config.concurrency()).thenReturn(3);
        java.util.concurrent.atomic.AtomicInteger inFlight = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger maxInFlight = new java.util.concurrent.atomic.AtomicInteger();
        when(service.extractor.extract(any(), eq(ExtractionRules.Kind.IMAGE))).thenAnswer(inv -> {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            Thread.sleep(50);
            inFlight.decrementAndGet();
            return ok();
        });

        RunSummary summary = service.run().orElseThrow();

        assertEquals(12, summary.extracted());
        assertEquals(0, summary.failed());
        assertTrue(maxInFlight.get() > 1, "extraction should overlap, max in flight: " + maxInFlight.get());
        assertTrue(maxInFlight.get() <= 3);
        verify(service.repository, times(12)).save(any());
    }

    @Test
    void infrastructureErrorsAreRecognised() {
        assertTrue(ExtractionService.isInfrastructureError(
                "org.jooq.exception.DataAccessException: Error getting connection from data source"));
        assertTrue(ExtractionService.isInfrastructureError("java.lang.RuntimeException: org.postgresql.util.PSQLException: x"));
        assertTrue(ExtractionService.isInfrastructureError("java.net.SocketException: Connection reset"));
        assertFalse(ExtractionService.isInfrastructureError(LOOP));
        assertFalse(ExtractionService.isInfrastructureError("java.io.IOException: bad file"));
    }

    private static Extraction failedRow(Path file, String error) {
        Extraction row = new Extraction();
        row.sourcePath = file.toString();
        row.status = ExtractionStatus.FAILED;
        row.error = error;
        row.extractedAt = Instant.now(); // failed just now: normally not due for 24 h
        row.sourceLastModified = file.toFile().lastModified();
        return row;
    }

    @Test
    void failedRowWithDatabaseErrorIsRetriedNextRunOthersAreNot(@TempDir Path dir) throws Exception {
        Path infra = Files.writeString(dir.resolve("infra.txt"), "one").toAbsolutePath().normalize();
        Path plain = Files.writeString(dir.resolve("plain.txt"), "two").toAbsolutePath().normalize();
        ExtractionService service = service(dir, 5);
        when(service.repository.findById(infra.toString())).thenReturn(failedRow(infra,
                "org.jooq.exception.DataAccessException: Error getting connection from data source"));
        when(service.repository.findById(plain.toString())).thenReturn(failedRow(plain, "java.io.IOException: bad file"));
        when(service.extractor.extract(any(), eq(ExtractionRules.Kind.TIKA)))
                .thenReturn(new ExtractedDocument(List.of("text"), ExtractionMethod.TIKA, null));

        RunSummary summary = service.run().orElseThrow();

        assertEquals(1, summary.extracted());   // infra.txt re-extracted
        assertEquals(1, summary.unchanged());   // plain.txt waits for its 24 h
        verify(service.extractor, times(1)).extract(any(), eq(ExtractionRules.Kind.TIKA));
    }

    @Test
    void databaseFailureWhileProcessingIsRecordedAsRetryable(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("a.txt"), "x");
        ExtractionService service = service(dir, 5);
        when(service.extractor.extract(any(), eq(ExtractionRules.Kind.TIKA)))
                .thenThrow(new org.jooq.exception.DataAccessException("Error getting connection from data source",
                        new java.sql.SQLException("Connection reset")));

        RunSummary summary = service.run().orElseThrow();

        assertEquals(1, summary.failed());
        verify(service.repository).save(argThat(e -> e.status == ExtractionStatus.FAILED
                && ExtractionService.isInfrastructureError(e.error)));
    }
}
