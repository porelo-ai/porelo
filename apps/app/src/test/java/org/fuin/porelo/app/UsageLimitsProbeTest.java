package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.fuin.porelo.app.identity.Probe;
import org.junit.jupiter.api.Test;

/** Doctor names the installed agents a program that starts tasks cannot hold a start back for. */
class UsageLimitsProbeTest {

    @Test
    void namesEachAgentThatDoesNotReadUsage() {
        final Probe probe =
                UsageLimitsProbe.of(List.of("one", "two", "three"), List.of("two", "three"));

        assertThat(probe.name()).isEqualTo("usage limits");
        assertThat(probe.healthy()).as("an agent's own choice, never a fault").isTrue();
        assertThat(probe.detail()).isEqualTo("not reported by two, three");
    }

    @Test
    void saysWhenEveryAgentReportsAndWhenNoneIsInstalled() {
        assertThat(UsageLimitsProbe.of(List.of("one"), List.of()).detail())
                .isEqualTo("reported by every installed agent");
        assertThat(UsageLimitsProbe.of(List.of(), List.of()).detail())
                .isEqualTo("no agent installed");
    }
}
