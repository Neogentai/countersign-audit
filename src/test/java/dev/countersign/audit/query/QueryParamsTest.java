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
        // Separators and non-ASCII inside ids must survive the encoding.
        var cursor = new QueryParams.Cursor(Instant.parse(at), "svc.with.dots:and:colons", "évt/42.x");
        assertThat(QueryParams.Cursor.decode(cursor.encode())).isEqualTo(cursor);
    }

    @Test
    void cursorCarriesNoGlobalSequenceOnlyTheCallersOwnKeys() {
        String encoded = new QueryParams.Cursor(Instant.parse("2026-10-22T14:00:00Z"), "svc-a", "evt-1").encode();
        assertThat(encoded.split("\\.")).hasSize(3);
    }

    @Test
    void outOfRangeCursorIsRejectedBeforeReachingTheDatabase() {
        String farFuture = new QueryParams.Cursor(Instant.parse("+202000-01-01T00:00:00Z"), "s", "e").encode();
        assertRejected(farFuture);
    }

    @ParameterizedTest // empty, junk, plain base64 without parts, two parts, non-numeric time part
    @ValueSource(strings = {"", "!!!", "bm90LWEtY3Vyc29y", "MQ.cw", "eA.cw.ZQ"})
    void garbageCursorIsRejected(String raw) {
        assertRejected(raw);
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

    private static void assertRejected(String raw) {
        var v = new Validation();
        assertThat(QueryParams.cursor(v, raw)).isNull();
        assertThatThrownBy(() -> v.throwIfInvalid("x")).isInstanceOf(AuditException.InvalidRequest.class);
    }
}
