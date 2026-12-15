package dev.countersign.audit.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.countersign.audit.common.AuditException;
import dev.countersign.audit.common.Validation;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QueryParamsTest {

    @ParameterizedTest
    @ValueSource(strings = {"2026-10-22T14:00:00.123456Z", "1969-12-31T23:59:59.999999Z", "0001-01-01T00:00:00Z"})
    void cursorRoundTripsAtMicrosecondPrecision(String at) {
        var cursor = new QueryParams.Cursor(Instant.parse(at), 42L);
        assertThat(QueryParams.Cursor.decode(cursor.encode())).isEqualTo(cursor);
    }

    @ParameterizedTest // "", junk, "not-a-cursor", ":1", "6311390400000000000:1" (year ~202000)
    @ValueSource(strings = {"", "!!!", "bm90LWEtY3Vyc29y", "OjE", "NjMxMTM5MDQwMDAwMDAwMDAwMDox"})
    void garbageCursorIsRejected(String raw) {
        var v = new Validation();
        assertThat(QueryParams.cursor(v, raw)).isNull();
        assertThatThrownBy(() -> v.throwIfInvalid("x")).isInstanceOf(AuditException.InvalidRequest.class);
    }

    @Test
    void windowMustBeNonEmptyAndHalfOpen() {
        var v = new Validation();
        QueryParams.window(v, "2026-10-22T14:00:00Z", "2026-10-22T16:00:00+02:00"); // same instant
        assertThatThrownBy(() -> v.throwIfInvalid("x")).isInstanceOf(AuditException.InvalidRequest.class);

        var ok = new Validation();
        var window = QueryParams.window(ok, "2026-10-22T14:00:00+02:00", "2026-10-22T15:00:00Z");
        ok.throwIfInvalid("x");
        assertThat(window.from()).isEqualTo(Instant.parse("2026-10-22T12:00:00Z"));
    }

    @Test
    void limitDefaultsAndIsBounded() {
        var v = new Validation();
        assertThat(QueryParams.limit(v, null)).isEqualTo(QueryParams.DEFAULT_LIMIT);
        assertThat(QueryParams.limit(v, "1")).isEqualTo(1);
        assertThat(QueryParams.limit(v, "1000")).isEqualTo(1000);
        v.throwIfInvalid("x");
    }
}
