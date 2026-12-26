package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Harm: a crafted repository takes the machine's memory through a git the daemon starts. */
class BoundedCommandRunnerTest {

    private static final long SMALL = 64L << 20;

    @TempDir Path dir;

    private final List<List<String>> started = new ArrayList<>();

    /** Notes what is started and starts something harmless in its place. */
    private final BoundedCommandRunner runner =
            new BoundedCommandRunner() {
                @Override
                protected Process start(final ProcessBuilder builder) throws IOException {
                    builder.command(BoundedPrograms.heldIfNamed(builder.command()));
                    started.add(builder.command());
                    return new ProcessBuilder("true").start();
                }
            };

    @ParameterizedTest
    @ValueSource(strings = {"git", "ssh", "ssh-add", "ssh-keygen", "ssh-keyscan"})
    @EnabledOnOs(value = OS.LINUX, disabledReason = "prlimit sets the bound on Linux alone")
    void gitAndEachShortHelperStartBehindTheirBound(final String program) {
        runner.run(Command.of(program, "marker"));

        assertThat(started).singleElement().satisfies(this::isBounded);
        assertThat(started.getFirst().getLast()).isEqualTo("marker");
    }

    private void isBounded(final List<String> words) {
        assertThat(words)
                .startsWith("/usr/bin/prlimit")
                .element(1)
                .asString()
                .startsWith("--data=");
    }

    // Harm: a fetch on a small host ends the person's tasks.
    @Test
    void aGitTakesAtMostHalfOfWhatThePersonMayUse() {
        assertThat(BoundedPrograms.git(OptionalLong.empty()))
                .as("without a bound of the person's")
                .isEqualTo(3_000_000_000L);
        assertThat(BoundedPrograms.git(OptionalLong.of(1L << 30)))
                .as("where the person may use 1 GiB")
                .isEqualTo(512L << 20);
        assertThat(BoundedPrograms.git(OptionalLong.of(10_000_000_000L)))
                .as("where the person may use 10 GB")
                .isEqualTo(3_000_000_000L);
    }

    // Harm: every container inherits a bound no project set.
    @Test
    void podmanStartsAsItIs() {
        runner.run(Command.of("podman", "ps"));

        assertThat(started).containsExactly(List.of("podman", "ps"));
    }

    // Harm: the gate's own refusal is lost, or its smaller bound is raised.
    @Test
    @EnabledOnOs(value = OS.LINUX, disabledReason = "prlimit sets the bound on Linux alone")
    void aCommandThatBringsItsBoundKeepsItAndIsNotJudged() throws Exception {
        final Path git = Files.createFile(dir.resolve("git"));
        Files.writeString(
                git, "#!/bin/sh\necho 'fatal: Out of memory, malloc failed' >&2\nexit 128\n");
        Files.setPosixFilePermissions(git, PosixFilePermissions.fromString("rwx------"));
        final List<String> held =
                List.of("/usr/bin/prlimit", "--data=" + SMALL, "--", git.toString());

        assertThat(new BoundedCommandRunner().run(Command.of(held)).exitCode()).isEqualTo(128);
        runner.run(Command.of(held));
        assertThat(started).containsExactly(held);
    }

    // Harm: a person's or a command's own setting is undone by the one that saves memory.
    @Test
    void whatTheCommandSetsOfGitWinsOverWhatSavesMemory() {
        final CommandResult asked =
                new BoundedCommandRunner()
                        .run(Command.of("git", "-c", "pack.threads=7", "config", "pack.threads"));

        assertThat(asked.trimmedOutput()).isEqualTo("7");
    }

    // Harm: a refusal nobody understands, or a runner that is of no use after one.
    @Test
    @DisabledOnOs(value = OS.MAC, disabledReason = "macOS has no such bound for a program")
    void aFetchPastTheBoundIsRefusedInWordsAndTheNextCommandRuns() throws Exception {
        final Path source = dir.resolve("source");
        final Path target = dir.resolve("target.git");
        git("init", "-q", "-b", "main", source.toString());
        try (RandomAccessFile large =
                new RandomAccessFile(source.resolve("large").toFile(), "rw")) {
            large.setLength(3 * SMALL);
        }
        git("-C", source.toString(), "add", "large");
        git(
                "-C",
                source.toString(),
                "-c",
                "user.name=a",
                "-c",
                "user.email=a@example.org",
                "commit",
                "-q",
                "-m",
                "large");
        // Packed, so that the side that sends copies it and only the one that takes it unpacks it.
        git("-C", source.toString(), "repack", "-q", "-a", "-d");
        git("init", "-q", "--bare", target.toString());
        final BoundedCommandRunner small =
                new BoundedCommandRunner(Duration.ofMinutes(1), () -> SMALL);

        assertThatThrownBy(
                        () ->
                                small.run(
                                        plain(
                                                "--git-dir",
                                                target.toString(),
                                                "fetch",
                                                "-q",
                                                source.toString(),
                                                "main")))
                .isInstanceOfSatisfying(
                        CommandException.class, ex -> assertThat(ex.outOfMemory()).isTrue())
                .hasMessageStartingWith("'git --git-dir")
                .hasMessageEndingWith("reached its memory bound of 64 MiB");
        assertThat(
                        small.run(plain("--git-dir", target.toString(), "rev-parse", "--git-dir"))
                                .successful())
                .as("the next command")
                .isTrue();
    }

    // Harm: a forge that is short of memory is told to the person as their own machine's bound.
    @Test
    void whatAnotherMachineSaysOfItsMemoryIsNotThisGits() {
        assertThat(BoundedPrograms.exhausted("remote: fatal: out of memory\nfatal: early EOF"))
                .isFalse();
        assertThat(
                        BoundedPrograms.exhausted(
                                "fatal: Out of memory, malloc failed (tried to allocate 9 bytes)\n"
                                        + "fatal: fetch-pack: invalid index-pack output"))
                .isTrue();
    }

    // Harm: a git that met its bound is told as a broken repository. Lines of a real git.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "fatal: Out of memory, malloc failed (tried to allocate 200000001 bytes)",
                "fatal: Out of memory, calloc failed",
                "error: inflate: out of memory",
                "fatal: mmap failed: Cannot allocate memory",
                "fatal: packfile objects/pack/pack-1.pack cannot be mapped: Cannot allocate memory",
                "xmalloc: out of memory (allocating 4096 bytes)"
            })
    void aGitThatMetItsBoundIsKnownByItsOwnLines(final String line) {
        assertThat(BoundedPrograms.exhausted("warning: something else\n" + line)).isTrue();
        assertThat(BoundedPrograms.exhaustedAtEitherEnd("remote: " + line + "        ")).isTrue();
    }

    // Harm: a merge conflict is told as a lack of memory, and the person looks in the wrong place.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "error: could not apply abc123... Fix out of memory crash",
                "error: pathspec 'out of memory.txt' did not match any file(s) known to git",
                "error: Your local changes would be overwritten: docs/malloc failed.md",
                "hint: Out of memory, malloc failed is the subject of this commit",
                "CONFLICT (content): Merge conflict in Cannot allocate memory"
            })
    void aNameOrAMessageThatSpeaksOfMemoryIsNoLackOfIt(final String line) {
        assertThat(BoundedPrograms.exhausted(line)).isFalse();
        assertThat(BoundedPrograms.exhaustedAtEitherEnd(line)).isFalse();
    }

    // Harm: an ssh behind the program that limits its time takes the machine's memory.
    @Test
    @EnabledOnOs(value = OS.LINUX, disabledReason = "prlimit sets the bound on Linux alone")
    void anSshBehindATimeLimitStartsBehindItsBound() {
        runner.run(Command.of("timeout", "12s", "ssh", "marker"));

        assertThat(started).singleElement().satisfies(this::isBounded);
    }

    // Harm: a missing program reads as one that ran and failed, and its caller goes on.
    @Test
    void aProgramThatIsNotThereStillFailsToStart() {
        final Command absent = Command.of(dir.resolve("git").toString(), "status");

        assertThatThrownBy(() -> new BoundedCommandRunner().run(absent))
                .isInstanceOf(CommandException.class)
                .hasMessageStartingWith("Cannot run '" + dir.resolve("git"));
    }

    // Harm: an error names the program that sets the bound and not the one that failed.
    @Test
    @EnabledOnOs(value = OS.LINUX, disabledReason = "prlimit sets the bound on Linux alone")
    void anErrorOfAHeldCommandNamesTheProgramItself() throws Exception {
        final Command held = Command.of(BoundedPrograms.held(List.of("git", "status")));

        assertThat(held.describe()).doesNotContain("prlimit").contains("/git ").endsWith("status");
    }

    private void git(final String... arguments) {
        new ProcessCommandRunner().run(plain(arguments)).orFail();
    }

    private static Command plain(final String... arguments) {
        final List<String> words = new ArrayList<>(List.of("git"));
        words.addAll(List.of(arguments));
        return Command.of(words)
                .withEnvironment(
                        Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1"));
    }
}
