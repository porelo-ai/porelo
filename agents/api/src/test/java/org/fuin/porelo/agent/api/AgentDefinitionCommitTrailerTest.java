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

/** Tests for the command an agent names to print its commit trailer lines. */
class AgentDefinitionCommitTrailerTest {

    private static final String MINIMAL =
            """
            name: example
            binary: example-cli

            git_identity:
              name: Example
              email: noreply@example.com

            headless:
              prompt_flag: "-p"
            """;

    private static AgentDefinition read(String yaml) {
        return AgentDefinitionReader.read(new StringReader(yaml), "test.yaml");
    }

    @Test
    void readsTheDeclaredArgumentsInOrder() {
        final AgentDefinition definition =
                read(
                        MINIMAL
                                + """
                commit_trailer:
                  arguments: ["/bin/sh", "/home/agent/.example/commit-trailer", "--marker"]
                """);

        assertThat(definition.commitTrailerArguments())
                .as("the command runs as declared, nothing added or reordered")
                .containsExactly("/bin/sh", "/home/agent/.example/commit-trailer", "--marker");
    }

    @Test
    void anAgentThatDeclaresNothingAddsNoTrailer() {
        assertThat(read(MINIMAL).commitTrailerArguments())
                .as("an absent section is an agent that adds no trailer")
                .isNull();
        assertThat(read(MINIMAL + "commit_trailer:\n  arguments:\n").commitTrailerArguments())
                .as("a key with no value says no more than no key")
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"[\"sh\", \"trailer\"]", "[\"./trailer\"]", "[\"\"]", "[\"~/trailer\"]"})
    void refusesACommandWhoseFirstElementIsNotAnAbsolutePath(String arguments) {
        assertThatThrownBy(
                        () -> read(MINIMAL + "commit_trailer:\n  arguments: " + arguments + "\n"))
                .as("a command found through PATH or the working directory is not one Porelo runs")
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("commit_trailer");
    }

    @Test
    void refusesAnEmptyCommand() {
        assertThatThrownBy(() -> read(MINIMAL + "commit_trailer:\n  arguments: []\n"))
                .as("an empty command names nothing to run, which is not the same as no command")
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("commit_trailer");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "[\"/bin/echo\", \"two\\nlines\"]",
                "[\"/bin/echo\", \"carriage\\rreturn\"]",
                "[\"/bin/echo\\ttab\"]",
                "[\"/bin/echo\", \"nul\\0byte\"]"
            })
    void refusesAnArgumentHoldingAControlCharacter(String arguments) {
        // Each argument becomes one line of a file the image build writes and the hook reads back
        // line by line; a line break would make two arguments of one.
        assertThatThrownBy(
                        () -> read(MINIMAL + "commit_trailer:\n  arguments: " + arguments + "\n"))
                .as("an argument that cannot be one line is refused")
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("commit_trailer");
    }

    @Test
    void keepsAnArgumentWithSpacesAndQuotesAsOne() {
        assertThat(
                        read(MINIMAL
                                        + "commit_trailer:\n"
                                        + "  arguments: [\"/bin/echo\", \"it's \\\"one\\\" $word\"]\n")
                                .commitTrailerArguments())
                .containsExactly("/bin/echo", "it's \"one\" $word");
    }

    @ParameterizedTest
    @ValueSource(strings = {"[\"/bin/echo\", 7]", "[\"/bin/echo\", off]", "\"/bin/echo\"", "{}"})
    void refusesArgumentsThatAreNotAListOfText(String arguments) {
        assertThatThrownBy(
                        () -> read(MINIMAL + "commit_trailer:\n  arguments: " + arguments + "\n"))
                .as("a value YAML did not read as text is refused rather than turned into text")
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("commit_trailer.arguments");
    }

    @Test
    void refusesAnUnknownKeyInTheSection() {
        assertThatThrownBy(
                        () ->
                                read(
                                        MINIMAL
                                                + """
                commit_trailer:
                  arguments: ["/bin/echo", "marker"]
                  shell: true
                """))
                .as("a misspelled key is refused rather than silently ignored")
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("commit_trailer");
    }

    @Test
    void theArgumentsSurviveTheWireInBothDirections() {
        final AgentDefinition declared =
                read(MINIMAL + "commit_trailer:\n  arguments: [\"/bin/echo\", \"marker\"]\n");

        final Map<String, Object> written = AgentDefinitionJson.write(declared);
        final AgentDefinition received = AgentDefinitionJson.read(written);

        assertThat(written)
                .as("the adapter sends the command under its wire name")
                .containsEntry("commitTrailerArguments", List.of("/bin/echo", "marker"));
        assertThat(received).as("the whole definition survives the round trip").isEqualTo(declared);
    }

    @Test
    void anAdapterThatSendsNothingAddsNoTrailer() {
        final Map<String, Object> sent = AgentDefinitionJson.write(read(MINIMAL));

        assertThat(sent)
                .as("no command is invented for an agent that declares none")
                .doesNotContainKey("commitTrailerArguments");
        assertThat(AgentDefinitionJson.read(sent).commitTrailerArguments()).isNull();
    }

    @Test
    void refusesARelativeCommandFromAnAdapter() {
        final Map<String, Object> sent =
                new LinkedHashMap<>(AgentDefinitionJson.write(read(MINIMAL)));
        sent.put("commitTrailerArguments", List.of("echo", "marker"));

        assertThatThrownBy(() -> AgentDefinitionJson.read(sent))
                .as("an adapter's description is checked as a file's is")
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("commit_trailer");
    }

    @Test
    void refusesANonTextArgumentFromAnAdapter() {
        final Map<String, Object> sent =
                new LinkedHashMap<>(AgentDefinitionJson.write(read(MINIMAL)));
        sent.put("commitTrailerArguments", List.of("/bin/echo", 7));

        assertThatThrownBy(() -> AgentDefinitionJson.read(sent))
                .as("a number is not turned into an argument")
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("commitTrailerArguments");
    }
}
