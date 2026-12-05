package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link CommitHook}: the image lines run in a scratch directory, and real commits made
 * through the hook they install, with harmless commands standing in for an agent's.
 */
class CommitHookTest {

    /** What a command run as a process said and how it ended. */
    private record Run(int code, String output) {}

    /** The image's Porelo directory, moved into the test's own, and the command's time bound. */
    private static String moved(String line, Path root, int seconds) {
        return line.replace("/etc/porelo/", root.resolve("etc-porelo") + "/")
                .replace(
                        "git config --system",
                        "git config --file " + root.resolve("gitconfig").toString())
                .replace("bound=30", "bound=" + seconds);
    }

    /**
     * Runs the image lines the way the build would, with every path under the test's directory, and
     * makes a repository whose commits go through the hook.
     */
    private static Path installed(Path root, @Nullable List<String> trailer) throws Exception {
        return installed(root, trailer, 30);
    }

    private static Path installed(Path root, @Nullable List<String> trailer, int seconds)
            throws Exception {
        final StringBuilder shell = new StringBuilder("set -e\n");
        for (final String line : CommitHook.layer(trailer)) {
            if (line.startsWith("#")) {
                continue;
            }
            shell.append(moved(line.startsWith("RUN ") ? line.substring(4) : line, root, seconds))
                    .append('\n');
        }
        Files.createDirectories(root.resolve("etc-porelo"));
        final Run built = run(root, List.of("/bin/sh", "-c", shell.toString()));
        assertThat(built.code()).as("the image lines run: %s", built.output()).isZero();
        final Path repository = Files.createDirectories(root.resolve("repository"));
        assertThat(run(repository, List.of("git", "init", "-q", ".")).code()).isZero();
        Files.writeString(repository.resolve("README.md"), "marker\n");
        assertThat(run(repository, List.of("git", "add", "README.md")).code()).isZero();
        return repository;
    }

    private static Run run(Path directory, List<String> command)
            throws IOException, InterruptedException {
        return run(directory, command, Map.of());
    }

    private static Run run(Path directory, List<String> command, Map<String, String> more)
            throws IOException, InterruptedException {
        final ProcessBuilder builder =
                new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
        final Map<String, String> environment = builder.environment();
        Path root = directory;
        while (!Files.exists(root.resolve("etc-porelo")) && root.getParent() != null) {
            root = root.getParent();
        }
        // The build keeps the system configuration from tests; this one is the test's own.
        environment.remove("GIT_CONFIG_NOSYSTEM");
        environment.put("GIT_CONFIG_SYSTEM", root.resolve("gitconfig").toString());
        environment.put("GIT_CONFIG_GLOBAL", "/dev/null");
        environment.put("HOME", root.toString());
        environment.put("GIT_AUTHOR_NAME", "Marker");
        environment.put("GIT_AUTHOR_EMAIL", "marker@example.invalid");
        environment.put("GIT_COMMITTER_NAME", "Marker");
        environment.put("GIT_COMMITTER_EMAIL", "marker@example.invalid");
        environment.putAll(more);
        final Process process = builder.start();
        final String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Run(process.waitFor(), output);
    }

    private static Run commit(Path repository, String... messages) throws Exception {
        final List<String> command = new ArrayList<>(List.of("git", "commit", "-q"));
        for (final String message : messages) {
            command.add("-m");
            command.add(message);
        }
        return run(repository, command);
    }

    private static String lastMessage(Path repository) throws Exception {
        return run(repository, List.of("git", "log", "-1", "--format=%B")).output();
    }

    private static String trailers(Path repository) throws Exception {
        return run(repository, List.of("git", "log", "-1", "--format=%(trailers:only,unfold)"))
                .output()
                .strip();
    }

    private static List<String> printing(String text) {
        return List.of("/bin/sh", "-c", "printf '%s\\n' '" + text + "'", "sh");
    }

    @Test
    void appliesTheLinesTheAgentsCommandPrints(@TempDir Path root) throws Exception {
        final Path repository = installed(root, printing("Assisted-by: Marker, marker-model"));

        final Run committed = commit(repository, "work");

        assertThat(committed.code()).as(committed.output()).isZero();
        assertThat(trailers(repository))
                .as("the commit carries the trailer its agent's command printed")
                .isEqualTo("Assisted-by: Marker, marker-model");
        assertThat(lastMessage(repository)).startsWith("work\n");
    }

    @Test
    void replacesATrailerOfTheSameKeyRatherThanAddingASecond(@TempDir Path root) throws Exception {
        final Path repository = installed(root, printing("Assisted-by: Marker, marker-model"));

        final Run committed = commit(repository, "work", "Assisted-by: Somebody, old-model");

        assertThat(committed.code()).as(committed.output()).isZero();
        assertThat(trailers(repository)).isEqualTo("Assisted-by: Marker, marker-model");
    }

    @Test
    void removesEveryCoAuthoredByLine(@TempDir Path root) throws Exception {
        final Path repository = installed(root, printing("Assisted-by: Marker, marker-model"));

        final Run committed =
                commit(
                        repository,
                        "work",
                        "Co-Authored-By: Someone <someone@example.invalid>\n"
                                + "co-authored-by: Another <another@example.invalid>");

        assertThat(committed.code()).as(committed.output()).isZero();
        assertThat(lastMessage(repository))
                .as("a vendor's co-author line goes, in any case")
                .doesNotContainIgnoringCase("co-authored-by");
        assertThat(trailers(repository)).isEqualTo("Assisted-by: Marker, marker-model");
    }

    @Test
    void anAgentThatNamesNoCommandAddsNothingAndStillLosesCoAuthors(@TempDir Path root)
            throws Exception {
        final Path repository = installed(root, null);

        final Run committed =
                commit(repository, "work", "Co-Authored-By: Someone <someone@example.invalid>");

        assertThat(committed.code()).as(committed.output()).isZero();
        assertThat(lastMessage(repository).strip()).isEqualTo("work");
        assertThat(root.resolve("etc-porelo/commit-trailer"))
                .as("no command file for an agent that names none")
                .doesNotExist();
    }

    @Test
    void aCommandThatFailsRefusesTheCommitAndIsHeard(@TempDir Path root) throws Exception {
        final Path repository =
                installed(
                        root,
                        List.of("/bin/sh", "-c", "echo 'marker: no model found' >&2; exit 3"));

        final Run committed = commit(repository, "work");

        assertThat(committed.code()).as("the commit is refused").isNotZero();
        assertThat(committed.output())
                .as("the command's own reason is shown, and the hook's")
                .contains("marker: no model found")
                .contains("exited 3, so the commit is refused");
        assertThat(run(repository, List.of("git", "rev-parse", "-q", "--verify", "HEAD")).code())
                .as("nothing was committed")
                .isNotZero();
    }

    @Test
    void aLineThatIsNoTrailerRefusesTheCommit(@TempDir Path root) throws Exception {
        final Path repository =
                installed(
                        root,
                        List.of(
                                "/bin/sh",
                                "-c",
                                "echo 'Assisted-by: Marker, marker-model'; echo 'just words'",
                                "sh"));

        final Run committed = commit(repository, "work");

        assertThat(committed.code()).as("a line that is no Key: value fails closed").isNotZero();
        assertThat(committed.output()).contains("no 'Key: value'").contains("just words");
        assertThat(run(repository, List.of("git", "rev-parse", "-q", "--verify", "HEAD")).code())
                .isNotZero();
    }

    @Test
    void anEmptyLineIsNoTrailerEither(@TempDir Path root) throws Exception {
        final Path repository =
                installed(
                        root,
                        List.of(
                                "/bin/sh",
                                "-c",
                                "echo; echo 'Assisted-by: Marker, marker-model'",
                                "sh"));

        assertThat(commit(repository, "work").code()).isNotZero();
    }

    @Test
    void runsTheWordsAsGivenWithTheMessageFileLastInTheTopDirectory(@TempDir Path root)
            throws Exception {
        // The second word holds what a shell would split and run; the command must see it whole.
        final Path repository =
                installed(
                        root,
                        List.of(
                                "/bin/sh",
                                "-c",
                                "printf 'Seen: %s\\n' \"$1\"; printf 'Where: %s\\n' \"$(pwd)\";"
                                        + " test -f \"$2\" && grep -q work \"$2\""
                                        + " && echo 'Message: read'",
                                "sh",
                                "it's two words; echo marker $HOME"));
        Files.createDirectories(repository.resolve("sub"));

        final Run committed = commit(repository.resolve("sub"), "work");

        assertThat(committed.code()).as(committed.output()).isZero();
        assertThat(trailers(repository))
                .contains("Seen: it's two words; echo marker $HOME")
                .contains("Where: " + repository.toRealPath())
                .contains("Message: read");
    }

    @Test
    void leavesAMessageOfOnlyBlankLinesAlone(@TempDir Path root) throws Exception {
        final Path repository =
                installed(root, List.of("/bin/sh", "-c", "echo 'never ran' >&2; exit 3"));
        final Path message = Files.writeString(repository.resolve("message"), "\n  \n\n");

        final Run hook =
                run(
                        repository,
                        List.of(
                                root.resolve("etc-porelo/git-hooks/commit-msg").toString(),
                                message.toString()));

        assertThat(hook.code()).as("git aborts an empty message itself").isZero();
        assertThat(hook.output()).doesNotContain("never ran");
        assertThat(Files.readString(message)).isEqualTo("\n  \n\n");
    }

    @Test
    void aMessageThatStartsWithAHashIsARealMessage(@TempDir Path root) throws Exception {
        final Path repository = installed(root, printing("Assisted-by: Marker, marker-model"));

        final Run committed = commit(repository, "#123");

        assertThat(committed.code()).as(committed.output()).isZero();
        assertThat(lastMessage(repository)).startsWith("#123\n");
        assertThat(trailers(repository))
                .as("a message git keeps gets its trailer")
                .isEqualTo("Assisted-by: Marker, marker-model");
    }

    @Test
    void aHashMessageLosesItsCoAuthorAndGetsItsTrailer(@TempDir Path root) throws Exception {
        final Path repository = installed(root, printing("Assisted-by: Marker, marker-model"));

        final Run committed =
                commit(repository, "#123", "Co-Authored-By: Someone <someone@example.invalid>");

        assertThat(committed.code()).as(committed.output()).isZero();
        assertThat(lastMessage(repository))
                .startsWith("#123\n")
                .doesNotContainIgnoringCase("co-authored-by");
        assertThat(trailers(repository)).isEqualTo("Assisted-by: Marker, marker-model");
    }

    @Test
    void asRootTheHookChangesNothingAndRunsNoCommand(@TempDir Path root) throws Exception {
        // Root's commits in a task are Porelo's own; the agent's command, in a file the agent may
        // write, never runs as root, and nothing is rewritten in the agent's repository as root.
        final Path ran = root.resolve("ran");
        final Path repository =
                installed(root, List.of("/bin/sh", "-c", "echo marker > " + ran, "sh"));
        final Path bin = Files.createDirectories(root.resolve("fake-bin"));
        Files.writeString(bin.resolve("id"), "#!/bin/sh\necho 0\n");
        bin.resolve("id").toFile().setExecutable(true);

        final Run committed =
                run(
                        repository,
                        List.of(
                                "git",
                                "commit",
                                "-q",
                                "-m",
                                "work",
                                "-m",
                                "Co-Authored-By: Someone <someone@example.invalid>"),
                        Map.of("PATH", bin + ":" + System.getenv("PATH")));

        assertThat(committed.code()).as(committed.output()).isZero();
        assertThat(ran).as("the agent's command never ran").doesNotExist();
        assertThat(lastMessage(repository))
                .as("the message is as root wrote it")
                .isEqualTo("work\n\nCo-Authored-By: Someone <someone@example.invalid>\n\n");
    }

    @Test
    void aCommandThatOutlastsItsBoundRefusesTheCommit(@TempDir Path root) throws Exception {
        final Path repository =
                installed(root, List.of("/bin/sh", "-c", "exec /bin/sleep 5", "sh"), 1);

        final long started = System.nanoTime();
        final Run committed = commit(repository, "work");

        assertThat(committed.code()).as("a command that hangs fails closed").isNotZero();
        assertThat(committed.output()).contains("did not finish within 1 seconds");
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - started))
                .as("the commit does not wait for the command")
                .isLessThan(java.time.Duration.ofSeconds(4));
        assertThat(run(repository, List.of("git", "rev-parse", "-q", "--verify", "HEAD")).code())
                .isNotZero();
    }

    @Test
    void refusesATrailerOfPorelosOwn(@TempDir Path root) throws Exception {
        final Path repository = installed(root, printing("porelo-issue: other"));

        final Run committed = commit(repository, "work", "Porelo-Issue: marker");

        assertThat(committed.code()).as("Porelo's trailers are never an agent's").isNotZero();
        assertThat(committed.output()).contains("Porelo's own");
        assertThat(run(repository, List.of("git", "rev-parse", "-q", "--verify", "HEAD")).code())
                .isNotZero();
    }

    @Test
    void putsTheTrailerAtTheEndOfAMessageHoldingADividerLine(@TempDir Path root) throws Exception {
        final Path repository = installed(root, printing("Assisted-by: Marker, marker-model"));

        final Run committed = commit(repository, "work", "---\nbelow the line");

        assertThat(committed.code()).as(committed.output()).isZero();
        assertThat(lastMessage(repository).strip())
                .startsWith("work\n\n---\nbelow the line")
                .endsWith("Assisted-by: Marker, marker-model");
    }

    @Test
    void aWordsFileNamingNothingRefusesTheCommit(@TempDir Path root) throws Exception {
        final Path repository = installed(root, printing("Assisted-by: Marker, marker-model"));
        Files.writeString(root.resolve("etc-porelo/commit-trailer"), "");

        final Run committed = commit(repository, "work");

        assertThat(committed.code()).isNotZero();
        assertThat(committed.output()).contains("names no command");
    }

    @Test
    void anUnreadableWordsFileRefusesTheCommit(@TempDir Path root) throws Exception {
        final Path repository = installed(root, printing("Assisted-by: Marker, marker-model"));
        final Path words = root.resolve("etc-porelo/commit-trailer");
        Files.setPosixFilePermissions(words, java.util.Set.of());
        org.junit.jupiter.api.Assumptions.assumeFalse(
                Files.isReadable(words), "this account reads a file whatever its mode");

        final Run committed = commit(repository, "work");

        assertThat(committed.code()).isNotZero();
        assertThat(committed.output()).contains("cannot read");
    }

    @Test
    void anEditorMessageOfOnlyCommentsIsStillAbortedByGit(@TempDir Path root) throws Exception {
        // git strips an edited message's comments after this hook ran: a trailer added to one of
        // only comments was all that was left, and git committed it.
        final Path repository = installed(root, printing("Assisted-by: Marker, marker-model"));

        final Run committed =
                run(
                        repository,
                        List.of("git", "commit", "-q"),
                        Map.of("GIT_EDITOR", "printf '# only a comment\\n' >"));

        assertThat(committed.code())
                .as("git aborts a message left with only comments: %s", committed.output())
                .isNotZero();
        assertThat(run(repository, List.of("git", "rev-parse", "-q", "--verify", "HEAD")).code())
                .as("nothing was committed")
                .isNotZero();
    }

    @Test
    void namesTheHookInTheSystemConfiguration() {
        assertThat(CommitHook.layer(null))
                .last()
                .isEqualTo("    && git config --system core.hooksPath " + CommitHook.DIRECTORY);
    }

    @Test
    void refusesAWordNoLineCanCarry() {
        assertThatThrownBy(() -> CommitHook.writeArguments(List.of("/bin/echo", "a\nb"), "f"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommitHook.writeArguments(List.of(), "f"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
