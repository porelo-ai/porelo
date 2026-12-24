package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.ErrorSaid;
import org.fuin.porelo.app.task.RestartReturns;
import org.fuin.porelo.app.task.StartAsked;
import org.fuin.porelo.contracts.daemon.common.VaultLocked;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartsHeld;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.process.ProgramLog;
import org.jspecify.annotations.Nullable;

/**
 * Brings back the tasks a restart of the host interrupted, once the person said Go on: at the lift,
 * when porelod starts, and at every sweep, so a task waiting for the vault comes back after the
 * unlock without a new Go on.
 *
 * <p>One pass at a time runs, on a thread of its own: bringing a task back starts its container and
 * its agent, which takes a while, and no call waits for it. Each task comes back as a {@code Start}
 * of it by name would bring it back, with no caller's key, so nothing is certified, asked or drawn
 * from a stock. A task is back once its container runs again and its agent's run from its inbox has
 * begun: the start goes on in a thread of its own for as long as the run does, and the pass goes on
 * to the next task without waiting for it.
 *
 * <p>The person's server makes one for the daemon and closes it with the server.
 */
final class RestartPasses {

    /** Starts one task by name, as a {@code Start} call would. */
    @FunctionalInterface
    interface Start {

        /**
         * Answers one start.
         *
         * @param request What the start asks.
         * @param replies Where its answer goes.
         * @param begun Called once the task's agent's run has begun.
         * @throws IOException If a reply cannot be sent.
         */
        void call(StartRequest request, Answers<? super StartAnswer> replies, Runnable begun)
                throws IOException;
    }

    private static final String VAULT_LOCKED =
            "the vault is locked; it comes back after 'porelo vault unlock'";

    private static final String HELD = "another hold keeps the account's unattended starts back";

    private static final String MEMORY =
            "too little of your memory on this machine is free; it comes back once a task was"
                    + " stopped";

    private final PoreloContext context;

    private final Start start;

    private final AtomicBoolean passing = new AtomicBoolean();

    private @Nullable ExecutorService thread;

    private boolean closed;

    /**
     * Brings tasks back in an account.
     *
     * @param context The account.
     * @param start How one task is started by name.
     */
    RestartPasses(final PoreloContext context, final Start start) {
        this.context = context;
        this.start = start;
    }

    /** Starts a pass unless one runs or nothing waits. */
    void nudge() {
        if (isClosed()
                || !new RestartReturns(context).waiting()
                || !passing.compareAndSet(false, true)) {
            return;
        }
        try {
            executor()
                    .execute(
                            () -> {
                                try {
                                    new RestartReturns(context).bringBack(this::started);
                                } catch (IOException | RuntimeException ex) {
                                    ProgramLog.failed(
                                            "porelod: what a restart interrupted was not brought"
                                                    + " back: "
                                                    + ex.getMessage(),
                                            "what a restart interrupted was not brought back",
                                            ex);
                                } finally {
                                    passing.set(false);
                                }
                            });
        } catch (RuntimeException ex) {
            passing.set(false);
            throw ex;
        }
    }

    /** Whether a pass runs now. */
    boolean passing() {
        return passing.get();
    }

    private synchronized boolean isClosed() {
        return closed;
    }

    /** Ends the pass thread; a pass that runs finishes, and none starts after. */
    synchronized void close() {
        closed = true;
        if (thread != null) {
            thread.shutdown();
        }
    }

    private synchronized ExecutorService executor() {
        if (closed) {
            throw new java.util.concurrent.RejectedExecutionException("the passes are closed");
        }
        if (thread == null) {
            thread =
                    Executors.newSingleThreadExecutor(
                            Thread.ofPlatform().daemon().name("porelod-restart-returns").factory());
        }
        return thread;
    }

    /**
     * One task brought back: its start runs on a thread of its own, and this returns when its
     * agent's run has begun or its start ended without one, never when the run ends.
     */
    RestartReturns.Outcome started(final TaskInventory.Task task) {
        final String project = task.project();
        final String repository = task.repository();
        final String shortName = task.shortName();
        if (project == null || repository == null || shortName == null) {
            return new RestartReturns.Outcome(
                    false, "nothing recorded which project or repository it was");
        }
        final CompletableFuture<RestartReturns.Outcome> outcome = new CompletableFuture<>();
        Thread.ofPlatform()
                .daemon()
                .name("porelod-restart-run-" + shortName)
                .start(
                        () ->
                                outcome.complete(
                                        answered(
                                                StartAsked.bringingBack(
                                                        project, repository, shortName),
                                                () ->
                                                        outcome.complete(
                                                                new RestartReturns.Outcome(
                                                                        true, "")))));
        try {
            return outcome.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new RestartReturns.Outcome(false, "its start was interrupted");
        } catch (ExecutionException ex) {
            return new RestartReturns.Outcome(false, "its start failed: " + ex.getMessage());
        }
    }

    /** What one start came to when it ended, read from what it answered. */
    private RestartReturns.Outcome answered(final StartRequest request, final Runnable begun) {
        final List<StartAnswer> sent = new ArrayList<>();
        final Answers<StartAnswer> replies =
                new Answers<>() {
                    /** {@inheritDoc} */
                    @Override
                    public void more(final StartAnswer reply) {
                        sent.add(reply);
                    }

                    /** {@inheritDoc} */
                    @Override
                    public void last(final StartAnswer reply) {
                        sent.add(reply);
                    }

                    /** {@inheritDoc} */
                    @Override
                    public boolean streaming() {
                        return false;
                    }

                    /** {@inheritDoc} */
                    @Override
                    public boolean open() {
                        return true;
                    }
                };
        try {
            start.call(request, replies, begun);
        } catch (VaultLocked ex) {
            return RestartReturns.Outcome.later(VAULT_LOCKED);
        } catch (StartsHeld ex) {
            return RestartReturns.Outcome.later(HELD);
        } catch (ContractException ex) {
            return new RestartReturns.Outcome(false, ErrorSaid.of(ex));
        } catch (IOException | RuntimeException ex) {
            return new RestartReturns.Outcome(false, "its start failed: " + ex.getMessage());
        }
        if (sent.isEmpty()) {
            return new RestartReturns.Outcome(false, "its start answered nothing");
        }
        final StartAnswer last = sent.getLast();
        final Long code = last.exitCode();
        final boolean ended = code != null && code == 0;
        if (ended && "RUNNING".equals(last.action())) {
            // Up already, brought back by somebody else's start.
            return new RestartReturns.Outcome(true, "");
        }
        if (ended) {
            return new RestartReturns.Outcome(false, "its start ran no agent");
        }
        if ("vault_locked".equals(last.reason())) {
            return RestartReturns.Outcome.later(VAULT_LOCKED);
        }
        if ("starts_held".equals(last.reason())) {
            return RestartReturns.Outcome.later(HELD);
        }
        if ("memory_short".equals(last.reason())) {
            return RestartReturns.Outcome.later(MEMORY);
        }
        return new RestartReturns.Outcome(false, why(last));
    }

    private static String why(final StartAnswer answer) {
        final List<String> output = answer.output();
        if (output != null) {
            for (int at = output.size() - 1; at >= 0; at--) {
                final String line = output.get(at);
                if (line.startsWith("porelo: ")) {
                    return line.substring("porelo: ".length());
                }
            }
        }
        return "its start ended with "
                + answer.exitCode()
                + (answer.reason() == null ? "" : " (" + answer.reason() + ")");
    }
}
