package dev.rabauer.quanta.backend.resources;

import dev.rabauer.quanta.backend.services.ChatService;
import io.smallrye.mutiny.Multi;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.jboss.resteasy.reactive.RestStreamElementType;

import java.util.List;

@Path("/chat")
public class ChatResource {

    @Inject
    ChatService chatService;

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public ChatResponse chat(ChatRequest request) {
        return chatService.chat(request);
    }

    /**
     * Streams the assistant's answer token-by-token via Server-Sent Events. Retrieved sources for
     * the answer can be fetched afterwards from {@code GET /chat/stream/sources}.
     */
    @POST
    @Path("/stream")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.SERVER_SENT_EVENTS)
    @RestStreamElementType(MediaType.TEXT_PLAIN)
    public Multi<String> chatStream(ChatRequest request) {
        return chatService.chatStream(request);
    }

    @GET
    @Path("/stream/sources")
    @Produces(MediaType.APPLICATION_JSON)
    public List<SourceDto> lastStreamSources() {
        return chatService.getLastStreamSources();
    }
}
