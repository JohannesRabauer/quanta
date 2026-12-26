package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.ContractFinder.Every;
import dev.rabauer.quanta.backend.counterpart.ContractFinder.Found;
import dev.rabauer.quanta.backend.jooq.tables.records.CounterpartContractRecord;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.impl.DSL;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static dev.rabauer.quanta.backend.jooq.Tables.COUNTERPART_CONTRACT;
import static dev.rabauer.quanta.backend.jooq.Tables.COUNTERPART_DOCUMENT;

@ApplicationScoped
public class ContractRepository {

    private static final String QUOTE_SEPARATOR = "\f";
    private static final int MAX_NAME_CHARS = 300;

    @Inject
    DSLContext dsl;

    /** A stored contract; {@code path} is null if the user added it, {@code caseId} is the case of its document. */
    public record Contract(long id, String path, Long caseId, String organisation, String name, ContractTerms terms,
                           BigDecimal amount, String currency, Every every, List<String> quotes, ContractStatus status,
                           LocalDate cancelledOn) {
    }

    /** What the user can set; amount, currency and interval are all null or all set. */
    public record Edit(String organisation, String name, ContractTerms terms, BigDecimal amount, String currency,
                       Every every, ContractStatus status, LocalDate cancelledOn) {
    }

    /**
     * Replaces the suggestion of a document. A document the user has decided on gets no new one, and neither does a
     * second document of the same case that only repeats the terms of a known contract.
     */
    @Transactional
    public void store(String path, Optional<Found> found, Instant now) {
        dsl.deleteFrom(COUNTERPART_CONTRACT).where(COUNTERPART_CONTRACT.SOURCE_PATH.eq(path))
                .and(COUNTERPART_CONTRACT.STATUS.eq(ContractStatus.SUGGESTED)).execute();
        if (found.isEmpty() || dsl.fetchExists(COUNTERPART_CONTRACT, COUNTERPART_CONTRACT.SOURCE_PATH.eq(path))) {
            return;
        }
        Found f = found.get();
        Long caseId = dsl.select(COUNTERPART_DOCUMENT.CASE_ID).from(COUNTERPART_DOCUMENT)
                .where(COUNTERPART_DOCUMENT.SOURCE_PATH.eq(path)).fetchOne(COUNTERPART_DOCUMENT.CASE_ID);
        if (caseId != null && contracts(COUNTERPART_DOCUMENT.CASE_ID.eq(caseId)).stream()
                .anyMatch(c -> sameTerms(c.terms(), f.terms()))) {
            return;
        }
        var row = dsl.newRecord(COUNTERPART_CONTRACT);
        row.setSourcePath(path);
        row.setQuotes(String.join(QUOTE_SEPARATOR, f.quotes()));
        row.setCreatedAt(now);
        fill(row, new Edit(f.organisation(), f.name(), f.terms(), f.price() == null ? null : f.price().amount(),
                f.price() == null ? null : f.price().currency(), f.every(), ContractStatus.SUGGESTED, null));
        row.insert();
    }

    private static boolean sameTerms(ContractTerms a, ContractTerms b) {
        return Objects.equals(a.term(), b.term()) && Objects.equals(a.notice(), b.notice()) && Objects.equals(a.renewal(), b.renewal())
                && (b.startsOn() == null || Objects.equals(a.startsOn(), b.startsOn()))
                && (b.endsOn() == null || Objects.equals(a.endsOn(), b.endsOn()));
    }

    /** All but the dismissed ones. */
    public List<Contract> active() {
        return contracts(COUNTERPART_CONTRACT.STATUS.ne(ContractStatus.DISMISSED));
    }

    public Optional<Contract> find(long id) {
        return contracts(COUNTERPART_CONTRACT.ID.eq(id)).stream().findFirst();
    }

    public List<Contract> ofDocument(String path) {
        return contracts(COUNTERPART_CONTRACT.SOURCE_PATH.eq(path));
    }

    @Transactional
    public long add(Edit e, Instant now) {
        var row = dsl.newRecord(COUNTERPART_CONTRACT);
        row.setCreatedAt(now);
        fill(row, e);
        row.insert();
        return row.getId();
    }

    @Transactional
    public boolean update(long id, Edit e) {
        var row = dsl.fetchOne(COUNTERPART_CONTRACT, COUNTERPART_CONTRACT.ID.eq(id));
        if (row == null) {
            return false;
        }
        fill(row, e);
        row.update();
        return true;
    }

    /** Only what the user added by hand can be deleted; what a document says is dismissed instead. */
    @Transactional
    public boolean delete(long id) {
        return dsl.deleteFrom(COUNTERPART_CONTRACT).where(COUNTERPART_CONTRACT.ID.eq(id))
                .and(COUNTERPART_CONTRACT.SOURCE_PATH.isNull()).execute() > 0;
    }

    private static void fill(CounterpartContractRecord row, Edit e) {
        row.setOrganisation(cut(e.organisation()));
        row.setName(cut(e.name()));
        row.setStartsOn(e.terms().startsOn());
        row.setEndsOn(e.terms().endsOn());
        row.setTerm(text(e.terms().term()));
        row.setNotice(text(e.terms().notice()));
        row.setRenewal(text(e.terms().renewal()));
        row.setContinuation(e.terms().continuation());
        row.setCancelTo(e.terms().cancelTo());
        row.setAmount(e.amount());
        row.setCurrency(e.currency());
        row.setEvery(e.every());
        row.setStatus(e.status());
        row.setCancelledOn(e.cancelledOn());
    }

    private List<Contract> contracts(Condition condition) {
        return dsl.select(COUNTERPART_CONTRACT.fields()).select(COUNTERPART_DOCUMENT.CASE_ID)
                .from(COUNTERPART_CONTRACT)
                .leftJoin(COUNTERPART_DOCUMENT).on(COUNTERPART_DOCUMENT.SOURCE_PATH.eq(COUNTERPART_CONTRACT.SOURCE_PATH))
                .where(condition)
                .orderBy(DSL.lower(COUNTERPART_CONTRACT.ORGANISATION), COUNTERPART_CONTRACT.ID)
                .fetch(ContractRepository::contract);
    }

    private static Contract contract(Record r) {
        var c = r.into(COUNTERPART_CONTRACT);
        return new Contract(c.getId(), c.getSourcePath(), r.get(COUNTERPART_DOCUMENT.CASE_ID), c.getOrganisation(), c.getName(),
                new ContractTerms(c.getStartsOn(), c.getEndsOn(), period(c.getTerm()), period(c.getNotice()), period(c.getRenewal()),
                        c.getContinuation(), c.getCancelTo()),
                c.getAmount(), c.getCurrency(), c.getEvery(),
                c.getQuotes() == null || c.getQuotes().isEmpty() ? List.of() : Arrays.asList(c.getQuotes().split(QUOTE_SEPARATOR)),
                c.getStatus(), c.getCancelledOn());
    }

    private static Period period(String value) {
        return value == null ? null : Period.parse(value);
    }

    private static String text(Period value) {
        return value == null ? null : value.toString();
    }

    private static String cut(String name) {
        return name.length() > MAX_NAME_CHARS ? name.substring(0, MAX_NAME_CHARS) : name;
    }
}
