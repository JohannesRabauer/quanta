package dev.rabauer.quanta.backend.storage;

import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.impl.DSL;

/**
 * Postgres full-text building blocks (German + English configurations). This is the only place with plain SQL
 * templates: jOOQ has no DSL for the {@code @@} / {@code ||} operators of {@code tsvector}/{@code tsquery}.
 * User input is only ever passed as a bind variable.
 */
public final class PgTextSearch {

    private PgTextSearch() {
    }

    /**
     * {@code to_tsvector('german', doc) || to_tsvector('english', doc)}. For the {@code extraction.text} column this
     * must stay identical to the index expression {@code extraction_text_fts} (V1 migration), so the document is
     * {@code coalesce(text, '')} with an inlined (not bound) empty string.
     */
    public static Field<Object> vector(Field<String> document) {
        return DSL.field("({0} || {1})", Object.class,
                DSL.function("to_tsvector", Object.class, DSL.inline("german"), document),
                DSL.function("to_tsvector", Object.class, DSL.inline("english"), document));
    }

    /** {@code coalesce(column, '')} as used in the index expression. */
    public static Field<String> orEmpty(Field<String> column) {
        return DSL.coalesce(column, DSL.inline(""));
    }

    /** {@code plainto_tsquery('german', q) || plainto_tsquery('english', q)}; {@code q} is a bind variable. */
    public static Field<Object> query(String q) {
        return DSL.field("({0} || {1})", Object.class,
                DSL.function("plainto_tsquery", Object.class, DSL.inline("german"), DSL.val(q)),
                DSL.function("plainto_tsquery", Object.class, DSL.inline("english"), DSL.val(q)));
    }

    /** {@code vector @@ query}. */
    public static Condition matches(Field<Object> vector, Field<Object> query) {
        return DSL.condition("{0} @@ {1}", vector, query);
    }

    /** {@code ts_rank(vector, query)}. */
    public static Field<Double> rank(Field<Object> vector, Field<Object> query) {
        return DSL.function("ts_rank", Double.class, vector, query);
    }

    /** {@code ts_headline('simple', text, plainto_tsquery('simple', q), options)}: excerpt with highlighted terms. */
    public static Field<String> headline(Field<String> text, String q, String options) {
        return DSL.function("ts_headline", String.class, DSL.inline("simple"), text,
                DSL.function("plainto_tsquery", Object.class, DSL.inline("simple"), DSL.val(q)), DSL.val(options));
    }
}
