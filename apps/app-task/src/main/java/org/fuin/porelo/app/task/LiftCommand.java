package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.core.process.SocketClients;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/**
 * Lifts what keeps this account's unattended starts back: the person's Go on.
 *
 * <p>Needs neither porelod nor an open vault: after a restart of the host the person may say it
 * before anything else runs. Where porelod answers, it lifts the hold and brings the tasks back;
 * where none does, this command lifts the hold in the account's own lasting state, lists the tasks
 * through the container runtime and brings them back itself.
 */
@Command(
        name = "lift",
        mixinStandardHelpOptions = true,
        subcommands = {LiftCommand.Restart.class, LiftCommand.Emergency.class},
        description = "Lets this account's held unattended starts go on.")
public class LiftCommand implements Callable<Integer> {

    @Spec private CommandSpec spec;

    @Override
    public Integer call() {
        spec.commandLine().usage(spec.commandLine().getErr());
        return 64;
    }

    /**
     * After an emergency stop: lets the account's unattended starts go on. Needs neither porelod
     * nor an open vault, and starts nothing the stop stopped.
     */
    @Command(
            name = "emergency",
            mixinStandardHelpOptions = true,
            description =
                    "After an emergency stop, lets this account's unattended starts go on; starts"
                            + " nothing the stop stopped.")
    public static class Emergency implements Callable<Integer>, PoreloFactory.ContextAware {

        @Spec private CommandSpec spec;

        private PoreloContext context = PoreloContext.UNSET;

        @Override
        public void setContext(final PoreloContext context) {
            this.context = context;
        }

        @Override
        public Integer call() {
            final PrintWriter out = spec.commandLine().getOut();
            final PrintWriter err = spec.commandLine().getErr();
            final StartsHolds holds = new StartsHolds(context);
            final StartsHolds.@org.jspecify.annotations.Nullable Hold hold = holds.emergency();
            if (hold == null) {
                out.println("no emergency stop holds this account's unattended starts");
                out.flush();
                return 0;
            }
            try {
                switch (holds.lift(hold.kind(), hold.id(), "person:cli")) {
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
                        err.println("porelo: an emergency stop's hold cannot be lifted here");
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

    /** After a restart of the host: lets the account's unattended starts go on. */
    @Command(
            name = "restart",
            mixinStandardHelpOptions = true,
            description =
                    "After a restart of the host, lets this account's unattended starts go on.")
    public static class Restart implements Callable<Integer>, PoreloFactory.ContextAware {

        @Spec private CommandSpec spec;

        private PoreloContext context = PoreloContext.UNSET;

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
            final org.fuin.porelo.contracts.http.@org.jspecify.annotations.Nullable HttpClient
                    porelod = porelod();
            if (porelod != null) {
                try (porelod) {
                    return liftedByPorelod(porelod, hold, out, err);
                } catch (final IOException | RuntimeException ex) {
                    err.println("porelo: porelod did not answer the lift: " + ex.getMessage());
                    err.flush();
                    return 70;
                }
            }
            try {
                switch (holds.lift(hold.kind(), hold.id(), "the person, at the command line")) {
                    case LIFTED -> {
                        out.println("unattended starts of this account go on");
                        out.flush();
                        return broughtBack(holds.listed(), out, err);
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

        /**
         * Asks porelod to lift the hold, which lists the tasks the restart interrupted and brings
         * them back at once.
         */
        private int liftedByPorelod(
                final org.fuin.porelo.contracts.http.HttpClient client,
                final StartsHolds.Hold hold,
                final PrintWriter out,
                final PrintWriter err)
                throws IOException {
            final List<String> listed;
            try {
                listed =
                        new org.fuin.porelo.contracts.daemon.taskcare.TaskCareClient(client)
                                .liftStartsHold(
                                        new org.fuin.porelo.contracts.daemon.taskcare
                                                .LiftStartsHoldRequest(hold.kind(), hold.id()),
                                        org.fuin.porelo.contracts.http.Limits.within(
                                                org.fuin.porelo.wire.LimitFactors.CALL))
                                .listed();
            } catch (final org.fuin.porelo.contracts.daemon.taskcare.NotHeld ex) {
                err.println("porelo: the hold changed while it was lifted; run it again");
                err.flush();
                return 75;
            } catch (final org.fuin.porelo.contracts.daemon.common.Failed ex) {
                err.println("porelo: porelod could not lift it: " + ex.message());
                err.flush();
                return 70;
            } catch (final org.fuin.porelo.contracts.http.ContractException ex) {
                err.println("porelo: porelod could not lift it: " + ErrorSaid.of(ex));
                err.flush();
                return 70;
            }
            out.println("unattended starts of this account go on");
            if (!listed.isEmpty()) {
                out.println(
                        "porelod brings back what the restart interrupted: "
                                + String.join(", ", listed));
            }
            out.flush();
            return 0;
        }

        /**
         * Says what the lift put on the list and brings it back here, where no porelod runs to do
         * it.
         */
        private int broughtBack(
                final List<String> listed, final PrintWriter out, final PrintWriter err) {
            if (listed.isEmpty()) {
                return 0;
            }
            final RestartReturns returns = new RestartReturns(context);
            try {
                returns.bringBack(this::startedHere);
            } catch (IOException ex) {
                err.println(
                        "porelo: what the restart interrupted could not be brought back: "
                                + ex.getMessage());
                err.flush();
                return 70;
            }
            final java.util.Map<String, RestartReturns.Standing> standings =
                    returns.standings(new TaskInventory(context).tasks());
            int notBack = 0;
            for (final String name : listed) {
                final RestartReturns.Standing standing = standings.get(name);
                if (standing == null) {
                    continue;
                }
                if (standing.state() == RestartReturns.State.NOT_BACK) {
                    notBack++;
                }
                out.println(
                        String.format(
                                "%-10s%s%s",
                                standing.state()
                                        .name()
                                        .toLowerCase(java.util.Locale.ROOT)
                                        .replace('_', ' '),
                                name,
                                standing.why().isEmpty() ? "" : ": " + standing.why()));
            }
            out.flush();
            return notBack == 0 ? 0 : 1;
        }

        /**
         * One task brought back as the person's own detached start of it would, returning once its
         * agent's run has begun, never when it ends.
         */
        private RestartReturns.Outcome startedHere(final TaskInventory.Task task) {
            final String project = task.project();
            final String repository = task.repository();
            final String shortName = task.shortName();
            if (project == null || repository == null || shortName == null) {
                return new RestartReturns.Outcome(
                        false, "nothing recorded which project or repository it was");
            }
            final java.io.StringWriter said = new java.io.StringWriter();
            final java.util.concurrent.CompletableFuture<RestartReturns.Outcome> outcome =
                    new java.util.concurrent.CompletableFuture<>();
            final picocli.CommandLine start =
                    TaskRunCommand.startThrough(
                            spec.root().commandLine(),
                            context,
                            () -> outcome.complete(new RestartReturns.Outcome(true, "")));
            start.setOut(new PrintWriter(said));
            start.setErr(new PrintWriter(said));
            Thread.ofPlatform()
                    .daemon()
                    .name("porelo-lift-start")
                    .start(
                            RunningTelemetry.carried(
                                    () -> {
                                        final int code;
                                        try {
                                            code =
                                                    start.execute(
                                                            "task",
                                                            "start",
                                                            shortName,
                                                            "-p",
                                                            project,
                                                            "-r",
                                                            repository,
                                                            "--detach",
                                                            "--no-input");
                                        } catch (RuntimeException ex) {
                                            outcome.complete(
                                                    new RestartReturns.Outcome(
                                                            false,
                                                            "its start failed: "
                                                                    + ex.getMessage()));
                                            return;
                                        }
                                        outcome.complete(ended(code, said.toString()));
                                    }));
            try {
                return outcome.get();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return new RestartReturns.Outcome(false, "its start was interrupted");
            } catch (java.util.concurrent.ExecutionException ex) {
                return new RestartReturns.Outcome(false, "its start failed: " + ex.getMessage());
            }
        }

        /** Connects to porelod, or answers {@code null} where none answers. */
        private org.fuin.porelo.contracts.http.@org.jspecify.annotations.Nullable HttpClient
                porelod() {
            final java.nio.file.Path socket = context.paths().daemonSocket();
            if (!java.nio.file.Files.exists(socket)) {
                return null;
            }
            try {
                return SocketClients.of(
                                new org.fuin.porelo.contracts.http.HttpClient.Settings(
                                        socket, java.time.Duration.ofSeconds(2), null))
                        .connect();
            } catch (final org.fuin.porelo.contracts.http.CallFailedException ex) {
                return null;
            }
        }

        /**
         * What a start that ended before its run began came to: a locked vault and another hold may
         * clear by themselves, anything else is its reason and stays.
         */
        static RestartReturns.Outcome ended(final int code, final String said) {
            final String why =
                    said.lines()
                            .filter(line -> line.startsWith("porelo: "))
                            .reduce((first, last) -> last)
                            .map(line -> line.substring("porelo: ".length()))
                            .orElse("its start exited with " + code);
            if (code == 0) {
                // Ended without a run: nothing ran again, so nothing came back.
                return new RestartReturns.Outcome(false, "its start ran no agent");
            }
            if (code == StartRefusal.STARTS_HELD.exitCode()
                    || code == StartRefusal.VAULT_LOCKED.exitCode() && said.contains("vault")) {
                return RestartReturns.Outcome.later(why);
            }
            return new RestartReturns.Outcome(false, why);
        }
    }
}
