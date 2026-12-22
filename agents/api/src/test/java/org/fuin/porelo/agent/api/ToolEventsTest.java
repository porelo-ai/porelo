package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.adapter.agent.AgentClient;
import org.fuin.porelo.contracts.adapter.agent.ToolEventsAnswer;
import org.fuin.porelo.contracts.adapter.agent.ToolEventsRequest;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for the tool calls an agent reads out of lines of its output, over the agent protocol. */
class ToolEventsTest {

    /** A sub-agent named by an issue id. */
    private static final String ISSUE = "B622"; // not-a-citation

    private static final Duration LONG = Duration.ofSeconds(10);

    /** A stand-in adapter: {@code run <id> <command>}, {@code bg <id> <job> <command>}, ... */
    private static final Agent STUB =
            new TestAgent() {
                @Override
                public AgentDefinition definition() {
                    throw new UnsupportedOperationException();
                }

                @Override
                public String name() {
                    return "tools";
                }

                @Override
                public List<ToolEvent> toolEvents(final String line) {
                    final String[] word = line.split(" ", 4);
                    return switch (word[0]) {
                        case "run" ->
                                List.of(
                                        new ToolEvent(
                                                0,
                                                word[1],
                                                ToolEvent.Phase.START,
                                                "Bash",
                                                ToolEvent.Kind.SHELL,
                                                word[2] + (word.length > 3 ? " " + word[3] : ""),
                                                false,
                                                null,
                                                "2026-11-11T10:00:00Z"));
                        case "bg" ->
                                List.of(
                                        new ToolEvent(
                                                0,
                                                word[1],
                                                ToolEvent.Phase.START,
                                                "Bash",
                                                ToolEvent.Kind.SHELL,
                                                word[3],
                                                true,
                                                word[2],
                                                null),
                                        new ToolEvent(
                                                0,
                                                word[1],
                                                ToolEvent.Phase.END,
                                                "Bash",
                                                ToolEvent.Kind.SHELL,
                                                null,
                                                true,
                                                word[2],
                                                null));
                        case "done" ->
                                List.of(
                                        new ToolEvent(
                                                0,
                                                word[1],
                                                ToolEvent.Phase.END,
                                                "Bash",
                                                ToolEvent.Kind.SHELL,
                                                null,
                                                false,
                                                null,
                                                null));
                        default -> List.of();
                    };
                }
            };

    @Test
    void theServerAnswersEachEventWithTheIndexOfItsLineInTheBatch(@TempDir final Path dir)
            throws Exception {

        final Path socket = dir.resolve("agent.sock");
        try (AgentServer server = new AgentServer(STUB, socket)) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (HttpClient client = AdapterHttp.client(socket, LONG)) {
                final List<ToolEvent> events =
                        asked(
                                client,
                                List.of(
                                        "thinking",
                                        "run 1 mvn -q test",
                                        "bg 2 job7 sleep 60",
                                        "done 1"));

                assertThat(events)
                        .as("an agent that has the method answers")
                        .isEqualTo(
                                List.of(
                                        new ToolEvent(
                                                1,
                                                "1",
                                                ToolEvent.Phase.START,
                                                "Bash",
                                                ToolEvent.Kind.SHELL,
                                                "mvn -q test",
                                                false,
                                                null,
                                                "2026-11-11T10:00:00Z"),
                                        new ToolEvent(
                                                2,
                                                "2",
                                                ToolEvent.Phase.START,
                                                "Bash",
                                                ToolEvent.Kind.SHELL,
                                                "sleep 60",
                                                true,
                                                "job7",
                                                null),
                                        new ToolEvent(
                                                2,
                                                "2",
                                                ToolEvent.Phase.END,
                                                "Bash",
                                                ToolEvent.Kind.SHELL,
                                                null,
                                                true,
                                                "job7",
                                                null),
                                        new ToolEvent(
                                                3,
                                                "1",
                                                ToolEvent.Phase.END,
                                                "Bash",
                                                ToolEvent.Kind.SHELL,
                                                null,
                                                false,
                                                null,
                                                null)));
            }
        }
    }

    @Test
    void anAgentThatReadsNoToolCallsAnswersNoneAndIsNotCannotSay(@TempDir final Path dir)
            throws Exception {

        final Agent plain =
                new TestAgent() {
                    @Override
                    public AgentDefinition definition() {
                        throw new UnsupportedOperationException();
                    }
                };
        assertThat(plain.toolEvents("run 1 ls")).as("the default reads nothing").isEmpty();

        final Path socket = dir.resolve("agent.sock");
        try (AgentServer server = new AgentServer(plain, socket)) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (HttpClient client = AdapterHttp.client(socket, LONG)) {
                assertThat(asked(client, List.of("run 1 ls")))
                        .as("an agent that reads none answers, with no events")
                        .isEmpty();
            }
        }
    }

    @Test
    void everyKindCrossesTheWireInItsContractSpelling() {

        assertThat(Arrays.stream(ToolEvent.Kind.values()).map(ToolEvent.Kind::wire))
                .as("the closed set of the contract")
                .containsExactly(
                        "shell", "edit", "read", "search", "web", "sub-agent", "mcp", "other");
        for (final ToolEvent.Kind kind : ToolEvent.Kind.values()) {
            assertThat(ToolEvent.Kind.of(kind.wire())).as(kind.wire()).isEqualTo(kind);
        }
        assertThat(ToolEvent.Kind.of("teleport"))
                .as("a kind this Porelo does not know is other, never left out")
                .isEqualTo(ToolEvent.Kind.OTHER);
    }

    @Test
    void anEventCrossesTheWireAndComesBackTheSame() {

        final ToolEvent full =
                new ToolEvent(
                        4,
                        "toolu_1",
                        ToolEvent.Phase.START,
                        "Task",
                        ToolEvent.Kind.SUB_AGENT,
                        "make all",
                        true,
                        "b1",
                        "2026-11-11T10:00:00Z");
        final ToolEvent bare =
                new ToolEvent(
                        0,
                        "toolu_2",
                        ToolEvent.Phase.END,
                        "Read",
                        ToolEvent.Kind.READ,
                        null,
                        false,
                        null,
                        null);

        assertThat(document(full).get("phase")).as("the wire's spelling").isEqualTo("START");
        assertThat(document(full).get("kind")).as("the wire's spelling").isEqualTo("sub-agent");
        assertThat(read(document(full))).isEqualTo(full);
        final Map<String, Object> fraction = new java.util.LinkedHashMap<>();
        document(bare).forEach((member, value) -> fraction.put(String.valueOf(member), value));
        fraction.put("line", 1.5);
        assertThat(read(fraction))
                .as("a plugin's line 1.5 is no event, never read as line 1")
                .isNull();
        assertThat(read(document(bare))).isEqualTo(bare);
        assertThat(document(bare).keySet().toString())
                .as("an absent value is left out")
                .doesNotContain("command", "jobId", "at");
        assertThat(read(Map.of("line", 0, "id", "x", "phase", "LATER")))
                .as("an event without a phase this Porelo knows is no event")
                .isNull();
    }

    @Test
    void aSubAgentsNameAndTheCallItRanUnderCrossTheWire(@TempDir final Path dir) throws Exception {

        final ToolEvent subAgent =
                new ToolEvent(
                        0,
                        "toolu_sub",
                        ToolEvent.Phase.START,
                        "Task",
                        ToolEvent.Kind.SUB_AGENT,
                        null,
                        false,
                        null,
                        null,
                        ISSUE,
                        null);
        final ToolEvent underIt =
                new ToolEvent(
                        1,
                        "toolu_shell",
                        ToolEvent.Phase.START,
                        "Bash",
                        ToolEvent.Kind.SHELL,
                        "mvn test",
                        false,
                        null,
                        null,
                        null,
                        "toolu_sub");

        assertThat(document(subAgent).get("name")).as("the name it was given").isEqualTo(ISSUE);
        assertThat(document(underIt).get("parent"))
                .as("the sub-agent call it ran under")
                .isEqualTo("toolu_sub");
        assertThat(read(document(subAgent))).isEqualTo(subAgent);
        assertThat(read(document(underIt))).isEqualTo(underIt);

        final Agent nesting =
                new TestAgent() {
                    @Override
                    public AgentDefinition definition() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public List<ToolEvent> toolEvents(final String line) {
                        return List.of(line.equals("sub") ? subAgent : underIt);
                    }
                };
        final Path socket = dir.resolve("agent.sock");
        try (AgentServer server = new AgentServer(nesting, socket)) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (HttpClient client = AdapterHttp.client(socket, LONG)) {
                assertThat(asked(client, List.of("sub", "shell")))
                        .as("both reach Porelo over the agent protocol")
                        .isEqualTo(List.of(subAgent, underIt));
            }
        }
    }

    @Test
    void anEndsDurationCrossesTheWire() {

        final ToolEvent ended =
                new ToolEvent(
                        2,
                        "toolu_3",
                        ToolEvent.Phase.END,
                        "bash",
                        ToolEvent.Kind.SHELL,
                        null,
                        false,
                        null,
                        null,
                        null,
                        null,
                        Long.valueOf(4_250));

        assertThat(document(ended).get("durationMs")).as("milliseconds").isEqualTo(4_250L);
        assertThat(read(document(ended))).isEqualTo(ended);
        assertThat(read(Map.of("line", 0, "id", "x", "phase", "END", "durationMs", 7)))
                .as("a whole number as a smaller type reads the same")
                .extracting(ToolEvent::durationMs)
                .isEqualTo(7L);
        assertThat(
                        document(
                                new ToolEvent(
                                        0,
                                        "x",
                                        ToolEvent.Phase.END,
                                        "t",
                                        ToolEvent.Kind.OTHER,
                                        null,
                                        false,
                                        null,
                                        null)))
                .as("absent, left out")
                .satisfies(sent -> assertThat(sent.containsKey("durationMs")).isFalse());
    }

    @Test
    void aNegativeOrBrokenDurationOrTokenCountIsNoEvent() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                new ToolEvent(
                                        0,
                                        "x",
                                        ToolEvent.Phase.END,
                                        "t",
                                        ToolEvent.Kind.OTHER,
                                        null,
                                        false,
                                        null,
                                        null,
                                        null,
                                        null,
                                        Long.valueOf(-1)))
                .as("a call takes no negative time")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(read(Map.of("line", 0, "id", "x", "phase", "END", "durationMs", -5)))
                .as("a negative duration on the wire is no event")
                .isNull();
        assertThat(read(Map.of("line", 0, "id", "x", "phase", "END", "durationMs", 1.5)))
                .as("a duration that is no whole number is no event")
                .isNull();
        assertThat(
                        read(
                                Map.of(
                                        "line",
                                        0,
                                        "id",
                                        "x",
                                        "phase",
                                        "END",
                                        "usage",
                                        Map.of("input", -3L))))
                .as("a negative token count is no event")
                .isNull();
        assertThat(
                        read(
                                Map.of(
                                        "line",
                                        0,
                                        "id",
                                        "x",
                                        "phase",
                                        "END",
                                        "usage",
                                        Map.of("output", 2.5))))
                .as("a token count that is no whole number is no event")
                .isNull();
    }

    @Test
    void aSubAgentsTokensCrossTheWireEachKindOnItsOwn() {
        final Map<String, Object> wire =
                Map.of(
                        "line",
                        0,
                        "id",
                        "toolu_sub",
                        "phase",
                        "END",
                        "kind",
                        "sub-agent",
                        "usage",
                        Map.of("input", 1_200L, "cacheRead", 300L, "output", 80L));

        final ToolEvent event = read(wire);

        assertThat(event).as("an end with its sub-agent's tokens is an event").isNotNull();
        assertThat(document(event).get("usage"))
                .as("each kind the agent gave, the others left out")
                .isEqualTo(Map.of("input", 1_200L, "cacheRead", 300L, "output", 80L));
        assertThat(read(document(event))).as("read back the same").isEqualTo(event);
    }

    @Test
    void oneEventOutOfShapeIsLeftOutAloneAndAValueThatMayBeAbsentCountsAsAbsent() {
        // Harm: one event a plugin got wrong hides every tool call of its batch, or names a line
        // nobody asked about.
        final Map<String, Object> good = Map.of("line", 1, "id", "good", "phase", "START");
        final List<ToolEvent> read =
                read(
                        List.of(
                                Map.of("line", 0, "phase", "START"),
                                Map.of("line", 0, "id", "x", "phase", "START", "usage", "many"),
                                Map.of("line", -1, "id", "x", "phase", "START"),
                                Map.of("line", 2, "id", "x", "phase", "START"),
                                good,
                                Map.of("line", 0, "id", "y", "phase", "END", "command", 5)),
                        2);

        assertThat(read).extracting(ToolEvent::id).containsExactly("good", "y");
        assertThat(read.getFirst())
                .as("what is absent has its default")
                .isEqualTo(
                        new ToolEvent(
                                1,
                                "good",
                                ToolEvent.Phase.START,
                                "",
                                ToolEvent.Kind.OTHER,
                                null,
                                false,
                                null,
                                null));
        assertThat(read.getLast().command()).isNull();
    }

    private static List<ToolEvent> asked(final HttpClient client, final List<String> lines)
            throws Exception {
        return AgentRecords.toolEvents(
                new AgentClient(client)
                        .toolEvents(new ToolEventsRequest(lines), AdapterHttp.within(LONG)),
                lines.size());
    }

    private static Map<?, ?> document(final ToolEvent event) {
        final Map<?, ?> answer = AgentRecords.toolEvents(List.of(event)).toDocument();
        return (Map<?, ?>) ((List<?>) answer.get("events")).getFirst();
    }

    private static ToolEvent read(final Map<?, ?> event) {
        final List<ToolEvent> read = read(List.of(event), 10);
        return read.isEmpty() ? null : read.getFirst();
    }

    private static List<ToolEvent> read(final List<Map<?, ?>> events, final int lines) {
        return AgentRecords.toolEvents(
                ToolEventsAnswer.read(Map.of("events", events)).orThrow(), lines);
    }
}
