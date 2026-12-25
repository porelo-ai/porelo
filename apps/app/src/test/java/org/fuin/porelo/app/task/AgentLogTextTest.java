package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm where it is wrong: a person watching an unattended agent misses what it does, or what the
 * agent read steers their terminal.
 */
class AgentLogTextTest {

    @TempDir Path dir;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private Path log;

    private AgentLogText text;

    @BeforeEach
    void aLogTheAgentWords() {
        log = dir.resolve("task.log");
        text = text(AgentLogTextTest::worded);
    }

    private AgentLogText text(
            final java.util.function.Function<List<String>, List<@Nullable String>> agent) {
        return new AgentLogText(log, agent, new PrintWriter(out, true), new PrintWriter(err, true));
    }

    /**
     * As an agent does: a line of its stream in words, setup chatter hidden, any other as it is.
     */
    private static List<@Nullable String> worded(final List<String> lines) {
        final List<@Nullable String> shown = new ArrayList<>();
        for (final String line : lines) {
            shown.add(
                    line.equals("{\"setup\":1}")
                            ? null
                            : line.replace("{\"say\":\"", "says ").replace("\"}", ""));
        }
        return shown;
    }

    private void written(final String more) throws IOException {
        Files.writeString(log, more, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    @Test
    void aGrowingLogIsShownInWordsEachLineOnceAndWhole() throws IOException {
        written("{\"setup\":1}\n{\"say\":\"one\"}\n{\"say\":\"tw");
        final byte[] cut = "ö".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(log, new byte[] {cut[0]}, StandardOpenOption.APPEND);
        text.show(false);
        assertThat(out).hasToString("says one\n");

        Files.write(log, new byte[] {cut[1]}, StandardOpenOption.APPEND);
        written("\"}\n{\"say\":\"three\"}\n");
        text.show(false);
        text.show(false);

        assertThat(out).hasToString("says one\nsays twö\nsays three\n");
    }

    @Test
    void theLastLineOfAnEndedRunIsShownWithoutItsEnd() throws IOException {
        written("{\"say\":\"killed here\"}");

        assertThat(text.show(true)).isTrue();

        assertThat(out).hasToString("says killed here\n");
    }

    @Test
    void aNewRunsLogIsReadFromItsBeginning() throws IOException {
        written("{\"say\":\"the first run\"}\nhalf a li");
        text.show(false);

        // Longer than the log before it at the first look, so its size tells nothing.
        RunLog.begin(log);
        written("{\"say\":\"again\"}\n{\"say\":\"" + "x".repeat(100) + "\"}\n");
        text.show(false);

        assertThat(out)
                .hasToString("says the first run\nsays again\nsays " + "x".repeat(100) + "\n");
    }

    @Test
    void whatTheAgentAnswersCannotSteerTheTerminal() throws IOException {
        written("{\"say\":\"\u001b[2Jgone\"}\n");

        text.show(true);

        assertThat(out).hasToString("says \\x1b[2Jgone\n");
    }

    @Test
    void anAgentThatDoesNotAnswerLeavesTheLinesReadableAndIsNamedOnce() throws IOException {
        text =
                text(
                        lines -> {
                            throw new IllegalStateException("it broke");
                        });
        written("one\n");
        text.show(false);
        written("t\u001b[1Awo\n");
        text.show(false);

        assertThat(out).hasToString("one\nt\\x1b[1Awo\n");
        assertThat(err.toString()).containsOnlyOnce("it broke");
    }

    @Test
    void aLineLongerThanAnAgentTakesIsNamedAndTheNextOneShown() throws IOException {
        // Harm: held whole, one line without an end takes the memory of the command.
        written("x".repeat(AgentLogText.MOST_LINE + 1) + "\n{\"say\":\"after\"}\n");

        text.show(false);

        assertThat(out)
                .hasToString(
                        "(a line of "
                                + (AgentLogText.MOST_LINE + 1)
                                + " bytes is left out here)\nsays after\n");
    }

    @Test
    void aFollowedRunThatEndedInTheMiddleOfALineIsShownToItsEnd() throws IOException {
        written("{\"say\":\"killed here\"}");

        for (int i = 0; i <= AgentLogText.QUIET; i++) {
            text.show(false);
        }

        assertThat(out).hasToString("says killed here\n");
    }

    @Test
    void anAgentThatTookTooLongIsNotWaitedForAgain() throws IOException {
        // Harm: a log of ten megabytes then takes hours to show.
        final int[] asked = {0};
        text =
                text(
                        lines -> {
                            asked[0]++;
                            throw new IllegalStateException(
                                    "too late", new java.util.concurrent.TimeoutException());
                        });
        written("one\n");
        text.show(false);
        written("two\n");
        text.show(false);

        assertThat(asked[0]).isEqualTo(1);
        assertThat(out).hasToString("one\ntwo\n");
    }

    @Test
    void nothingShownIsAnswered() throws IOException {
        written("{\"setup\":1}\n");

        assertThat(text.show(true)).isFalse();
    }
}
