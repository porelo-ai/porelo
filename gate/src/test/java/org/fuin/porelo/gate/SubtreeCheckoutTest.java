package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A made checkout is one git subtree works on, and holds no word of where its parts come from. */
class SubtreeCheckoutTest {

    @TempDir Path dir;

    private final CommandRunner real = new ProcessCommandRunner();

    private final List<Command> ran = new CopyOnWriteArrayList<>();

    private final List<String> told = new ArrayList<>();

    private Path lib;

    private Path docs;

    private Path place;

    @BeforeEach
    void twoSources() throws IOException {
        lib = source("lib");
        docs = source("docs");
        place = dir.resolve("made");
    }

    @Test
    void eachSourceIsASquashedSubtree() throws IOException {
        make(SubtreeCheckout.MOST_BYTES, added("lib", lib), added("docs", docs));

        assertThat(place.resolve("lib/file")).hasContent("lib's own");
        assertThat(place.resolve("docs/file")).hasContent("docs's own");
        assertThat(git(place, "status", "--porcelain")).isEmpty();
        assertThat(git(place, "symbolic-ref", "HEAD")).isEqualTo("refs/heads/main");
        final SubtreeHistory.Reading reading = new SubtreeHistory(real, place).read("HEAD");
        assertThat(reading.subtrees())
                .extracting(SubtreeHistory.Found::directory, SubtreeHistory.Found::split)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("lib", git(lib, "rev-parse", "main")),
                        org.assertj.core.groups.Tuple.tuple(
                                "docs", git(docs, "rev-parse", "main")));
        assertThat(reading.subtrees()).allMatch(SubtreeHistory.Found::squashed);
        assertThat(reading.unproven()).isEmpty();
        assertThat(told).containsExactly("start lib", "done lib", "start docs", "done docs");
    }

    @Test
    void gitSubtreePullsIntoItAsIntoItsOwn() throws IOException {
        make(SubtreeCheckout.MOST_BYTES, added("lib", lib));
        final Path work = dir.resolve("lib-work");
        Files.writeString(work.resolve("later"), "x");
        git(work, "add", "-A");
        git(work, "commit", "-q", "-m", "later");
        git(work, "push", "-q", lib.toString(), "main");

        git(place, "subtree", "pull", "-q", "--squash", "--prefix=lib", lib.toString(), "main");

        assertThat(place.resolve("lib/later")).hasContent("x");
    }

    @Test
    void noWordOfASourceIsLeftInIt() throws IOException {
        make(SubtreeCheckout.MOST_BYTES, added("lib", lib), added("docs", docs));

        assertThat(git(place, "remote")).isEmpty();
        assertThat(place.resolve(".git/FETCH_HEAD")).doesNotExist();
        // Git notes an address without its ".git".
        final String address = dir.resolve("lib").toString();
        assertThat(filesHolding(place, address)).isEmpty();
        assertThat(git(place, "cat-file", "--batch-all-objects", "--batch"))
                .doesNotContain("marker-subject")
                .contains("Squashed 'lib/' content from commit");

        // The same search finds it where git subtree made the checkout itself.
        final Path plain = dir.resolve("plain");
        git(dir, "init", "-q", plain.toString());
        git(plain, "commit", "-q", "--allow-empty", "-m", "Empty");
        git(plain, "subtree", "add", "-q", "--squash", "--prefix=lib", lib.toString(), "main");
        assertThat(filesHolding(plain, address)).isNotEmpty();
    }

    @Test
    void thePersonsGitSettingsNeitherSignNorRunAnything() throws IOException {
        make(SubtreeCheckout.MOST_BYTES, added("lib", lib));

        assertThat(ran)
                .filteredOn(
                        command ->
                                command.arguments().contains("commit")
                                        || command.arguments().contains("commit-tree")
                                        || command.arguments().contains("init"))
                .isNotEmpty()
                .filteredOn(command -> !command.arguments().contains("--bare"))
                .allSatisfy(
                        command ->
                                assertThat(command.environment())
                                        .containsEntry("GIT_CONFIG_GLOBAL", "/dev/null")
                                        .containsEntry("GIT_CONFIG_NOSYSTEM", "1"));
    }

    @Test
    void aSubmoduleDeepInTheSecondSourceLeavesNothingBehind() throws IOException {
        final Path work = dir.resolve("docs-work");
        git(
                work,
                "update-index",
                "--add",
                "--cacheinfo",
                "160000," + git(lib, "rev-parse", "main") + ",a/b/module");
        git(work, "commit", "-q", "-m", "module");
        git(work, "push", "-q", docs.toString(), "main");

        assertThatThrownBy(
                        () ->
                                make(
                                        SubtreeCheckout.MOST_BYTES,
                                        added("lib", lib),
                                        added("docs", docs)))
                .isInstanceOfSatisfying(
                        SubtreeCheckout.NotAdded.class,
                        ex -> {
                            assertThat(ex.directory()).isEqualTo("docs");
                            assertThat(ex.reason()).isEqualTo(SubtreeCheckout.Reason.SUBMODULE);
                        })
                .hasMessageContaining("a/b/module");
        assertThat(place).doesNotExist();
        scratchIsGone();
    }

    @Test
    void aSourcePastTheBoundIsRefusedAndNothingIsLeft() {
        assertThatThrownBy(() -> make(1, added("lib", lib)))
                .isInstanceOfSatisfying(
                        SubtreeCheckout.NotAdded.class,
                        ex -> assertThat(ex.reason()).isEqualTo(SubtreeCheckout.Reason.UNREADABLE))
                .hasMessageContaining("larger than");
        assertThat(place).doesNotExist();
        scratchIsGone();
    }

    @Test
    void aBranchThatIsNotThereLeavesNothingAndNamesNoAddress() {
        assertThatThrownBy(
                        () ->
                                make(
                                        SubtreeCheckout.MOST_BYTES,
                                        new SubtreeCheckout.Source(
                                                "lib", lib.toString(), "missing")))
                .isInstanceOf(SubtreeCheckout.NotAdded.class)
                .hasMessageNotContaining(lib.toString());
        assertThat(place).doesNotExist();
    }

    @Test
    void whatStandsAtThePlaceIsNeverTouched() throws IOException {
        Files.createDirectory(place);
        Files.writeString(place.resolve("mine"), "x");

        assertThatThrownBy(() -> make(SubtreeCheckout.MOST_BYTES, added("lib", lib)))
                .isInstanceOf(FileAlreadyExistsException.class);

        assertThat(place.resolve("mine")).hasContent("x");
        final Path link = dir.resolve("link");
        Files.createSymbolicLink(link, dir.resolve("elsewhere"));
        place = link;
        assertThatThrownBy(() -> make(SubtreeCheckout.MOST_BYTES, added("lib", lib)))
                .isInstanceOf(FileAlreadyExistsException.class);
        assertThat(dir.resolve("elsewhere")).doesNotExist();
    }

    // Harm: a checkout nobody touched is held to be somebody's, and its name is never free again.
    @Test
    void oneNobodyTouchedHoldsNothingMoreAndAskingRunsNoProgram() throws IOException {
        make(SubtreeCheckout.MOST_BYTES, added("lib", lib), added("docs", docs));
        final Path marker = dir.resolve("marker");
        final Path program =
                Files.writeString(dir.resolve("program"), "#!/bin/sh\necho ran > " + marker);
        assertThat(program.toFile().setExecutable(true)).isTrue();
        git(place, "config", "core.fsmonitor", program.toString());
        Files.copy(
                program,
                Files.createDirectories(place.resolve(".git/hooks")).resolve("post-index-change"));

        assertThat(checkout(real, SubtreeCheckout.MOST_BYTES).addedTo(place)).isNull();

        assertThat(marker).doesNotExist();
    }

    @Test
    void removingItFollowsNoLink() throws IOException {
        make(SubtreeCheckout.MOST_BYTES, added("lib", lib));
        final Path mine = Files.createDirectory(dir.resolve("mine"));
        Files.writeString(mine.resolve("kept"), "x");
        Files.createSymbolicLink(place.resolve("lib/link"), mine);

        SubtreeCheckout.remove(place);

        assertThat(place).doesNotExist();
        assertThat(mine.resolve("kept")).hasContent("x");
    }

    private void scratchIsGone() {
        assertThat(ran.stream().map(Command::workingDirectory).filter(each -> each != null))
                .isNotEmpty()
                .allSatisfy(folder -> assertThat(folder).doesNotExist());
    }

    private static SubtreeCheckout.Source added(final String directory, final Path source) {
        return new SubtreeCheckout.Source(directory, source.toString(), "main");
    }

    private void make(final long most, final SubtreeCheckout.Source... sources) throws IOException {
        final CommandRunner runner =
                command -> {
                    ran.add(command);
                    return real.run(command);
                };
        checkout(runner, most)
                .make(
                        place,
                        List.of(sources),
                        new SubtreeCheckout.Progress() {
                            @Override
                            public void started(final String directory) {
                                told.add("start " + directory);
                            }

                            @Override
                            public void done(final String directory) {
                                told.add("done " + directory);
                            }
                        });
    }

    private static SubtreeCheckout checkout(final CommandRunner runner, final long most) {
        return new SubtreeCheckout(
                runner,
                new SourceRemote(
                        runner,
                        url -> GitCredentials.Lease.EMPTY,
                        UnaryOperator.identity(),
                        Duration.ofSeconds(30)),
                most);
    }

    private static List<Path> filesHolding(final Path root, final String text) throws IOException {
        final List<Path> holding = new ArrayList<>();
        try (var files = Files.walk(root)) {
            for (final Path file : files.filter(Files::isRegularFile).toList()) {
                if (Files.readString(file, java.nio.charset.StandardCharsets.ISO_8859_1)
                        .contains(text)) {
                    holding.add(file);
                }
            }
        }
        return holding;
    }

    private Path source(final String name) throws IOException {
        final Path work = dir.resolve(name + "-work");
        git(dir, "init", "-q", "-b", "main", work.toString());
        Files.writeString(work.resolve("file"), name + "'s own");
        git(work, "add", "-A");
        git(work, "commit", "-q", "-m", "marker-subject " + name);
        final Path bare = dir.resolve(name + ".git");
        git(dir, "clone", "-q", "--bare", work.toString(), bare.toString());
        return bare;
    }

    private String git(final Path where, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        return real.runOrFail(
                        Command.of(all)
                                .in(where)
                                .withEnvironment(
                                        Map.of(
                                                "GIT_CONFIG_GLOBAL", "/dev/null",
                                                "GIT_AUTHOR_NAME", "T",
                                                "GIT_AUTHOR_EMAIL", "t@example.org",
                                                "GIT_COMMITTER_NAME", "T",
                                                "GIT_COMMITTER_EMAIL", "t@example.org")))
                .standardOutput()
                .strip();
    }
}
