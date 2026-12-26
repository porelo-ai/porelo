package org.fuin.porelo.app.account;

import java.io.Console;
import java.util.function.Supplier;
import org.fuin.porelo.core.process.PersonWait;
import org.fuin.porelo.core.process.StepLog;
import org.jspecify.annotations.Nullable;

/**
 * Asks the person at this process's terminal, and writes to the step log how long each answer was
 * waited for. Without a terminal nobody is asked and nothing is written.
 */
public final class TerminalQuestions {

    /** Reads from a person at a terminal, once a question is shown. */
    interface Reading {

        /** Shows a question and reads a line; {@code null} at end of input. */
        @Nullable String line(String question);

        /** Shows a question and reads a line without echo; {@code null} at end of input. */
        char @Nullable [] hidden(String question);
    }

    /** The terminal's reads, or {@code null} where there is no terminal to ask at. */
    private final Supplier<@Nullable Reading> terminal;

    /**
     * Constructor.
     *
     * @param terminal Answers the terminal's reads at each question, or {@code null} without one.
     */
    TerminalQuestions(final Supplier<@Nullable Reading> terminal) {
        this.terminal = terminal;
    }

    /**
     * Returns the asker of this process's terminal.
     *
     * @return One that asks only when standard input and output are a terminal.
     */
    public static Offer.Asker asker() {
        return new TerminalQuestions(TerminalQuestions::console)::ask;
    }

    /**
     * Returns the passphrase prompt of this process's terminal.
     *
     * @return One that asks only when standard input and output are a terminal.
     */
    static VaultPrompt passphrase() {
        return new TerminalQuestions(TerminalQuestions::console)::askPassphrase;
    }

    /**
     * Tells whether a person can be asked at this process's terminal.
     *
     * @return Whether standard input and output are a terminal.
     */
    public static boolean there() {
        return console() != null;
    }

    /**
     * Asks the person at this process's terminal for a secret, which is not shown as it is typed.
     *
     * @param prompt What to ask.
     * @return What was typed, or {@code null} without a terminal or at end of input.
     */
    public static char @Nullable [] secret(final String prompt) {
        final Reading reading = console();
        return reading == null
                ? null
                : PersonWait.asked(StepLog.Name.WAIT_SECRET, () -> reading.hidden(prompt));
    }

    @Nullable String ask(final String question) {
        final Reading reading = terminal.get();
        return reading == null
                ? null
                : PersonWait.asked(StepLog.Name.WAIT_QUESTION, () -> reading.line(question));
    }

    char @Nullable [] askPassphrase(final String prompt) {
        final Reading reading = terminal.get();
        return reading == null
                ? null
                : PersonWait.asked(StepLog.Name.WAIT_PASSPHRASE, () -> reading.hidden(prompt));
    }

    private static @Nullable Reading console() {
        final Console console = System.console();
        // A console object alone is no terminal: since Java 22 one exists for a pipe too.
        if (console == null || !console.isTerminal()) {
            return null;
        }
        return new Reading() {
            @Override
            public @Nullable String line(final String question) {
                return console.readLine("%s ", question);
            }

            @Override
            public char @Nullable [] hidden(final String question) {
                return console.readPassword("%s", question);
            }
        };
    }
}
