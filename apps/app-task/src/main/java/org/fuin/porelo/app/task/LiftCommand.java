package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/**
 * Lifts what keeps this account's unattended starts back: the person's Go on.
 *
 * <p>Needs neither porelod nor an open vault: after a restart of the host the person may say it
 * before anything else runs, and it reads and writes only the account's own lasting state.
 */
@Command(
        name = "lift",
        mixinStandardHelpOptions = true,
        subcommands = {LiftCommand.Restart.class},
        description = "Lets this account's held unattended starts go on.")
public class LiftCommand implements Callable<Integer> {

    @Spec private CommandSpec spec;

    @Override
    public Integer call() {
        spec.commandLine().usage(spec.commandLine().getErr());
        return 64;
    }

    /** After a restart of the host: lets the account's unattended starts go on. */
    @Command(
            name = "restart",
            mixinStandardHelpOptions = true,
            description =
                    "After a restart of the host, lets this account's unattended starts go on.")
    public static class Restart implements Callable<Integer>, PoreloFactory.ContextAware {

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
            final StartsHolds holds = new StartsHolds(context);
            final List<StartsHolds.Hold> standing =
                    holds.holds().stream()
                            .filter(hold -> StartsHolds.RESTART.equals(hold.kind()))
                            .toList();
            if (standing.isEmpty()) {
                out.println("no restart of the host holds this account's unattended starts");
                out.flush();
                return 0;
            }
            final StartsHolds.Hold hold = standing.getFirst();
            try {
                switch (holds.lift(hold.kind(), hold.id(), "the person, at the command line")) {
                    case LIFTED -> {
                        out.println("unattended starts of this account go on");
                        out.flush();
                        return 0;
                    }
                    case NOT_HELD -> {
                        err.println("porelo: the hold changed while it was lifted; run it again");
                        err.flush();
                        return 75;
                    }
                    case NOT_LIFTABLE -> {
                        err.println("porelo: a restart's hold cannot be lifted here");
                        err.flush();
                        return 70;
                    }
                }
            } catch (IOException ex) {
                err.println("porelo: the lift could not be kept: " + ex.getMessage());
                err.flush();
                return 70;
            }
            return 70;
        }
    }
}
