package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests the command an agent takes a line of Porelo's by. Harm: a command found where the agent
 * last put something of that name, or one that never carries the line and says it did.
 */
class AgentDefinitionWakeCommandTest {

    private static final String MINIMAL =
            """
            name: example
            binary: example-cli
            git_identity: { name: Example, email: noreply@example.com }
            headless: { prompt_flag: "-p" }
            """;

    private static AgentDefinition read(final String command) {
        return AgentDefinitionReader.read(
                new StringReader(MINIMAL + "session:\n  wake_command: " + command + "\n"),
                "test.yaml");
    }

    @Test
    void theLineIsOneArgumentWhateverItHoldsAndTheCommandSurvivesTheWayToPorelo() {
        final AgentDefinition declared = read("[\"/opt/take\", \"--line\", \"{line}\"]");

        final AgentDefinition received =
                DefinitionDocuments.read(DefinitionDocuments.write(declared));

        assertThat(received).isEqualTo(declared);
        assertThat(received.wakeCommandFor("A file; $HOME 'x' {line}"))
                .containsExactly("/opt/take", "--line", "A file; $HOME 'x' {line}");
    }

    @Test
    void anAgentThatDeclaresNoneHasNone() {
        assertThat(
                        AgentDefinitionReader.read(new StringReader(MINIMAL), "test.yaml")
                                .wakeCommandFor("a line"))
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "[]",
                "[\"take\", \"{line}\"]",
                "[\"/opt/take\"]",
                "[\"/opt/take\", \"--line={line}\"]",
                "[\"/opt/take\", \"{line}\", \"{line}\"]",
                "[\"/opt/take\", \"{line}\", \"two\\nlines\"]",
                "[\"/opt/take\", \"{line}\", 7]"
            })
    void aCommandThatCannotCarryTheLineIsRefused(final String command) {
        assertThatThrownBy(() -> read(command))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("session.wake_command");
    }

    @Test
    void anAdaptersDescriptionIsCheckedAsAFileIs() {
        final Map<String, Object> sent =
                new LinkedHashMap<>(DefinitionDocuments.write(read("[\"/opt/take\", \"{line}\"]")));
        sent.put("wakeCommand", List.of("take", "{line}"));

        assertThatThrownBy(() -> DefinitionDocuments.read(sent))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("session.wake_command");
    }
}
