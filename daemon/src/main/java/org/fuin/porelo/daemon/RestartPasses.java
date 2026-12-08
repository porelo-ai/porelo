package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.RestartReturns;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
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
         * @param parameters The call's parameters.
         * @param replies Where its answer goes.
         * @param begun Called once the task's agent's run has begun.
         * @throws IOException If a reply cannot be sent.
         */
        void call(Map<String, Object> parameters, VarlinkServer.Replies replies, Runnable begun)
                throws IOException;
    }

    private static final String VAULT_LOCKED =
            "the vault is locked; it comes back after 'porelo vault unlock'";

    private static final String HELD = "another hold keeps the account's unattended starts back";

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
                                    System.err.println(
                                            "porelod: what a restart interrupted was not brought"
                                                    + " back: "
                                                    + ex.getMessage());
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
                                                Map.of(
                                                        "project",
                                                        project,
                                                        "repository",
                                                        repository,
                                                        "task",
                                                        shortName),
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
    private RestartReturns.Outcome answered(
            final Map<String, Object> parameters, final Runnable begun) {
        final List<Map<String, Object>> sent = new ArrayList<>();
        final VarlinkServer.Replies replies =
                new VarlinkServer.Replies() {
                    /** {@inheritDoc} */
                    @Override
                    public void more(final Map<String, Object> reply) {
                        sent.add(reply);
                    }

                    /** {@inheritDoc} */
                    @Override
                    public void last(final Map<String, Object> reply) {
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
            start.call(parameters, replies, begun);
        } catch (VarlinkException ex) {
            final String error = String.valueOf(ex.getErrorName());
            if (error.endsWith(".VaultLocked")) {
                return RestartReturns.Outcome.later(VAULT_LOCKED);
            }
            if (error.endsWith(".StartsHeld")) {
                return RestartReturns.Outcome.later(HELD);
            }
            return new RestartReturns.Outcome(false, String.valueOf(ex.getMessage()));
        } catch (IOException | RuntimeException ex) {
            return new RestartReturns.Outcome(false, "its start failed: " + ex.getMessage());
        }
        if (sent.isEmpty()) {
            return new RestartReturns.Outcome(false, "its start answered nothing");
        }
        final Map<String, Object> last = sent.getLast();
        final boolean ended = last.get("exitCode") instanceof Number code && code.intValue() == 0;
        if (ended && "RUNNING".equals(last.get("action"))) {
            // Up already, brought back by somebody else's start.
            return new RestartReturns.Outcome(true, "");
        }
        if (ended) {
            return new RestartReturns.Outcome(false, "its start ran no agent");
        }
        if ("vault_locked".equals(last.get("reason"))) {
            return RestartReturns.Outcome.later(VAULT_LOCKED);
        }
        if ("starts_held".equals(last.get("reason"))) {
            return RestartReturns.Outcome.later(HELD);
        }
        return new RestartReturns.Outcome(false, why(last));
    }

    private static String why(final Map<String, Object> answer) {
        if (answer.get("output") instanceof List<?> output) {
            for (int at = output.size() - 1; at >= 0; at--) {
                final String line = String.valueOf(output.get(at));
                if (line.startsWith("porelo: ")) {
                    return line.substring("porelo: ".length());
                }
            }
        }
        return "its start ended with "
                + answer.get("exitCode")
                + (answer.get("reason") instanceof String reason ? " (" + reason + ")" : "");
    }
}
