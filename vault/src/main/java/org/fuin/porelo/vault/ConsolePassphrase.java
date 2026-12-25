package org.fuin.porelo.vault;

import java.io.Console;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.core.process.PersonWait;
import org.fuin.porelo.core.process.StepLog;
import org.jspecify.annotations.Nullable;

/**
 * Asks the operator to type the passphrase.
 *
 * <p>The last tier, and the only one that always works. Returns empty when there is no terminal,
 * which is what happens under a hook, in CI, or from the daemon - all places where blocking forever
 * on a prompt nobody can see would be worse than failing.
 */
public class ConsolePassphrase implements PassphraseSource {

    private final String promptText;

    /**
     * Constructor.
     *
     * @param promptText What to show before reading.
     */
    public ConsolePassphrase(String promptText) {
        this.promptText = promptText;
    }

    @Override
    public Optional<char[]> passphrase() {
        final Console console = System.console();
        // isTerminal() as well: since Java 22 a Console exists when standard input is a pipe, and
        // switching echo off on a pipe fails with "Inappropriate ioctl for device" instead of
        // answering that there is nobody to ask.
        if (console == null || !console.isTerminal()) {
            return Optional.empty();
        }
        return asked(
                () -> Asterisks.read(promptText), () -> console.readPassword("%s", promptText));
    }

    /**
     * Asks with stars, and without any feedback where that gave nothing: one wait of the step log
     * around both, whose lines are written while the terminal is not in raw mode.
     *
     * @param stars Reads showing a star per character.
     * @param silent Reads without feedback; {@code null} at end of input.
     * @return What was typed, or empty when nothing was.
     */
    static Optional<char[]> asked(
            final Supplier<Optional<char[]>> stars, final Supplier<char @Nullable []> silent) {
        final char[] typed =
                PersonWait.asked(
                        StepLog.Name.WAIT_PASSPHRASE,
                        () -> {
                            final Optional<char[]> shown = stars.get();
                            // Raw mode was not available - no stty, or a terminal that will not
                            // have it. Reading without any feedback is worse than nothing to look
                            // at, but it is better than refusing to read at all.
                            return shown.isPresent() ? shown.get() : silent.get();
                        });
        return typed == null || typed.length == 0 ? Optional.empty() : Optional.of(typed);
    }

    @Override
    public String name() {
        return "prompt";
    }
}
