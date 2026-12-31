package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/**
 * Tests for {@link TaskTakeOutCommand}.
 *
 * <p>The harm guarded: a file of an agent's lands on the person's machine though they were not
 * reminded what it may do, in the place of a file of theirs, under a name the agent chose, or as
 * something that can be run.
 */
class TaskTakeOutCommandTest {

    private static final String TASK = "porelo-uc-shell";

    private static final String FILE = "/workspace/report.bin";

    private static final String ACCEPT = "--accept-reminder";

    @TempDir Path dir;

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private final List<String> questions = new ArrayList<>();

    private RecordingRuntime.Task task;

    private Path mine;

    private PoreloContext context;

    @BeforeEach
    void aStoppedTaskWithAFile() throws IOException {
        task = new RecordingRuntime.Task(TASK, "c1");
        task.running = false;
        task.files.put(FILE, "marker");
        runtime.state().tasks.put(TASK, task);
        mine = Files.createDirectory(dir.resolve("mine"));
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime);
    }

    /** Runs the command where a person types the answer, or where nobody can be asked. */
    private int run(final @Nullable String answer, final String... arguments) {
        final TaskTakeOutCommand command =
                new TaskTakeOutCommand(
                        answer == null
                                ? Offer.Asker.NOBODY
                                : question -> {
                                    questions.add(question);
                                    return answer;
                                });
        command.setContext(context);
        return new CommandLine(command)
                .setOut(new PrintWriter(out, true))
                .setErr(new PrintWriter(err, true))
                .execute(arguments);
    }

    private List<Path> mine() throws IOException {
        try (Stream<Path> files = Files.list(mine)) {
            return files.toList();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aFileComesOutWholeIntoANewFileThatCannotBeRunAndTheTaskStaysAsItWas(final boolean running)
            throws IOException {
        task.running = running;

        assertThat(run("y", TASK, FILE, mine.toString())).as(err.toString()).isZero();

        final Path file = mine.resolve("report.bin");
        assertThat(file).hasContent("marker");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
                .isEqualTo("rw-------");
        assertThat(out.toString())
                .contains(
                        file.toString(),
                        "6 bytes",
                        "sha256 ed5b8120601641c516d02ed9dc643a59648524248d5e2af877da39ea253c723e");
        assertThat(mine()).as("nothing beside it").containsExactly(file);
        assertThat(task.running).isEqualTo(running);
        assertThat(dir.resolve("state/taken-files/" + TASK + ".jsonl"))
                .content()
                .contains(FILE, System.getProperty("user.name"));
        try (Stream<Path> copies = Files.list(dir.resolve("state/take-outs"))) {
            assertThat(copies).as("no copy is left").isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "n", "no", "what"})
    void nothingIsReadOrWrittenUnlessTheReminderIsAccepted(final String answer) throws IOException {
        assertThat(run(answer, TASK, FILE, mine.toString())).isNotZero();

        assertThat(questions).singleElement().asString().endsWith("[y/N]");
        assertThat(err.toString()).contains("comes from an agent", "may do harm");
        assertThat(mine()).isEmpty();
        assertThat(runtime.state().asked).noneMatch(line -> line.startsWith("archive"));
    }

    @Test
    void withoutATerminalOnlyTheReminderIsAcceptedByItsOwnOption() throws IOException {
        assertThat(run(null, TASK, FILE, mine.toString())).isEqualTo(65);
        assertThat(err.toString()).contains("may do harm", ACCEPT);
        assertThat(mine()).isEmpty();
        assertThat(run(null, "--yes", TASK, FILE, mine.toString())).isEqualTo(2);
        assertThat(mine()).isEmpty();

        assertThat(run(null, ACCEPT, TASK, FILE, mine.toString())).as(err.toString()).isZero();
        assertThat(mine.resolve("report.bin")).hasContent("marker");
    }

    @Test
    void nothingThatIsThereIsReplacedALinkToNowhereIncluded() throws IOException {
        final Path there = Files.writeString(mine.resolve("report.bin"), "mine");
        final Path link = mine.resolve("link");
        Files.createSymbolicLink(link, mine.resolve("nowhere"));

        for (final String named : List.of(mine.toString(), there.toString(), link.toString())) {
            assertThat(run("y", TASK, FILE, named)).as(named).isEqualTo(73);
        }

        assertThat(there).hasContent("mine");
        assertThat(mine.resolve("nowhere")).doesNotExist();
        assertThat(questions).as("refused before anybody is asked").isEmpty();
    }

    @Test
    void theNewFileIsNamedAsThePersonTypedIt() throws IOException {
        assertThat(run("y", TASK, "/workspace/../workspace/report.bin", mine + "/own name"))
                .as(err.toString())
                .isZero();
        assertThat(run("y", TASK, FILE, mine + "/missing/")).isEqualTo(73);

        assertThat(mine()).containsExactly(mine.resolve("own name"));
        for (final String path : List.of("report.bin", "/", "/workspace/..", "/a\u001b[2J")) {
            assertThat(run("y", TASK, path, mine.toString())).as(path).isEqualTo(65);
        }
    }

    @Test
    void whatIsRefusedSaysWhyAndMovesNoTerminal() throws IOException {
        Files.createDirectories(dir.resolve("run/" + TASK));
        Files.writeString(dir.resolve("run/" + TASK + "/take-out.limit"), "5");

        assertThat(run("y", TASK, FILE, mine.toString())).isEqualTo(65);
        assertThat(err.toString()).contains("6 bytes", "5 at most", "limits.take_out");
        assertThat(run("y", TASK, "/workspace/a\u202eb", mine.toString())).isEqualTo(66);
        assertThat(run("y", "no\u001b[2Jbody", FILE, mine.toString())).isEqualTo(69);

        assertThat(err.toString()).contains("a\\u202eb").doesNotContain("\u202e", "\u001b");
        assertThat(mine()).isEmpty();
    }
}
