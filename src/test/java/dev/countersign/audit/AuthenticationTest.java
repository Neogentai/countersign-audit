package dev.countersign.audit;

import static dev.countersign.audit.TestSupport.AUDIENCE;
import static dev.countersign.audit.TestSupport.DAY_FROM;
import static dev.countersign.audit.TestSupport.DAY_TO;
import static dev.countersign.audit.TestSupport.ISSUER;
import static dev.countersign.audit.TestSupport.READ;
import static dev.countersign.audit.TestSupport.WRITE;
import static dev.countersign.audit.TestSupport.access;
import static dev.countersign.audit.TestSupport.accessEvent;
import static dev.countersign.audit.TestSupport.claims;
import static dev.countersign.audit.TestSupport.ingest;
import static dev.countersign.audit.TestSupport.json;
import static dev.countersign.audit.TestSupport.newTenant;
import static dev.countersign.audit.TestSupport.post;
import static dev.countersign.audit.TestSupport.reader;
import static dev.countersign.audit.TestSupport.token;
import static dev.countersign.audit.TestSupport.writer;
import static io.restassured.RestAssured.given;

import io.restassured.http.ContentType;
import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.jwt.build.Jwt;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/** 401 = no/invalid credentials, 403 = valid credentials without the required scope. */
@QuarkusTest
class AuthenticationTest {

    @Test
    void missingTokenIs401OnEveryEndpoint() {
        given().contentType(ContentType.JSON).body(json(accessEvent("e"))).post("/v1/audit/events")
                .then().statusCode(401);
        given().queryParam("datasetId", "d").queryParam("from", DAY_FROM).queryParam("to", DAY_TO)
                .get("/v1/audit/access").then().statusCode(401);
        given().queryParam("from", DAY_FROM).queryParam("to", DAY_TO).get("/v1/audit/ingest-counts")
                .then().statusCode(401);
    }

    @Test
    void malformedTokenIs401() {
        post("not-a-jwt", accessEvent("e")).statusCode(401);
    }

    @Test
    void tokenSignedWithAnotherKeyIs401() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        String forged = claims(newTenant(), "svc", WRITE).sign(generator.generateKeyPair().getPrivate());
        post(forged, accessEvent("e")).statusCode(401);
    }

    @Test
    void unsignedAlgNoneTokenIs401() {
        var b64 = Base64.getUrlEncoder().withoutPadding();
        long exp = Instant.now().plusSeconds(600).getEpochSecond();
        String header = b64.encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String body = b64.encodeToString(("{\"iss\":\"" + ISSUER + "\",\"aud\":\"" + AUDIENCE
                + "\",\"sub\":\"svc\",\"tenantId\":\"t\",\"scope\":\"audit:write\",\"exp\":" + exp + "}")
                .getBytes(StandardCharsets.UTF_8));
        post(header + "." + body + ".", accessEvent("e")).statusCode(401);
    }

    @Test
    void expiredTokenIs401() {
        long now = Instant.now().getEpochSecond();
        String expired = claims(newTenant(), "svc", WRITE).issuedAt(now - 7200).expiresAt(now - 3600).sign();
        post(expired, accessEvent("e")).statusCode(401);
    }

    @Test
    void wrongIssuerOrAudienceIs401() {
        String wrongIssuer = Jwt.issuer("https://someone-else").audience(AUDIENCE).subject("svc")
                .claim("tenantId", newTenant()).claim("scope", WRITE).sign();
        String wrongAudience = Jwt.issuer(ISSUER).audience("another-service").subject("svc")
                .claim("tenantId", newTenant()).claim("scope", WRITE).sign();
        post(wrongIssuer, accessEvent("e")).statusCode(401);
        post(wrongAudience, accessEvent("e")).statusCode(401);
    }

    @Test
    void tokenWithoutTenantIs401() {
        post(token(null, "svc", WRITE), accessEvent("e")).statusCode(401);
        post(token("  ", "svc", WRITE), accessEvent("e")).statusCode(401);
    }

    @Test
    void tokenWithoutSubjectIs401() {
        String noSubject = Jwt.issuer(ISSUER).audience(AUDIENCE).claim("tenantId", newTenant())
                .claim("scope", WRITE).sign();
        post(noSubject, accessEvent("e")).statusCode(401);
    }

    @Test
    void readScopeCannotWrite() {
        post(reader(newTenant()), accessEvent("e")).statusCode(403);
    }

    @Test
    void writeScopeCannotRead() {
        String w = writer(newTenant());
        access(w, "dataset-a", DAY_FROM, DAY_TO).statusCode(403);
        ingest(w, DAY_FROM, DAY_TO).statusCode(403);
    }

    @Test
    void tokenWithoutAnyAuditScopeIs403() {
        String noScopes = token(newTenant(), "svc", "profile email");
        post(noScopes, accessEvent("e")).statusCode(403);
        access(noScopes, "dataset-a", DAY_FROM, DAY_TO).statusCode(403);
    }

    @Test
    void scopeClaimIsSpaceDelimited() {
        String tenant = newTenant();
        String both = token(tenant, "svc", READ + " " + WRITE);
        post(both, accessEvent("e")).statusCode(201);
        access(both, "dataset-a", DAY_FROM, DAY_TO).statusCode(200);
    }
}
