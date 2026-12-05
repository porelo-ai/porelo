package org.fuin.porelo.agent.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** Tests for what configures a {@link PiFamilyJsonFormatter}: the events an agent drops. */
class PiFamilyJsonFormatterConfigurationTest {

    /** An event of an agent's own whose type reads as an error, so only its silence hides it. */
    private static final String OWN_EVENT = "{\"type\":\"own_error_tally\",\"error\":\"tally\"}";

    @Test
    void anAgentsOwnSilentEventIsDropped() {

        // Prevents an agent's bookkeeping event from showing in the log as an error.
        final PiFamilyJsonFormatter formatter =
                new PiFamilyJsonFormatter(Set.of("own_error_tally"));

        assertThat(formatter.format(OWN_EVENT)).isNull();
    }

    @Test
    void withoutTheConfigurationTheSameEventShowsAsAnError() {

        // Prevents the configuration from hiding an event of an agent that did not name it.
        assertThat(new PiFamilyJsonFormatter().format(OWN_EVENT)).isEqualTo("[error] tally");
    }

    @Test
    void theSilentEventsAreTheFamilysAndTheAgentsOwn() {
        assertThat(new PiFamilyJsonFormatter().silentEvents())
                .isEqualTo(PiFamilyJsonFormatter.SILENT_EVENTS);
        assertThat(new PiFamilyJsonFormatter(Set.of("advisor_cost_changed")).silentEvents())
                .containsAll(PiFamilyJsonFormatter.SILENT_EVENTS)
                .contains("advisor_cost_changed")
                .hasSize(PiFamilyJsonFormatter.SILENT_EVENTS.size() + 1);
    }
}
