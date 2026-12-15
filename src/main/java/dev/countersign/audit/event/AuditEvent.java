package dev.countersign.audit.event;

import java.time.Instant;

/**
 * A validated audit event as the producer described it. Tenant and reporter are not here on purpose:
 * they come only from the verified token (see {@link dev.countersign.audit.common.Caller}).
 * {@code occurredAt} is already normalised to UTC and truncated to microseconds (Postgres precision),
 * so a stored event and a replay compare equal with {@link #equals}.
 */
public record AuditEvent(
        String eventId,
        Kind kind,
        String serviceName,
        String userId,
        String datasetId,
        String providerId,
        Instant occurredAt,
        long recordCount) {

    public enum Kind { INGEST, ACCESS }
}
