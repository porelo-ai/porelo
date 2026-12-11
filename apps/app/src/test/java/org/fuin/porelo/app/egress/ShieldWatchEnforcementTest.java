package org.fuin.porelo.app.egress;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.shield.ProbeWindows;
import org.fuin.porelo.shield.recording.RecordingEnforcement;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * A clearance watcher allows through a handle the enforcement rebuilds for its container, never
 * through the process id it was started with, and the start's own probe never reaches an allow.
 */
class ShieldWatchEnforcementTest {

    private static final Instant FROM = Instant.parse("2026-01-01T10:00:00Z");

    private static final String CONTAINER = "porelo-uc-shell-1";

    @TempDir Path dir;

    private final RecordingEnforcement enforcement = new RecordingEnforcement(Path.of("states"));

    @Test
    void theProbesOwnConnectionIsNeverAllowedAndAnotherIsThroughTheHandle() throws Exception {
        ProbeWindows.add(
                dir,
                List.of(
                        new ProbeWindows.Window(
                                "tcp", "192.0.2.10", 443, FROM, FROM.plusSeconds(30))));
        final Path events = dir.resolve("events.jsonl");
        Files.writeString(
                events,
                event("192.0.2.10", FROM.plusSeconds(1))
                        + event("198.51.100.7", FROM.plusSeconds(2)),
                StandardCharsets.UTF_8);

        final String out = watch("--container", CONTAINER, events);

        assertThat(enforcement.calls)
                .as("the other connection is allowed through the rebuilt handle, the probe's never")
                .containsExactly("enforced " + CONTAINER, "allow 198.51.100.7");
        assertThat(out).contains("allowed   198.51.100.7");
    }

    @Test
    void theAddressRecordedForANameIsTheOneAllowed() throws Exception {
        final Path events = dir.resolve("events.jsonl");
        Files.writeString(events, event("198.51.100.7", FROM), StandardCharsets.UTF_8);
        Files.writeString(
                dir.resolve("dnsmasq.log"),
                "Jan  1 10:00:00 dnsmasq[7]: reply example.test is 198.51.100.7\n",
                StandardCharsets.UTF_8);

        watch("--container", CONTAINER, events);

        assertThat(enforcement.calls).contains("allow 198.51.100.7");
        assertThat(org.fuin.porelo.wire.GrantedAddresses.forName(dir, "example.test"))
                .containsExactly("198.51.100.7");
    }

    @Test
    void aWatcherNotToldItsContainerDecidesButSaysItCouldNotApply() throws Exception {
        final Path events = dir.resolve("events.jsonl");
        Files.writeString(events, event("198.51.100.7", FROM), StandardCharsets.UTF_8);

        final StringWriter err = new StringWriter();
        watch(null, null, events, err);

        assertThat(enforcement.calls).as("no handle without a container").isEmpty();
        assertThat(err.toString())
                .contains("DECIDED ALLOW BUT COULD NOT APPLY IT for 198.51.100.7")
                .contains("not told its task's container");
    }

    private String watch(final String option, final String container, final Path events)
            throws Exception {
        return watch(option, container, events, new StringWriter());
    }

    private String watch(
            final String option, final String container, final Path events, final StringWriter err)
            throws Exception {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                "XDG_RUNTIME_DIR".equals(name)
                                        ? dir.resolve("run").toString()
                                        : null,
                        dir);
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final ShieldWatchCommand command = new ShieldWatchCommand().enforcedBy(enforcement);
        command.setContext(context);
        final StringWriter out = new StringWriter();
        final CommandLine line = new CommandLine(command);
        line.setOut(new PrintWriter(out, true));
        line.setErr(new PrintWriter(err, true));
        final List<String> arguments =
                new java.util.ArrayList<>(
                        List.of(
                                "--project",
                                "uc",
                                // This process: alive for the whole run, so only the count ends it.
                                "--pid",
                                String.valueOf(ProcessHandle.current().pid()),
                                "--pid-started",
                                ProcessHandle.current()
                                        .info()
                                        .startInstant()
                                        .orElseThrow()
                                        .toString(),
                                "--events",
                                events.toString(),
                                "--socket",
                                dir.resolve("clearance.sock").toString(),
                                "--journal",
                                dir.resolve("journal.jsonl").toString(),
                                "--allow-all",
                                "--count",
                                "1"));
        if (option != null) {
            arguments.add(option);
            arguments.add(container);
        }
        CompletableFuture.supplyAsync(() -> line.execute(arguments.toArray(String[]::new)))
                .get(30, TimeUnit.SECONDS);
        return out.toString();
    }

    private static String event(final String destination, final Instant at) {
        return "{\"destination\":\""
                + destination
                + "\",\"protocol\":\"tcp\",\"port\":443,\"at\":\""
                + at
                + "\",\"prefix\":\"porelo-drop \"}\n";
    }
}
