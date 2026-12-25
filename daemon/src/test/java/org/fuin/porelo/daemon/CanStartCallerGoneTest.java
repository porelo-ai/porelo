package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.GitCalls;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * A check before a start whose caller has gone stops, and nothing of it is kept; one whose caller
 * stays is answered, and the next takes its answer over.
 *
 * <p>Git's question to the forge is a real program that waits, as it does for a slow forge.
 */
@Timeout(60)
@ExtendWith(WatcherStandIn.class)
class CanStartCallerGoneTest {

    private static final Map<String, Object> ASKED = Map.of("project", "uc", "repository", "app");

    @TempDir Path dir;

    private final AtomicBoolean forgeWaits = new AtomicBoolean(true);

    /** How often git asked the forge. */
    private final AtomicInteger questions = new AtomicInteger();

    private final CommandRunner real = new ProcessCommandRunner();

    private final FakeCommandRunner others = new FakeCommandRunner();

    private Path pid;

    private PoreloContext context;

    @BeforeEach
    void machine() throws Exception {
        pid = dir.resolve("git.pid");
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir.resolve("home"));
        final RecordingRuntime runtime = new RecordingRuntime();
        runtime.state().version = "5.8.1";
        context =
                new PoreloContext(
                                this::answer,
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime)
                        .withEnvironment(name -> null)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        Files.createDirectories(dir.resolve("bin"));
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = Files.writeString(dir.resolve("bin").resolve(name), "#!/bin/sh\n");
            binary.toFile().setExecutable(true);
        }
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
        PoreloDaemonTest.installedExample(context);
        final Path file = context.paths().projects().defaultProjectFile("uc");
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  app:
                    upstream: "https://forge.example/acme/app.git"
                """);
    }

    private CommandResult answer(final Command command) {
        if (!GitCalls.isGit(command)) {
            return others.run(command);
        }
        if (!command.arguments().contains("ls-remote")) {
            return real.run(command);
        }
        questions.incrementAndGet();
        if (forgeWaits.get()) {
            return real.run(
                    Command.of(
                            "sh", "-c", "echo $$ > \"$1\"; exec sleep 30", "sh", pid.toString()));
        }
        return new CommandResult(command, 0, "a".repeat(40) + "\trefs/heads/main\n", "");
    }

    @Test
    void aCheckWhoseCallerClosesEndsItsQuestionAndKeepsNothing() throws Exception {
        final Path socket = dir.resolve("porelod.sock");
        try (DaemonSocket server = PoreloDaemon.serving(context, socket)) {
            final Thread serving = Thread.ofVirtual().start(server);
            try {
                try (SocketChannel raw = SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
                    raw.write(ByteBuffer.wrap(request()));
                    waitFor(
                            () -> Files.exists(pid) && Files.size(pid) > 0,
                            Duration.ofSeconds(30),
                            "git asks the forge");
                }
                final long asking = Long.parseLong(Files.readString(pid).strip());
                waitFor(
                        () -> !ProcessHandle.of(asking).map(ProcessHandle::isAlive).orElse(false),
                        Duration.ofSeconds(2),
                        "git ended within two seconds of the caller going");

                forgeWaits.set(false);
                assertThat(questions).hasValue(1);
                try (DaemonClient client = new DaemonClient(socket)) {
                    final Map<String, Object> stayed = client.call("CanStart", ASKED);
                    assertThat(stayed).as("%s", stayed).containsEntry("ready", true);
                    assertThat(questions).as("asked anew, nothing was kept").hasValue(2);

                    assertThat(client.call("CanStart", ASKED)).isEqualTo(stayed);
                    assertThat(questions).as("taken over from the check before").hasValue(2);
                }
            } finally {
                server.close();
                serving.join(Duration.ofSeconds(5));
            }
        }
    }

    private static byte[] request() {
        final byte[] asked = Json.write(ASKED).getBytes(StandardCharsets.UTF_8);
        final String head =
                "POST /"
                        + DaemonClient.path("CanStart")
                        + " HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\n"
                        + "Content-Length: "
                        + asked.length
                        + "\r\n\r\n";
        return (head + new String(asked, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
    }

    @FunctionalInterface
    private interface Condition {
        boolean holds() throws Exception;
    }

    private static void waitFor(final Condition condition, final Duration within, final String what)
            throws Exception {
        final Instant until = Instant.now().plus(within);
        while (!condition.holds() && Instant.now().isBefore(until)) {
            Thread.sleep(10);
        }
        assertThat(condition.holds()).as(what).isTrue();
    }
}
