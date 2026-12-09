package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What an adapter writes to its standard error reaches the caller's log, so its own measurements
 * can be read where it runs as a service; a line is bounded, so an adapter cannot flood that log.
 */
class AdapterProcessLogTest {

    /** What the fake adapter writes to its standard error once it is ready. */
    private static final String MEASURED = "read: 12 requests, 9 not modified, 840 ms";

    /** Longer than any line the caller keeps. */
    private static final int LONG = 5_000;

    @TempDir Path directory;

    /** Held, so the platform's logger keeps the handler while the test runs. */
    private final Logger log = Logger.getLogger(AdapterProcess.class.getName());

    private final List<LogRecord> records = new CopyOnWriteArrayList<>();

    private final Handler recorder =
            new Handler() {
                @Override
                public void publish(final LogRecord entry) {
                    records.add(entry);
                }

                @Override
                public void flush() {}

                @Override
                public void close() {}
            };

    @BeforeEach
    void record() {
        log.addHandler(recorder);
    }

    @AfterEach
    void stopRecording() {
        log.removeHandler(recorder);
    }

    @Test
    void aLineAnAdapterWritesToStandardErrorReachesTheCallersLogNamingTheAdapter()
            throws Exception {
        final Path adapter = java(directory.resolve("porelo-adapter-measuring"), Measuring.class);

        try (var process =
                new AdapterProcess(
                        adapter, directory.resolve("a.sock"), LimitFactors.DEFAULT, client -> {})) {
            final List<String> logged = awaitLines(2);

            assertThat(logged)
                    .as("the measurement line is logged once, after the adapter's file name")
                    .containsOnlyOnce("porelo-adapter-measuring: " + MEASURED);
            assertThat(records)
                    .as("every adapter line is logged at INFO, which a service's log keeps")
                    .allSatisfy(entry -> assertThat(entry.getLevel()).isEqualTo(Level.INFO));
            final String cut =
                    logged.stream().filter(line -> line.contains("xxx")).findFirst().orElseThrow();
            assertThat(cut.length())
                    .as("a line longer than the bound is cut, not logged whole")
                    .isLessThan(LONG / 2);
            assertThat(cut).as("a cut line says it was cut").endsWith(AdapterProcess.CUT);
        }
    }

    // Harm: long tokens before the bound shrink to their stand-in, so a token read only in part
    // at the end of a long line moves within the bound and its start reaches the log.
    @Test
    void aTokenReadOnlyInPartLeavesNoPrefixEvenWhenTokensBeforeItShrink() throws IOException {
        final String longToken = "long-marker-value-" + "y".repeat(22);
        final String token = "marker-token-value";
        final String line =
                longToken.repeat(AdapterProcess.LINE_LIMIT / longToken.length())
                        + "z".repeat(23)
                        + token
                        + "\n";

        final String logged =
                AdapterProcess.boundedLine(new StringReader(line), () -> List.of(longToken, token));

        assertThat(logged).doesNotContain(longToken).doesNotContain(token.substring(0, 5));
        assertThat(logged).as("the line was read in part").endsWith(AdapterProcess.CUT);
    }

    private List<String> awaitLines(final int count) throws InterruptedException {
        final long until = System.nanoTime() + 10_000_000_000L;
        while (records.size() < count && System.nanoTime() < until) {
            Thread.sleep(20);
        }
        return records.stream().map(LogRecord::getMessage).toList();
    }

    private static Path java(final Path file, final Class<?> main) throws IOException {
        Files.setPosixFilePermissions(
                file.getParent(), PosixFilePermissions.fromString("rwx------"));
        Files.writeString(
                file,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + main.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    /** An adapter that writes a measurement and an overlong line to its standard error. */
    public static final class Measuring {

        /**
         * Serves.
         *
         * @param arguments {@code --limits <line> serve <socket>}: the socket comes last.
         */
        public static void main(final String[] arguments) {
            try (VarlinkServer server =
                    new VarlinkServer(
                            Path.of(arguments[arguments.length - 1]), AdapterProtocol.INTERFACE)) {
                System.out.println("ready " + arguments[arguments.length - 1]);
                System.out.flush();
                System.err.println(MEASURED);
                System.err.println("x".repeat(LONG));
                System.err.flush();
                server.run();
            }
        }
    }
}
