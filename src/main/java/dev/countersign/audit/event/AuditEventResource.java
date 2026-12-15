package dev.countersign.audit.event;

import dev.countersign.audit.common.CallerContext;
import dev.countersign.audit.common.Scopes;
import dev.countersign.audit.event.AuditEventService.Acceptance;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.Map;
import org.jboss.resteasy.reactive.RestResponse;

/** HTTP mapping only: parse, delegate, choose the status. */
@Path("/v1/audit/events")
@Produces(MediaType.APPLICATION_JSON)
public class AuditEventResource {

    /** Response body for 201 (first acceptance) and 200 (identical replay). */
    public record Acknowledgement(String eventId, String status, String receivedAt) {}

    private final CallerContext callerContext;
    private final AuditEventService service;

    public AuditEventResource(CallerContext callerContext, AuditEventService service) {
        this.callerContext = callerContext;
        this.service = service;
    }

    /**
     * 201 ACCEPTED: stored and committed. 200 DUPLICATE: identical replay, nothing changed.
     * 400 invalid event, 401/403 auth, 409 same key with different data, 503 transient (nothing stored).
     */
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @RolesAllowed(Scopes.WRITE)
    public RestResponse<Acknowledgement> accept(Map<String, Object> body) {
        var caller = callerContext.current();
        AuditEvent event = EventParser.parse(body);
        Acceptance acceptance = service.accept(caller, event);
        String receivedAt = acceptance.receivedAt().toString();
        return switch (acceptance) {
            case Acceptance.Accepted a -> RestResponse.status(RestResponse.Status.CREATED,
                    new Acknowledgement(event.eventId(), "ACCEPTED", receivedAt));
            case Acceptance.Duplicate d -> RestResponse.ok(
                    new Acknowledgement(event.eventId(), "DUPLICATE", receivedAt));
        };
    }
}
