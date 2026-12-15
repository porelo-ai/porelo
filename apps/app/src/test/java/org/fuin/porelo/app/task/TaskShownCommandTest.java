package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code porelo task shown --save} writes Porelo's copies whole or not at all. */
class TaskShownCommandTest {
    private static final String TASK = "porelo-uc-work";

    /** The container id of the task, as its start recorded it. */
    private static final String ID = "a".repeat(64);

    @TempDir Path dir;

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    /** What one run of the command line wrote, and its exit code. */
    /** A PNG's header stating 1 x 1, padded past it. */
    private static final byte[] PNG = png();

    private static byte[] png() {
        final byte[] png = new byte[45];
        final byte[] head = {
            (byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13, 'I', 'H', 'D', 'R'
        };
        System.arraycopy(head, 0, png, 0, head.length);
        ByteBuffer.wrap(png, 16, 8).putInt(1).putInt(1);
        return png;
    }

    private record Ran(int code, String out, String err) {}

    private static Ran run(final PoreloContext context, final String... arguments) {
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final var cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(out));
        cli.setErr(new PrintWriter(err));
        final int code = cli.execute(arguments);
        return new Ran(code, out.toString(), err.toString());
    }

    private static void kept(final PoreloContext context) throws Exception {
        new TaskShown(context.paths())
                .keep(
                        TASK,
                        ID,
                        TaskShown.check(new ShownPicture.Read("png", 1, 1), PNG),
                        "a.png",
                        5);
    }

    @Test
    void aCopyThatCannotBeReadLeavesNoFileBehind() throws Exception {
        final PoreloContext context = context();
        kept(context);
        // Pushed out, or removed, after the listing: the index still keeps it, its file is gone.
        Files.delete(
                context.paths()
                        .tasks()
                        .workRecords()
                        .resolve(TASK + TaskShown.SUFFIX)
                        .resolve("1.png"));
        final Path save = Files.createDirectories(dir.resolve("save"));

        final Ran ran = run(context, "task", "shown", TASK, "--save", save.toString());

        assertThat(ran.code()).as("refused: " + ran.err()).isEqualTo(74);
        try (var left = Files.list(save)) {
            assertThat(left.toList()).as("no empty or cut-short copy").isEmpty();
        }
    }

    @Test
    void aCopyIsWrittenWholeAndAFileAlreadyThereIsNeverTouched() throws Exception {
        final PoreloContext context = context();
        kept(context);
        final Path save = Files.createDirectories(dir.resolve("save"));

        final Ran first = run(context, "task", "shown", TASK, "--save", save.toString());
        assertThat(first.code()).as("saved: " + first.err()).isZero();
        assertThat(Files.readAllBytes(save.resolve(TASK + "-1.png")))
                .as("Porelo's copy")
                .isEqualTo(PNG);

        Files.writeString(save.resolve(TASK + "-1.png"), "the person's own");
        final Ran again = run(context, "task", "shown", TASK, "--save", save.toString());
        assertThat(again.code()).as("refused").isEqualTo(74);
        assertThat(Files.readString(save.resolve(TASK + "-1.png")))
                .as("the file there stays as it was")
                .isEqualTo("the person's own");
    }
}
