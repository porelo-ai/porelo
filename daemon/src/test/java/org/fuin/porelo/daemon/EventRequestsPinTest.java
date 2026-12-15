package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the event log's methods answer for each shape of call a client can send, over the socket: a
 * change to how they read their parameters keeps every one of these answers.
 *
 * <p>The harm guarded: a client asking for the account's record of decisions and being shown fewer
 * events than it asked for, or refused where it was answered before.
 */
class EventRequestsPinTest {

    @TempDir Path dir;

    private PoreloContext context;

    @BeforeEach
    void machine() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private interface Calls {
        void with(VarlinkClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (VarlinkServer server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                calls.with(client);
            }
        }
    }

    private static List<?> events(final VarlinkClient client, final Map<String, Object> asked) {
        return (List<?>) client.call(PoreloDaemon.INTERFACE + ".Events", asked).get("events");
    }

    private void twoEvents() {
        EventLog.record(context, EventLog.APPROVED, "uc", "porelo-uc-one", "first");
        EventLog.record(context, EventLog.REJECTED, "uc", "porelo-uc-two", "second");
    }

    private static List<Object> details(final List<?> events) {
        return events.stream().<Object>map(event -> ((Map<?, ?>) event).get("detail")).toList();
    }

    @Test
    void eventsWithoutSinceAnswersEveryEventOldestFirst() throws Exception {
        twoEvents();
        serving(
                client ->
                        assertThat(details(events(client, Map.of())))
                                .containsExactly("first", "second"));
    }

    @Test
    void eventsSinceAnInstantAnswersThoseAtOrAfterIt() throws Exception {
        twoEvents();
        serving(
                client -> {
                    assertThat(details(events(client, Map.of("since", "2000-01-01T00:00:00Z"))))
                            .as("both lie after an instant long past")
                            .containsExactly("first", "second");
                    assertThat(events(client, Map.of("since", "2999-01-01T00:00:00Z")))
                            .as("none lies after an instant to come")
                            .isEmpty();
                });
    }

    @Test
    void eventsWithSinceAsANumberIsRefusedNamingIt() throws Exception {
        twoEvents();
        serving(
                client ->
                        assertThatThrownBy(() -> events(client, Map.of("since", 4_102_444_800L)))
                                .as("a number is no instant, nor a call for every event")
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        refused -> {
                                            assertThat(refused.getErrorName())
                                                    .isEqualTo(
                                                            "org.varlink.service.InvalidParameter");
                                            assertThat(refused.getParameters())
                                                    .isEqualTo(Map.of("parameter", "since"));
                                        }));
    }

    @Test
    void eventsWithSinceNoInstantIsFailedSayingWhatItTakes() throws Exception {
        serving(
                client ->
                        assertThatThrownBy(() -> events(client, Map.of("since", "yesterday")))
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        failed -> {
                                            assertThat(failed.getErrorName())
                                                    .isEqualTo(PoreloDaemon.INTERFACE + ".Failed");
                                            assertThat(failed.getParameters())
                                                    .containsEntry(
                                                            "message",
                                                            "since takes an instant such as"
                                                                    + " 2026-10-28T03:00:00Z");
                                        }));
    }

    @Test
    void eventsWithAnUnknownFieldAnswersAsWithoutIt() throws Exception {
        twoEvents();
        serving(
                client ->
                        assertThat(events(client, Map.of("unknown", "x")))
                                .isEqualTo(events(client, Map.of())));
    }

    @Test
    void verifyEventsAnswersAnUnknownFieldAsWithoutIt() throws Exception {
        twoEvents();
        serving(
                client -> {
                    final Map<String, Object> plain =
                            client.call(PoreloDaemon.INTERFACE + ".VerifyEvents", Map.of());

                    assertThat(plain)
                            .containsOnlyKeys(
                                    "holds",
                                    "lines",
                                    "firstBroken",
                                    "notAnchored",
                                    "missing",
                                    "anchorRead",
                                    "beforeAnchor");
                    assertThat(((Number) plain.get("lines")).longValue()).isEqualTo(2L);
                    assertThat(
                                    client.call(
                                            PoreloDaemon.INTERFACE + ".VerifyEvents",
                                            Map.of("unknown", 7)))
                            .isEqualTo(plain);
                });
    }
}
