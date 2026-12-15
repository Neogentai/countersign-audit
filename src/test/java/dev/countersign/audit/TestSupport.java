package dev.countersign.audit;

import static io.restassured.RestAssured.given;

import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import io.smallrye.jwt.build.Jwt;
import io.smallrye.jwt.build.JwtClaimsBuilder;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;
import java.util.UUID;

/** Token minting, event bodies and request shortcuts shared by the tests. */
public final class TestSupport {

    public static final String ISSUER = "https://issuer.countersign.local";
    public static final String AUDIENCE = "countersign-audit";
    public static final String WRITE = "audit:write";
    public static final String READ = "audit:read";

    private TestSupport() {}

    /** A fresh tenant per test keeps tests independent on the shared Dev Services database. */
    public static String newTenant() {
        return "tenant-" + UUID.randomUUID();
    }

    public static JwtClaimsBuilder claims(String tenantId, String sub, String scope) {
        JwtClaimsBuilder builder = Jwt.issuer(ISSUER).audience(AUDIENCE).subject(sub).claim("scope", scope)
                .expiresIn(Duration.ofMinutes(10));
        return tenantId == null ? builder : builder.claim("tenantId", tenantId);
    }

    /** Signed with the dev private key (smallrye.jwt.sign.key.location in the test profile). */
    public static String token(String tenantId, String sub, String scope) {
        return claims(tenantId, sub, scope).sign();
    }

    public static String writer(String tenantId) {
        return token(tenantId, "svc-dataset-query", WRITE);
    }

    public static String reader(String tenantId) {
        return token(tenantId, "auditor-1", READ);
    }

    /** The example event from the brief; tests override fields as needed. */
    public static Map<String, Object> accessEvent(String eventId) {
        var m = new LinkedHashMap<String, Object>();
        m.put("eventId", eventId);
        m.put("kind", "ACCESS");
        m.put("serviceName", "dataset-query");
        m.put("userId", "user-b");
        m.put("datasetId", "dataset-a");
        m.put("occurredAt", "2026-10-22T14:00:00Z");
        m.put("recordCount", 25);
        return m;
    }

    public static Map<String, Object> ingestEvent(String eventId, String providerId, long count) {
        var m = new LinkedHashMap<String, Object>();
        m.put("eventId", eventId);
        m.put("kind", "INGEST");
        m.put("serviceName", "ingest-gateway");
        m.put("userId", "svc-loader");
        m.put("datasetId", "dataset-a");
        m.put("providerId", providerId);
        m.put("occurredAt", "2026-10-22T14:00:00Z");
        m.put("recordCount", count);
        return m;
    }

    public static <V> Map<String, V> with(Map<String, V> base, String key, V value) {
        var m = new LinkedHashMap<>(base);
        m.put(key, value);
        return m;
    }

    public static <V> Map<String, V> without(Map<String, V> base, String key) {
        var m = new LinkedHashMap<>(base);
        m.remove(key);
        return m;
    }

    /** Minimal JSON writer: strings quoted, numbers/booleans/null raw, RawJson verbatim. */
    public static String json(Map<String, Object> map) {
        var joiner = new StringJoiner(",", "{", "}");
        map.forEach((k, v) -> joiner.add(quote(k) + ":" + value(v)));
        return joiner.toString();
    }

    /** A JSON fragment inserted verbatim, e.g. {@code new RawJson("25.5")}. */
    public record RawJson(String json) {}

    private static String value(Object v) {
        if (v == null) {
            return "null";
        }
        if (v instanceof RawJson raw) {
            return raw.json();
        }
        if (v instanceof Number || v instanceof Boolean) {
            return v.toString();
        }
        return quote(v.toString());
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    public static RequestSpecification as(String token) {
        return given().header("Authorization", "Bearer " + token);
    }

    public static ValidatableResponse post(String token, Map<String, Object> event) {
        return as(token).contentType(ContentType.JSON).body(json(event)).post("/v1/audit/events").then();
    }

    /** Test set-up: the event must be newly accepted, so a broken set-up can never pass silently. */
    public static void accepted(String token, Map<String, Object> event) {
        post(token, event).statusCode(201);
    }

    public static ValidatableResponse access(String token, String datasetId, String from, String to) {
        return as(token).queryParam("datasetId", datasetId).queryParam("from", from).queryParam("to", to)
                .get("/v1/audit/access").then();
    }

    public static ValidatableResponse ingest(String token, String from, String to) {
        return as(token).queryParam("from", from).queryParam("to", to).get("/v1/audit/ingest-counts").then();
    }

    public static final String DAY_FROM = "2026-10-22T00:00:00Z";
    public static final String DAY_TO = "2026-10-23T00:00:00Z";
}
