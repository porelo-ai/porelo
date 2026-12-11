package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for the optional function that reads one answer's usage, over a real socket. */
class AgentReadUsageTest {

    private static final AnswerUsage ANSWER =
            new AnswerUsage(
                    "example-format",
                    "asked",
                    "answered",
                    1L,
                    null,
                    null,
                    2L,
                    null,
                    List.of("input", "output"),
                    Map.of("read", 1L),
                    Map.of(),
                    "stop",
                    true,
                    false,
                    null,
                    null);

    /** Names the function in its describe, or not, and records what it was asked. */
    private static class Reading extends TestAgent {

        final List<String> seen = new ArrayList<>();

        private final boolean serves;

        private final AgentDefinition definition;

        Reading(boolean serves) {
            this.serves = serves;
            this.definition = new InFileProbe().definition();
        }

        @Override
        public AgentDefinition definition() {
            return definition;
        }

        @Override
        public AdapterDescription describe() {
            final List<String> functions = new ArrayList<>(List.of("definition", "build-command"));
            if (serves) {
                functions.add("read-usage");
            }
            return AdapterDescription.of(
                    "reading",
                    List.of(),
                    AdapterDescription.Service.of(
                            AgentContracts.AGENT,
                            List.of("api-key"),
                            functions.toArray(String[]::new)));
        }

        @Override
        public AnswerUsage readUsage(
                String target,
                String request,
                boolean stream,
                List<String> events,
                int status,
                java.util.Map<String, String> headers) {
            seen.add(
                    target + "|" + request + "|" + stream + "|" + events + "|" + status + "|"
                            + headers);
            return target.startsWith("/none") ? null : ANSWER;
        }
    }

    /** Gives the agents above a definition. */
    private static final class InFileProbe extends YamlAgent {
        InFileProbe() {
            super("usage-in-code");
        }

        @Override
        public AdapterDescription describe() {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<String> headlessCommand(RunRequest request) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void theCallReachesTheAgentAndItsRecordCrossesTheWire(@TempDir Path dir) throws Exception {
        final Reading agent = new Reading(true);
        try (AgentServer server = new AgentServer(agent, dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final Map<String, Object> answered =
                        client.call(
                                AgentProtocol.READ_USAGE,
                                Map.of(
                                        "target",
                                        "/v1/example?x=1",
                                        "request",
                                        "{\"a\":1}",
                                        "stream",
                                        Boolean.TRUE,
                                        "events",
                                        List.of("data: one", "data: two"),
                                        "status",
                                        429L,
                                        "headers",
                                        Map.of("retry-after", "30")));

                assertThat(AnswerUsage.fromMap((Map<?, ?>) answered.get("usage")))
                        .as("the agent's own record")
                        .isEqualTo(ANSWER);
                assertThat(agent.seen)
                        .as("the six parameters as sent, the events in order")
                        .containsExactly(
                                "/v1/example?x=1|{\"a\":1}|true|[data: one, data: two]|429|{retry-after=30}");

                assertThat(
                                client.call(
                                        AgentProtocol.READ_USAGE,
                                        Map.of(
                                                "target",
                                                "/none",
                                                "request",
                                                "",
                                                "stream",
                                                Boolean.FALSE,
                                                "events",
                                                List.of("{}"),
                                                "status",
                                                200L,
                                                "headers",
                                                Map.of())))
                        .as("an answer the agent does not read has no usage")
                        .doesNotContainKey("usage");
            }
        }
    }

    @Test
    void aDescribeThatLeavesTheFunctionOutAnswersNotSupportedWithoutCallingTheAgent(
            @TempDir Path dir) throws Exception {
        final Reading agent = new Reading(false);
        try (AgentServer server = new AgentServer(agent, dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                AgentProtocol.READ_USAGE,
                                                Map.of(
                                                        "target",
                                                        "/v1/example",
                                                        "request",
                                                        "",
                                                        "stream",
                                                        Boolean.FALSE,
                                                        "events",
                                                        List.of())))
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused ->
                                        assertThat(refused.getErrorName())
                                                .isEqualTo(AgentProtocol.NOT_SUPPORTED));
                assertThat(agent.seen).as("never called").isEmpty();
            }
        }
    }

    @Test
    void anAgentThatImplementsNothingReadsNoUsage() {
        assertThat(
                        TestAgent.of(new InFileProbe().definition())
                                .readUsage(
                                        "/v1/example",
                                        "",
                                        false,
                                        List.of(),
                                        200,
                                        java.util.Map.of()))
                .isNull();
    }

    @Test
    void theContractNamesTheFunctionAsOptional() {
        assertThat(AgentContracts.AGENT.functions())
                .anySatisfy(
                        function -> {
                            assertThat(function.name()).isEqualTo("read-usage");
                            assertThat(function.mandatory()).isFalse();
                            assertThat(function.methods()).containsExactly("ReadUsage");
                        });
    }

    @Test
    void theClientSideReadsTheRecordAndRefusesAnAnswerOutOfShape(@TempDir Path dir)
            throws Exception {
        final Reading agent = new Reading(true);
        try (AgentServer server = new AgentServer(agent, dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final java.time.Duration deadline = java.time.Duration.ofSeconds(10);
                assertThat(
                                InstalledAgent.readUsage(
                                        client,
                                        Path.of("agent"),
                                        deadline,
                                        "/v1/example",
                                        "{}",
                                        false,
                                        List.of("{}"),
                                        200,
                                        java.util.Map.of()))
                        .isEqualTo(ANSWER);
                assertThat(
                                InstalledAgent.readUsage(
                                        client,
                                        Path.of("agent"),
                                        deadline,
                                        "/none",
                                        "{}",
                                        false,
                                        List.of("{}"),
                                        200,
                                        java.util.Map.of()))
                        .as("an answer the agent does not read")
                        .isNull();
            }
        }
    }

    @Test
    void aLateCallIsFollowedByANormalOneOverANewConnection(@TempDir Path dir) throws Exception {
        final java.util.concurrent.atomic.AtomicInteger calls =
                new java.util.concurrent.atomic.AtomicInteger();
        final Reading agent =
                new Reading(true) {
                    @Override
                    public AnswerUsage readUsage(
                            String target,
                            String request,
                            boolean stream,
                            List<String> events,
                            int status,
                            java.util.Map<String, String> headers) {
                        if (calls.incrementAndGet() == 1) {
                            try {
                                Thread.sleep(1500);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        return super.readUsage(target, request, stream, events, status, headers);
                    }
                };
        try (AgentServer server = new AgentServer(agent, dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);
            try (UsageCaller caller =
                    new UsageCaller(
                            () -> new VarlinkClient(server.socketPath()),
                            Path.of("agent"),
                            java.time.Duration.ofMillis(300))) {
                assertThatThrownBy(
                                () ->
                                        caller.read(
                                                "/v1/example",
                                                "{}",
                                                false,
                                                List.of("{}"),
                                                200,
                                                java.util.Map.of()))
                        .as("late: a failure, never a hang")
                        .isInstanceOf(AgentException.class);

                assertThat(
                                caller.read(
                                        "/v1/example",
                                        "{}",
                                        false,
                                        List.of("{}"),
                                        200,
                                        java.util.Map.of()))
                        .as("the next question is answered and counted")
                        .isEqualTo(ANSWER);
            }
        }
    }
}
