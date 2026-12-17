package org.fuin.porelo.app.agents;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterDescription.Service;
import org.junit.jupiter.api.Test;

/** The service line of {@code porelo agents --verbose} shows the contract's major and minor. */
class AgentsCommandServiceLineTest {

    @Test
    void showsTheMajorAndTheMinorTheAgentDescribes() {
        assertThat(
                        AgentsCommand.serviceLine(
                                new Service(
                                        "agent",
                                        "Agent",
                                        7,
                                        2,
                                        List.of("definition", "build-command"),
                                        List.of())))
                .isEqualTo(
                        "             service: agent Agent 7.2 functions: definition, build-command");
        assertThat(
                        AgentsCommand.serviceLine(
                                new Service("agent", "Agent", 7, List.of("definition"), List.of())))
                .contains("Agent 7.0 functions");
    }
}
