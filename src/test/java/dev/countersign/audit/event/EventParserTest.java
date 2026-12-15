package dev.countersign.audit.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.countersign.audit.common.AuditException;
import dev.countersign.audit.common.Problem.FieldError;
import java.math.BigInteger;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Pure unit tests: no Quarkus, no database. */
class EventParserTest {

    private static Map<String, Object> example() {
        var m = new HashMap<String, Object>();
        m.put("eventId", "evt-42");
        m.put("kind", "ACCESS");
        m.put("serviceName", "dataset-query");
        m.put("userId", "user-b");
        m.put("datasetId", "dataset-a");
        m.put("occurredAt", "2026-10-22T14:00:00Z");
        m.put("recordCount", 25);
        return m;
    }

    @Test
    void parsesTheExampleFromTheBrief() {
        AuditEvent event = EventParser.parse(example());
        assertThat(event).isEqualTo(new AuditEvent("evt-42", AuditEvent.Kind.ACCESS, "dataset-query", "user-b",
                "dataset-a", null, Instant.parse("2026-10-22T14:00:00Z"), 25));
    }

    @Test
    void normalisesOffsetsToUtcAndTruncatesToMicroseconds() {
        var body = example();
        body.put("occurredAt", "2026-10-22T09:00:00.123456789-05:00");
        assertThat(EventParser.parse(body).occurredAt()).isEqualTo(Instant.parse("2026-10-22T14:00:00.123456Z"));
    }

    @Test
    void acceptsLongCountsAndIgnoresUnknownFieldsIncludingTenantId() {
        var body = example();
        body.put("recordCount", 5_000_000_000L);
        body.put("tenantId", "someone-else");
        body.put("futureField", true);
        AuditEvent event = EventParser.parse(body);
        assertThat(event.recordCount()).isEqualTo(5_000_000_000L);
    }

    @Test
    void ingestRequiresProvider() {
        var body = example();
        body.put("kind", "INGEST");
        assertThat(errorsOf(body)).extracting(FieldError::field).containsExactly("providerId");
        body.put("providerId", "prov-1");
        assertThat(EventParser.parse(body).providerId()).isEqualTo("prov-1");
    }

    @Test
    void reportsEveryInvalidFieldAtOnce() {
        var body = new HashMap<String, Object>();
        body.put("kind", "NOPE");
        body.put("recordCount", 1.5);
        assertThat(errorsOf(body)).extracting(FieldError::field).containsExactlyInAnyOrder(
                "eventId", "kind", "serviceName", "userId", "datasetId", "occurredAt", "recordCount");
    }

    @Test
    void capsCountsAtTheLargestExactJsonInteger() {
        var body = example();
        body.put("recordCount", EventParser.MAX_RECORD_COUNT);
        assertThat(EventParser.parse(body).recordCount()).isEqualTo(9_007_199_254_740_991L);
        body.put("recordCount", EventParser.MAX_RECORD_COUNT + 1);
        assertThat(errorsOf(body)).extracting(FieldError::field).containsExactly("recordCount");
        body.put("recordCount", new BigInteger("9223372036854775808"));
        assertThat(errorsOf(body)).extracting(FieldError::field).containsExactly("recordCount");
    }

    @Test
    void rejectsTextThePostgresDriverCannotStoreFaithfully() {
        var body = example();
        body.put("eventId", "a\ud800");      // unpaired surrogate: the driver would store "a?"
        body.put("userId", "user\u0000b");   // NUL: Postgres rejects it
        body.put("datasetId", "data\u0007"); // other control characters
        assertThat(errorsOf(body)).extracting(FieldError::field)
                .containsExactlyInAnyOrder("eventId", "userId", "datasetId");
        body.put("eventId", "evt-\uD83D\uDE80"); // a valid surrogate pair (emoji) is fine
        body.put("userId", "user-b");
        body.put("datasetId", "dataset-a");
        assertThat(EventParser.parse(body).eventId()).isEqualTo("evt-\uD83D\uDE80");
    }

    @Test
    void rejectsANullBody() {
        assertThatThrownBy(() -> EventParser.parse(null)).isInstanceOf(AuditException.InvalidRequest.class);
    }

    private static java.util.List<FieldError> errorsOf(Map<String, Object> body) {
        try {
            EventParser.parse(body);
            throw new AssertionError("expected InvalidRequest");
        } catch (AuditException.InvalidRequest e) {
            return e.errors();
        }
    }
}
