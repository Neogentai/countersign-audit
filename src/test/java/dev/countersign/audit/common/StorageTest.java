package dev.countersign.audit.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class StorageTest {

    @ParameterizedTest
    @ValueSource(strings = {"08006", "08001", "40001", "40P01", "53300", "57014", "57P01", "55P03"})
    void transientStatesBecome503(String sqlState) {
        assertThat(Storage.translate(new SQLException("x", sqlState))).isInstanceOf(AuditException.Unavailable.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"23505", "23514", "42P01", "22008"})
    void bugsAndBadDataStay500(String sqlState) {
        assertThat(Storage.translate(new SQLException("x", sqlState))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void poolTimeoutsWithoutSqlStateAreTransient() {
        assertThat(Storage.isTransient(new SQLException("Sorry, acquisition timeout!"))).isTrue();
        assertThat(Storage.isTransient(new SQLTransientConnectionException("x", "XX000"))).isTrue();
    }
}
