package dev.countersign.audit.common;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

/** The error contract for paths that are hard to reach over HTTP: bugs (500) and transient failures (503). */
class ProblemMappersTest {

    private final ProblemMappers mappers = new ProblemMappers();

    /** A UriInfo that only knows its path: all the mapper uses. */
    private static final UriInfo URI = (UriInfo) Proxy.newProxyInstance(UriInfo.class.getClassLoader(),
            new Class<?>[] {UriInfo.class}, (proxy, method, args) -> {
                if (method.getName().equals("getPath")) {
                    return "/v1/audit/events";
                }
                throw new UnsupportedOperationException(method.getName());
            });

    @Test
    void unexpectedExceptionsBecomeAGeneric500ThatLeaksNothing() {
        var secret = new IllegalStateException("Database error",
                new SQLException("ERROR: relation audit_event at db.internal:5432 password=hunter2", "42P01"));

        Response response = mappers.unexpected(secret, URI);

        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(response.getMediaType().toString()).isEqualTo(Problem.MEDIA_TYPE);
        Problem body = (Problem) response.getEntity();
        assertThat(body.toString()).doesNotContain("audit_event", "db.internal", "hunter2", "Database error");
        assertThat(body.detail()).isEqualTo("An unexpected error occurred");
    }

    @Test
    void transientFailuresAre503WithRetryAfterAndNoInternals() {
        var transientFailure = Storage.translate(new SQLException("connection to db.internal refused", "08001"));

        Response response = mappers.audit((AuditException) transientFailure, URI);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeaderString("Retry-After")).isEqualTo(ProblemMappers.RETRY_AFTER_SECONDS);
        assertThat(response.getEntity().toString()).doesNotContain("db.internal");
    }
}
