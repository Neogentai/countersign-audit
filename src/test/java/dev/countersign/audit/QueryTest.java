package dev.countersign.audit;

import static dev.countersign.audit.TestSupport.DAY_FROM;
import static dev.countersign.audit.TestSupport.DAY_TO;
import static dev.countersign.audit.TestSupport.access;
import static dev.countersign.audit.TestSupport.accepted;
import static dev.countersign.audit.TestSupport.accessEvent;
import static dev.countersign.audit.TestSupport.as;
import static dev.countersign.audit.TestSupport.ingest;
import static dev.countersign.audit.TestSupport.ingestEvent;
import static dev.countersign.audit.TestSupport.newTenant;
import static dev.countersign.audit.TestSupport.post;
import static dev.countersign.audit.TestSupport.reader;
import static dev.countersign.audit.TestSupport.with;
import static dev.countersign.audit.TestSupport.without;
import static dev.countersign.audit.TestSupport.writer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@QuarkusTest
class QueryTest {

    @Inject
    DataSource dataSource;

    @Test
    void windowIsHalfOpenAndOffsetsAreNormalisedToUtc() {
        String tenant = newTenant();
        String w = writer(tenant);
        accepted(w, with(accessEvent("before"), "occurredAt", "2026-10-22T13:59:59.999999Z"));
        post(w, with(with(accessEvent("at-from"), "occurredAt", "2026-10-22T14:00:00Z"), "recordCount", 10))
                .statusCode(201);
        post(w, with(with(accessEvent("last"), "occurredAt", "2026-10-22T14:59:59.999999Z"), "recordCount", 100))
                .statusCode(201);
        post(w, with(with(accessEvent("at-to"), "occurredAt", "2026-10-22T15:00:00Z"), "recordCount", 1000))
                .statusCode(201);

        access(reader(tenant), "dataset-a", "2026-10-22T14:00:00Z", "2026-10-22T15:00:00Z")
                .body("totalRecordCount", equalTo(110)).body("eventCount", equalTo(2))
                .body("items.eventId", contains("at-from", "last"))
                .body("from", equalTo("2026-10-22T14:00:00Z")).body("to", equalTo("2026-10-22T15:00:00Z"));
        // The same instants expressed in +02:00 select exactly the same events.
        access(reader(tenant), "dataset-a", "2026-10-22T16:00:00+02:00", "2026-10-22T17:00:00+02:00")
                .body("totalRecordCount", equalTo(110))
                .body("from", equalTo("2026-10-22T14:00:00Z"));
    }

    @Test
    void ingestWindowIsHalfOpenToo() {
        String tenant = newTenant();
        accepted(writer(tenant), with(ingestEvent("at-from", "p", 5), "occurredAt", "2026-10-22T14:00:00Z"));
        accepted(writer(tenant), with(ingestEvent("at-to", "p", 7), "occurredAt", "2026-10-22T15:00:00Z"));
        ingest(reader(tenant), "2026-10-22T14:00:00Z", "2026-10-22T15:00:00Z")
                .body("totalRecordCount", equalTo(5)).body("groups", hasSize(1));
    }

    @Test
    void lateAndOutOfOrderEventsAreReportedByOccurrenceTime() {
        String tenant = newTenant();
        String w = writer(tenant);
        accepted(w, with(with(accessEvent("e-14"), "occurredAt", "2026-10-22T14:00:00Z"), "recordCount", 1));
        accepted(w, with(with(accessEvent("e-12"), "occurredAt", "2026-10-22T12:00:00Z"), "recordCount", 2));
        accepted(w, with(with(accessEvent("e-13"), "occurredAt", "2026-10-22T13:00:00Z"), "recordCount", 3));

        access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO)
                .body("items.eventId", contains("e-12", "e-13", "e-14"))
                .body("totalRecordCount", equalTo(6));

        // A late arrival for an already-queried window shows up in that window on the next query.
        post(w, with(with(accessEvent("e-11-late"), "occurredAt", "2026-10-22T11:00:00Z"), "recordCount", 4))
                .statusCode(201);
        access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO)
                .body("items.eventId", contains("e-11-late", "e-12", "e-13", "e-14"))
                .body("totalRecordCount", equalTo(10));
    }

    @Test
    void receiptTimeIsNeverUsedForWindows() {
        String tenant = newTenant();
        accepted(writer(tenant), with(accessEvent("old"), "occurredAt", "2025-01-01T00:00:00Z"));
        Instant now = Instant.now();
        access(reader(tenant), "dataset-a", now.minus(1, ChronoUnit.HOURS).toString(),
                now.plus(1, ChronoUnit.HOURS).toString()).body("eventCount", equalTo(0));
        access(reader(tenant), "dataset-a", "2025-01-01T00:00:00Z", "2025-01-02T00:00:00Z")
                .body("eventCount", equalTo(1));
    }

    @Test
    void accessFiltersByUserAndServiceAndDataset() {
        String tenant = newTenant();
        String w = writer(tenant);
        accepted(w, accessEvent("a"));
        accepted(w, with(accessEvent("b"), "userId", "user-c"));
        accepted(w, with(accessEvent("c"), "serviceName", "bulk-export"));
        accepted(w, with(accessEvent("d"), "datasetId", "dataset-z"));

        access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO).body("eventCount", equalTo(3));
        filtered(reader(tenant)).queryParam("userId", "user-c").get("/v1/audit/access").then()
                .body("items.eventId", contains("b"));
        filtered(reader(tenant)).queryParam("serviceName", "bulk-export").get("/v1/audit/access").then()
                .body("items.eventId", contains("c"));
        filtered(reader(tenant)).queryParam("userId", "user-b").queryParam("serviceName", "dataset-query")
                .get("/v1/audit/access").then().body("items.eventId", contains("a"));
    }

    @Test
    void ingestFiltersApply() {
        String tenant = newTenant();
        String w = writer(tenant);
        accepted(w, ingestEvent("1", "p1", 1));
        accepted(w, ingestEvent("2", "p2", 2));
        accepted(w, with(ingestEvent("3", "p1", 4), "userId", "svc-other"));
        accepted(w, with(ingestEvent("4", "p1", 8), "serviceName", "other-gateway"));
        accepted(w, with(ingestEvent("5", "p1", 16), "datasetId", "dataset-b"));

        ingestWith(reader(tenant), "providerId", "p2").body("totalRecordCount", equalTo(2));
        ingestWith(reader(tenant), "userId", "svc-other").body("totalRecordCount", equalTo(4));
        ingestWith(reader(tenant), "serviceName", "other-gateway").body("totalRecordCount", equalTo(8));
        ingestWith(reader(tenant), "datasetId", "dataset-b").body("totalRecordCount", equalTo(16))
                .body("groups[0].datasetId", equalTo("dataset-b"));
        ingest(reader(tenant), DAY_FROM, DAY_TO).body("totalRecordCount", equalTo(31));
    }

    @Test
    void pagesAreStableAndTotalsCoverTheWholeWindow() {
        String tenant = newTenant();
        String w = writer(tenant);
        for (int i = 0; i < 5; i++) {
            // Two events share a timestamp to exercise the id tiebreaker.
            String at = i < 2 ? "2026-10-22T10:00:00Z" : "2026-10-22T1" + i + ":00:00Z";
            accepted(w, with(with(accessEvent("p-" + i), "occurredAt", at), "recordCount", i + 1));
        }
        List<String> seen = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            RequestSpecification spec = filtered(reader(tenant)).queryParam("limit", 2);
            if (cursor != null) {
                spec = spec.queryParam("cursor", cursor);
            }
            JsonPath page = spec.get("/v1/audit/access").then().statusCode(200)
                    .body("totalRecordCount", equalTo(15)).body("eventCount", equalTo(5))
                    .extract().jsonPath();
            seen.addAll(page.getList("items.eventId", String.class));
            cursor = page.getString("nextCursor");
            pages++;
        } while (cursor != null);

        assertThat(pages).isEqualTo(3);
        assertThat(seen).containsExactlyInAnyOrder("p-0", "p-1", "p-2", "p-3", "p-4").doesNotHaveDuplicates();
    }

    @Test
    void emptyWindowReturnsZeroTotals() {
        access(reader(newTenant()), "dataset-a", DAY_FROM, DAY_TO).statusCode(200)
                .body("totalRecordCount", equalTo(0)).body("items", hasSize(0)).body("nextCursor", nullValue());
        ingest(reader(newTenant()), DAY_FROM, DAY_TO).statusCode(200)
                .body("totalRecordCount", equalTo(0)).body("groups", hasSize(0));
    }

    @Test
    void accessReportsOnlyAccessEventsForTheRequestedDataset() {
        String tenant = newTenant();
        String w = writer(tenant);
        accepted(w, accessEvent("access-a"));
        accepted(w, ingestEvent("ingest-a", "prov-1", 999)); // same dataset, other kind
        accepted(w, with(accessEvent("access-b"), "datasetId", "dataset-b"));

        access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO)
                .body("items.eventId", contains("access-a"))
                .body("eventCount", equalTo(1)).body("totalRecordCount", equalTo(25));
    }

    @Test
    void totalsBeyondTheRangeOfALongAreExact() throws Exception {
        // 1025 events at the per-event cap (2^53 - 1) sum past Long.MAX_VALUE. Seeded with one SQL statement
        // because this exercises the read path; the write path's cap is covered elsewhere.
        String tenant = newTenant();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     insert into audit_event (tenant_id, reporter_sub, event_id, kind, service_name, user_id,
                                              dataset_id, provider_id, occurred_at, record_count)
                     select ?, 'svc', 'big-' || g, 'INGEST', 'gw', 'u', 'dataset-a', 'p',
                            timestamptz '2026-10-22T14:00:00Z', 9007199254740991
                     from generate_series(1, 1025) g""")) {
            ps.setString(1, tenant);
            ps.executeUpdate();
        }
        String expected = BigInteger.valueOf(9_007_199_254_740_991L).multiply(BigInteger.valueOf(1025)).toString();
        assertThat(new BigInteger(expected)).isGreaterThan(BigInteger.valueOf(Long.MAX_VALUE));

        String body = ingest(reader(tenant), DAY_FROM, DAY_TO).statusCode(200).extract().asString();
        assertThat(body).contains("\"totalRecordCount\":" + expected).contains("\"recordCount\":" + expected);
    }

    @Test
    void repeatedParametersAre400InsteadOfSilentlyPickingOne() {
        filtered(reader(newTenant())).queryParam("userId", "user-a", "user-b").get("/v1/audit/access").then()
                .statusCode(400).body("errors.field", hasItem("userId"));
        as(reader(newTenant())).queryParam("from", DAY_FROM, "2026-10-22T12:00:00Z").queryParam("to", DAY_TO)
                .get("/v1/audit/ingest-counts").then().statusCode(400).body("errors.field", hasItem("from"));
    }

    static Stream<Arguments> invalidAccessQueries() {
        Map<String, String> ok = Map.of("datasetId", "d", "from", DAY_FROM, "to", DAY_TO);
        return Stream.of(
                Arguments.of(without(ok, "datasetId"), "datasetId"),
                Arguments.of(without(ok, "from"), "from"),
                Arguments.of(without(ok, "to"), "to"),
                Arguments.of(with(ok, "from", "2026-10-22T00:00:00"), "from"),
                Arguments.of(with(ok, "to", "2026-10-23"), "to"),
                Arguments.of(with(ok, "to", DAY_FROM), "from"),
                Arguments.of(with(with(ok, "from", DAY_TO), "to", DAY_FROM), "from"),
                Arguments.of(with(ok, "userId", ""), "userId"),
                Arguments.of(with(ok, "serviceName", " "), "serviceName"),
                Arguments.of(with(ok, "datasetId", "dataset\u0000a"), "datasetId"),
                Arguments.of(with(ok, "limit", "0"), "limit"),
                Arguments.of(with(ok, "limit", "1001"), "limit"),
                Arguments.of(with(ok, "limit", "ten"), "limit"),
                Arguments.of(with(ok, "cursor", "%%%not-a-cursor"), "cursor"));
    }

    @ParameterizedTest
    @MethodSource("invalidAccessQueries")
    void invalidAccessQueriesAre400(Map<String, String> params, String field) {
        as(reader(newTenant())).queryParams(params).get("/v1/audit/access").then().statusCode(400)
                .contentType("application/problem+json").body("errors.field", hasItem(field));
    }

    static Stream<Arguments> invalidIngestQueries() {
        Map<String, String> ok = Map.of("from", DAY_FROM, "to", DAY_TO);
        return Stream.of(
                Arguments.of(without(ok, "from"), "from"),
                Arguments.of(without(ok, "to"), "to"),
                Arguments.of(with(ok, "from", "yesterday"), "from"),
                Arguments.of(with(with(ok, "from", DAY_TO), "to", DAY_FROM), "from"),
                Arguments.of(with(ok, "providerId", ""), "providerId"));
    }

    @ParameterizedTest
    @MethodSource("invalidIngestQueries")
    void invalidIngestQueriesAre400(Map<String, String> params, String field) {
        as(reader(newTenant())).queryParams(params).get("/v1/audit/ingest-counts").then().statusCode(400)
                .body("errors.field", hasItem(field));
    }

    private static RequestSpecification filtered(String token) {
        return as(token).queryParam("datasetId", "dataset-a").queryParam("from", DAY_FROM).queryParam("to", DAY_TO);
    }

    private static io.restassured.response.ValidatableResponse ingestWith(String token, String name, String value) {
        return as(token).queryParam("from", DAY_FROM).queryParam("to", DAY_TO).queryParam(name, value)
                .get("/v1/audit/ingest-counts").then().statusCode(200);
    }
}
