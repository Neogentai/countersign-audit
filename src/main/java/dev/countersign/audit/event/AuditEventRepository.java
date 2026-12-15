package dev.countersign.audit.event;

import dev.countersign.audit.common.AuditException;
import dev.countersign.audit.common.Caller;
import dev.countersign.audit.common.Jdbc;
import dev.countersign.audit.common.Storage;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;

/** Write side. Plain JDBC because the whole write is one statement: an ORM would only hide it. */
@ApplicationScoped
public class AuditEventRepository {

    /**
     * Accept + deduplicate + "count" in one autocommit statement. If the key exists, or a concurrent
     * transaction is inserting it, Postgres waits for that transaction, then does nothing and returns
     * no row. The HTTP response is written only after this statement has committed.
     */
    private static final String INSERT = """
            insert into audit_event (tenant_id, reporter_sub, event_id, kind, service_name, user_id,
                                     dataset_id, provider_id, occurred_at, record_count)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            on conflict (tenant_id, reporter_sub, event_id) do nothing
            returning received_at
            """;

    private static final String SELECT_BY_KEY = """
            select kind, service_name, user_id, dataset_id, provider_id, occurred_at, record_count, received_at
            from audit_event
            where tenant_id = ? and reporter_sub = ? and event_id = ?
            """;

    /** What the insert found. */
    public sealed interface Outcome {
        record Inserted(Instant receivedAt) implements Outcome {}

        record AlreadyStored(AuditEvent stored, Instant receivedAt) implements Outcome {}
    }

    private final DataSource dataSource;

    public AuditEventRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public Outcome insertOrFetch(Caller caller, AuditEvent event) {
        List<Object> key = List.of(caller.tenantId(), caller.subject(), event.eventId());
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(true);
            try (PreparedStatement insert = Jdbc.prepare(connection, INSERT, insertParams(key, event));
                 ResultSet rs = insert.executeQuery()) {
                if (rs.next()) {
                    return new Outcome.Inserted(Jdbc.instant(rs, "received_at"));
                }
            }
            // Conflict: the existing row is committed (ON CONFLICT waited for its writer) and immutable.
            try (PreparedStatement select = Jdbc.prepare(connection, SELECT_BY_KEY, key);
                 ResultSet rs = select.executeQuery()) {
                if (!rs.next()) {
                    // Only if the row vanished between the statements (e.g. a retention purge): retryable.
                    throw new AuditException.Unavailable("Deduplication row not found; retry", null);
                }
                return new Outcome.AlreadyStored(storedEvent(event.eventId(), rs), Jdbc.instant(rs, "received_at"));
            }
        } catch (SQLException e) {
            throw Storage.translate(e);
        }
    }

    private static List<Object> insertParams(List<Object> key, AuditEvent event) {
        var params = new java.util.ArrayList<>(key);
        params.add(event.kind().name());
        params.add(event.serviceName());
        params.add(event.userId());
        params.add(event.datasetId());
        params.add(event.providerId());
        params.add(event.occurredAt());
        params.add(event.recordCount());
        return params;
    }

    private static AuditEvent storedEvent(String eventId, ResultSet rs) throws SQLException {
        return new AuditEvent(
                eventId,
                AuditEvent.Kind.valueOf(rs.getString("kind")),
                rs.getString("service_name"),
                rs.getString("user_id"),
                rs.getString("dataset_id"),
                rs.getString("provider_id"),
                Jdbc.instant(rs, "occurred_at"),
                rs.getLong("record_count"));
    }
}
