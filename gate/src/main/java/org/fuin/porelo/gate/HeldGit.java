package org.fuin.porelo.gate;

import java.io.IOException;
import org.fuin.porelo.core.process.BoundedPrograms;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.wire.LimitFactors;

/**
 * Runs git on what a task pushed, held to the memory and the time one git may take there: work past
 * it is refused, and the machine keeps the rest.
 */
public final class HeldGit {

    private HeldGit() {}

    /**
     * Returns a runner that holds each git and runs every other program as it is.
     *
     * @param runner Runs the programs.
     * @param limits The account's factors.
     * @return The runner; its git throws a {@link GateException} past the limit.
     */
    public static CommandRunner of(final CommandRunner runner, final LimitFactors limits) {
        final BoundedGit git = new BoundedGit(runner, limit(limits));
        return command -> gitIn(command) == 0 ? git.runAsIs(command) : runner.run(command);
    }

    /**
     * Returns where a command names git: a runner that prepares git finds a held one by it.
     *
     * @param command The command.
     * @return The index of {@code git} among its words, or -1 when it runs another program.
     */
    public static int gitIn(final Command command) {
        return BoundedGit.gitIn(command);
    }

    /**
     * Returns a held git for a reader that takes git's output as it comes.
     *
     * @param limits The account's factors.
     * @return The git, without the account's and the system's configuration.
     */
    public static GitSubprocess reading(final LimitFactors limits) {
        return new BoundedGit(new ProcessCommandRunner(), limit(limits)).streaming();
    }

    /**
     * Returns whether a git of {@link #reading} ended because it met its limit.
     *
     * @param failure What reading threw.
     * @return Whether memory or time ended it.
     */
    public static boolean exceeded(final IOException failure) {
        return failure instanceof GitSubprocess.Failed ex
                && (ex.timedOut() || BoundedPrograms.exhaustedAtEitherEnd(ex.said()));
    }

    static BoundedGit.Limit limit(final LimitFactors limits) {
        return new BoundedGit.Limit(
                BoundedGit.Limit.MEMORY,
                limits.machines(IncomingMerge.STEP),
                BoundedGit.Limit.PRLIMIT);
    }
}
