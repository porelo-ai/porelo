package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.contracts.base.Json;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * The host program's two steps on this account's hold of kind {@value StartsHolds#HOST}, run as the
 * account: one sets reasons, the other takes them. Both need neither porelod nor an open vault, and
 * answer one JSON line with the reasons read back and whether they changed.
 */
public final class HostStartsCommands {

    /** Usage: a reason that is none of the host's. */
    static final int USAGE = 64;

    /** The hold could not be changed, or not read back as written. */
    static final int FAILED = 70;

    private HostStartsCommands() {}

    /** Sets reasons of the host's hold, making the hold where none stands. */
    @Command(
            name = "hold-starts",
            hidden = true,
            mixinStandardHelpOptions = true,
            exitCodeOnInvalidInput = USAGE,
            description =
                    "For the host's program: holds this account's unattended starts for the"
                            + " reasons given (lock, down) until the host takes them.")
    public static class Hold implements Callable<Integer>, PoreloFactory.ContextAware {

        @Parameters(
                arity = "1..*",
                paramLabel = "<reason>",
                description = "lock while the host locks the person, down while it is down.")
        private List<String> reasons = new ArrayList<>();

        @Spec private CommandSpec spec;

        private PoreloContext context = PoreloContext.UNSET;

        @Override
        public void setContext(final PoreloContext context) {
            this.context = context;
        }

        @Override
        public Integer call() {
            return change(context, spec, Set.copyOf(reasons), Set.of());
        }
    }

    /** Takes reasons of the host's hold, and sets others in the same write. */
    @Command(
            name = "release-starts",
            hidden = true,
            mixinStandardHelpOptions = true,
            exitCodeOnInvalidInput = USAGE,
            description =
                    "For the host's program: takes the reasons given from the host's hold of"
                            + " this account's unattended starts; the hold goes with its last"
                            + " reason.")
    public static class Release implements Callable<Integer>, PoreloFactory.ContextAware {

        @Parameters(
                arity = "1..*",
                paramLabel = "<reason>",
                description = "The reasons to take: lock, down.")
        private List<String> reasons = new ArrayList<>();

        @Option(
                names = "--hold",
                paramLabel = "<reason>",
                description = "A reason set in the same write, so the hold never lapses between.")
        private List<String> held = new ArrayList<>();

        @Spec private CommandSpec spec;

        private PoreloContext context = PoreloContext.UNSET;

        @Override
        public void setContext(final PoreloContext context) {
            this.context = context;
        }

        @Override
        public Integer call() {
            return change(context, spec, Set.copyOf(held), Set.copyOf(reasons));
        }
    }

    private static int change(
            final PoreloContext context,
            final CommandSpec spec,
            final Set<String> set,
            final Set<String> taken) {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final Set<String> named = new LinkedHashSet<>(set);
        named.addAll(taken);
        for (final String reason : named) {
            if (!StartsHolds.HOST_REASONS.contains(reason)) {
                err.println(
                        "porelo: "
                                + reason
                                + " is no reason of the host's hold; it takes "
                                + String.join(", ", StartsHolds.HOST_REASONS));
                err.flush();
                return USAGE;
            }
        }
        if (set.stream().anyMatch(taken::contains)) {
            err.println("porelo: a reason is either held or taken, not both");
            err.flush();
            return USAGE;
        }
        final StartsHolds.HostChange changed;
        try {
            changed = new StartsHolds(context).changeHost(set, taken);
        } catch (IOException ex) {
            err.println("porelo: the host's hold could not be changed: " + ex.getMessage());
            err.flush();
            return FAILED;
        }
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("reasons", changed.reasons());
        answer.put("changed", changed.changed());
        out.println(Json.write(answer));
        out.flush();
        return 0;
    }
}
