package dev.countersign.audit.event;

import dev.countersign.audit.common.AuditException;
import dev.countersign.audit.common.Validation;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Validates a raw JSON object into an {@link AuditEvent}, reporting every field error at once.
 *
 * <p>Deliberately type-strict instead of binding to a typed DTO: Jackson's default coercions would
 * silently accept {@code "recordCount": 25.7} (truncated to 25) or {@code "recordCount": "25"}, and an
 * audit count must never be guessed. Unknown fields are ignored (tolerant reader, so producers can add
 * fields before this service knows them); a {@code tenantId} in the body is never read.
 */
final class EventParser {

    /**
     * 2^53 - 1: the largest integer every JSON parser represents exactly (RFC 7493, I-JSON). Totals are
     * summed as arbitrary-precision numbers, so many large events cannot overflow a query.
     */
    static final long MAX_RECORD_COUNT = 9_007_199_254_740_991L;

    private static final String KIND_RULE = "must be one of " + Arrays.stream(AuditEvent.Kind.values())
            .map(Enum::name).collect(Collectors.joining(", "));

    private EventParser() {}

    static AuditEvent parse(Map<String, Object> body) {
        if (body == null) {
            throw new AuditException.InvalidRequest("Request body must be a JSON object", List.of());
        }
        var v = new Validation();
        String eventId = v.requiredText("eventId", body.get("eventId"));
        AuditEvent.Kind kind = kind(v, body.get("kind"));
        String serviceName = v.requiredText("serviceName", body.get("serviceName"));
        String userId = v.requiredText("userId", body.get("userId"));
        String datasetId = v.requiredText("datasetId", body.get("datasetId"));
        String providerId = v.optionalText("providerId", body.get("providerId"));
        Instant occurredAt = v.requiredTimestamp("occurredAt", body.get("occurredAt"));
        Long recordCount = recordCount(v, body.get("recordCount"));
        if (kind == AuditEvent.Kind.INGEST && body.get("providerId") == null) {
            v.reject("providerId", "is required for INGEST events");
        }
        v.throwIfInvalid("Invalid audit event");
        return new AuditEvent(eventId, kind, serviceName, userId, datasetId, providerId, occurredAt, recordCount);
    }

    private static AuditEvent.Kind kind(Validation v, Object value) {
        String raw = v.requiredText("kind", value);
        if (raw == null) {
            return null;
        }
        for (AuditEvent.Kind kind : AuditEvent.Kind.values()) {
            if (kind.name().equals(raw)) {
                return kind;
            }
        }
        v.reject("kind", KIND_RULE);
        return null;
    }

    /** Jackson maps JSON integers to Integer/Long/BigInteger and anything with a fraction to Double. */
    private static Long recordCount(Validation v, Object value) {
        if (value == null) {
            v.reject("recordCount", "is required");
            return null;
        }
        if (!(value instanceof Integer || value instanceof Long || value instanceof BigInteger)) {
            v.reject("recordCount", "must be a JSON integer");
            return null;
        }
        if (value instanceof BigInteger || ((Number) value).longValue() > MAX_RECORD_COUNT) {
            v.reject("recordCount", "must be at most " + MAX_RECORD_COUNT);
            return null;
        }
        long count = ((Number) value).longValue();
        if (count < 0) {
            v.reject("recordCount", "must be zero or greater");
            return null;
        }
        return count;
    }
}
