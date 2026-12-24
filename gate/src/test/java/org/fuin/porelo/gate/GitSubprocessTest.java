package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.fuin.porelo.wire.BoundedCommand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link GitSubprocess}: a request's git is bounded in time. */
class GitSubprocessTest {

    @Test
    void aGitThatHangsIsStoppedAtItsLimit() {

        // The limit was waited for only after all output had been read, so it started once git had
        // closed its output: a hung git held its request for ever.
        final Instant started = Instant.now();

        assertThatThrownBy(() -> held("sleep", 1).run(List.of("30"), new byte[0]))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("timed out");
        assertThat(Duration.between(started, Instant.now())).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void aGitThatAnswersInTimeIsAnswered() throws IOException {
        assertThat(new String(held("echo", 5).run(List.of("hello"), new byte[0])).strip())
                .isEqualTo("hello");
    }

    private static boolean killed(final String script, final Path body) throws IOException {
        return held("sh", 5)
                .streamKilled(List.of("-c", script), body, OutputStream.nullOutputStream());
    }

    @Test
    void aGitThatWasKilledOrWhoseChildWasIsToldFromOneThatFailed(@TempDir final Path dir)
            throws IOException {
        // Harm: a push is said to need less memory where it is wrong, or the other way round.
        final Path body = Files.createFile(dir.resolve("body"));

        assertThat(killed("kill -9 $$", body)).isTrue();
        assertThat(killed("echo 'error: rev-list died of signal 9' >&2", body))
                .as("git's own words for its child")
                .isTrue();
        assertThat(killed("echo 'fatal: bad object' >&2; exit 128", body)).isFalse();
        assertThat(
                        held("sleep", 1)
                                .streamKilled(List.of("30"), body, OutputStream.nullOutputStream()))
                .as("ended at its limit of time")
                .isFalse();

        assertThatThrownBy(() -> held("sh", 5).runOrFail(List.of("-c", "kill -9 $$"), new byte[0]))
                .hasMessage("git -c exited 137")
                .matches(GitSubprocess::killed);
        assertThatThrownBy(() -> held("sh", 5).runOrFail(List.of("-c", "exit 128"), new byte[0]))
                .matches(failure -> !GitSubprocess.killed(failure));
    }

    /** A git that met its bound, with what a real one says then. */
    private static GitSubprocess exhausted() {
        final List<String> program =
                BoundedCommand.prefix(BoundedCommand.PRLIMIT, 64L << 20, List.of());
        program.addAll(
                List.of(
                        "sh",
                        "-c",
                        "echo 'fatal: Out of memory, malloc failed (tried to allocate 9 bytes)' >&2;"
                                + " exit 128"));
        return GitSubprocess.withoutConfig(program, Duration.ofSeconds(30));
    }

    // Harm: an answer git could not finish for want of memory is passed on as a whole one.
    @Test
    void aGitThatMetItsBoundIsToldAsThatWhereAFailureIsAnAnswer(@TempDir final Path directory)
            throws IOException {
        final Path input = Files.createFile(directory.resolve("input"));

        assertThatThrownBy(() -> exhausted().run(List.of("upload-pack"), new byte[0]))
                .isInstanceOf(IOException.class)
                .hasMessage("git upload-pack reached its memory bound of 64 MiB");
        assertThatThrownBy(
                        () ->
                                exhausted().stream(
                                        List.of("upload-pack"),
                                        input,
                                        OutputStream.nullOutputStream()))
                .isInstanceOf(IOException.class)
                .hasMessage("git upload-pack reached its memory bound of 64 MiB");
    }

    private static GitSubprocess held(final String program, final int seconds) {
        final List<String> words =
                BoundedCommand.prefix(BoundedCommand.PRLIMIT, 1L << 30, List.of());
        words.add(program);
        return GitSubprocess.withoutConfig(words, Duration.ofSeconds(seconds));
    }
}
