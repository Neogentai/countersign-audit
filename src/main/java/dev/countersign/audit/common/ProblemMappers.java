package dev.countersign.audit.common;

import io.quarkus.logging.Log;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.net.URI;
import java.util.List;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.exc.MismatchedInputException;

/** The one place that turns exceptions into HTTP responses (RFC 9457 problem+json). */
public class ProblemMappers {

    /** Seconds a producer should wait before retrying after a 503. */
    static final String RETRY_AFTER_SECONDS = "2";

    @ServerExceptionMapper
    public Response audit(AuditException e, UriInfo uri) {
        return switch (e) {
            case AuditException.InvalidRequest invalid -> respond(new Problem(URI.create("about:blank"),
                    "Bad Request", 400, invalid.getMessage(), instance(uri), invalid.errors()));
            case AuditException.Conflict conflict -> respond(Problem.of(409, "Conflict", conflict.getMessage(),
                    instance(uri)));
            case AuditException.Unavailable unavailable -> {
                Log.warnf(unavailable.getCause(), "Transient storage failure on %s", uri.getPath());
                yield Response.status(503).type(Problem.MEDIA_TYPE).header("Retry-After", RETRY_AFTER_SECONDS)
                        .entity(Problem.of(503, "Service Unavailable",
                                "Transient storage failure; nothing was recorded. Retry the same request.",
                                instance(uri)))
                        .build();
            }
        };
    }

    /** Wrong JSON shape (for example an array instead of an object). Beats Quarkus' empty-body 400. */
    @ServerExceptionMapper
    public Response mismatchedInput(MismatchedInputException e, UriInfo uri) {
        return respond(new Problem(URI.create("about:blank"), "Bad Request", 400,
                "Request body must be a JSON object", instance(uri), List.of()));
    }

    /** Malformed JSON. */
    @ServerExceptionMapper
    public Response unreadableJson(JacksonException e, UriInfo uri) {
        return respond(Problem.of(400, "Bad Request", "Request body is not valid JSON", instance(uri)));
    }

    /** Framework-raised 404/405/415 and friends: keep the status, normalise the body. */
    @ServerExceptionMapper
    public Response web(WebApplicationException e, UriInfo uri) {
        int status = e.getResponse().getStatus();
        if (status >= 500) {
            Log.error("Request failed", e);
        }
        Response.ResponseBuilder builder = Response.status(status).type(Problem.MEDIA_TYPE)
                .entity(Problem.of(status, title(status), null, instance(uri)));
        e.getResponse().getHeaders().forEach((name, values) -> {
            if (!name.equalsIgnoreCase("Content-Type")) {
                values.forEach(v -> builder.header(name, v));
            }
        });
        return builder.build();
    }

    /** Anything else is a bug: log the stack, leak nothing (no SQL, hostnames or messages). */
    @ServerExceptionMapper
    public Response unexpected(Exception e, UriInfo uri) {
        Log.error("Unhandled exception", e);
        return respond(Problem.of(500, "Internal Server Error", "An unexpected error occurred", instance(uri)));
    }

    private static Response respond(Problem p) {
        return Response.status(p.status()).type(Problem.MEDIA_TYPE).entity(p).build();
    }

    private static String title(int status) {
        Response.Status s = Response.Status.fromStatusCode(status);
        return s == null ? "HTTP " + status : s.getReasonPhrase();
    }

    private static URI instance(UriInfo uri) {
        return URI.create(uri.getPath());
    }
}
