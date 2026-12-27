package org.fuin.porelo.core.process;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import org.fuin.porelo.wire.BoundedCommand;

/**
 * Runs external programs, git and the short helpers each under a bound of memory as {@link
 * BoundedPrograms} says.
 *
 * <p>One that meets its bound fails with a {@link CommandException} that names the program and the
 * bound. A command that brings a bound of its own runs as it is and is not judged here, since
 * whoever set that bound does it.
 */
public class BoundedCommandRunner extends ProcessCommandRunner {

    private final LongSupplier git;

    /** Constructor with the default timeout. */
    public BoundedCommandRunner() {
        super();
        this.git = BoundedPrograms::git;
    }

    /**
     * Constructor with a timeout.
     *
     * @param timeout How long a program may run before it is killed.
     */
    public BoundedCommandRunner(final Duration timeout) {
        this(timeout, BoundedPrograms::git);
    }

    /** Constructor for a test that holds git to less. */
    BoundedCommandRunner(final Duration timeout, final LongSupplier git) {
        super(timeout);
        this.git = git;
    }

    @Override
    public CommandResult run(final Command command) {
        return judged(super.run(command));
    }

    @Override
    public CommandResult run(final Command command, final Consumer<String> lines) {
        return judged(super.run(command, lines));
    }

    @Override
    public CommandResult streamOutput(final Command command, final Consumer<String> lines) {
        return judged(super.streamOutput(command, lines));
    }

    @Override
    public CommandResult followOutput(
            final Command command, final Predicate<String> wanted, final Consumer<String> lines) {
        return judged(super.followOutput(command, wanted, lines));
    }

    @Override
    CommandResult judged(final CommandResult result) {
        return BoundedCommand.isBounded(result.command().arguments())
                ? result
                : BoundedPrograms.judged(result, git.getAsLong());
    }

    /** Set only here, so that a failure and a span name the program itself. */
    @Override
    protected Process start(final ProcessBuilder builder) throws IOException {
        final long most = git.getAsLong();
        final List<String> command = builder.command();
        final long bound =
                BoundedCommand.isBounded(command) ? 0 : BoundedPrograms.bound(command, most);
        builder.command(BoundedPrograms.heldIfNamed(command, most));
        final Process started = super.start(builder);
        return bound == 0 ? started : BoundedCommand.held(bound, started);
    }
}
