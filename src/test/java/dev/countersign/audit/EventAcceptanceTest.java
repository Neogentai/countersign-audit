package dev.countersign.audit;

import static dev.countersign.audit.TestSupport.DAY_FROM;
import static dev.countersign.audit.TestSupport.DAY_TO;
import static dev.countersign.audit.TestSupport.access;
import static dev.countersign.audit.TestSupport.accessEvent;
import static dev.countersign.audit.TestSupport.as;
import static dev.countersign.audit.TestSupport.ingest;
import static dev.countersign.audit.TestSupport.ingestEvent;
import static dev.countersign.audit.TestSupport.json;
import static dev.countersign.audit.TestSupport.newTenant;
import static dev.countersign.audit.TestSupport.post;
import static dev.countersign.audit.TestSupport.reader;
import static dev.countersign.audit.TestSupport.token;
import static dev.countersign.audit.TestSupport.with;
import static dev.countersign.audit.TestSupport.without;
import static dev.countersign.audit.TestSupport.writer;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;

import dev.countersign.audit.TestSupport.RawJson;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@QuarkusTest
class EventAcceptanceTest {

    @Test
    void accessEventIsAcceptedAndCounted() {
        String tenant = newTenant();
        post(writer(tenant), accessEvent("evt-42")).statusCode(201)
                .contentType(ContentType.JSON)
                .body("eventId", equalTo("evt-42"))
                .body("status", equalTo("ACCEPTED"))
                .body("receivedAt", notNullValue());

        access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO).statusCode(200)
                .body("totalRecordCount", equalTo(25))
                .body("eventCount", equalTo(1))
                .body("items", hasSize(1))
                .body("items[0].userId", equalTo("user-b"))
                .body("items[0].serviceName", equalTo("dataset-query"))
                .body("items[0].recordCount", equalTo(25))
                .body("items[0].occurredAt", equalTo("2026-10-22T14:00:00Z"));
    }

    @Test
    void ingestEventsAreTotalledByDatasetAndProviderExcludingAccess() {
        String tenant = newTenant();
        String w = writer(tenant);
        post(w, ingestEvent("i-1", "prov-1", 100)).statusCode(201);
        post(w, ingestEvent("i-2", "prov-1", 50)).statusCode(201);
        post(w, ingestEvent("i-3", "prov-2", 7)).statusCode(201);
        post(w, with(ingestEvent("i-4", "prov-1", 3), "datasetId", "dataset-b")).statusCode(201);
        post(w, accessEvent("a-1")).statusCode(201); // ACCESS on dataset-a must not appear

        ingest(reader(tenant), DAY_FROM, DAY_TO).statusCode(200)
                .body("totalRecordCount", equalTo(160))
                .body("groups", hasSize(3))
                .body("groups[0].datasetId", equalTo("dataset-a"))
                .body("groups[0].providerId", equalTo("prov-1"))
                .body("groups[0].recordCount", equalTo(150))
                .body("groups[0].eventCount", equalTo(2))
                .body("groups[1].providerId", equalTo("prov-2"))
                .body("groups[1].recordCount", equalTo(7))
                .body("groups[2].datasetId", equalTo("dataset-b"))
                .body("groups[2].recordCount", equalTo(3));
    }

    @Test
    void separateAccessesCountAgain() {
        String tenant = newTenant();
        post(writer(tenant), accessEvent("evt-1")).statusCode(201);
        post(writer(tenant), accessEvent("evt-2")).statusCode(201); // same data, new eventId = new access

        access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO).body("totalRecordCount", equalTo(50))
                .body("eventCount", equalTo(2));
    }

    @Test
    void identicalReplayIsASuccessfulNoOp() {
        String tenant = newTenant();
        post(writer(tenant), accessEvent("evt-42")).statusCode(201);
        post(writer(tenant), accessEvent("evt-42")).statusCode(200).body("status", equalTo("DUPLICATE"));
        // Same instant written with another offset is the same event.
        post(writer(tenant), with(accessEvent("evt-42"), "occurredAt", "2026-10-22T09:00:00-05:00"))
                .statusCode(200).body("status", equalTo("DUPLICATE"));

        access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO).body("totalRecordCount", equalTo(25))
                .body("eventCount", equalTo(1));
    }

    @Test
    void changedDataUnderTheSameKeyIs409AndChangesNothing() {
        String tenant = newTenant();
        post(writer(tenant), accessEvent("evt-42")).statusCode(201);
        post(writer(tenant), with(accessEvent("evt-42"), "recordCount", 26)).statusCode(409)
                .contentType("application/problem+json").body("status", equalTo(409));
        post(writer(tenant), with(accessEvent("evt-42"), "kind", "INGEST") /* + providerId */)
                .statusCode(400); // INGEST without providerId is invalid before dedup is consulted
        post(writer(tenant), with(with(accessEvent("evt-42"), "kind", "INGEST"), "providerId", "p"))
                .statusCode(409);

        access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO).body("totalRecordCount", equalTo(25));
    }

    @Test
    void dedupKeyIncludesTheTrustedReportingServiceAndTenant() {
        String tenantA = newTenant();
        String tenantB = newTenant();
        post(token(tenantA, "svc-one", "audit:write"), accessEvent("evt-42")).statusCode(201);
        post(token(tenantA, "svc-two", "audit:write"), accessEvent("evt-42")).statusCode(201);
        post(token(tenantB, "svc-one", "audit:write"), accessEvent("evt-42")).statusCode(201);

        access(reader(tenantA), "dataset-a", DAY_FROM, DAY_TO).body("totalRecordCount", equalTo(50));
        access(reader(tenantB), "dataset-a", DAY_FROM, DAY_TO).body("totalRecordCount", equalTo(25));
    }

    @Test
    void tenantComesOnlyFromTheTokenNeverFromBodyOrHeaders() {
        String tenant = newTenant();
        String victim = newTenant();
        as(writer(tenant))
                .header("X-Tenant-Id", victim).header("tenantId", victim)
                .contentType(ContentType.JSON)
                .body(json(with(accessEvent("evt-42"), "tenantId", victim)))
                .post("/v1/audit/events").then().statusCode(201);

        access(reader(victim), "dataset-a", DAY_FROM, DAY_TO).body("totalRecordCount", equalTo(0))
                .body("items", hasSize(0));
        ingest(reader(victim), DAY_FROM, DAY_TO).body("groups", hasSize(0));
        access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO).body("totalRecordCount", equalTo(25));
        // A reader cannot widen its view with headers either.
        as(reader(victim)).header("X-Tenant-Id", tenant).header("tenantId", tenant)
                .queryParam("datasetId", "dataset-a").queryParam("from", DAY_FROM).queryParam("to", DAY_TO)
                .get("/v1/audit/access").then().statusCode(200).body("totalRecordCount", equalTo(0));
    }

    @Test
    void providerIdIsOptionalOnAccessAndRequiredOnIngest() {
        String tenant = newTenant();
        post(writer(tenant), with(accessEvent("a-1"), "providerId", "prov-9")).statusCode(201);
        post(writer(tenant), without(ingestEvent("i-1", "p", 1), "providerId")).statusCode(400)
                .body("errors.field", hasItem("providerId"));
    }

    static Stream<Arguments> invalidEvents() {
        Map<String, Object> ok = accessEvent("evt-x");
        return Stream.of(
                Arguments.of("eventId missing", without(ok, "eventId"), "eventId"),
                Arguments.of("eventId empty", with(ok, "eventId", ""), "eventId"),
                Arguments.of("eventId blank", with(ok, "eventId", "   "), "eventId"),
                Arguments.of("eventId not a string", with(ok, "eventId", 42), "eventId"),
                Arguments.of("eventId too long", with(ok, "eventId", "x".repeat(257)), "eventId"),
                Arguments.of("kind missing", without(ok, "kind"), "kind"),
                Arguments.of("kind unknown", with(ok, "kind", "DELETE"), "kind"),
                Arguments.of("kind lower case", with(ok, "kind", "access"), "kind"),
                Arguments.of("serviceName missing", without(ok, "serviceName"), "serviceName"),
                Arguments.of("serviceName empty", with(ok, "serviceName", ""), "serviceName"),
                Arguments.of("userId missing", without(ok, "userId"), "userId"),
                Arguments.of("userId null", with(ok, "userId", null), "userId"),
                Arguments.of("datasetId missing", without(ok, "datasetId"), "datasetId"),
                Arguments.of("providerId empty", with(ok, "providerId", ""), "providerId"),
                Arguments.of("occurredAt missing", without(ok, "occurredAt"), "occurredAt"),
                Arguments.of("occurredAt without zone", with(ok, "occurredAt", "2026-10-22T14:00:00"), "occurredAt"),
                Arguments.of("occurredAt date only", with(ok, "occurredAt", "2026-10-22"), "occurredAt"),
                Arguments.of("occurredAt epoch number", with(ok, "occurredAt", 1761141600), "occurredAt"),
                Arguments.of("occurredAt garbage", with(ok, "occurredAt", "yesterday"), "occurredAt"),
                Arguments.of("recordCount missing", without(ok, "recordCount"), "recordCount"),
                Arguments.of("recordCount negative", with(ok, "recordCount", -1), "recordCount"),
                Arguments.of("recordCount fractional", with(ok, "recordCount", new RawJson("25.5")), "recordCount"),
                Arguments.of("recordCount as string", with(ok, "recordCount", "25"), "recordCount"),
                Arguments.of("recordCount too large", with(ok, "recordCount", new RawJson("9223372036854775808")),
                        "recordCount"),
                Arguments.of("recordCount above 2^53-1", with(ok, "recordCount", new RawJson("9007199254740992")),
                        "recordCount"),
                Arguments.of("NUL in an id", with(ok, "userId", new RawJson("\"user\\u0000b\"")), "userId"),
                Arguments.of("control character", with(ok, "datasetId", new RawJson("\"data\\u0007\"")), "datasetId"));
    }

    @ParameterizedTest(name = "{0} -> 400")
    @MethodSource("invalidEvents")
    void invalidEventsAre400WithTheFieldNamed(String description, Map<String, Object> event, String field) {
        post(writer(newTenant()), event).statusCode(400)
                .contentType("application/problem+json")
                .body("errors.field", hasItem(field));
    }

    @Test
    void malformedJsonAndWrongShapesAre400() {
        String w = writer(newTenant());
        as(w).contentType(ContentType.JSON).body("{not json").post("/v1/audit/events").then().statusCode(400);
        as(w).contentType(ContentType.JSON).body("[]").post("/v1/audit/events").then().statusCode(400);
        as(w).contentType(ContentType.JSON).body("null").post("/v1/audit/events").then().statusCode(400);
        as(w).contentType(ContentType.TEXT).body("hello").post("/v1/audit/events").then().statusCode(415);
    }

    @Test
    void zeroRecordCountIsValid() {
        String tenant = newTenant();
        post(writer(tenant), with(accessEvent("evt-0"), "recordCount", 0)).statusCode(201);
        access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO).body("eventCount", equalTo(1))
                .body("totalRecordCount", equalTo(0));
    }

    @Test
    void problemBodiesNeverLeakInternals() {
        post(writer(newTenant()), with(accessEvent("e"), "recordCount", "x")).statusCode(400)
                .body("detail", containsString("Invalid audit event"));
    }
}
