package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentServer;
import org.fuin.porelo.agent.api.ToolEvent;
import org.fuin.porelo.app.TestAgent;
import org.fuin.porelo.contracts.adapter.agent.AgentClient;
import org.fuin.porelo.contracts.adapter.agent.ToolEventsRequest;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests that a run's record misses no tool call unsaid because of how long an output line is:
 * whoever reads the record takes it as what the run did.
 */
class RunToolCallsTest {

    private static final Duration LONG = Duration.ofSeconds(30);

    private final ToolCalls calls = new ToolCalls("porelo-uc-work", new CommandMask(List.of()));

    private final List<String> shown = new CopyOnWriteArrayList<>();

    /**
     * Reads {@code start <id> ... end}, and nothing from a line that lacks its start or its end.
     */
    private static List<ToolEvent> events(final String line) {
        return line.startsWith("start ") && line.endsWith(" end")
                ? List.of(
                        new ToolEvent(
                                0,
                                line.split(" ", 3)[1],
                                ToolEvent.Phase.START,
                                "Edit",
                                ToolEvent.Kind.EDIT,
                                null,
                                false,
                                null,
                                null))
                : List.of();
    }

    private static Optional<List<ToolEvent>> read(final List<String> lines) {
        return Optional.of(lines.stream().flatMap(line -> events(line).stream()).toList());
    }

    private void follow(
            final Path dir,
            final String output,
            final Function<List<String>, Optional<List<ToolEvent>>> agent)
            throws Exception {
        final Path log = Files.writeString(dir.resolve("task.log"), output);
        RunFollower.start(
                        log,
                        calls.readBy(agent),
                        ArrayList::new,
                        shown::add,
                        Duration.ofMillis(10),
                        LONG)
                .close();
    }

    private List<Object> recorded() {
        return calls.entries().stream().map(entry -> entry.get("id")).toList();
    }

    @ParameterizedTest
    // Without its end, the run was killed right after the line.
    @ValueSource(strings = {"\n", ""})
    void aCallInALineShownInPiecesIsRecorded(final String end, @TempDir final Path dir)
            throws Exception {
        final String line = "start call-1 " + "y".repeat(RunFollower.MOST_LINE * 2) + " end";

        follow(dir, "before\n" + line + end, RunToolCallsTest::read);

        assertThat(recorded()).containsExactly("call-1");
        assertThat(calls.asked()).isEqualTo(ToolCalls.ASKED);
        assertThat(shown)
                .as("the person sees the pieces")
                .containsExactly(
                        "before",
                        line.substring(0, RunFollower.MOST_LINE),
                        line.substring(RunFollower.MOST_LINE, RunFollower.MOST_LINE * 2),
                        line.substring(RunFollower.MOST_LINE * 2));
    }

    @ParameterizedTest
    // Without its end, the line would grow for as long as the run writes.
    @ValueSource(strings = {"\nstart call-2 end\n", ""})
    void aLinePastTheBoundMarksTheRecordAndTheRunGoesOn(final String rest, @TempDir final Path dir)
            throws Exception {
        final String line = "start call-1 " + "y".repeat(RunFollower.MOST_WHOLE) + " end";

        follow(dir, "start call-0 end\n" + line + rest, RunToolCallsTest::read);

        assertThat(calls.asked())
                .as("a call may be missing, and the record says so")
                .isEqualTo(ToolCalls.CANNOT_SAY);
        assertThat(recorded())
                .as("the calls of the other lines")
                .isEqualTo(rest.isEmpty() ? List.of("call-0") : List.of("call-0", "call-2"));
        assertThat(String.join("", shown))
                .as("the long line is still shown, whole in its pieces")
                .isEqualTo("start call-0 end" + line + rest.replace("\n", ""));
    }

    @Test
    void aCharacterAtACutIsWholeInTheLineTheAgentReads(@TempDir final Path dir) throws Exception {
        // One character straddles the cut of a piece, one the end of what is read in one go.
        final String line = "a".repeat(RunFollower.MOST_LINE - 1) + "語" + "b".repeat(49_149) + "語c";
        final List<String> whole = new CopyOnWriteArrayList<>();

        follow(
                dir,
                line + "\n",
                lines -> {
                    whole.addAll(lines);
                    return Optional.of(List.of());
                });

        assertThat(whole).containsExactly(line);
        assertThat(String.join("", shown)).isEqualTo(line);
    }

    @Test
    void aLineIsAskedAboutUpToWhatARequestTakesAndSaidToBeMissedPastIt(@TempDir final Path dir)
            throws Exception {
        final TestAgent agent =
                new TestAgent() {
                    @Override
                    public AgentDefinition definition() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public List<ToolEvent> toolEvents(final String line) {
                        return events(line);
                    }
                };
        final Path socket = dir.resolve("agent.sock");
        try (AgentServer server = new AgentServer(agent, socket);
                HttpClient http = AdapterHttp.client(socket, LONG)) {
            Thread.ofPlatform().daemon().start(server::serve);
            final AgentClient client = new AgentClient(http);
            final Function<List<String>, Optional<List<ToolEvent>>> asked =
                    lines -> {
                        try {
                            return Optional.of(
                                    client
                                            .toolEvents(
                                                    new ToolEventsRequest(lines),
                                                    AdapterHttp.within(LONG))
                                            .events()
                                            .stream()
                                            .flatMap(
                                                    event ->
                                                            events(lines.get((int) event.line()))
                                                                    .stream())
                                            .toList());
                        } catch (CallFailedException ex) {
                            throw new IllegalStateException(ex);
                        }
                    };

            follow(
                    dir,
                    "start call-1 " + "y".repeat(RunFollower.MOST_WHOLE - 1024) + " end\n",
                    asked);
            assertThat(recorded()).containsExactly("call-1");
            assertThat(calls.asked()).isEqualTo(ToolCalls.ASKED);

            // Each control character is six bytes in a request.
            follow(
                    dir,
                    "start call-2 "
                            + "\u0001".repeat(RunFollower.MOST_WHOLE / 4)
                            + " end\nstart call-3 end\n",
                    asked);
            assertThat(calls.asked()).isEqualTo(ToolCalls.CANNOT_SAY);
            assertThat(recorded())
                    .as("the agent is asked on after a refused request")
                    .containsExactly("call-1", "call-3");
        }
    }
}
