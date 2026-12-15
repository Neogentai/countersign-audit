package dev.countersign.audit.query;

import dev.countersign.audit.common.Timestamps;
import dev.countersign.audit.common.Validation;
import jakarta.ws.rs.core.MultivaluedMap;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

/**
 * Query-string rules. Every parameter arrives as a String so bad input is a 400 with the field named,
 * not the 404 Jakarta REST returns when a typed parameter fails to convert.
 */
final class QueryParams {

    static final int DEFAULT_LIMIT = 100;
    static final int MAX_LIMIT = 1000;

    private QueryParams() {}

    /** Half-open occurrence-time window [from, to), normalised to UTC. */
    record Window(Instant from, Instant to) {}

    /**
     * Keyset position: the last (occurredAt, id) returned. Opaque to clients (base64url of
     * "epochMicros:id") so the encoding can change without breaking them.
     */
    record Cursor(Instant occurredAt, long id) {

        String encode() {
            long micros = Math.addExact(Math.multiplyExact(occurredAt.getEpochSecond(), 1_000_000L),
                    occurredAt.getNano() / 1_000);
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString((micros + ":" + id).getBytes(StandardCharsets.UTF_8));
        }

        static Cursor decode(String raw) {
            String decoded = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            if (colon < 1) {
                throw new IllegalArgumentException("malformed cursor");
            }
            long micros = Long.parseLong(decoded.substring(0, colon));
            long id = Long.parseLong(decoded.substring(colon + 1));
            Instant at = Instant.ofEpochSecond(Math.floorDiv(micros, 1_000_000L),
                    Math.floorMod(micros, 1_000_000L) * 1_000L);
            if (!Timestamps.isSupported(at)) {
                throw new IllegalArgumentException("cursor position out of range");
            }
            return new Cursor(at, id);
        }
    }

    /**
     * Rejects present-but-empty ({@code ?userId=}) and repeated ({@code ?userId=a&userId=b}) parameters.
     * The framework would otherwise turn the first into "no filter" (silently widening an audit query)
     * and quietly pick one value for the second.
     */
    static void rejectAmbiguous(Validation v, MultivaluedMap<String, String> query, String... names) {
        for (String name : names) {
            List<String> values = query.get(name);
            if (values == null) {
                continue;
            }
            if (values.size() > 1) {
                v.reject(name, "must not be repeated");
            } else if (values.getFirst().isEmpty()) {
                v.reject(name, "must not be empty when present");
            }
        }
    }

    static Window window(Validation v, String from, String to) {
        Instant start = v.requiredTimestamp("from", from);
        Instant end = v.requiredTimestamp("to", to);
        if (start != null && end != null && !start.isBefore(end)) {
            v.reject("from", "must be earlier than to");
        }
        return new Window(start, end);
    }

    static int limit(Validation v, String raw) {
        if (raw == null) {
            return DEFAULT_LIMIT;
        }
        try {
            int value = Integer.parseInt(raw);
            if (value >= 1 && value <= MAX_LIMIT) {
                return value;
            }
        } catch (NumberFormatException ignored) {
            // reported below
        }
        v.reject("limit", "must be an integer between 1 and " + MAX_LIMIT);
        return DEFAULT_LIMIT;
    }

    static Cursor cursor(Validation v, String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return Cursor.decode(raw);
        } catch (RuntimeException e) {
            v.reject("cursor", "is not a cursor returned by this API");
            return null;
        }
    }
}
