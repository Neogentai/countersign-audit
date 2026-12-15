package dev.countersign.audit.query;

import dev.countersign.audit.common.Jdbc;
import dev.countersign.audit.common.Storage;
import jakarta.enterprise.context.ApplicationScoped;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;

/**
 * Read side. Every query is tenant-scoped and filters on occurrence time with a half-open window
 * [from, to). Reads run in a read-only REPEATABLE READ transaction, so a page and its totals come from
 * one snapshot and can never disagree, however many writers commit meanwhile.
 */
@ApplicationScoped
public class AuditQueryRepository {

    public record AccessFilter(String tenantId, String datasetId, QueryParams.Window window, String userId,
                               String serviceName) {}

    public record IngestFilter(String tenantId, QueryParams.Window window, String datasetId, String providerId,
                               String userId, String serviceName) {}

    public record AccessRow(String reporterSub, String eventId, String userId, String serviceName, long recordCount,
                            Instant occurredAt) {}

    public record AccessPage(List<AccessRow> rows, boolean hasMore, BigInteger totalRecordCount, long eventCount) {}

    private final DataSource dataSource;

    public AuditQueryRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public AccessPage access(AccessFilter filter, QueryParams.Cursor after, int limit) {
        Where where = Where.of("tenant_id = ? and kind = 'ACCESS' and dataset_id = ?",
                filter.tenantId(), filter.datasetId())
                .and("occurred_at >= ? and occurred_at < ?", filter.window().from(), filter.window().to())
                .andEqualsIfPresent("user_id", filter.userId())
                .andEqualsIfPresent("service_name", filter.serviceName());
        String totalsSql = "select count(*), coalesce(sum(record_count), 0) from audit_event " + where.sql();

        Where page = after == null ? where : where.and("(occurred_at, reporter_sub, event_id) > (?, ?, ?)",
                after.occurredAt(), after.reporterSub(), after.eventId());
        String pageSql = "select reporter_sub, event_id, user_id, service_name, record_count, occurred_at from audit_event "
                + page.sql() + " order by occurred_at, reporter_sub, event_id limit ?";
        List<Object> pageParams = new ArrayList<>(page.params());
        pageParams.add(limit + 1); // one extra row tells us whether another page exists

        return inReadOnlySnapshot(connection -> {
            long eventCount;
            BigInteger total;
            try (PreparedStatement ps = Jdbc.prepare(connection, totalsSql, where.params());
                 ResultSet rs = ps.executeQuery()) {
                rs.next();
                eventCount = rs.getLong(1);
                total = rs.getBigDecimal(2).toBigIntegerExact();
            }
            List<AccessRow> rows = new ArrayList<>();
            try (PreparedStatement ps = Jdbc.prepare(connection, pageSql, pageParams);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new AccessRow(rs.getString("reporter_sub"), rs.getString("event_id"), rs.getString("user_id"),
                            rs.getString("service_name"), rs.getLong("record_count"),
                            Jdbc.instant(rs, "occurred_at")));
                }
            }
            boolean hasMore = rows.size() > limit;
            if (hasMore) {
                rows.removeLast();
            }
            return new AccessPage(List.copyOf(rows), hasMore, total, eventCount);
        });
    }

    public List<IngestGroup> ingestTotals(IngestFilter filter) {
        Where where = Where.of("tenant_id = ? and kind = 'INGEST'", filter.tenantId())
                .and("occurred_at >= ? and occurred_at < ?", filter.window().from(), filter.window().to())
                .andEqualsIfPresent("dataset_id", filter.datasetId())
                .andEqualsIfPresent("provider_id", filter.providerId())
                .andEqualsIfPresent("user_id", filter.userId())
                .andEqualsIfPresent("service_name", filter.serviceName());
        String sql = """
                select dataset_id, provider_id, sum(record_count) as record_count, count(*) as event_count
                from audit_event
                """ + where.sql() + " group by dataset_id, provider_id order by dataset_id, provider_id";

        return inReadOnlySnapshot(connection -> {
            List<IngestGroup> groups = new ArrayList<>();
            try (PreparedStatement ps = Jdbc.prepare(connection, sql, where.params());
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    groups.add(new IngestGroup(rs.getString("dataset_id"), rs.getString("provider_id"),
                            rs.getBigDecimal("record_count").toBigIntegerExact(), rs.getLong("event_count")));
                }
            }
            return List.copyOf(groups);
        });
    }

    @FunctionalInterface
    private interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    private <T> T inReadOnlySnapshot(Work<T> work) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setReadOnly(true);
            try {
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            } finally {
                // Hand the pooled connection back in its default state.
                connection.setReadOnly(false);
                connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw Storage.translate(e);
        }
    }
}
