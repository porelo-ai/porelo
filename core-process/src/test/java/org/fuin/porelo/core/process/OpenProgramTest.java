package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** Tests for a program {@link ProcessCommandRunner} keeps open for questions. */
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "the programs here are shell scripts")
@Timeout(60)
class OpenProgramTest {

    private final AtomicReference<Process> started = new AtomicReference<>();

    private OpenProgram open(final Duration limit, final String script) {
        return new ProcessCommandRunner(limit) {
            @Override
            protected Process start(final ProcessBuilder builder) throws IOException {
                final Process process = super.start(builder);
                started.set(process);
                return process;
            }
        }.open(Command.of("sh", "-c", script));
    }

    private OpenProgram open(final String script) {
        return open(Duration.ofSeconds(30), script);
    }

    private static byte[] line(final String text) {
        return (text + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static String line(final InputStream in) throws IOException {
        final StringBuilder line = new StringBuilder();
        for (int read = in.read(); read != '\n'; read = in.read()) {
            if (read == -1) {
                throw new EOFException("no line");
            }
            line.append((char) read);
        }
        return line.toString();
    }

    private void gone() {
        assertThat(started.get().isAlive()).as("the program still runs").isFalse();
    }

    @Test
    void oneProgramAnswersOneQuestionAfterAnotherUntilItIsClosed() {
        try (OpenProgram program = open("while read -r word; do echo \"$$ $word\"; done")) {
            final String first = program.ask(line("one"), OpenProgramTest::line);
            final String second = program.ask(line("two"), OpenProgramTest::line);

            assertThat(first).endsWith(" one");
            assertThat(second).isEqualTo(first.replace(" one", " two"));
            assertThat(started.get().isAlive()).as("it waits for the next question").isTrue();
        }
        gone();
    }

    // Harm: a git that hangs holds a read of the organization for ever.
    @Test
    void anAnswerThatDoesNotComeInTimeEndsTheProgram() {
        try (OpenProgram program = open(Duration.ofMillis(300), "echo said >&2; exec sleep 50")) {
            assertThatThrownBy(() -> program.ask(line("one"), OpenProgramTest::line))
                    .isInstanceOfSatisfying(
                            CommandException.class,
                            ex -> {
                                assertThat(ex.timedOut()).isTrue();
                                assertThat(ex.standardError()).isEqualTo("said\n");
                            });
            gone();
            assertThatThrownBy(() -> program.ask(line("two"), OpenProgramTest::line))
                    .as("its next answer would begin nobody knows where")
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void anAnswerItsReaderRefusesEndsTheProgram() {
        for (final Exception why :
                new Exception[] {new IOException("odd"), new IllegalArgumentException("odd")}) {
            try (OpenProgram program = open("cat")) {
                assertThatThrownBy(
                                () ->
                                        program.ask(
                                                line("one"),
                                                in -> {
                                                    if (why instanceof IOException ex) {
                                                        throw ex;
                                                    }
                                                    throw (RuntimeException) why;
                                                }))
                        .isInstanceOf(
                                why instanceof IOException
                                        ? CommandException.class
                                        : IllegalArgumentException.class)
                        .hasMessageContaining("odd");
                gone();
            }
        }
    }

    @Test
    void aProgramThatEndsInsteadOfAnsweringSaysWhy() {
        try (OpenProgram program = open("read -r word; echo broken >&2; exit 3")) {
            assertThatThrownBy(() -> program.ask(line("one"), OpenProgramTest::line))
                    .isInstanceOf(CommandException.class)
                    .hasMessageContaining("exit code 3")
                    .hasMessageContaining("broken");
        }
    }

    // Harm: why git ended, out of memory for one, is lost when it ended before it was asked.
    @Test
    void aProgramThatEndsBeforeItIsAskedSaysWhy() {
        try (OpenProgram program =
                open("exec <&-; echo ready; sleep 0.3; echo broken >&2; exit 3")) {
            final String said = program.ask(new byte[0], OpenProgramTest::line);
            assertThat(said).isEqualTo("ready");

            assertThatThrownBy(() -> program.ask(line("one"), OpenProgramTest::line))
                    .isInstanceOf(CommandException.class)
                    .hasMessageContaining("exit code 3")
                    .hasMessageContaining("broken");
        }
    }

    @Test
    void aWaitCalledOffEndsTheProgramAndLeavesTheThreadInterrupted() {
        try (OpenProgram program = open("exec sleep 50")) {
            Thread.currentThread().interrupt();

            assertThatThrownBy(() -> program.ask(line("one"), OpenProgramTest::line))
                    .isInstanceOfSatisfying(
                            CommandException.class, ex -> assertThat(ex.cancelled()).isTrue());
        } finally {
            assertThat(Thread.interrupted()).as("the interruption is the caller's").isTrue();
        }
        gone();
    }

    @Test
    void aProgramThatIgnoresTheEndOfItsInputIsEndedByClosing() {
        open("trap '' TERM; exec sleep 50").close();

        gone();
    }

    @Test
    void finishingTellsHowTheProgramEndedAndThatAllItSaidWasRead() {
        try (OpenProgram program = open("echo all; cat; echo why >&2; exit 4")) {
            final String all = program.ask(new byte[0], OpenProgramTest::line);
            assertThat(all).isEqualTo("all");
            final CommandResult result = program.finish();
            assertThat(result.exitCode()).isEqualTo(4);
            assertThat(result.standardError()).isEqualTo("why\n");
        }
        try (OpenProgram program = open("echo all; cat; echo more")) {
            program.ask(new byte[0], OpenProgramTest::line);
            assertThatThrownBy(program::finish)
                    .isInstanceOf(CommandException.class)
                    .hasMessageContaining("more than was read");
        }
        gone();
    }

    @Test
    void aGitThatMeetsItsBoundOfMemorySaysSo() {
        final OpenProgram program =
                new BoundedCommandRunner(Duration.ofSeconds(30), () -> 64L * 1024 * 1024) {
                    @Override
                    protected Process start(final ProcessBuilder builder) throws IOException {
                        return new ProcessBuilder(
                                        "sh", "-c", "echo 'fatal: out of memory' >&2; exit 128")
                                .start();
                    }
                }.open(Command.of("git", "cat-file", "--batch"));
        try (program) {
            assertThatThrownBy(() -> program.ask(line("one"), OpenProgramTest::line))
                    .isInstanceOfSatisfying(
                            CommandException.class, ex -> assertThat(ex.outOfMemory()).isTrue());
        }
    }
}
