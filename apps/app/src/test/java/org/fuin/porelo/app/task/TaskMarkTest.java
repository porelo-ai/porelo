package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.model.TrustMark;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that a task running unsigned or of a project nothing verified is named so wherever it is
 * listed: work that runs unchecked unmarked reads as checked.
 */
class TaskMarkTest {

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private Path root;

    private PoreloContext context(final Path dir) {
        root = dir;
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    /** A task the runtime lists with its project and the commit its file was verified at. */
    private Path task(final String container, final String project, final String commit)
            throws IOException {
        runner.answering(
                "ps",
                container
                        + "\tUp 4 minutes\t1788500000\t0\t"
                        + project
                        + "\tguarded\t\t"
                        + commit
                        + "\t"
                        + "c0ffee".repeat(10)
                        + "\t\tstandard\n");
        final Path state = root.resolve("run/porelo").resolve(container);
        Files.createDirectories(state);
        new Sidecar(
                        Sidecar.VERSION,
                        project,
                        "guarded",
                        state.resolve("r.nft").toString(),
                        "/usr/bin/porelo",
                        state.toString())
                .writeTo(state.resolve("sidecar.json"));
        Files.writeString(state.resolve("lacks"), "");
        return state;
    }

    private static void certify(final Path state) throws IOException {
        Files.writeString(state.resolve(TaskState.CERTIFIERS), "task:uc:* cert-authority k\n");
    }

    private TaskInventory.Task only(final PoreloContext context) {
        return new TaskInventory(TaskInventory.Parts.of(context)).tasks().getFirst();
    }

    private String listed(final PoreloContext context) {
        final TaskListCommand list = new TaskListCommand();
        list.setContext(context);
        final StringWriter out = new StringWriter();
        list.render(new PrintWriter(out, true));
        return out.toString();
    }

    @Test
    void aTaskOfAProjectNothingVerifiedAnswersUnverified(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        certify(task("porelo-uc-shell-1", "uc", ""));

        assertThat(only(context).asMap())
                .as("an empty commit is a file nothing verified")
                .containsEntry("verified", false)
                .containsEntry("certified", true);
        assertThat(listed(context))
                .as("task list names it in its line")
                .containsPattern("(?m)^shell\\S* .*unverified$");
    }

    @Test
    void anUncertifiedTaskIsListedUnsignedAndACertifiedOneOfAVerifiedProjectIsNotMarked(
            @TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "uc", "0123abcd");

        assertThat(only(context).asMap()).containsEntry("verified", true);
        assertThat(listed(context))
                .as("no certificate reads as unsigned, never as certified")
                .containsPattern("(?m)^shell\\S* .* unsigned$");

        certify(state);

        assertThat(only(context).mark()).as("certified and verified").isEmpty();
        assertThat(listed(context)).doesNotContain("unsigned").doesNotContain("unverified");
    }

    @Test
    void theDefaultProjectIsMarkedUnsignedOnlyAsItHasNoFileToVerify(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        task("porelo-default-shell-1", "default", "");

        assertThat(only(context).asMap()).containsEntry("verified", true);
        assertThat(only(context).mark()).isEqualTo(TrustMark.UNSIGNED);
        assertThat(listed(context)).doesNotContain("unverified");
    }

    // Harm: a task nobody knows the protection of is taken for one confined as every other.
    @Test
    void aTaskWithoutItsRecordedFactsIsListedWeakerWithWhatIsKnown(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "uc", "0123abcd");
        certify(state);
        assertThat(only(context).protection().weaker()).as("an ordinary task").isFalse();
        assertThat(listed(context)).as("an ordinary task").doesNotContain("weaker");

        Files.delete(state.resolve("lacks"));
        assertThat(only(context).asMap())
                .as("its missing protections are not recorded, its runtime is")
                .containsEntry("runtime", "standard")
                .containsEntry("weaker", true)
                .doesNotContainKey("lacks");
        assertThat(listed(context))
                .containsPattern("(?m)^shell\\S* .* standard, weaker: protection unknown$");

        Files.writeString(state.resolve("lacks"), "security_label\n");
        runner.answering(
                "ps", "porelo-uc-shell-1\tUp 4 minutes\t1788500000\t0\tuc\tguarded\t\t0123abcd\n");
        assertThat(only(context).asMap())
                .as("its runtime is not recorded, its missing protections are")
                .containsEntry("lacks", java.util.List.of("security_label"))
                .containsEntry("weaker", true)
                .doesNotContainKey("runtime");
        assertThat(listed(context)).containsPattern("(?m)^shell\\S* .* weaker: runtime unknown$");
    }

    // Harm: one mark hides the other.
    @Test
    void theMarksOfATaskStandInOneColumnJoinedByCommas(@TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "uc", "");
        Files.writeString(state.resolve("lacks"), "gate\n");

        assertThat(listed(context))
                .containsPattern("(?m)^shell\\S* .* unsigned, unverified, weaker: no gate$");
    }
}
