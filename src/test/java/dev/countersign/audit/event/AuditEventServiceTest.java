package dev.countersign.audit.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.countersign.audit.common.AuditException;
import dev.countersign.audit.common.Caller;
import dev.countersign.audit.event.AuditEventRepository.Outcome;
import dev.countersign.audit.event.AuditEventService.Acceptance;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** The acceptance rule in isolation, against a stub repository (no database). */
class AuditEventServiceTest {

    private static final Caller CALLER = new Caller("tenant-a", "svc-a");
    private static final Instant RECEIVED = Instant.parse("2026-12-15T10:00:00Z");
    private static final AuditEvent EVENT = new AuditEvent("evt-1", AuditEvent.Kind.ACCESS, "dataset-query",
            "user-b", "dataset-a", null, Instant.parse("2026-10-22T14:00:00Z"), 25);

    private static AuditEventService serviceReturning(Outcome outcome) {
        return new AuditEventService(new AuditEventRepository(null) {
            @Override
            public Outcome insertOrFetch(Caller caller, AuditEvent event) {
                return outcome;
            }
        });
    }

    @Test
    void firstDeliveryIsAccepted() {
        assertThat(serviceReturning(new Outcome.Inserted(RECEIVED)).accept(CALLER, EVENT))
                .isEqualTo(new Acceptance.Accepted(RECEIVED));
    }

    @Test
    void identicalReplayIsADuplicateCarryingTheOriginalReceiptTime() {
        assertThat(serviceReturning(new Outcome.AlreadyStored(EVENT, RECEIVED)).accept(CALLER, EVENT))
                .isEqualTo(new Acceptance.Duplicate(RECEIVED));
    }

    @Test
    void differentDataUnderTheSameKeyIsAConflict() {
        AuditEvent stored = new AuditEvent("evt-1", AuditEvent.Kind.ACCESS, "dataset-query", "user-b",
                "dataset-a", null, EVENT.occurredAt(), 26);
        assertThatThrownBy(() -> serviceReturning(new Outcome.AlreadyStored(stored, RECEIVED)).accept(CALLER, EVENT))
                .isInstanceOf(AuditException.Conflict.class);
    }
}
