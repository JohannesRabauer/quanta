package dev.rabauer.quanta.backend.extraction;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("/extraction")
public class ExtractionResource {

    @Inject
    ExtractionService extractionService;

    @POST
    @Path("/run")
    @Produces(MediaType.APPLICATION_JSON)
    public Response run() {
        if (extractionService.startAsync()) {
            return Response.accepted().build();
        }
        String reason = extractionService.isEnabled() ? "An extraction run is already in progress"
                : "Extraction is disabled (quanta.extraction.enabled=false)";
        return Response.status(Response.Status.CONFLICT).entity(reason).type(MediaType.TEXT_PLAIN).build();
    }

    @GET
    @Path("/status")
    @Produces(MediaType.APPLICATION_JSON)
    public ExtractionStatusView status() {
        return extractionService.status();
    }
}
