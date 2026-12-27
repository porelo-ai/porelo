package org.fuin.porelo.testing;

import java.util.function.Consumer;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.OpenProgram;

/**
 * A runner a test puts between the code and the real one, for code that also keeps programs open:
 * what runs to completion goes through the test's own, and a program kept open is the real one's.
 */
public final class OpeningRunner implements CommandRunner {

    private final CommandRunner real;

    private final CommandRunner between;

    private final Consumer<Command> opening;

    /**
     * Constructor.
     *
     * @param real Keeps the programs open.
     * @param between Runs every other program.
     */
    public OpeningRunner(final CommandRunner real, final CommandRunner between) {
        this(real, between, command -> {});
    }

    /**
     * Constructor.
     *
     * @param real Keeps the programs open.
     * @param between Runs every other program.
     * @param opening Told of each program before it is opened.
     */
    public OpeningRunner(
            final CommandRunner real,
            final CommandRunner between,
            final Consumer<Command> opening) {
        this.real = real;
        this.between = between;
        this.opening = opening;
    }

    @Override
    public CommandResult run(final Command command) {
        return between.run(command);
    }

    @Override
    public OpenProgram open(final Command command) {
        opening.accept(command);
        return real.open(command);
    }
}
