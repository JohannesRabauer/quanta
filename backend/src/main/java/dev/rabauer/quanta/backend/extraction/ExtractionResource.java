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

import jakarta.ws.rs.Consumes;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Set;

@Path("/extraction")
public class ExtractionResource {

    static final int MAX_LIST_LIMIT = 1000;

    @Inject
    ExtractionService extractionService;

    @Inject
    ExtractionRepository extractionRepository;

    @Inject
    dev.rabauer.quanta.backend.services.IndexingService indexingService;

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

    /** Body of {@code POST /extraction/unlock}. {@code toString} hides the password so it can never end up in a log. */
    public record UnlockRequest(String path, String password) {
        @Override
        public String toString() {
            return "UnlockRequest[path=" + path + ", password=***]";
        }
    }

    /**
     * Extracts one password-protected PDF with a password typed in by the user. The password is only used for this
     * call: it is not stored, not logged and not kept in the database (the POST body keeps it out of URLs).
     * On success the text is saved like any other extraction and indexing is started.
     */
    @POST
    @Path("/unlock")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response unlock(UnlockRequest request) {
        if (request == null || request.path() == null || request.path().isBlank()
                || request.password() == null || request.password().isEmpty()) {
            throw new BadRequestException("path and password are required");
        }
        String path = request.path().trim();
        try {
            extractionService.unlock(path, request.password());
        } catch (InvalidPasswordException e) {
            return Response.status(422).entity("The password is wrong. Nothing was changed.")
                    .type(MediaType.TEXT_PLAIN).header("Cache-Control", "no-store").build();
        } catch (NoSuchElementException | NoSuchFileException e) {
            throw new NotFoundException("No extraction found for path: " + path);
        } catch (IllegalStateException e) {
            return Response.status(Response.Status.CONFLICT).entity(e.getMessage()).type(MediaType.TEXT_PLAIN).build();
        } catch (IOException e) {
            // never echo e.getMessage(): keep the response free of anything derived from the request
            return Response.serverError().entity("Could not extract the file: " + e.getClass().getSimpleName())
                    .type(MediaType.TEXT_PLAIN).build();
        }
        try {
            indexingService.startAsync(false);
        } catch (RuntimeException ignored) {
            // indexing also runs after the next extraction run
        }
        return Response.ok(ExtractionDetail.of(extractionRepository.findById(path)))
                .header("Cache-Control", "no-store").build();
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
