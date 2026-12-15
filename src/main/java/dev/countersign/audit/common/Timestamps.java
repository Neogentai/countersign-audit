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

    /**
     * Empty when the text is not an ISO 8601 date-time with an offset, or is outside years 1..9999.
     * Truncates to microseconds because that is what timestamptz stores.
     */
    public static Optional<Instant> parseWithOffset(String text) {
        try {
            OffsetDateTime parsed = OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
            if (parsed.getYear() < 1 || parsed.getYear() > 9999) {
                return Optional.empty();
            }
            return Optional.of(parsed.toInstant().truncatedTo(ChronoUnit.MICROS));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }
}
