package org.fuin.porelo.wire.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** An adapter whose starter is gone would run on for good, one per start that was killed. */
class StarterWatchTest {

    private static final String JAVA =
            Path.of(System.getProperty("java.home"), "bin", "java").toString();

    private static final String CLASSES = System.getProperty("java.class.path");

    @TempDir Path dir;

    /** Serves until it is closed, as an adapter does; its first argument says how it closes. */
    static final class Served {

        public static void main(final String[] arguments) throws Exception {
            StarterWatch.begin(arguments);
            final Process started = new ProcessBuilder("sleep", "300").start();
            final CountDownLatch closed = new CountDownLatch(1);
            final AdapterTelemetry<String> telemetry =
                    new AdapterTelemetry<>(
                            "off",
                            () -> "open",
                            (opened, routes) -> routes,
                            opened -> write(Path.of(arguments[2])));
            telemetry.serving(
                    "open",
                    () -> {
                        if (arguments[0].equals("stuck")) {
                            await(new CountDownLatch(1));
                        }
                        closed.countDown();
                    },
                    () -> {
                        System.out.println(started.pid());
                        await(closed);
                    });
            System.exit(0);
        }

        private static void await(final CountDownLatch latch) {
            try {
                latch.await();
            } catch (InterruptedException ex) {
                throw new IllegalStateException(ex);
            }
        }

        private static void write(final Path file) {
            try {
                Files.writeString(file, "ended");
            } catch (IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
        }
    }

    /** Starts an adapter as its first argument says, and is then killed. */
    static final class Starter {

        public static void main(final String[] arguments) throws Exception {
            final Process adapter = new ProcessBuilder(arguments).start();
            final BufferedReader said = adapter.inputReader();
            System.out.println(adapter.pid() + " " + said.readLine());
            Thread.sleep(300_000);
            // Held until here, as a starter holds the adapter it uses.
            adapter.destroy();
        }
    }

    @Test
    void anAdapterEndsWithAKilledStarterAndLeavesNothingBehind() throws Exception {
        final Path telemetry = dir.resolve("telemetry");

        final List<ProcessHandle> left = afterItsStarterWasKilled("orderly", telemetry);

        assertThat(left).as("neither the adapter nor what it had started").isEmpty();
        assertThat(telemetry).as("ended as by a stop, its last records sent").hasContent("ended");
    }

    @Test
    void anAdapterThatDoesNotCloseEndsAllTheSame() throws Exception {
        assertThat(afterItsStarterWasKilled("stuck", dir.resolve("telemetry"))).isEmpty();
    }

    @Test
    void anAdapterToldToStopLeavesNothingItStarted() throws Exception {
        final Process adapter = new ProcessBuilder(served("orderly", dir.resolve("ended"))).start();
        final ProcessHandle started =
                ProcessHandle.of(Long.parseLong(adapter.inputReader().readLine())).orElseThrow();
        try {
            adapter.destroy();
            assertThat(adapter.waitFor(30, TimeUnit.SECONDS)).as("the stop ends").isTrue();

            assertThat(leftAfterAWhile(List.of(started))).isEmpty();
        } finally {
            adapter.destroyForcibly();
            started.destroyForcibly();
        }
    }

    private static List<ProcessHandle> leftAfterAWhile(final List<ProcessHandle> started)
            throws InterruptedException {
        final long end = System.nanoTime() + StarterWatch.GRACE.plusSeconds(25).toNanos();
        while (started.stream().anyMatch(ProcessHandle::isAlive) && System.nanoTime() < end) {
            TimeUnit.MILLISECONDS.sleep(50);
        }
        return started.stream().filter(ProcessHandle::isAlive).toList();
    }

    private static List<String> served(final String way, final Path telemetry) {
        return List.of(
                JAVA, "-cp", CLASSES, Served.class.getName(), way, "serve", telemetry.toString());
    }

    private static List<ProcessHandle> afterItsStarterWasKilled(
            final String way, final Path telemetry) throws Exception {
        final List<String> command =
                new ArrayList<>(List.of(JAVA, "-cp", CLASSES, Starter.class.getName()));
        command.addAll(served(way, telemetry));
        final Process starter =
                new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        final List<ProcessHandle> started =
                Arrays.stream(starter.inputReader().readLine().split(" "))
                        .map(pid -> ProcessHandle.of(Long.parseLong(pid)).orElseThrow())
                        .toList();
        try {
            starter.destroyForcibly().waitFor();
            return leftAfterAWhile(started);
        } finally {
            started.forEach(ProcessHandle::destroyForcibly);
        }
    }
}
