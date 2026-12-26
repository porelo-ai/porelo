package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.ProjectPaths;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.SubtreeSources.SubtreeRow;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The repositories a checkout Porelo made holds, as its project's row names them. */
class SubtreeRowTest {

    private static final Map<String, String> ALONE =
            Map.of(
                    "GIT_CONFIG_GLOBAL", "/dev/null",
                    "GIT_CONFIG_NOSYSTEM", "1",
                    "GIT_AUTHOR_NAME", "t",
                    "GIT_AUTHOR_EMAIL", "t@example.org",
                    "GIT_COMMITTER_NAME", "t",
                    "GIT_COMMITTER_EMAIL", "t@example.org");

    @TempDir Path dir;

    private final List<Command> ran = new ArrayList<>();

    private final CommandRunner runner =
            command -> {
                ran.add(command);
                return new ProcessCommandRunner().run(command.withEnvironment(ALONE));
            };

    private SubtreeSources sources;

    private Path both;

    private Path lib;

    @BeforeEach
    void aCheckoutWithASubtree() throws IOException {
        sources = new SubtreeSources(new SubtreeSources.Parts(this::paths));
        lib = repository("lib");
        both = repository("both");
        git(both, "subtree", "add", "-q", "--squash", "--prefix=lib", lib.toString(), "main");
    }

    @Test
    void aRowNamesWhatTheCheckoutHoldsAndAsksNoAddress() {
        sources.keep(both, new SubtreeSources.Kept("lib", lib.toString(), "main", true, null));
        ran.clear();

        final List<SubtreeRow> rows = SubtreeRow.made(runner, sources, both.toString());

        assertThat(rows)
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.directory()).isEqualTo("lib");
                            assertThat(row.address()).isEqualTo(lib.toString());
                            assertThat(row.addressFrom()).isEqualTo("made");
                            assertThat(row.branch()).isEqualTo("main");
                            assertThat(row.split()).isEqualTo(git(lib, "rev-parse", "HEAD"));
                            assertThat(row.squashed()).isTrue();
                            assertThat(row.moved()).isNull();
                        });
        assertThat(ran).noneMatch(command -> command.arguments().contains("ls-remote"));
    }

    @Test
    void theHistoryIsReadOnceForEachCommit() throws IOException {
        SubtreeRow.made(runner, sources, both.toString());
        ran.clear();

        assertThat(SubtreeRow.made(runner, sources, both.toString())).hasSize(1);
        assertThat(ran).as("only its commit is asked").hasSize(1);

        git(both, "subtree", "add", "-q", "--squash", "--prefix=more", lib.toString(), "main");
        assertThat(SubtreeRow.made(runner, sources, both.toString())).hasSize(2);
    }

    @Test
    void whatCannotBeReadIsLeftOutAndNeverFailsTheListing() throws IOException {
        sources.keep(both, new SubtreeSources.Kept("lib", lib.toString(), "main", true, null));
        Files.writeString(paths().subtreeSources(), "no record");
        assertThat(SubtreeRow.made(runner, sources, both.toString())).isNull();

        Files.delete(paths().subtreeSources());
        assertThat(SubtreeRow.made(runner, sources, dir.resolve("none").toString())).isNull();
        assertThat(SubtreeRow.made(runner, sources, "a\0b")).isNull();
    }

    private ProjectPaths paths() {
        return new PoreloPaths(
                        new XdgPaths(
                                dir.resolve("config"),
                                dir.resolve("data"),
                                dir.resolve("state"),
                                dir.resolve("run"),
                                dir),
                        dir.resolve("bin"))
                .projects();
    }

    private Path repository(final String name) throws IOException {
        final Path made = Files.createDirectory(dir.resolve(name)).toRealPath();
        git(made, "init", "-q", "-b", "main");
        Files.writeString(made.resolve("FILE"), name);
        git(made, "add", "--", "FILE");
        git(made, "commit", "-q", "-m", "first");
        return made;
    }

    private String git(final Path in, final String... arguments) {
        final List<String> line = new ArrayList<>(List.of("git", "-C", in.toString()));
        line.addAll(List.of(arguments));
        return new ProcessCommandRunner()
                .runOrFail(Command.of(line).withEnvironment(ALONE))
                .standardOutput()
                .strip();
    }
}
