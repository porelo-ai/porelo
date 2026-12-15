package org.fuin.porelo.app.task;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.FilterDirectory;
import org.fuin.porelo.app.messaging.FilterScreen;

/**
 * Screens the files a start gives its task by the message filter before anything is made, and names
 * a file it stops by its name alone, never by anything it holds.
 */
final class GivenScreen {

    /** The peer a given file is screened as coming from. */
    static final String PEER = "given";

    /** The message filter's check of one text; the one place a start calls it. */
    @FunctionalInterface
    interface Filter {

        /**
         * Has the filter screen the text, through its {@code screen} function.
         *
         * @param peer Where it came from.
         * @param text The text the task would be given.
         * @return The rule that refused it, or empty when it may be given.
         * @throws IOException When the filter cannot run or be reached.
         */
        Optional<String> refuse(String peer, String text) throws IOException;
    }

    /**
     * Why a file stops the start.
     *
     * @param reason {@link StartRefusal#GIVEN_WITHHELD} or {@link StartRefusal#GIVEN_UNSCREENED}.
     * @param file The file's name.
     * @param line The line a person reads, naming the file alone.
     */
    record Stopped(StartRefusal reason, String file, String line) {}

    private GivenScreen() {}

    /**
     * The installed message filter.
     *
     * @param context The machine.
     * @return The filter.
     */
    static Filter installed(final PoreloContext context) {
        return (peer, text) -> {
            final java.nio.file.Path program;
            try {
                program = FilterDirectory.of(context.paths().messaging()).executable();
            } catch (final org.fuin.porelo.app.mailbox.FilterDirectory.Missing
                    | java.io.UncheckedIOException ex) {
                throw new IOException(ex.getMessage(), ex);
            }
            final java.nio.file.Path staging =
                    java.nio.file.Files.createTempDirectory("porelo-given-");
            try {
                // One file per call, under a plain name of its own: the name a person gave is
                // said by this class alone, and never reaches the filter.
                final FilterScreen.Result decided =
                        FilterScreen.screen(
                                context.runner(),
                                program,
                                context.limits(),
                                Map.of("given", text),
                                staging);
                return decided.accepted() ? Optional.empty() : Optional.of("rejected");
            } finally {
                java.nio.file.Files.deleteIfExists(staging);
            }
        };
    }

    /**
     * Screens each file, in the order given, and stops at the first the filter withholds or cannot
     * judge.
     *
     * @param filter The filter.
     * @param given The files by name, to text.
     * @return What stopped the start, or empty when every file may be given.
     */
    static Optional<Stopped> screen(final Filter filter, final Map<String, String> given) {
        for (final Map.Entry<String, String> file : given.entrySet()) {
            final Optional<String> rule;
            try {
                if (noVerdictPossible(file.getValue())) {
                    throw new IOException("the filter gives no verdict for this text");
                }
                rule = filter.refuse(PEER, file.getValue());
            } catch (IOException | RuntimeException ex) {
                return Optional.of(
                        new Stopped(
                                StartRefusal.GIVEN_UNSCREENED,
                                file.getKey(),
                                "--given: "
                                        + file.getKey()
                                        + " could not be screened: the message filter could not"
                                        + " judge it or could not be reached"));
            }
            if (rule.isPresent()) {
                return Optional.of(
                        new Stopped(
                                StartRefusal.GIVEN_WITHHELD,
                                file.getKey(),
                                "--given: "
                                        + file.getKey()
                                        + " was withheld by the message filter"));
            }
        }
        return Optional.empty();
    }

    /**
     * A text with a NUL or a byte-order mark gets no verdict from the filter, so it is not given.
     */
    private static boolean noVerdictPossible(final String text) {
        return text.indexOf('\0') >= 0 || text.startsWith("\uFEFF");
    }
}
