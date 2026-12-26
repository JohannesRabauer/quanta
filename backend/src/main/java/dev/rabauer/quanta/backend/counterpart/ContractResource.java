package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.ContractFinder.Every;
import dev.rabauer.quanta.backend.counterpart.ContractRepository.Contract;
import dev.rabauer.quanta.backend.counterpart.ContractRepository.Edit;
import dev.rabauer.quanta.backend.counterpart.ContractTerms.CancelTo;
import dev.rabauer.quanta.backend.counterpart.ContractTerms.Continuation;
import dev.rabauer.quanta.backend.counterpart.ContractTerms.Outlook;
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
import jakarta.ws.rs.core.MediaType;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.List;

/** The contract radar: running contracts and the last day to cancel each of them. */
@Path("/counterpart/contracts")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class ContractResource {

    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999.99");
    private static final int MAX_YEARS = 100;

    @Inject
    ContractRepository repository;

    /** The terms as stored, and what follows from them on the given day. Periods are ISO 8601, for example "P3M". */
    public record ContractView(long id, String path, Long caseId, String organisation, String name, LocalDate startsOn,
                               LocalDate endsOn, String term, String notice, String renewal, Continuation continuation,
                               CancelTo cancelTo, BigDecimal amount, String currency, Every every, List<String> quotes,
                               ContractStatus status, LocalDate cancelledOn, Outlook outlook) {

        static ContractView of(Contract c, LocalDate today) {
            ContractTerms t = c.terms();
            return new ContractView(c.id(), c.path(), c.caseId(), c.organisation(), c.name(), t.startsOn(), t.endsOn(),
                    text(t.term()), text(t.notice()), text(t.renewal()), t.continuation(), t.cancelTo(), c.amount(), c.currency(),
                    c.every(), c.quotes(), c.status(), c.cancelledOn(),
                    // once cancelled, the end stays what it was on that day
                    t.outlook(c.cancelledOn() != null ? c.cancelledOn() : today));
        }

        private static String text(Period p) {
            return p == null ? null : p.toString();
        }
    }

    public record ContractUpdate(String organisation, String name, LocalDate startsOn, LocalDate endsOn, String term,
                                 String notice, String renewal, Continuation continuation, CancelTo cancelTo,
                                 BigDecimal amount, String currency, Every every, ContractStatus status, LocalDate cancelledOn) {
    }

    /** @param today the user's day; the server may be in another time zone */
    @GET
    public List<ContractView> all(@QueryParam("today") String today) {
        LocalDate day = day(today);
        return repository.active().stream().map(c -> ContractView.of(c, day)).toList();
    }

    @POST
    public ContractView add(@QueryParam("today") String today, ContractUpdate contract) {
        return view(repository.add(edit(contract), Instant.now()), day(today));
    }

    @PUT
    @Path("/{id}")
    public ContractView update(@PathParam("id") long id, @QueryParam("today") String today, ContractUpdate contract) {
        LocalDate day = day(today);
        if (!repository.update(id, edit(contract))) {
            throw new NotFoundException("No such contract: " + id);
        }
        return view(id, day);
    }

    @DELETE
    @Path("/{id}")
    public void delete(@PathParam("id") long id) {
        if (!repository.delete(id)) {
            throw new NotFoundException("No contract added by hand: " + id);
        }
    }

    private ContractView view(long id, LocalDate today) {
        return repository.find(id).map(c -> ContractView.of(c, today)).orElseThrow(NotFoundException::new);
    }

    private static Edit edit(ContractUpdate u) {
        if (u == null || isBlank(u.organisation()) || isBlank(u.name()) || u.continuation() == null || u.status() == null) {
            throw new BadRequestException("organisation, name, continuation and status are required");
        }
        Period renewal = period(u.renewal());
        if (u.continuation() == Continuation.RENEWS && (renewal == null || renewal.isZero())) {
            throw new BadRequestException("say by how much the contract is renewed");
        }
        if (u.startsOn() != null && u.endsOn() != null && u.endsOn().isBefore(u.startsOn())) {
            throw new BadRequestException("the contract cannot end before it starts");
        }
        if (u.amount() != null && (u.amount().signum() < 0 || u.amount().compareTo(MAX_AMOUNT) > 0
                || u.currency() == null || !u.currency().matches("[A-Z]{3}") || u.every() == null)) {
            throw new BadRequestException("an amount must be positive and needs a currency and an interval");
        }
        boolean priced = u.amount() != null;
        return new Edit(u.organisation().strip(), u.name().strip(), new ContractTerms(u.startsOn(), u.endsOn(), period(u.term()),
                period(u.notice()), u.continuation() == Continuation.RENEWS ? renewal : null, u.continuation(),
                u.cancelTo() == null ? CancelTo.ANY_DAY : u.cancelTo()), u.amount(), priced ? u.currency() : null,
                priced ? u.every() : null, u.status(),
                u.status() != ContractStatus.CANCELLED ? null : u.cancelledOn() == null ? LocalDate.now() : u.cancelledOn());
    }

    private static Period period(String value) {
        if (isBlank(value)) {
            return null;
        }
        try {
            Period p = Period.parse(value);
            if (p.isNegative() || p.toTotalMonths() > 12 * MAX_YEARS || p.getDays() > 366 * MAX_YEARS) {
                throw new BadRequestException("not a usable period: " + value);
            }
            return p;
        } catch (DateTimeException e) {
            throw new BadRequestException("not a period: " + value);
        }
    }

    private static LocalDate day(String value) {
        try {
            return isBlank(value) ? LocalDate.now() : LocalDate.parse(value);
        } catch (DateTimeException e) {
            throw new BadRequestException("not a date: " + value);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
