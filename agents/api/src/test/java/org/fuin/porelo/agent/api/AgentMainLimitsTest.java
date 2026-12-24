package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/** Tests for how an agent program takes {@code --limits} before its mode. */
class AgentMainLimitsTest {

    private static final AgentDefinition DEFINITION =
            AgentDefinitionReader.read(
                    new StringReader(
                            """
                            name: example
                            binary: example-cli

                            git_identity:
                              name: Example
                              email: noreply@example.com

                            headless:
                              prompt_flag: "-p"
                            """),
                    "test.yaml");

    private final List<LimitFactors> handed = new ArrayList<>();

    private final Agent agent =
            new TestAgent() {
                @Override
                public AgentDefinition definition() {
                    return DEFINITION;
                }

                @Override
                public Agent withLimits(LimitFactors limits) {
                    handed.add(limits);
                    return this;
                }
            };

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"describe", "definition"})
    void onlyServingOpensTheTelemetry(final String mode) {
        // Harm: a listing that asks each agent what it is waits for a collector once per agent.
        final List<String> made = new ArrayList<>();

        final int code =
                AgentMain.execute(
                        new org.fuin.porelo.wire.adapter.AdapterTelemetry<>(
                                "off",
                                () -> {
                                    throw new AssertionError(mode + " asks no collector");
                                },
                                (opened, routes) -> routes,
                                opened -> {}),
                        opened -> {
                            made.add(opened);
                            return agent;
                        },
                        new String[] {mode},
                        new PrintStream(out, true, StandardCharsets.UTF_8),
                        new PrintStream(err, true, StandardCharsets.UTF_8));

        assertThat(code).as("%s", err).isZero();
        assertThat(made).containsExactly("off");
    }

    private int run(String... arguments) {
        return AgentMain.execute(
                agent,
                arguments,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @Test
    void theLineBeforeTheModeReachesTheAgentOnceAndTheModeStillRuns() {
        assertThat(run("--limits", "services=2.0,retries=3", "describe")).isZero();

        assertThat(handed)
                .as("the factors Porelo named, handed to the agent before it serves")
                .containsExactly(LimitFactors.parse("services=2.0,retries=3.0"));
        assertThat(out.toString(StandardCharsets.UTF_8))
                .as("the mode after the line runs as without it")
                .contains("\"services\"");
    }

    @Test
    void withoutTheLineAProgramRunByHandTakesAllFourAtOne() {
        assertThat(run("describe")).isZero();
        assertThat(run()).as("no mode is describe, as before").isZero();

        assertThat(handed).containsExactly(LimitFactors.DEFAULT, LimitFactors.DEFAULT);
    }

    @Test
    void theDefinitionModePrintsTheDefinitionAsJsonBesideTheDescription() {
        assertThat(run("definition")).isZero();

        assertThat(out.toString(StandardCharsets.UTF_8))
                .as("what an operator or a test reads where the describe no longer carries it")
                .contains("\"name\"")
                .doesNotContain("\"services\"");
    }

    @Test
    void aBadLineEndsWithSixtyFourNamingWhatIsWrongBeforeAnythingRuns() {
        assertThat(run("--limits", "timeouts=2.0", "describe")).isEqualTo(64);
        assertThat(err.toString(StandardCharsets.UTF_8))
                .startsWith("--limits: 'timeouts' is no limit");

        assertThat(run("--limits")).as("the option without its line").isEqualTo(64);

        assertThat(handed).as("the agent is never served on a refused line").isEmpty();
        assertThat(out.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void anAgentThatCannotTakeItsFactorsEndsWithSeventyNamingWhy() {
        final Agent refusing =
                new TestAgent() {
                    @Override
                    public AgentDefinition definition() {
                        return DEFINITION;
                    }

                    @Override
                    public Agent withLimits(LimitFactors limits) {
                        throw new IllegalStateException("no clock here");
                    }
                };

        assertThat(
                        AgentMain.execute(
                                refusing,
                                new String[] {"describe"},
                                new PrintStream(out, true, StandardCharsets.UTF_8),
                                new PrintStream(err, true, StandardCharsets.UTF_8)))
                .as("a failure of its own, said as one, never a stack trace")
                .isEqualTo(70);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("example: no clock here");
    }

    @Test
    void serveAfterTheLineStillWantsItsSocket() {
        assertThat(run("--limits", "polling=0.5", "serve")).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("serve <socket>");
    }
}
