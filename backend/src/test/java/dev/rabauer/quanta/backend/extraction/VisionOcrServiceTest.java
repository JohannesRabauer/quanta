package dev.rabauer.quanta.backend.extraction;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.InternalServerException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.ollama.OllamaChatRequestParameters;
import dev.langchain4j.model.output.FinishReason;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.awt.image.BufferedImage;
import java.net.ConnectException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class VisionOcrServiceTest {

    private static final String LOOP_BODY = "{\"error\":\"prediction aborted, token repeat limit reached\"}";
    private static final BufferedImage IMAGE = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);

    @Test
    void blankAnswerFailsTheFile() {
        VisionEmptyResultException e = assertThrows(VisionEmptyResultException.class,
                () -> VisionOcrService.toResult("  \n ", FinishReason.STOP));
        assertEquals("vision model returned no text", e.toString());
        assertFalse(VisionOcrService.isModelUnavailable(e));
        assertThrows(VisionEmptyResultException.class, () -> VisionOcrService.toResult(null, FinishReason.STOP));
        assertThrows(VisionEmptyResultException.class,
                () -> VisionOcrService.toResult("<think>x</think>", FinishReason.LENGTH));
    }

    @Test
    void truncatedAnswerIsKeptAndMarked() {
        VisionResult r = VisionOcrService.toResult("Seite eins", FinishReason.LENGTH);
        assertEquals("Seite eins\n[truncated]", r.text());
    }

    @Test
    void normalAnswerAndNoTextDescriptionAreFine() {
        assertEquals("Hallo", VisionOcrService.toResult("Hallo", FinishReason.STOP).text());
        VisionResult d = VisionOcrService.toResult("NO_TEXT: Ein Hund.", null);
        assertTrue(d.noText());
        assertEquals("Ein Hund.", d.text());
    }

    private static RuntimeException loopError() {
        return new InternalServerException(LOOP_BODY, new HttpException(500, LOOP_BODY));
    }

    @Test
    void repeatLimitErrorIsAFileProblemNotAnOutage() {
        RuntimeException e = loopError();
        assertTrue(VisionOcrService.isLoopingOutput(e));
        assertTrue(VisionOcrService.isModelError(e));
        assertFalse(VisionOcrService.isModelUnavailable(e));
        assertInstanceOf(VisionModelErrorException.class, VisionOcrService.translate(e));
        // other 500s with a model error body are file problems as well
        RuntimeException other = new HttpException(500, "{\"error\":\"image decode failed\"}");
        assertTrue(VisionOcrService.isModelError(other));
        assertFalse(VisionOcrService.isModelUnavailable(other));
        assertFalse(VisionOcrService.isLoopingOutput(other));
    }

    @Test
    void realOutagesStayUnavailable() {
        assertTrue(VisionOcrService.isModelUnavailable(new HttpException(503, "{\"error\":\"overloaded\"}")));
        assertTrue(VisionOcrService.isModelUnavailable(new HttpException(502, "bad gateway")));
        assertTrue(VisionOcrService.isModelUnavailable(new HttpException(500, "<html>proxy error</html>")));
        assertTrue(VisionOcrService.isModelUnavailable(new InternalServerException("boom")));
        assertTrue(VisionOcrService.isModelUnavailable(
                new HttpException(500, "{\"error\":\"llama runner process has terminated\"}")));
        assertTrue(VisionOcrService.isModelUnavailable(
                new HttpException(500, "{\"error\":\"unable to load model: /root/.ollama/x\"}")));
        assertTrue(VisionOcrService.isModelUnavailable(new RuntimeException(new ConnectException("refused"))));
        assertInstanceOf(VisionUnavailableException.class, VisionOcrService.translate(new HttpException(503, "x")));
    }

    private static VisionOcrService service(ChatModel model, String provider) {
        VisionOcrService service = new VisionOcrService();
        service.chatModel = model;
        service.provider = provider;
        service.config = mock(ExtractionConfig.class);
        when(service.config.visionRetryRepeatPenalty()).thenReturn(1.3);
        when(service.config.visionRetryTemperature()).thenReturn(0.3);
        return service;
    }

    @Test
    void loopingPageIsRetriedOnceWithAntiLoopOptions() throws Exception {
        ChatModel model = mock(ChatModel.class);
        when(model.chat(any(UserMessage.class))).thenThrow(loopError());
        when(model.chat(any(ChatRequest.class))).thenReturn(ChatResponse.builder()
                .aiMessage(AiMessage.from("Hallo Welt")).finishReason(FinishReason.STOP).build());

        VisionResult result = service(model, "ollama").recognize(IMAGE);

        assertEquals("Hallo Welt", result.text());
        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(model, times(1)).chat(captor.capture());
        OllamaChatRequestParameters p = assertInstanceOf(OllamaChatRequestParameters.class,
                captor.getValue().parameters());
        assertEquals(1.3, p.repeatPenalty());
        assertEquals(0.3, p.temperature());
    }

    @Test
    void stillLoopingAfterRetryIsAFileFailure() {
        ChatModel model = mock(ChatModel.class);
        when(model.chat(any(UserMessage.class))).thenThrow(loopError());
        when(model.chat(any(ChatRequest.class))).thenThrow(loopError());

        VisionModelErrorException e = assertThrows(VisionModelErrorException.class,
                () -> service(model, "ollama").recognize(IMAGE));
        assertTrue(e.getMessage().contains("repeat"));
        verify(model, times(1)).chat(any(UserMessage.class));
        verify(model, times(1)).chat(any(ChatRequest.class));
    }

    @Test
    void nonOllamaProviderDoesNotRetryWithOllamaOptions() {
        ChatModel model = mock(ChatModel.class);
        when(model.chat(any(UserMessage.class))).thenThrow(loopError());

        assertThrows(VisionModelErrorException.class, () -> service(model, "openai").recognize(IMAGE));
        verify(model, never()).chat(any(ChatRequest.class));
    }

    @Test
    void outageIsNotRetriedAndBecomesUnavailable() {
        ChatModel model = mock(ChatModel.class);
        when(model.chat(any(UserMessage.class))).thenThrow(new RuntimeException(new ConnectException("refused")));

        assertThrows(VisionUnavailableException.class, () -> service(model, "ollama").recognize(IMAGE));
        verify(model, never()).chat(any(ChatRequest.class));
    }
}
