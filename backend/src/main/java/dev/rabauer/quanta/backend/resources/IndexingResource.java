package dev.rabauer.quanta.backend.resources;

import dev.rabauer.quanta.backend.services.IndexingService;
import jakarta.inject.Inject;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** Progress of the indexing stage (summary, tags, embeddings), which runs after every extraction run. */
@Path("/indexing")
public class IndexingResource {

    @Inject
    IndexingService indexingService;

    @GET
    @Path("/status")
    @Produces(MediaType.APPLICATION_JSON)
    public IndexingService.StatusView status() {
        return indexingService.status();
    }

    /**
     * Starts an indexing run in the background (202). With {@code force=true} every file is indexed again, e.g.
     * after changing models or prompts. 409 if a run is already in progress or indexing is disabled.
     */
    @POST
    @Path("/run")
    @Produces(MediaType.APPLICATION_JSON)
    public Response run(@QueryParam("force") @DefaultValue("false") boolean force) {
        if (indexingService.startAsync(force)) {
            return Response.accepted().build();
        }
        return Response.status(Response.Status.CONFLICT)
                .entity("An indexing run is already in progress, or indexing is disabled")
                .type(MediaType.TEXT_PLAIN).build();
    }
}
