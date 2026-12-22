package org.fuin.porelo.acceptance.growth;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.acceptance.AnsweringServer;
import org.fuin.porelo.acceptance.AnsweringServer.Document;
import org.fuin.porelo.contracts.http.HttpClient;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * A list-shaped answer asked for and received over HTTP, at 1000, 2000 and 4000 items.
 *
 * <p>Harm guarded: a step of the wire that copies or scans a reply once per read, or keeps it
 * twice, makes reading a large list cost quadratic time and memory, and the service's whole list
 * stalls the person's window.
 */
@ExtendWith(GrowthExtension.class)
class HttpGrowthTest {

    /**
     * Bytes allocated per item for one send and one receive of a reply of about 0.9 KiB per item.
     * Measured at about 15.8 KB at each of the three sizes, most of it the answer's body gathered
     * as it arrives; the budget leaves a quarter above the measured figure.
     */
    private static final long BUDGET_PER_ITEM = 19 * 1024;

    @Test
    void aReplyCostsInProportionToItsItemsBothWays(final Growth growth) throws Exception {
        final List<Point> points =
                growth.unit("item")
                        .sizes(1000, 2000, 4000)
                        // Time and CPU are recorded and shown, never checked: on a shared runner
                        // both carry other work's stalls at these few milliseconds. The bytes
                        // are exact, and they are what a copy too many or a quadratic step costs.
                        .limits(
                                new Limits(
                                        Limits.UNCHECKED, 2.5, Limits.UNCHECKED, BUDGET_PER_ITEM))
                        .runs(10, 9, 5)
                        .check(RoundTrip::new);

        assertThat(points.getFirst().allocatedBytes())
                .as("a reply of 1000 items is written and read")
                .isGreaterThan(1000L * 1024);
    }

    /** A call over a unix socket whose answer is the list. */
    private static final class RoundTrip implements Workload, AutoCloseable {

        private final Path directory;

        private final AnsweringServer server;

        private final HttpClient client;

        RoundTrip(final int items) throws IOException {
            final Document answer = new Document(answer(items));
            directory = Files.createTempDirectory("growth");
            final Path socket = directory.resolve("s");
            server = new AnsweringServer(socket, (call, answers) -> answers.last(answer));
            client =
                    HttpClient.of(
                            new HttpClient.Settings(socket, Duration.ofSeconds(10), channel -> {}));
        }

        @Override
        public void run() throws Exception {
            final Document received =
                    client.call(
                                    AnsweringServer.Operation.CALL,
                                    new Document(Map.of()),
                                    AnsweringServer::read,
                                    org.fuin.porelo.contracts.http.Limits.within(
                                            Duration.ofMinutes(1)))
                            .value();
            if (!received.toDocument().containsKey("items")) {
                throw new IllegalStateException("No answer came: " + received);
            }
        }

        @Override
        public void close() throws IOException {
            client.close();
            server.close();
            Files.deleteIfExists(directory.resolve("s"));
            Files.deleteIfExists(directory);
        }
    }

    /**
     * About 0.9 KiB per item, so that 4000 items stay below the wire's limit of 4 MiB a message,
     * with the dashes, typographic quotes, umlauts, emoji and line breaks real items hold.
     */
    private static Map<String, @Nullable Object> answer(final int items) {
        final List<Object> rows = new ArrayList<>();
        for (int i = 0; i < items; i++) {
            final Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", "example/repo#" + (1000 + i));
            row.put("number", 1000 + i);
            row.put(
                    "title",
                    "An item title – “of ordinary length” that says what must be true " + i);
            row.put("state", i % 3 == 0 ? "Backlog" : "New");
            row.put("size", "M");
            row.put("estimateMinutes", 99.5);
            row.put("group", "example/group#" + (500 + i % 60));
            row.put("labels", List.of("core", "wire"));
            row.put("updated", "2026-12-12T10:00:00Z");
            row.put(
                    "body",
                    "What must be true – the “reply” reads Größe and Ärger 🚀.\n".repeat(9));
            rows.add(row);
        }
        final Map<String, @Nullable Object> answer = new LinkedHashMap<>();
        answer.put("items", rows);
        answer.put("cursor", "c" + items);
        return answer;
    }
}
