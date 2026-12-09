package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;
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
    private final Logger log = Logger.getLogger(AdapterOutput.class.getName());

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
            final String measured = "porelo-adapter-measuring: " + MEASURED;
            final List<String> logged =
                    awaitLines(
                            lines -> lines.contains(measured),
                            "the measurement line",
                            lines -> lines.stream().anyMatch(line -> line.contains("xxx")),
                            "the overlong line");

            assertThat(logged)
                    .as("the measurement line is logged once, after the adapter's file name")
                    .containsOnlyOnce(measured);
            assertThat(records)
                    .as("every adapter line is logged at INFO, which a service's log keeps")
                    .allSatisfy(entry -> assertThat(entry.getLevel()).isEqualTo(Level.INFO));
            final String cut =
                    logged.stream().filter(line -> line.contains("xxx")).findFirst().orElseThrow();
            assertThat(cut)
                    .as("a line longer than the bound is cut to it and says so")
                    .isEqualTo(
                            "porelo-adapter-measuring: "
                                    + "x".repeat(AdapterOutput.LINE_LIMIT)
                                    + AdapterOutput.CUT);
        }
    }

    // Harm: a control character an adapter writes moves the cursor or forges a line in the log.
    @Test
    void controlCharactersBecomeSpaces() throws IOException {
        assertThat(line("a\tb\u0007c\u001b[2Jd\n")).isEqualTo("a b c [2Jd");
    }

    // Harm: line and paragraph separators and invisible format characters such as bidi overrides
    // make a logged line read as something else than the adapter wrote.
    @Test
    void separatorsAndFormatCharactersBecomeSpaces() throws IOException {
        assertThat(line("a\u2028b\u2029c\u202ed\u200be\n")).isEqualTo("a b c d e");
    }

    @Test
    void aCarriageReturnBeforeTheLineEndLeavesNoTrace() throws IOException {
        final StringReader reader = new StringReader("first\r\nsecond\r\n");
        assertThat(AdapterOutput.boundedLine(reader, List::of)).isEqualTo("first");
        assertThat(AdapterOutput.boundedLine(reader, List::of)).isEqualTo("second");
        assertThat(AdapterOutput.boundedLine(reader, List::of)).isNull();
    }

    // Harm: an adapter's last words before it ends are lost when they lack a line end.
    @Test
    void aLastLineWithoutALineEndIsReturned() throws IOException {
        final StringReader reader = new StringReader("last words");
        assertThat(AdapterOutput.boundedLine(reader, List::of)).isEqualTo("last words");
        assertThat(AdapterOutput.boundedLine(reader, List::of)).isNull();
    }

    @Test
    void anEmptyOutputHasNoLine() throws IOException {
        assertThat(AdapterOutput.boundedLine(new StringReader(""), List::of)).isNull();
    }

    // Harm: a line is cut one character early or late, so the log holds more than its bound.
    @Test
    void aLineOfExactlyTheBoundIsKeptWholeAndOneLongerIsCut() throws IOException {
        final String bound = "y".repeat(AdapterOutput.LINE_LIMIT);
        assertThat(line(bound + "\n")).isEqualTo(bound);
        assertThat(line(bound + "z\n")).isEqualTo(bound + AdapterOutput.CUT);
    }

    // Harm: a cut that splits a surrogate pair leaves half a character, which a log sink may
    // refuse or write as garbage.
    @Test
    void aCutLeavesNoHalfOfASurrogatePair() throws IOException {
        final String logged =
                line("y".repeat(AdapterOutput.LINE_LIMIT - 1) + "\uD83D\uDE00" + "z\n");
        final String kept = logged.substring(0, logged.length() - AdapterOutput.CUT.length());

        assertThat(logged).endsWith(AdapterOutput.CUT);
        assertThat(Character.isHighSurrogate(kept.charAt(kept.length() - 1)))
                .as("the kept part ends in a whole character")
                .isFalse();
    }

    private static @Nullable String line(final String output) throws IOException {
        return AdapterOutput.boundedLine(new StringReader(output), List::of);
    }

    private List<String> awaitLines(
            final Predicate<List<String>> first,
            final String firstName,
            final Predicate<List<String>> second,
            final String secondName)
            throws InterruptedException {
        final long until = System.nanoTime() + 10_000_000_000L;
        List<String> lines = List.of();
        while (System.nanoTime() < until) {
            lines = records.stream().map(LogRecord::getMessage).toList();
            if (first.test(lines) && second.test(lines)) {
                return lines;
            }
            Thread.sleep(20);
        }
        throw new AssertionError(
                "Within 10 seconds, "
                        + (first.test(lines) ? "" : firstName + " ")
                        + (first.test(lines) || second.test(lines) ? "" : "and ")
                        + (second.test(lines) ? "" : secondName + " ")
                        + "was not logged");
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
