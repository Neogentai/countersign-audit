package dev.countersign.audit;

import static dev.countersign.audit.TestSupport.DAY_FROM;
import static dev.countersign.audit.TestSupport.DAY_TO;
import static dev.countersign.audit.TestSupport.access;
import static dev.countersign.audit.TestSupport.accessEvent;
import static dev.countersign.audit.TestSupport.newTenant;
import static dev.countersign.audit.TestSupport.post;
import static dev.countersign.audit.TestSupport.reader;
import static dev.countersign.audit.TestSupport.writer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

/**
 * Real transient failure, not a mock: a second session holds an ACCESS EXCLUSIVE lock on the table,
 * so the service's statements hit lock_timeout (SQLSTATE 55P03), the same path as a failover, a
 * saturated pool or a statement timeout.
 */
@QuarkusTest
class FailureAndDurabilityTest {

    @Inject
    DataSource dataSource;

    @Test
    void transientFailureIs503WithNoPartialWriteAndTheRetrySucceeds() throws Exception {
        String tenant = newTenant();
        String token = writer(tenant);

        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (Statement s = blocker.createStatement()) {
                s.execute("lock table audit_event in access exclusive mode");
            }
            post(token, accessEvent("evt-503")).statusCode(503)
                    .header("Retry-After", notNullValue())
                    .contentType("application/problem+json");
            access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO).statusCode(503);
            blocker.rollback();
        }

        assertThat(storedRows(tenant)).as("no false success, no partial write").isZero();

        // The producer retries the same event: recorded exactly once.
        post(token, accessEvent("evt-503")).statusCode(201);
        post(token, accessEvent("evt-503")).statusCode(200);
        access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO).statusCode(200)
                .body("totalRecordCount", equalTo(25)).body("eventCount", equalTo(1));
    }

    @Test
    void anAcknowledgedEventIsAlreadyCommittedWhenTheResponseArrives() throws Exception {
        String tenant = newTenant();
        post(writer(tenant), accessEvent("evt-durable")).statusCode(201);
        // A separate session can only see committed rows: the 201 was not sent from a buffer or queue.
        assertThat(storedRows(tenant)).isEqualTo(1);
    }

    private long storedRows(String tenant) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("select count(*) from audit_event where tenant_id = ?")) {
            ps.setString(1, tenant);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }
}
