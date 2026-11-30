package dev.rabauer.quanta.backend.extraction;

import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Path("/extraction")
public class ExtractionResource {

    static final int MAX_LIST_LIMIT = 1000;

    @Inject
    ExtractionService extractionService;

    @Inject
    ExtractionRepository extractionRepository;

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

    /**
     * Extraction rows with the given statuses (comma-separated, default {@code FAILED,CONFLICT}), without text,
     * newest first.
     */
    @GET
    @Path("/files")
    @Produces(MediaType.APPLICATION_JSON)
    public List<ExtractionListItem> files(@QueryParam("status") @DefaultValue("FAILED,CONFLICT") String status,
                                          @QueryParam("limit") @DefaultValue("200") int limit) {
        if (limit < 1 || limit > MAX_LIST_LIMIT) {
            throw new BadRequestException("limit must be between 1 and " + MAX_LIST_LIMIT);
        }
        return extractionRepository.listByStatus(parseStatuses(status), limit);
    }

    /** One extraction row including the extracted text. */
    @GET
    @Path("/file")
    @Produces(MediaType.APPLICATION_JSON)
    public ExtractionDetail file(@QueryParam("path") String path) {
        if (path == null || path.isBlank()) {
            throw new BadRequestException("path must not be blank");
        }
        Extraction extraction = extractionRepository.findById(path.trim());
        if (extraction == null) {
            throw new NotFoundException("No extraction found for path: " + path.trim());
        }
        return ExtractionDetail.of(extraction);
    }

    static Set<ExtractionStatus> parseStatuses(String value) {
        Set<ExtractionStatus> statuses = EnumSet.noneOf(ExtractionStatus.class);
        for (String part : value.split(",")) {
            String name = part.trim().toUpperCase(Locale.ROOT);
            if (name.isEmpty()) {
                continue;
            }
            try {
                statuses.add(ExtractionStatus.valueOf(name));
            } catch (IllegalArgumentException e) {
                throw new BadRequestException("Unknown status: " + part.trim());
            }
        }
        if (statuses.isEmpty()) {
            throw new BadRequestException("status must not be blank");
        }
        return statuses;
    }
}
