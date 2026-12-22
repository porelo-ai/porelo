package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.fuin.porelo.contracts.adapter.agent.AgentClient;
import org.fuin.porelo.contracts.adapter.agent.EndedRequest;
import org.fuin.porelo.contracts.adapter.agent.FormatRequest;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for what an agent answers about single lines of its output: how they read, and whether one
 * is its run's end.
 */
class AgentServerLinesTest {

    private static final Duration LONG = Duration.ofSeconds(10);

    private static final Agent AGENT =
            new TestAgent() {
                @Override
                public AgentDefinition definition() {
                    throw new UnsupportedOperationException();
                }

                @Override
                public String name() {
                    return "lines";
                }

                @Override
                public LogFormatter logFormatter() {
                    return line ->
                            line.startsWith("#") ? null : line.toUpperCase(java.util.Locale.ROOT);
                }

                @Override
                public AgentEnd ended(String line) {
                    return line.equals("END")
                            ? new AgentEnd(false, "402 more credits", AgentEnd.PROVIDER, 402)
                            : null;
                }
            };

    @Test
    void linesAreFormattedInPlaceAndAHiddenOneAnswersNothing(@TempDir Path dir) throws Exception {

        // The log's lines were formatted only from its whole file: 53 MB read for one update of a
        // small console.
        try (AgentServer server = new AgentServer(AGENT, dir.resolve("agent.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (HttpClient http = AdapterHttp.client(dir.resolve("agent.sock"), LONG)) {
                final AgentClient client = new AgentClient(http);
                assertThat(
                                client.format(
                                                new FormatRequest(
                                                        List.of("a tool call", "# noise", "done")),
                                                AdapterHttp.within(LONG))
                                        .lines())
                        .isEqualTo(Arrays.asList("A TOOL CALL", null, "DONE"));

                assertThat(
                                AgentRecords.ended(
                                        client.ended(
                                                new EndedRequest("END"), AdapterHttp.within(LONG))))
                        .isEqualTo(new AgentEnd(false, "402 more credits", AgentEnd.PROVIDER, 402));
                assertThat(
                                client.ended(new EndedRequest("working"), AdapterHttp.within(LONG))
                                        .ended())
                        .isNull();
            }
        }
    }
}
