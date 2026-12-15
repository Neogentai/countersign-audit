package dev.countersign.audit.common;

import jakarta.enterprise.context.RequestScoped;
import jakarta.json.JsonString;
import jakarta.ws.rs.NotAuthorizedException;
import org.eclipse.microprofile.jwt.JsonWebToken;

/**
 * Resolves the {@link Caller} from the verified token. Tenant isolation derives only from here:
 * no request body field or header is ever consulted for the tenant.
 */
@RequestScoped
public class CallerContext {

    public static final String TENANT_CLAIM = "tenantId";

    private final JsonWebToken jwt;

    public CallerContext(JsonWebToken jwt) {
        this.jwt = jwt;
    }

    public Caller current() {
        String tenantId = stringClaim(TENANT_CLAIM);
        String subject = jwt.getSubject();
        // SmallRye already requires tenantId (smallrye.jwt.required.claims); this is defence in depth
        // against an empty or non-string claim.
        if (isBlank(tenantId) || isBlank(subject)) {
            throw new NotAuthorizedException("Token must carry non-empty tenantId and sub claims", "Bearer");
        }
        return new Caller(tenantId, subject);
    }

    private String stringClaim(String name) {
        Object value = jwt.getClaim(name);
        if (value instanceof JsonString json) {
            return json.getString();
        }
        return value instanceof String s ? s : null;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
