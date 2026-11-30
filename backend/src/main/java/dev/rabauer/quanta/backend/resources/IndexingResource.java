package dev.rabauer.quanta.backend.resources;

import dev.rabauer.quanta.backend.services.IndexingService;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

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
}
