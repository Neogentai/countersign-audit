package dev.countersign.audit.common;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

/** ISO 8601 timestamps that must carry a zone offset ("Z" or "+05:00"), normalised to UTC. */
public final class Timestamps {

    private Timestamps() {}

    private static final Instant MIN = Instant.parse("0001-01-01T00:00:00Z");
    private static final Instant MAX = Instant.parse("9999-12-31T23:59:59.999999Z");

    /**
     * Empty when the text is not an ISO 8601 date-time with an offset, or is outside the supported range.
     * Truncates to microseconds because that is what timestamptz stores.
     */
    public static Optional<Instant> parseWithOffset(String text) {
        try {
            Instant instant = OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant()
                    .truncatedTo(ChronoUnit.MICROS);
            return isSupported(instant) ? Optional.of(instant) : Optional.empty();
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /** Years 1..9999 UTC: well inside timestamptz, and what ISO 8601 without extensions can express. */
    public static boolean isSupported(Instant instant) {
        return !instant.isBefore(MIN) && !instant.isAfter(MAX);
    }
}
