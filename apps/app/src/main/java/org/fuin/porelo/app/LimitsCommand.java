package org.fuin.porelo.app;

import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Prints the account's limits line, the one {@code porelod} answers through Tasks1's {@code
 * Limits}, for a program that is not started by {@code porelod} and still has to follow the
 * account's factors: the planner service, started at boot without the window, takes it as its
 * {@code --limits} through the executable {@code PORELO_EXECUTABLE} names.
 *
 * <p>Read from the account's {@code config.yml} as {@code porelod} reads it, needing neither the
 * daemon nor an open vault. A line that cannot be read is never printed as the defaults: the caller
 * fails closed on the exit code.
 */
@Command(
        name = "limits",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description =
                "Prints the account's limits line, as porelod answers it. Exit 0, 74 config.yml"
                        + " unreadable, 78 no valid settings in it.")
public class LimitsCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** {@code config.yml} is there but cannot be read. */
    static final int UNREADABLE = 74;

    /**
     * {@code config.yml} reads but holds no valid settings: a syntax error, an unknown key, a bad
     * value.
     */
    static final int BAD_SETTING = 78;

    @Option(
            names = "--line",
            required = true,
            description =
                    "Prints the line: services, machines, polling and retries, in that order.")
    private boolean line;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.real();

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final String written;
        try {
            // The same call porelod's Limits answers from, so the two cannot read it apart.
            written = context.limits().line();
        } catch (UncheckedIOException ex) {
            err.println("porelo limits: " + ex.getMessage() + ": " + reason(ex));
            err.flush();
            return UNREADABLE;
        } catch (IllegalArgumentException ex) {
            err.println("porelo limits: " + ex.getMessage());
            err.flush();
            return BAD_SETTING;
        }
        out.println(written);
        out.flush();
        return 0;
    }

    /**
     * Why the file did not read, in words: a file system's refusal names only its path as its
     * message, so its kind is said where it gives no reason of its own.
     */
    static String reason(final UncheckedIOException ex) {
        final java.io.IOException cause =
                java.util.Objects.requireNonNull(ex.getCause(), "an UncheckedIOException has one");
        if (cause instanceof java.nio.file.FileSystemException refused) {
            final String said = refused.getReason();
            return said != null ? said : cause.getClass().getSimpleName();
        }
        return String.valueOf(cause.getMessage());
    }
}
