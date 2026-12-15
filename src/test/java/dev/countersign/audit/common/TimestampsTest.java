package dev.countersign.audit.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class TimestampsTest {

    @ParameterizedTest
    @CsvSource({
            "2026-10-22T14:00:00Z, 2026-10-22T14:00:00Z",
            "2026-10-22T14:00Z, 2026-10-22T14:00:00Z",
            "2026-10-22T16:00:00+02:00, 2026-10-22T14:00:00Z",
            "2026-10-22T09:30:00-04:30, 2026-10-22T14:00:00Z",
            "2026-10-22T14:00:00.1234567Z, 2026-10-22T14:00:00.123456Z"})
    void acceptsOffsetsAndNormalisesToUtc(String input, String expected) {
        assertThat(Timestamps.parseWithOffset(input)).contains(Instant.parse(expected));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-10-22T14:00:00", "2026-10-22", "14:00:00Z", "2026-10-22 14:00:00Z",
            "2026-10-22T14:00:00Z[UTC]", "+10000-01-01T00:00:00Z", "yesterday", ""})
    void rejectsMissingZonesAndOtherFormats(String input) {
        assertThat(Timestamps.parseWithOffset(input)).isEmpty();
    }
}
