package org.fuin.porelo.acceptance.growth;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.wire.varlink.VarlinkConnection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * A list-shaped reply sent and received through the wire, at 1000, 2000 and 4000 items.
 *
 * <p>Harm guarded: a step of the wire that copies or scans a reply once per read, or keeps it
 * twice, makes reading a large list cost quadratic time and memory, and the service's whole list
 * stalls the person's window.
 */
@ExtendWith(GrowthExtension.class)
class VarlinkGrowthTest {

    /**
     * Bytes allocated per item for one send and one receive of a reply of about 0.9 KiB per item.
     * Measured at about 9.9 KB with the reply written and read as UTF-8 bytes, against 24 KB when
     * it passed through a String each way and 82 to 236 KB, growing, when every read copied the
     * whole buffer; the budget leaves a quarter above the measured figure.
     */
    private static final long BUDGET_PER_ITEM = 12 * 1024;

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

    /** A reply sent from one end of a unix socket and received at the other. */
    private static final class RoundTrip implements Workload, AutoCloseable {

        private final Map<String, Object> reply;

        private final Path directory;

        private final ServerSocketChannel server;

        private final VarlinkConnection sending;

        private final VarlinkConnection receiving;

        private final ExecutorService sender = Executors.newSingleThreadExecutor();

        RoundTrip(final int items) throws IOException {
            reply = reply(items);
            directory = Files.createTempDirectory("growth");
            final UnixDomainSocketAddress address =
                    UnixDomainSocketAddress.of(directory.resolve("s"));
            server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
            server.bind(address);
            receiving = new VarlinkConnection(SocketChannel.open(address));
            sending = new VarlinkConnection(server.accept());
        }

        @Override
        public void run() throws Exception {
            final Future<?> sent =
                    sender.submit(
                            () -> {
                                sending.send(reply);
                                return null;
                            });
            // Bounded both ways, so a send that fails cannot leave the receive waiting for ever.
            final Map<String, Object> received = receiving.receive(Duration.ofMinutes(1));
            sent.get(1, TimeUnit.MINUTES);
            if (received == null || !received.containsKey("parameters")) {
                throw new IllegalStateException("No reply came: " + received);
            }
        }

        @Override
        public void close() throws IOException {
            sender.shutdownNow();
            sending.close();
            receiving.close();
            server.close();
            Files.deleteIfExists(directory.resolve("s"));
            Files.deleteIfExists(directory);
        }
    }

    /**
     * About 0.9 KiB per item, so that 4000 items stay below the wire's limit of 4 MiB a message,
     * with the dashes, typographic quotes, umlauts, emoji and line breaks real items hold.
     */
    private static Map<String, Object> reply(final int items) {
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
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("items", rows);
        parameters.put("cursor", "c" + items);
        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("parameters", parameters);
        return reply;
    }
}
