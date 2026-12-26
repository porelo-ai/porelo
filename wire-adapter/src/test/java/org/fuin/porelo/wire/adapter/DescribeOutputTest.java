package org.fuin.porelo.wire.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link DescribeOutput} and the describe run that reads through it. */
class DescribeOutputTest {

    private static final Duration WAIT = Duration.ofSeconds(10);

    private static final String ANSWER =
            "{\"adapter\":\"acme\",\"services\":[{\"name\":\"review\",\"contract\":\"Review\","
                    + "\"version\":\"2.0\",\"functions\":[\"read\"],\"credentialKinds\":[\"token\"]}]}";

    @TempDir private Path temp;

    @Test
    void a_describe_a_child_writes_after_the_adapter_ended_is_read() throws IOException {
        final Path adapter = script("(sleep 0.2; cat <<'EOF'\n" + ANSWER + "\nEOF\n) &\nexit 0\n");

        final AdapterDescription described = Describe.run(adapter, WAIT);

        assertThat(described.adapter()).isEqualTo("acme");
        assertThat(readers()).as("reader threads left").isZero();
    }

    @Test
    void a_run_leaves_neither_its_pipe_nor_its_reader_behind() throws Exception {
        final Path parent = Files.createDirectory(temp.resolve("parent"));
        final Path adapter = script("cat <<'EOF'\n" + ANSWER + "\nEOF\n");

        try (DescribeOutput output =
                DescribeOutput.start(
                        new ProcessBuilder(adapter.toString()), 100, parent, "mkfifo")) {
            final long deadline = System.nanoTime() + WAIT.toNanos();
            assertThat(output.read(deadline)).isPresent();
            assertThat(output.ended(deadline)).isTrue();
            assertThat(output.exitValue()).isZero();
            output.succeeded();
        }

        assertThat(entries(parent)).as("files left under the parent").isZero();
        assertThat(readers()).as("reader threads left").isZero();
    }

    @Test
    void a_process_that_does_not_start_leaves_neither_its_pipe_nor_its_reader_behind()
            throws IOException {
        final Path parent = Files.createDirectory(temp.resolve("parent"));
        final ProcessBuilder missing = new ProcessBuilder(temp.resolve("missing").toString());

        assertThatThrownBy(() -> DescribeOutput.start(missing, 100, parent, "mkfifo"))
                .isInstanceOf(IOException.class);

        assertThat(entries(parent)).as("files left under the parent").isZero();
        assertThat(readers()).as("reader threads left").isZero();
    }

    // Harm: one adapter that cannot be asked ends the whole listing of every adapter.
    @Test
    void a_describe_without_mkfifo_fails_that_adapter_only() throws IOException {
        final Path adapter = script("cat <<'EOF'\n" + ANSWER + "\nEOF\n");
        final Path parent = Files.createDirectory(temp.resolve("no-tool"));
        final String mkfifo = temp.resolve("no-mkfifo").toString();

        assertThatThrownBy(
                        () ->
                                Describe.run(
                                        adapter,
                                        WAIT,
                                        (builder, most) ->
                                                DescribeOutput.start(
                                                        builder, most, parent, mkfifo)))
                .isInstanceOf(Describe.Failed.class)
                .hasMessageContaining("cannot be asked")
                .hasMessageContaining(mkfifo);
        try (Stream<Path> left = Files.list(parent)) {
            assertThat(left).as("left in the pipe's parent").isEmpty();
        }
    }

    @Test
    void a_missing_mkfifo_fails_loudly_and_leaves_nothing_behind() throws IOException {
        final Path parent = Files.createDirectory(temp.resolve("parent"));
        final Path adapter = script("echo marker\n");
        final String mkfifo = temp.resolve("no-mkfifo").toString();

        assertThatThrownBy(
                        () ->
                                DescribeOutput.start(
                                        new ProcessBuilder(adapter.toString()),
                                        100,
                                        parent,
                                        mkfifo))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(mkfifo)
                .hasMessageContaining("named pipe");

        assertThat(entries(parent)).as("files left under the parent").isZero();
        assertThat(readers()).as("reader threads left").isZero();
    }

    // Harm: Windows has no named pipe in a folder, so no adapter could be asked there.
    @Test
    void aDescribeIsReadThroughThePipeOfTheJdkAndLeavesNoReader() throws IOException {
        final Path adapter = script("cat <<'EOF'\n" + ANSWER + "\nEOF\n");

        final AdapterDescription described =
                Describe.run(adapter, WAIT, DescribeOutput::startPlain);

        assertThat(described.adapter()).isEqualTo("acme");
        assertThat(readers()).as("reader threads left").isZero();
    }

    @Test
    void aDescribeThroughThePipeOfTheJdkEndsAtItsBound() throws IOException {
        final Path adapter = script("exec sleep 30\n");

        final long from = System.nanoTime();

        assertThatThrownBy(
                        () ->
                                Describe.run(
                                        adapter, Duration.ofSeconds(1), DescribeOutput::startPlain))
                .hasMessageContaining("did not describe itself within 1 seconds");
        assertThat(Duration.ofNanos(System.nanoTime() - from))
                .as("the adapter would have gone on for 30 seconds")
                .isLessThan(Duration.ofSeconds(20));
        assertThat(readers()).as("reader threads left").isZero();
    }

    private Path script(final String body) throws IOException {
        final Path file = temp.resolve("adapter-" + System.nanoTime());
        Files.writeString(file, "#!/bin/sh\n" + body);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    private static long entries(final Path directory) throws IOException {
        try (Stream<Path> all = Files.list(directory)) {
            return all.count();
        }
    }

    private static long readers() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(Thread::isAlive)
                .filter(thread -> thread.getName().startsWith(DescribeOutput.THREAD))
                .count();
    }
}
