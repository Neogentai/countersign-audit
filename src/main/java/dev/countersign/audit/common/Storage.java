package dev.countersign.audit.common;

import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;

/** Classifies JDBC failures: transient ones become 503 (retry is safe), the rest are bugs (500). */
public final class Storage {

    private Storage() {}

    public static RuntimeException translate(SQLException e) {
        if (isTransient(e)) {
            return new AuditException.Unavailable("Transient storage failure", e);
        }
        return new IllegalStateException("Database error", e);
    }

    static boolean isTransient(SQLException e) {
        if (e instanceof SQLTransientException || e instanceof SQLRecoverableException) {
            return true;
        }
        String state = e.getSQLState();
        if (state == null) {
            // Postgres always sets SQLSTATE; a null one comes from the pool (acquisition timeout) or
            // the driver's I/O layer (connection lost).
            return true;
        }
        return state.startsWith("08")        // connection exception
                || state.startsWith("40")    // serialization failure / deadlock: rolled back
                || state.startsWith("53")    // insufficient resources (too many connections, disk full)
                || state.startsWith("57")    // statement_timeout, admin/crash shutdown, cannot connect now
                || state.equals("55P03");    // lock_not_available (lock_timeout)
    }
}
