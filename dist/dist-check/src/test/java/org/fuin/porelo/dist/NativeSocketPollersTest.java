package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the native binaries this build wrote until a virtual thread of each waits on a socket, and
 * reads from the kernel which threads watch it.
 *
 * <p>Harm: where virtual threads watch, one can lose its only wake-up while the program starts, and
 * the connections it watches then hang until the program ends. No JVM test shows it, and a setting
 * given to the image's build has no effect, so it is the binary that is run.
 */
class NativeSocketPollersTest {

    /** The ordinary thread that watches for reads. */
    private static final String ORDINARY = "Read-Poller";

    /** The ordinary thread that exists only where virtual threads watch. */
    private static final String OF_VIRTUAL = "MasterPoller";

    private static final Duration LIMIT = Duration.ofSeconds(60);

    @Test
    void poreloWatchesItsSocketsOnOrdinaryThreads(@TempDir final Path dir) throws Exception {
        final Path socket = dir.resolve("agent");
        final Process process =
                start(dir, "porelo", "vault", "agent", "--ephemeral", "--socket", "" + socket);
        try {
            assertOrdinaryThreadsWatch(process, dir, connected(process, dir, socket));
        } finally {
            end(process);
        }
    }

    @Test
    void porelodWatchesItsSocketsOnOrdinaryThreads(@TempDir final Path dir) throws Exception {
        final Process process = start(dir, "porelod");
        try {
            final Path socket = dir.resolve("runtime/porelo/porelod.sock");
            assertOrdinaryThreadsWatch(process, dir, connected(process, dir, socket));
        } finally {
            end(process);
        }
    }

    @Test
    void poreloHostWatchesItsSocketsOnOrdinaryThreads(@TempDir final Path dir) throws Exception {
        final Path socket = dir.resolve("forge");
        try (ServerSocketChannel silent = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            silent.bind(UnixDomainSocketAddress.of(socket));
            final Process process =
                    start(
                            dir,
                            "porelo-host",
                            "forge",
                            "measure",
                            "--socket",
                            "" + socket,
                            "--host",
                            "localhost",
                            "--requests",
                            "1",
                            "--concurrency",
                            "1");
            try {
                // Never accepted and never answered: the call waits for its answer.
                assertOrdinaryThreadsWatch(process, dir, null);
            } finally {
                end(process);
            }
        }
    }

    /** Starts a binary of this build with nothing of the person running it. */
    private static Process start(final Path dir, final String name, final String... arguments)
            throws IOException {
        final String property = "porelo.check.binary." + name;
        final String binary = System.getProperty(property);
        assertThat(binary).as("%s is set by -Pdist", property).isNotNull();
        assertThat(Path.of(binary)).as("the native binary").isExecutable();
        Files.createDirectory(
                dir.resolve("runtime"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        final ProcessBuilder builder =
                new ProcessBuilder(Stream.concat(Stream.of(binary), Stream.of(arguments)).toList());
        final Map<String, String> environment = builder.environment();
        environment.clear();
        // No program on it: the daemon would start podman, whose own process outlives it.
        environment.put("PATH", Files.createDirectory(dir.resolve("bin")).toString());
        if (!name.equals("porelo-host")) {
            environment.put("HOME", dir.resolve("home").toString());
            environment.put("XDG_CONFIG_HOME", dir.resolve("config").toString());
            environment.put("XDG_DATA_HOME", dir.resolve("data").toString());
            environment.put("XDG_STATE_HOME", dir.resolve("state").toString());
            environment.put("XDG_CACHE_HOME", dir.resolve("cache").toString());
            environment.put("XDG_RUNTIME_DIR", dir.resolve("runtime").toString());
            // The daemon's connections are on ordinary threads, which need no poller, without it.
            environment.put("PORELO_THREADS", "virtual");
        }
        return builder.redirectInput(Path.of("/dev/null").toFile())
                .redirectErrorStream(true)
                .redirectOutput(dir.resolve("out").toFile())
                .start();
    }

    /** A connection that sends nothing, so the program waits for its first byte. */
    private static SocketChannel connected(final Process process, final Path dir, final Path socket)
            throws Exception {
        await(process, () -> Files.exists(socket));
        assertThat(socket)
                .as("the program's socket; it said: %s", Files.readString(dir.resolve("out")))
                .exists();
        final SocketChannel[] made = new SocketChannel[1];
        // Bound a moment before it listens.
        await(
                process,
                () -> {
                    try {
                        made[0] = SocketChannel.open(UnixDomainSocketAddress.of(socket));
                        return true;
                    } catch (IOException ex) {
                        return false;
                    }
                });
        assertThat(made[0]).as("a connection to the program").isNotNull();
        return made[0];
    }

    private static void assertOrdinaryThreadsWatch(
            final Process process, final Path dir, final SocketChannel waitedOn) throws Exception {
        try (waitedOn) {
            final Set<String> seen = new TreeSet<>();
            await(
                    process,
                    () -> {
                        seen.addAll(threads(process.pid()));
                        return seen.contains(ORDINARY) || seen.contains(OF_VIRTUAL);
                    });
            assertThat(seen)
                    .as(
                            "the program's threads once a virtual one waits on a socket; it said: %s",
                            Files.readString(dir.resolve("out")))
                    .contains(ORDINARY)
                    .doesNotContain(OF_VIRTUAL);
        }
    }

    /** The names the kernel gives a process's threads. */
    private static List<String> threads(final long pid) {
        try (Stream<Path> tasks = Files.list(Path.of("/proc", "" + pid, "task"))) {
            return tasks.map(NativeSocketPollersTest::name).toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private static String name(final Path task) {
        try {
            return Files.readString(task.resolve("comm")).strip();
        } catch (IOException ex) {
            // It ended between the listing and the read.
            return "";
        }
    }

    private static void await(final Process process, final BooleanSupplier holds)
            throws InterruptedException {
        final long end = System.nanoTime() + LIMIT.toNanos();
        while (!holds.getAsBoolean() && process.isAlive() && System.nanoTime() < end) {
            Thread.sleep(20);
        }
    }

    private static void end(final Process process) throws InterruptedException {
        process.destroy();
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor();
        }
    }
}
