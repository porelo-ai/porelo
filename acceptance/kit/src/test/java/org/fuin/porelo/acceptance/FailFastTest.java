package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.opentest4j.TestAbortedException;

class FailFastTest {

    @AfterEach
    void forget() {
        FailFast.reset();
    }

    @Test
    void aScenarioAfterAFailureIsSkippedNamingTheFirstFailure() {
        FailFast.failed("first (a.feature:3)");
        FailFast.failed("second (b.feature:9)");

        assertThatThrownBy(() -> FailFast.skipIfFailed(true))
                .isInstanceOf(TestAbortedException.class)
                .hasMessageContaining("first (a.feature:3)")
                .hasMessageNotContaining("second");
    }

    @Test
    void offRunsEveryScenarioAfterAFailure() {
        FailFast.failed("first (a.feature:3)");

        assertThatCode(() -> FailFast.skipIfFailed(false)).doesNotThrowAnyException();
    }

    @Test
    void onRunsEveryScenarioWhileNoneFailed() {
        assertThatCode(() -> FailFast.skipIfFailed(true)).doesNotThrowAnyException();
    }
}
