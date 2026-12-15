package dev.countersign.audit.common;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Collects field errors so a client sees every problem in one 400, and holds the shared rules for
 * text and timestamp inputs (used by both the event body and the query string).
 */
public final class Validation {

    public static final int MAX_TEXT_LENGTH = 256;
    static final String TIMESTAMP_RULE =
            "must be an ISO 8601 timestamp with a timezone offset, e.g. 2026-10-22T14:00:00Z (encode '+' as %2B in URLs)";

    private final List<Problem.FieldError> errors = new ArrayList<>();

    public void reject(String field, String message) {
        errors.add(new Problem.FieldError(field, message));
    }

    /** A non-blank string of at most {@value #MAX_TEXT_LENGTH} characters, or null after recording why not. */
    public String requiredText(String field, Object value) {
        if (value == null) {
            reject(field, "is required");
            return null;
        }
        return text(field, value);
    }

    /** Absent (null) means "not given"; a present value must satisfy the same rules as a required one. */
    public String optionalText(String field, Object value) {
        return value == null ? null : text(field, value);
    }

    /** A required timestamp with an explicit offset, normalised to UTC. */
    public Instant requiredTimestamp(String field, Object value) {
        String raw = requiredText(field, value);
        if (raw == null) {
            return null;
        }
        return Timestamps.parseWithOffset(raw).orElseGet(() -> {
            reject(field, TIMESTAMP_RULE);
            return null;
        });
    }

    public void throwIfInvalid(String detail) {
        if (!errors.isEmpty()) {
            throw new AuditException.InvalidRequest(detail, errors);
        }
    }

    private String text(String field, Object value) {
        if (!(value instanceof String s)) {
            reject(field, "must be a string");
            return null;
        }
        if (s.isBlank()) {
            reject(field, "must not be empty");
            return null;
        }
        if (s.length() > MAX_TEXT_LENGTH) {
            reject(field, "must be at most " + MAX_TEXT_LENGTH + " characters");
            return null;
        }
        if (!isStorable(s)) {
            reject(field, "must not contain control characters or unpaired surrogates");
            return null;
        }
        return s;
    }

    /**
     * Postgres rejects NUL, and the JDBC driver silently rewrites an unpaired surrogate to '?', so two
     * different eventIds could be stored as the same key. Both must be a 400, never a 500 or a merge.
     */
    private static boolean isStorable(String s) {
        return s.codePoints().noneMatch(cp -> Character.isISOControl(cp) || Character.getType(cp) == Character.SURROGATE);
    }
}
