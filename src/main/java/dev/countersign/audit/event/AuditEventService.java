package dev.countersign.audit.event;

import dev.countersign.audit.common.AuditException;
import dev.countersign.audit.common.Caller;
import dev.countersign.audit.event.AuditEventRepository.Outcome;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Instant;

/**
 * The acceptance rule: first delivery is stored, an identical replay is a no-op, and different data
 * under the same (tenant, reporting service, eventId) key is a conflict. Atomicity and the
 * concurrent-duplicate guarantee come from the repository's single INSERT ... ON CONFLICT.
 */
@ApplicationScoped
public class AuditEventService {

    public sealed interface Acceptance {
        Instant receivedAt();

        record Accepted(Instant receivedAt) implements Acceptance {}

        record Duplicate(Instant receivedAt) implements Acceptance {}
    }

    private final AuditEventRepository repository;

    public AuditEventService(AuditEventRepository repository) {
        this.repository = repository;
    }

    public Acceptance accept(Caller caller, AuditEvent event) {
        return switch (repository.insertOrFetch(caller, event)) {
            case Outcome.Inserted inserted -> new Acceptance.Accepted(inserted.receivedAt());
            case Outcome.AlreadyStored existing when existing.stored().equals(event) ->
                    new Acceptance.Duplicate(existing.receivedAt());
            case Outcome.AlreadyStored ignored -> throw new AuditException.Conflict("eventId '" + event.eventId()
                    + "' was already recorded for this reporting service with different data");
        };
    }
}
