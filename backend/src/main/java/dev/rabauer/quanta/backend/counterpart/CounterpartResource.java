package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Target;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.CaseDetail;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.CaseView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.Highlight;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.ObligationView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.Overview;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.SourceView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.StatusView;
import dev.rabauer.quanta.backend.extraction.Extraction;
import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.services.Chunker;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Cases, their documents, and who owes what by when. */
@Path("/counterpart")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class CounterpartResource {

    @Inject
    CounterpartService service;

    @Inject
    CounterpartRepository repository;

    @Inject
    ExtractionRepository extractionRepository;

    public record CaseUpdate(String organisation, String title, boolean closed) {
    }

    /** {@code caseId} moves the document there; otherwise a title opens a new case; neither takes it out of all cases. */
    public record SortRequest(Long caseId, String organisation, String title) {
    }

    public record ObligationUpdate(Side side, String action, LocalDate due, ObligationStatus status) {
    }

    @GET
    @Path("/status")
    public StatusView status() {
        return service.status();
    }

    /** Starts a run in the background (202); 409 if one is in progress or Counterpart is not switched on or set up. */
    @POST
    @Path("/run")
    @Consumes(MediaType.WILDCARD)
    public Response run() {
        if (service.startAsync()) {
            return Response.accepted().build();
        }
        return Response.status(Response.Status.CONFLICT)
                .entity("A Counterpart run is already in progress, or Counterpart is not switched on")
                .type(MediaType.TEXT_PLAIN).build();
    }

    @GET
    @Path("/overview")
    public Overview overview() {
        return new Overview(repository.obligations(List.of(ObligationStatus.SUGGESTED, ObligationStatus.CONFIRMED)),
                repository.cases(), repository.documentsOf(null));
    }

    @GET
    @Path("/cases/{id}")
    public CaseDetail getCase(@PathParam("id") long id) {
        CaseView summary = repository.findCase(id);
        if (summary == null) {
            throw new NotFoundException("No such case: " + id);
        }
        return new CaseDetail(summary, repository.documentsOf(id), repository.obligationsOfCase(id));
    }

    @PUT
    @Path("/cases/{id}")
    public CaseView updateCase(@PathParam("id") long id, CaseUpdate update) {
        if (update == null) {
            throw new BadRequestException("a case is required");
        }
        String organisation = required(update.organisation(), "organisation");
        String title = required(update.title(), "title");
        if (!repository.updateCase(id, organisation, title, update.closed(), Instant.now())) {
            throw new NotFoundException("No such case: " + id);
        }
        return repository.findCase(id);
    }

    @PUT
    @Path("/documents/case")
    public void sort(@QueryParam("path") String path, SortRequest request) {
        required(path, "path");
        if (request == null) {
            throw new BadRequestException("a target is required");
        }
        Target target = Target.NONE;
        if (request.caseId() != null) {
            target = new Target(request.caseId(), null, null);
        } else if (request.title() != null || request.organisation() != null) {
            target = new Target(null, required(request.organisation(), "organisation"), required(request.title(), "title"));
        }
        if (!repository.sort(path, target, Instant.now())) {
            throw new NotFoundException("No such document or case");
        }
    }

    @PUT
    @Path("/obligations/{id}")
    public ObligationView updateObligation(@PathParam("id") long id, ObligationUpdate update) {
        if (update == null || update.side() == null || update.due() == null || update.status() == null) {
            throw new BadRequestException("side, due and status are required");
        }
        if (!repository.updateObligation(id, update.side(), required(update.action(), "action"), update.due(), update.status())) {
            throw new NotFoundException("No such obligation: " + id);
        }
        return repository.findObligation(id);
    }

    /** The document's text with the position of every quote. */
    @GET
    @Path("/source")
    public SourceView source(@QueryParam("path") String path) {
        Extraction extraction = extractionRepository.findById(required(path, "path"));
        if (extraction == null || extraction.text == null) {
            throw new NotFoundException("The text of this document is no longer available");
        }
        String text = Chunker.stripPageMarkers(extraction.text).strip();
        List<Highlight> highlights = repository.obligationsOfDocument(path).stream()
                .flatMap(o -> QuoteFinder.find(text, o.quote()).stream().map(s -> new Highlight(o.id(), s.start(), s.end())))
                .toList();
        return new SourceView(path, text, highlights);
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException(name + " must not be blank");
        }
        return value.strip();
    }
}
