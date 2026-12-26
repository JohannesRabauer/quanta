package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Edit;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Target;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.AnswerView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.CaseCheckView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.CaseDetail;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.CaseView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.Highlight;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.HistoryView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.ObligationView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.Overview;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.SortedView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.SourceView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.StatusView;
import dev.rabauer.quanta.backend.extraction.Extraction;
import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.services.Chunker;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.jboss.logging.Logger;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** Cases, their documents, and who owes what by when. */
@Path("/counterpart")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class CounterpartResource {

    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999.99");

    private static final int MAX_QUESTION_CHARS = 500;
    private static final Logger LOG = Logger.getLogger(CounterpartResource.class);

    @Inject
    CounterpartService service;

    @Inject
    CaseInsightService insights;

    @Inject
    ContractRepository contracts;

    @Inject
    CounterpartRepository repository;

    @Inject
    ExtractionRepository extractionRepository;

    public record CaseUpdate(String organisation, String title, boolean closed) {
    }

    /** {@code caseId} moves the document there; otherwise a title opens a new case; neither takes it out of all cases. */
    public record SortRequest(Long caseId, String organisation, String title) {
    }

    /** {@code doneOn} is the user's today when it is marked as done; without it the server's date is taken. */
    public record ObligationUpdate(Side side, String action, LocalDate due, ObligationStatus status, BigDecimal amount,
                                   String currency, LocalDate doneOn, LocalDate firstDue) {
    }

    public record AuthorUpdate(Boolean writtenByMe) {
    }

    public record Question(String question) {
    }

    public record MergeRequest(Long into) {
    }

    public record NewNote(NoteKind kind, LocalDate date, String text) {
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
            throw noSuchCase(id);
        }
        return new CaseDetail(summary, repository.documentsOf(id), repository.obligationsOfCase(id),
                repository.notesOf(id), repository.contact(id, service.names()).orElse(null));
    }

    /** How every organisation behaved so far: who wrote when, and which dates were kept. */
    @GET
    @Path("/history")
    public HistoryView history() {
        return new HistoryView(repository.cases(), repository.letters(),
                repository.history(List.of(ObligationStatus.CONFIRMED, ObligationStatus.DONE)));
    }

    /** Answers from the record of this case only; every point carries the passage that proves it. */
    @POST
    @Path("/cases/{id}/ask")
    public AnswerView ask(@PathParam("id") long id, Question question) {
        String text = required(question == null ? null : question.question(), "question");
        if (text.length() > MAX_QUESTION_CHARS) {
            throw new BadRequestException("the question is too long");
        }
        return withModel(() -> insights.ask(id, text)).orElseThrow(() -> noSuchCase(id));
    }

    /** Looks for questions the other side has not answered and for statements that do not fit together. */
    @POST
    @Path("/cases/{id}/check")
    @Consumes(MediaType.WILDCARD)
    public CaseCheckView check(@PathParam("id") long id) {
        return withModel(() -> insights.check(id)).orElseThrow(() -> noSuchCase(id));
    }

    /** All originals of the case with an index, to hand over to somebody else. */
    @GET
    @Path("/cases/{id}/bundle.zip")
    @Produces("application/zip")
    public Response bundle(@PathParam("id") long id) {
        CaseDetail c = getCase(id);
        String me = service.status().me();
        StreamingOutput zip = out -> CaseBundle.write(c, me, LocalDate.now(), out);
        return Response.ok(zip).header("Content-Disposition", "attachment; filename=\"case-" + id + ".zip\"").build();
    }

    private static <T> T withModel(Supplier<T> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            LOG.warn("The AI model could not read the case", e);
            throw new WebApplicationException(Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity("The AI model did not answer. Is it running?").type(MediaType.TEXT_PLAIN).build());
        }
    }

    private static NotFoundException noSuchCase(long id) {
        return new NotFoundException("No such case: " + id);
    }

    /** Moves everything into another case and removes this one. */
    @POST
    @Path("/cases/{id}/merge")
    public void merge(@PathParam("id") long id, MergeRequest request) {
        if (request == null || request.into() == null || request.into() == id) {
            throw new BadRequestException("another case is required");
        }
        if (!repository.merge(id, request.into(), Instant.now())) {
            throw new NotFoundException("No such case");
        }
    }

    @POST
    @Path("/cases/{id}/notes")
    public void addNote(@PathParam("id") long id, NewNote note) {
        if (note == null || note.kind() == null || note.date() == null) {
            throw new BadRequestException("kind and date are required");
        }
        repository.addNote(id, note.kind(), note.date(), required(note.text(), "text"), Instant.now())
                .orElseThrow(() -> new NotFoundException("No such case: " + id));
    }

    @DELETE
    @Path("/notes/{id}")
    public void deleteNote(@PathParam("id") long id) {
        if (!repository.deleteNote(id)) {
            throw new NotFoundException("No such note: " + id);
        }
    }

    @POST
    @Path("/cases/{id}/obligations")
    public ObligationView addObligation(@PathParam("id") long id, ObligationUpdate obligation) {
        return repository.addObligation(id, edit(obligation), Instant.now()).map(repository::findObligation)
                .orElseThrow(() -> new NotFoundException("No such case: " + id));
    }

    @DELETE
    @Path("/obligations/{id}")
    public void deleteObligation(@PathParam("id") long id) {
        if (!repository.deleteObligation(id)) {
            throw new NotFoundException("No obligation added by hand: " + id);
        }
    }

    @PUT
    @Path("/documents/author")
    public void setAuthor(@QueryParam("path") String path, AuthorUpdate update) {
        if (update == null || update.writtenByMe() == null) {
            throw new BadRequestException("writtenByMe is required");
        }
        if (!repository.setAuthor(required(path, "path"), update.writtenByMe())) {
            throw new NotFoundException("No such document");
        }
    }

    /** Confirmed deadlines and the last days to cancel a contract, for a calendar program, to download or subscribe to. */
    @GET
    @Path("/calendar.ics")
    @Produces("text/calendar;charset=UTF-8")
    public String calendar() {
        return CounterpartCalendar.of(repository.obligations(List.of(ObligationStatus.CONFIRMED)), contracts.active(), LocalDate.now(), Instant.now());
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
    public SortedView sort(@QueryParam("path") String path, SortRequest request) {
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
        return new SortedView(repository.caseOf(path));
    }

    @PUT
    @Path("/obligations/{id}")
    public ObligationView updateObligation(@PathParam("id") long id, ObligationUpdate update) {
        if (!repository.updateObligation(id, edit(update))) {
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
        List<Highlight> highlights = Stream.concat(
                repository.obligationsOfDocument(path).stream().flatMap(o -> highlight(text, o.quote(), o.id())),
                contracts.ofDocument(path).stream().flatMap(c -> c.quotes().stream().flatMap(q -> highlight(text, q, -c.id()))))
                .toList();
        return new SourceView(path, text, highlights);
    }

    private static Stream<Highlight> highlight(String text, String quote, long id) {
        return QuoteFinder.find(text, quote).stream().map(s -> new Highlight(id, s.start(), s.end()));
    }

    private static Edit edit(ObligationUpdate u) {
        if (u == null || u.side() == null || u.due() == null || u.status() == null) {
            throw new BadRequestException("side, due and status are required");
        }
        if (u.amount() != null && (u.amount().signum() < 0 || u.amount().compareTo(MAX_AMOUNT) > 0
                || u.currency() == null || !u.currency().matches("[A-Z]{3}"))) {
            throw new BadRequestException("an amount must be positive and needs a three-letter currency");
        }
        return new Edit(u.side(), required(u.action(), "action"), u.due(), u.status(), u.amount(),
                u.amount() == null ? null : u.currency(), u.doneOn() == null ? LocalDate.now() : u.doneOn(), u.firstDue());
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException(name + " must not be blank");
        }
        return value.strip();
    }
}
