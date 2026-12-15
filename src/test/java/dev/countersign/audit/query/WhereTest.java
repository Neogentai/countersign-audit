package dev.countersign.audit.query;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WhereTest {

    @Test
    void andReturnsANewClauseAndLeavesTheBaseUntouched() {
        Where base = Where.of("tenant_id = ?", "t");
        Where narrowed = base.and("(occurred_at, id) > (?, ?)", "x", 1L);

        assertThat(base.sql()).isEqualTo("where tenant_id = ?");
        assertThat(base.params()).containsExactly("t");
        assertThat(narrowed.sql()).isEqualTo("where tenant_id = ? and (occurred_at, id) > (?, ?)");
        assertThat(narrowed.params()).containsExactly("t", "x", 1L);
    }

    @Test
    void optionalFiltersAreAddedOnlyWhenPresent() {
        Where where = Where.of("tenant_id = ?", "t")
                .andEqualsIfPresent("user_id", null)
                .andEqualsIfPresent("service_name", "svc");
        assertThat(where.sql()).isEqualTo("where tenant_id = ? and service_name = ?");
        assertThat(where.params()).containsExactly("t", "svc");
    }
}
