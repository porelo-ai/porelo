package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What a start learns of a checkout's sources and how it pulls them, over real repositories. */
class TaskMovedSourcesTest {

    private static final Map<String, String> ALONE =
            Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1");

    @TempDir Path dir;

    private final List<Command> ran = new CopyOnWriteArrayList<>();

    private final StringWriter said = new StringWriter();

    private final TaskMovedSources sources = new TaskMovedSources();

    private PoreloContext context;

    private Path source;

    private Path checkout;

    @BeforeEach
    void aCheckoutWithOneSource() throws Exception {
        context =
                new PoreloContext(
                        command -> {
                            ran.add(command);
                            return new ProcessCommandRunner().run(command.withEnvironment(ALONE));
                        },
                        new PoreloPaths(
                                new XdgPaths(
                                        dir.resolve("config"),
                                        dir.resolve("data"),
                                        dir.resolve("state"),
                                        dir.resolve("run"),
                                        dir),
                                dir.resolve("bin")),
                        arguments -> 0);
        source = repository("source");
        checkout = repository("app").toRealPath();
        git(
                checkout,
                "subtree",
                "add",
                "-q",
                "--squash",
                "--prefix=lib",
                source.toString(),
                "main");
        ran.clear();
    }

    @Test
    void aCheckoutWithNothingConfirmedRunsNoGit() {
        assertThat(sources.moved(context, checkout)).isEmpty();
        assertThat(ran).isEmpty();
    }

    @Test
    void aConfirmedSourceIsNamedOnceItMovedAndNoMoreOnceItIsPulled() throws Exception {
        keep();
        assertThat(sources.moved(context, checkout)).isEmpty();
        commit(source, "next");

        assertThat(sources.moved(context, checkout)).containsExactly("lib");
        assertThat(sources.pull(context, checkout, List.of("lib"), new PrintWriter(said, true)))
                .isTrue();

        assertThat(checkout.resolve("lib/FILE")).hasContent("next");
        assertThat(sources.moved(context, checkout)).isEmpty();
        assertThat(said.toString()).contains("pulled     lib");
    }

    @Test
    void aPullThatIsRefusedSaysWhyAndChangesNothing() throws Exception {
        keep();
        commit(source, "next");
        Files.writeString(checkout.resolve("FILE"), "changed");

        assertThat(sources.pull(context, checkout, List.of("lib"), new PrintWriter(said, true)))
                .isFalse();

        assertThat(said.toString()).contains("not committed", "FILE");
        assertThat(checkout.resolve("lib/FILE")).hasContent("source");
    }

    @Test
    void aRecordThatDoesNotReadEndsNoStartHere() throws Exception {
        keep();
        final List<Path> records;
        try (var files = Files.walk(dir)) {
            records =
                    files.filter(Files::isRegularFile)
                            .filter(
                                    file ->
                                            file.startsWith(dir.resolve("config"))
                                                    || file.startsWith(dir.resolve("data"))
                                                    || file.startsWith(dir.resolve("state")))
                            .filter(file -> holds(file, "\"lib\""))
                            .toList();
        }
        assertThat(records).hasSize(1);
        Files.writeString(records.getFirst(), "no record");

        assertThat(sources.moved(context, checkout)).isEmpty();
    }

    private static boolean holds(final Path file, final String text) {
        try {
            return Files.readString(file).contains(text);
        } catch (final java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private void keep() {
        new SubtreeSources(context)
                .keep(
                        checkout,
                        new SubtreeSources.Kept("lib", source.toString(), "main", false, null));
    }

    private Path repository(final String name) throws Exception {
        final Path repository = Files.createDirectories(dir.resolve(name));
        git(repository, "init", "-q", "--initial-branch=main");
        git(repository, "config", "user.name", "T");
        git(repository, "config", "user.email", "t@example.org");
        commit(repository, name);
        return repository;
    }

    private void commit(final Path repository, final String content) throws Exception {
        Files.writeString(repository.resolve("FILE"), content);
        git(repository, "add", "FILE");
        git(repository, "commit", "-q", "-m", content);
    }

    private static void git(final Path repository, final String... arguments) {
        final List<String> words = new ArrayList<>(List.of("git", "-C", repository.toString()));
        words.addAll(List.of(arguments));
        new ProcessCommandRunner()
                .runOrFail(Command.of(words.toArray(String[]::new)).withEnvironment(ALONE));
    }
}
