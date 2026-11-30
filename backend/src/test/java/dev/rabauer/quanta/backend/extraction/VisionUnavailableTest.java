package dev.rabauer.quanta.backend.extraction;

import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.exception.ModelNotFoundException;
import jakarta.enterprise.event.Event;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class VisionUnavailableTest {

    @Test
    void classifiesModelServiceProblems() {
        assertTrue(VisionOcrService.isModelUnavailable(new ModelNotFoundException("model 'x' not found")));
        assertTrue(VisionOcrService.isModelUnavailable(new RuntimeException(new ConnectException("refused"))));
        assertTrue(VisionOcrService.isModelUnavailable(new RuntimeException(new RuntimeException(new UnknownHostException("ollama")))));
        assertTrue(VisionOcrService.isModelUnavailable(new RuntimeException(new HttpConnectTimeoutException("t"))));
        assertTrue(VisionOcrService.isModelUnavailable(new java.net.SocketTimeoutException("connect timed out")));
        assertTrue(VisionOcrService.isModelUnavailable(
                new dev.langchain4j.exception.TimeoutException("Connect timeout")));
        assertTrue(VisionOcrService.isModelUnavailable(new HttpException(503, "unavailable")));
    }

    @Test
    void doesNotClassifyFileProblems() {
        assertFalse(VisionOcrService.isModelUnavailable(new IllegalStateException("bad image")));
        assertFalse(VisionOcrService.isModelUnavailable(new java.net.SocketTimeoutException("Read timed out")));
        assertFalse(VisionOcrService.isModelUnavailable(
                new RuntimeException(new dev.langchain4j.exception.TimeoutException("t"))));
        assertFalse(VisionOcrService.isModelUnavailable(new HttpException(400, "bad request")));
        assertFalse(VisionOcrService.isModelUnavailable(new InvalidRequestException("nope")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void postponesVisionFilesButStillProcessesTextFiles(@TempDir Path dir) throws Exception {
        Path png1 = Files.writeString(dir.resolve("a.png"), "x");
        Path png2 = Files.writeString(dir.resolve("b.png"), "x");
        Path txt = Files.writeString(dir.resolve("c.txt"), "hello");
        png1.toFile().setLastModified(3_000_000_000L);
        png2.toFile().setLastModified(2_000_000_000L);
        txt.toFile().setLastModified(1_000_000_000L);

        ExtractionService service = new ExtractionService();
        service.config = mock(ExtractionConfig.class);
        when(service.config.enabled()).thenReturn(true);
        when(service.config.outputMode()).thenReturn(OutputMode.SIDECAR);
        when(service.config.mirrorPath()).thenReturn(Optional.empty());
        when(service.config.maxFileSizeMb()).thenReturn(200L);
        when(service.config.maxDeletionRatio()).thenReturn(0.5);
        service.repository = mock(ExtractionRepository.class);
        when(service.repository.listRefs()).thenReturn(List.of());
        service.writer = mock(OutputWriter.class);
        when(service.writer.inspect(any(), any()))
                .thenReturn(new OutputWriter.Inspection(OutputWriter.State.ABSENT, null, null));
        when(service.writer.write(any(), any(), any())).thenReturn("sha");
        service.extractor = mock(DocumentExtractor.class);
        when(service.extractor.extract(any(), eq(ExtractionRules.Kind.IMAGE)))
                .thenThrow(new VisionUnavailableException("model not found", null));
        when(service.extractor.extract(any(), eq(ExtractionRules.Kind.TIKA)))
                .thenReturn(new ExtractedDocument(List.of("hello"), ExtractionMethod.TIKA, null));
        service.runFinished = mock(Event.class);
        service.filesystemPathToWatch = dir.toString();

        RunSummary summary = service.run().orElseThrow();

        assertEquals(2, summary.postponed());
        assertEquals(0, summary.failed());
        assertEquals(1, summary.extracted());
        // vision tried only once, then skipped
        verify(service.extractor, times(1)).extract(any(), eq(ExtractionRules.Kind.IMAGE));
        verify(service.repository, never()).save(argThat(e -> e.status == ExtractionStatus.FAILED));
    }

    @Test
    @SuppressWarnings("unchecked")
    void singleUnavailableErrorAfterSuccessIsFileFailure_twoConsecutiveArePostponed(@TempDir Path dir) throws Exception {
        String[] names = {"a.png", "b.png", "c.png", "d.png", "e.png"};
        long ts = 5_000_000_000L;
        for (String n : names) {
            Files.writeString(dir.resolve(n), n); // distinct content
            dir.resolve(n).toFile().setLastModified(ts);
            ts -= 1_000_000_000L;
        }
        ExtractionService service = new ExtractionService();
        service.config = mock(ExtractionConfig.class);
        when(service.config.enabled()).thenReturn(true);
        when(service.config.outputMode()).thenReturn(OutputMode.SIDECAR);
        when(service.config.mirrorPath()).thenReturn(Optional.empty());
        when(service.config.maxFileSizeMb()).thenReturn(200L);
        when(service.config.maxDeletionRatio()).thenReturn(0.5);
        service.repository = mock(ExtractionRepository.class);
        when(service.repository.listRefs()).thenReturn(List.of());
        service.writer = mock(OutputWriter.class);
        when(service.writer.inspect(any(), any()))
                .thenReturn(new OutputWriter.Inspection(OutputWriter.State.ABSENT, null, null));
        when(service.writer.write(any(), any(), any())).thenReturn("sha");
        service.extractor = mock(DocumentExtractor.class);
        // order: a ok, b unavailable (-> FAILED), c unavailable (2nd in a row -> postpone), d, e postponed
        when(service.extractor.extract(any(), eq(ExtractionRules.Kind.IMAGE)))
                .thenReturn(new ExtractedDocument(List.of("text"), ExtractionMethod.VISION, "m"))
                .thenThrow(new VisionUnavailableException("500", null))
                .thenThrow(new VisionUnavailableException("500", null));
        service.runFinished = mock(Event.class);
        service.filesystemPathToWatch = dir.toString();

        RunSummary summary = service.run().orElseThrow();

        assertEquals(1, summary.extracted());
        assertEquals(1, summary.failed());
        assertEquals(3, summary.postponed());
        verify(service.extractor, times(3)).extract(any(), eq(ExtractionRules.Kind.IMAGE));
        verify(service.repository, times(1)).save(argThat(e -> e.status == ExtractionStatus.FAILED));
    }
}
