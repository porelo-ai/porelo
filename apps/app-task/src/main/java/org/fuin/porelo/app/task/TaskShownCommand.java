package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.TaskResult;
import org.fuin.porelo.app.base.TaskShown;
import org.fuin.porelo.app.base.TerminalText;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.wire.Json;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Lists the pictures a task showed its person, a removed task's too, oldest first, and saves
 * Porelo's copies on request: the same pictures as the daemon's {@code Shown}, from the same code.
 *
 * <p>A saved picture is named by the task and Porelo's number, never by the name the agent gave.
 */
@Command(
        name = "shown",
        mixinStandardHelpOptions = true,
        description =
                "The pictures a task showed its person, a removed task's too, oldest first: each"
                        + " one's number, time, kind, size and the name the agent gave. --save"
                        + " writes Porelo's copies as <task>-<number>.<kind>.")
public class TaskShownCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(
            index = "0",
            paramLabel = "<task>",
            description = "The task's container name, or its own name.")
    private String task = "";

    @Option(
            names = "--save",
            paramLabel = "<dir>",
            description =
                    "Writes each kept picture into this existing directory as"
                            + " <task>-<number>.<kind>; a file of that name is never overwritten.")
    private @Nullable Path save;

    @Option(names = "--json", description = "Answers a program: drafts, as the daemon's Shown.")
    private boolean json;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.real();

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        task = TaskTarget.spelled(context, task);
        if (!TaskResult.named(task)) {
            err.println("porelo: '" + task + "' is no task's name");
            err.flush();
            return 64;
        }
        final TaskShown store = new TaskShown(context.paths());
        final List<TaskShown.Draft> drafts;
        try {
            drafts = store.drafts(task);
        } catch (IOException ex) {
            err.println(
                    "porelo: the pictures of " + task + " could not be read: " + ex.getMessage());
            err.flush();
            return 74;
        }
        final Path directory = save;
        if (directory != null && !Files.isDirectory(directory)) {
            err.println("porelo: --save takes an existing directory, not " + directory);
            err.flush();
            return 64;
        }
        if (json) {
            out.println(
                    Json.write(
                            java.util.Map.of(
                                    "drafts",
                                    drafts.stream().map(TaskShown.Draft::asMap).toList())));
        }
        for (final TaskShown.Draft draft : drafts) {
            if (!json) {
                out.println(
                        draft.number()
                                + "  "
                                + draft.at()
                                + "  "
                                + draft.kind()
                                + "  "
                                + size(draft)
                                + "  "
                                + TerminalText.line(draft.name()));
            }
            if (directory != null) {
                final Path file =
                        directory.resolve(task + "-" + draft.number() + "." + draft.kind());
                try {
                    write(store, draft, file);
                } catch (IOException ex) {
                    out.flush();
                    err.println("porelo: " + file + " could not be written: " + ex.getMessage());
                    err.flush();
                    return 74;
                }
                if (!json) {
                    out.println("  saved " + file);
                }
            }
        }
        out.flush();
        return 0;
    }

    private static String size(final TaskShown.Draft draft) {
        final String pixels =
                draft.width() == null || draft.height() == null
                        ? ""
                        : draft.width() + "x" + draft.height() + ", ";
        return pixels + draft.size() + " bytes";
    }

    /**
     * Writes Porelo's copy part by part, into a new file, never through a link; a copy that could
     * not be read whole is removed again, never left cut short.
     */
    private void write(final TaskShown store, final TaskShown.Draft draft, final Path file)
            throws IOException {
        // Opened apart: a file already there is refused and never removed.
        final var opened =
                java.nio.channels.FileChannel.open(
                        file,
                        java.util.Set.of(
                                StandardOpenOption.CREATE_NEW,
                                StandardOpenOption.WRITE,
                                LinkOption.NOFOLLOW_LINKS));
        try (var channel = opened) {
            long offset = 0;
            while (true) {
                final TaskShown.Part part = store.content(task, draft.number(), offset);
                if (part == null) {
                    throw new IOException("picture " + draft.number() + " is no longer kept");
                }
                final java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(part.data());
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                offset += part.data().length;
                if (!part.more()) {
                    break;
                }
            }
        } catch (IOException ex) {
            Files.deleteIfExists(file);
            throw ex;
        }
    }
}
