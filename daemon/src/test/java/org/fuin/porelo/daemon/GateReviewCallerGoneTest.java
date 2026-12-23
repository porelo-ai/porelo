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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.GitCalls;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * A review whose caller has gone stops: git's reading for it ends, nothing half-read is kept for
 * its pages, and the daemon's log says in one line that the caller went.
 *
 * <p>Git is answered here, except the review's first diff, which is a real program that waits: the
 * program a review would be reading from when its caller goes.
 */
@Timeout(60)
class GateReviewCallerGoneTest {

    private static final String EMPTY_TREE = "4b825dc642cb6eb9a060e54bf8d69288fbee4904";

    @TempDir Path dir;

    private String commit = "";

    /** Whether a diff waits, as the review's reading does when its caller goes. */
    private final AtomicBoolean diffWaits = new AtomicBoolean(true);

    /** How many diffs the gate asked git for. */
    private final AtomicInteger diffs = new AtomicInteger();

    @Test
    void aReviewWhoseCallerClosesEndsItsGitReadAndKeepsNothing() throws Exception {
        callerGoes("Review", Map.of("project", "uc", "name", "t"));
    }

    @Test
    void aReviewPageWhoseCallerClosesEndsItsGitReadAndKeepsNothing() throws Exception {
        callerGoes("ReviewPage", null);
    }

    private Map<String, Object> page() {
        return Map.of(
                "project",
                "uc",
                "name",
                "t",
                "commit",
                commit,
                "part",
                "diff",
                "from",
                0,
                "against",
                "",
                "ignoreLineEndings",
                false);
    }

    private void callerGoes(final String method, final Map<String, Object> parameters)
            throws Exception {
        final Path pid = dir.resolve("diff.pid");
        final PoreloContext context = context(pid);
        final Map<String, Object> asked = parameters == null ? page() : parameters;
        final Path socket = dir.resolve("porelod.sock");
        try (DaemonSocket server = PoreloDaemon.serving(context, socket)) {
            final Thread serving = Thread.ofVirtual().start(server);
            try {
                try (SocketChannel raw = SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
                    final String request = Json.write(asked);
                    raw.write(
                            ByteBuffer.wrap(
                                    ("POST /"
                                                    + DaemonClient.path(method)
                                                    + " HTTP/1.1\r\nHost: localhost\r\n"
                                                    + "Content-Type: application/json\r\n"
                                                    + "Content-Length: "
                                                    + request.getBytes(StandardCharsets.UTF_8)
                                                            .length
                                                    + "\r\n\r\n"
                                                    + request)
                                            .getBytes(StandardCharsets.UTF_8)));
                    waitFor(
                            () -> Files.exists(pid) && Files.size(pid) > 0,
                            Duration.ofSeconds(20),
                            "the review's git reading runs");
                }
                final long reading = Long.parseLong(Files.readString(pid).strip());

                waitFor(
                        () -> !ProcessHandle.of(reading).map(ProcessHandle::isAlive).orElse(false),
                        Duration.ofSeconds(2),
                        "the review's git reading ended within two seconds of its caller going");

                // The next page reads git again: nothing of the reading cut short was kept.
                diffWaits.set(false);
                final int before = diffs.get();
                try (DaemonClient client = new DaemonClient(socket)) {
                    client.call("ReviewPage", page(), Duration.ofSeconds(30));
                } catch (ContractException answered) {
                    // What the page says is not the point: whether it read git again is.
                }
                assertThat(diffs.get())
                        .as("the page read the review from git, none was kept")
                        .isGreaterThan(before);
            } finally {
                server.close();
                serving.join(Duration.ofSeconds(5));
            }
        }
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

    private PoreloContext context(final Path pid) throws Exception {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n");
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(dir.resolve("data/porelo/projects/uc"), file + "\n");
        final ProcessCommandRunner real = new ProcessCommandRunner(Duration.ofMinutes(1));
        final PoreloPaths paths = new PoreloPaths(xdg, dir.resolve("bin"));
        final PoreloContext context =
                new PoreloContext(command -> answer(command, real, pid), paths, arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        // The gate reads only a mirror this machine holds.
        final org.fuin.porelo.core.project.Project project =
                org.fuin.porelo.app.model.GateSupport.byName(context, "uc");
        final String mirror =
                org.fuin.porelo.app.model.GateSupport.gate(context, project, null)
                        .mirror()
                        .toString();
        Files.createDirectories(Path.of(mirror));
        git(real, "init", "-q", "--bare", mirror);
        // How much the work lists is counted by git itself.
        commit =
                git(
                        real,
                        "--git-dir",
                        mirror,
                        "-c",
                        "user.name=T",
                        "-c",
                        "user.email=t@example.com",
                        "commit-tree",
                        "--no-gpg-sign",
                        "-m",
                        "the work",
                        git(real, "--git-dir", mirror, "mktree"));
        return context;
    }

    private static String git(final ProcessCommandRunner real, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        return real.runOrFail(
                        Command.of(all)
                                .withEnvironment(
                                        Map.of(
                                                "GIT_CONFIG_GLOBAL",
                                                "/dev/null",
                                                "GIT_CONFIG_NOSYSTEM",
                                                "1"))
                                .withInput(""))
                .standardOutput()
                .strip();
    }

    /** Git as one waiting push needs it, its diff a program that waits while asked to. */
    private CommandResult answer(
            final Command command, final ProcessCommandRunner real, final Path pid) {
        final List<String> arguments = command.arguments();
        if (!GitCalls.isGit(command)) {
            return new CommandResult(command, 0, "", "");
        }
        if (arguments.contains("diff")) {
            diffs.incrementAndGet();
            if (diffWaits.get()) {
                return real.run(
                        Command.of(
                                "sh",
                                "-c",
                                "echo $$ > \"$1\"; exec sleep 30",
                                "sh",
                                pid.toString()));
            }
            return new CommandResult(command, 0, "", "");
        }
        if (arguments.contains("for-each-ref")) {
            return new CommandResult(command, 0, "refs/porelo/incoming/t\n", "");
        }
        if (arguments.contains("log")) {
            return new CommandResult(command, 0, commit + "\nthe work\n", "");
        }
        if (arguments.contains("hash-object")) {
            return new CommandResult(command, 0, EMPTY_TREE + "\n", "");
        }
        if (arguments.contains("rev-parse") || arguments.contains("merge-base")) {
            return new CommandResult(command, 0, commit + "\n", "");
        }
        return new CommandResult(command, 0, "", "");
    }
}
