package dev.countersign.audit.query;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * An immutable, parameterised WHERE clause: {@link #and} returns a new instance, so a base clause can
 * be shared by the totals query and a narrower page query without one leaking into the other.
 *
 * <p>Optional equality filters become real predicates only when a value is present (rather than
 * "? is null or col = ?"), so each query shape gets a plan that can use the partial covering indexes.
 * Column names come from code constants, never from user input; values are always bound parameters.
 */
final class Where {

    private final String sql;
    private final List<Object> params;

    private Where(String sql, List<Object> params) {
        this.sql = sql;
        this.params = List.copyOf(params);
    }

    static Where of(String predicate, Object... values) {
        return new Where("where " + predicate, List.of(values));
    }

    Where and(String predicate, Object... values) {
        List<Object> combined = new ArrayList<>(params);
        Collections.addAll(combined, values);
        return new Where(sql + " and " + predicate, combined);
    }

    Where andEqualsIfPresent(String column, Object value) {
        return value == null ? this : and(column + " = ?", value);
    }

    String sql() {
        return sql;
    }

    List<Object> params() {
        return params;
    }
}
