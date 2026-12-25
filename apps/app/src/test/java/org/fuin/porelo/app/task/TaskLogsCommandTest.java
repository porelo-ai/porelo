package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for how {@link TaskLogsCommand} follows a growing log. */
class TaskLogsCommandTest {

    private final StringWriter written = new StringWriter();

    private final PrintWriter out = new PrintWriter(written);

    @Test
    void printsOnlyWhatArrivedSinceTheLastRead(@TempDir Path dir) throws IOException {

        // By byte position rather than line count: a log grows between two reads, and counting
        // lines would reprint whatever arrived in between.
        final Path log = dir.resolve("gate.log");
        Files.writeString(log, "first\n");
        final long after = TaskLogsCommand.print(log, 0, out);
        out.flush();
        assertThat(written.toString()).isEqualTo("first\n");

        Files.writeString(log, "first\nsecond\n");
        TaskLogsCommand.print(log, after, out);
        out.flush();
        assertThat(written.toString()).isEqualTo("first\nsecond\n");
    }

    @Test
    void startsAgainWhenTheLogGotShorter(@TempDir Path dir) throws IOException {

        // Something truncated or replaced it. Seeking to the old position would be past the end,
        // and the follow would print nothing for ever while the file filled up again.
        final Path log = dir.resolve("gate.log");
        Files.writeString(log, "a long first run of output\n");
        final long after = TaskLogsCommand.print(log, 0, out);
        written.getBuffer().setLength(0);

        Files.writeString(log, "new\n");
        final long position = TaskLogsCommand.print(log, after, out);
        out.flush();

        assertThat(written.toString()).isEqualTo("new\n");
        assertThat(position).isEqualTo(Files.size(log));
    }

    @Test
    void saysNothingAboutALogThatHasNotChanged(@TempDir Path dir) throws IOException {

        final Path log = dir.resolve("gate.log");
        Files.writeString(log, "a line\n");
        final long after = TaskLogsCommand.print(log, 0, out);
        written.getBuffer().setLength(0);

        assertThat(TaskLogsCommand.print(log, after, out)).isEqualTo(after);
        out.flush();
        assertThat(written.toString()).isEmpty();
    }

    @Test
    void waitsRatherThanFailingForALogThatIsNotThereYet(@TempDir Path dir) throws IOException {

        // A helper writes its log when it starts, which may be after somebody began following.
        assertThat(TaskLogsCommand.print(dir.resolve("not-yet.log"), 0, out)).isZero();
    }

    @Test
    void aLogLargerThanTwoGibibytesIsPrintedWhole(@TempDir Path dir) throws IOException {

        // Read into one buffer whose size was cast to an int: past 2 GiB the size went negative and
        // the command threw.
        final Path log = dir.resolve("task.log");
        final long size = (1L << 31) + 4096;
        try (java.io.RandomAccessFile file = new java.io.RandomAccessFile(log.toFile(), "rw")) {
            file.setLength(size - 4);
            file.seek(size - 4);
            file.write("end\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        final long[] written = {0};
        final StringBuilder last = new StringBuilder();
        final PrintWriter counting =
                new PrintWriter(
                        new java.io.Writer() {
                            @Override
                            public void write(
                                    final char[] buffer, final int offset, final int length) {
                                written[0] += length;
                                if (length == 0) {
                                    return;
                                }
                                last.setLength(0);
                                last.append(
                                        buffer,
                                        offset + Math.max(0, length - 4),
                                        Math.min(4, length));
                            }

                            @Override
                            public void flush() {}

                            @Override
                            public void close() {}
                        });

        assertThat(TaskLogsCommand.print(log, 0, counting))
                .as("where the next read starts")
                .isEqualTo(size);
        assertThat(written[0]).as("every byte, one character each").isEqualTo(size);
        assertThat(last.toString()).isEqualTo("end\n");
    }

    @Test
    void anAgentsOutputIsMadeSafeAtATerminalAndGoesToAPipeAsItCame(@TempDir Path dir)
            throws Exception {
        // Harm: a program that reads the log gets other bytes, or a person's terminal is steered.
        final String container = StartRunPinTest.CONTAINER;
        final String id = "a".repeat(64);
        final var runtime = new org.fuin.porelo.runtime.recording.RecordingRuntime();
        final var context =
                StartRunPinTest.context(new org.fuin.porelo.testing.FakeCommandRunner(), dir)
                        .withRuntimes(settings -> runtime);
        org.fuin.porelo.app.TaskIdentityFixture.running(
                context.paths(), container, "acme", "t1", id);
        final var task = new org.fuin.porelo.runtime.recording.RecordingRuntime.Task(container, id);
        task.running = true;
        task.since = "2026-11-14T08:00:00Z";
        runtime.state().tasks.put(container, task);
        final String raw = "one\u001b[2J\ntwo";
        Files.writeString(
                context.paths().tasks().containerState(container).resolve("task.log"), raw);

        assertThat(logs(context, container, false)).as("into a pipe").isEqualTo(raw);
        assertThat(logs(context, container, true))
                .as("at a terminal")
                .isEqualTo("one\\x1b[2J\ntwo\n");
    }

    private static String logs(
            final org.fuin.porelo.app.base.PoreloContext context,
            final String container,
            final boolean terminal) {
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final TaskLogsCommand command = new TaskLogsCommand(() -> terminal);
        command.setContext(context);
        final int code =
                new picocli.CommandLine(command)
                        .setOut(new PrintWriter(out))
                        .setErr(new PrintWriter(err))
                        .execute(container, "task.log");
        assertThat(code).as(err.toString()).isZero();
        return out.toString();
    }
}
