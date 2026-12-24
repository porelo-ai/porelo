package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Harm: a helper, one added later among them, takes the memory of the whole machine. */
class HelperScopeTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "gate",
                "mcp",
                "egress",
                "vault",
                "repository",
                "watcher",
                "relay",
                "builds",
                "source-builds-example",
                "one-nobody-listed"
            })
    void everyHelperHasABoundAndLosesOnlyTheProcessThatMetIt(final String helper) {
        assertThat(HelperScope.bounds(helper))
                .anyMatch(each -> each.startsWith("MemoryMax="))
                .anyMatch(each -> each.startsWith("TasksMax="))
                .contains("OOMPolicy=continue");
    }

    @ParameterizedTest
    @ValueSource(strings = {"gate", "mcp", "egress"})
    void whatTheAgentAsksAsMuchAsItLikesYieldsToTheMachine(final String helper) {
        assertThat(HelperScope.bounds(helper)).contains("CPUWeight=50");
    }
}
