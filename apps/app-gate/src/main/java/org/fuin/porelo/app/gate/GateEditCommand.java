package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.gate.review.Body;
import org.fuin.porelo.gate.review.CommentFields;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.gate.review.HoldRefused;
import org.fuin.porelo.gate.review.ReviewError;
import org.fuin.porelo.gate.review.ReviewHolds;
import org.fuin.porelo.gate.review.ReviewRefusal;
import org.fuin.porelo.gate.review.ReviewRefused;
import org.fuin.porelo.gate.review.Task;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Changes the text of one held outgoing comment or reply, if its content is still the one shown.
 *
 * <p>The text is read from standard input, never from an argument: a process list is
 * world-readable.
 */
@Command(
        name = "edit",
        mixinStandardHelpOptions = true,
        description =
                "Changes the text of one held outgoing comment or reply, if its digest is still the"
                        + " one shown, and shows the changed item with its new digest. The text is"
                        + " read from standard input.")
public class GateEditCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(
            index = "0",
            paramLabel = "<task>",
            description = "The task, by its own name or its container's.")
    private String task;

    @Parameters(index = "1", paramLabel = "<id>", description = "The held item's id.")
    private String id;

    @Option(
            names = "--digest",
            paramLabel = "<digest>",
            required = true,
            description = "The digest 'porelo gate held' showed for the item.")
    private String digest;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    private @Nullable ReviewHolds holds;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    /**
     * Uses this store instead of the machine's.
     *
     * @param holds The held items.
     */
    void use(final ReviewHolds holds) {
        this.holds = holds;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        if (!task.matches(Task.NAME)) {
            return failed(64, "the task given is no task's container name");
        }
        try {
            final TaskTarget.Found meant =
                    holds == null ? HeldTask.of(context, task) : HeldTask.taken(task);
            if (HeldTask.several(meant)) {
                return failed(meant.code(), TerminalText.line(meant.refusal()));
            }
            // A name no task has is refused by the store, as an item it does not hold.
            final String container = Objects.requireNonNullElse(meant.container(), task);
            final Body text = new Body(text());
            final ReviewHolds used =
                    holds == null ? new HoldJournal(context.paths().gate().reviewHolds()) : holds;
            out.print(HeldItemRows.shown(List.of(used.edit(container, id, digest, text))));
            out.flush();
            return 0;
        } catch (HoldRefused ex) {
            return failed(70, ex.reason().wireName() + ": " + TerminalText.line(ex.id()));
        } catch (ReviewRefused ex) {
            return failed(70, GateCommentCommand.refused(ex.refusal()));
        } catch (CharacterCodingException ex) {
            return failed(64, "the text on standard input is not UTF-8");
        } catch (IllegalArgumentException ex) {
            // An incoming item or a resolve: the person named one that is not edited.
            return failed(64, TerminalText.line(String.valueOf(ex.getMessage())));
        } catch (IOException | RuntimeException ex) {
            return failed(70, TerminalText.line(String.valueOf(ex.getMessage())));
        }
    }

    /** Reads the text; the line feed that ends the input's last line is no part of it. */
    private String text() throws IOException, ReviewRefused {
        final InputStream input = context.input().stream();
        // One more for the last line feed, one more to see that there is too much.
        final byte[] bytes = input.readNBytes(CommentFields.MAX_TEXT_BYTES + 2);
        if (bytes.length == CommentFields.MAX_TEXT_BYTES + 2) {
            // Refused before it is decoded: the cut may lie inside a character.
            throw new ReviewRefused(new ReviewRefusal(ReviewError.TOO_LARGE, "text 8 KiB"));
        }
        final String text =
                StandardCharsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes))
                        .toString();
        return text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
    }

    private int failed(final int code, final String why) {
        final PrintWriter err = spec.commandLine().getErr();
        err.println("porelo: " + why);
        err.flush();
        return code;
    }
}
