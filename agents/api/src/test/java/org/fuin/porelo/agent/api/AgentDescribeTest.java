package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterRecords;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Refuses incompatible programs and unadvertised calls before a task uses them. */
class AgentDescribeTest {
    @ParameterizedTest
    @ValueSource(ints = {7, 9})
    void refusesAnUnknownContractVersionByProgramName(int version) {
        final AdapterDescription description =
                AdapterDescription.of(
                        "example",
                        List.of(),
                        new AdapterDescription.Service(
                                "agent",
                                "Agent",
                                version,
                                List.of("definition", "build-command"),
                                List.of("api-key")));
        assertThatThrownBy(
                        () ->
                                AdapterRecords.description(
                                                AdapterRecords.answer(description),
                                                "/program/example")
                                        .checkedFor(AgentDirectory.SERVICE, AgentContracts.KNOWN))
                .as("an incompatible agent must be refused before a start uses it")
                .isInstanceOf(AdapterRefused.class)
                .hasMessageContaining("example")
                .satisfies(
                        ex ->
                                assertThat(((AdapterRefused) ex).reason())
                                        .as("the refusal preserves the machine-readable reason")
                                        .isEqualTo(AdapterRefused.Reason.VERSION_UNKNOWN));
    }

    @Test
    void anUnadvertisedFunctionIsNamedWithoutCallingTheProgram() {
        final AdapterDescription description =
                AdapterDescription.of(
                        "example",
                        List.of(),
                        AdapterDescription.Service.of(
                                AgentContracts.AGENT,
                                List.of("api-key"),
                                "definition",
                                "build-command"));
        final java.util.concurrent.atomic.AtomicBoolean called =
                new java.util.concurrent.atomic.AtomicBoolean();
        assertThatThrownBy(
                        () ->
                                InstalledAgent.supported(
                                        description,
                                        "Ended",
                                        () -> {
                                            called.set(true);
                                            return null;
                                        }))
                .as("asking an unadvertised function can run unsupported program behavior")
                .isInstanceOf(FunctionNotSupported.class)
                .hasMessageContaining("example")
                .hasMessageContaining("ended");
        assertThat(called).as("the program was not called").isFalse();
    }
}
