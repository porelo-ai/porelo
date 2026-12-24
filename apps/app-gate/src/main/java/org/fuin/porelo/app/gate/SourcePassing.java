package org.fuin.porelo.app.gate;

import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.fuin.porelo.app.model.SourceReleases;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.gate.GitHttpServer;
import org.jspecify.annotations.Nullable;

/**
 * Passes a task's push on to its upstream as the gate does, and then, beside the agent's request,
 * to the source repositories the task works on.
 *
 * <p>The agent's push is answered for the upstream alone: a source that refuses is shown to the
 * person with the task, and never undoes a push that went. That a release is wanted is kept before
 * the push is answered, so a gate that ends in between releases it when it is served again.
 */
final class SourcePassing implements GitHttpServer.Upstream, AutoCloseable {

    private final GitHttpServer.Upstream upstream;

    private final Consumer<String> prepare;

    private final Predicate<String> want;

    /** Guards the two below. */
    private final Object turn = new Object();

    private boolean open = true;

    private boolean ended;

    /** What the upstream took while that its release is wanted could not be kept, or "". */
    private volatile String took = "";

    private final Thread releasing;

    /**
     * Creates it and releases what an earlier gate of the task left open.
     *
     * @param upstream The upstream's own pass-on.
     * @param prepare Keeps the commit that is about to be passed on, or "" when it was refused.
     * @param want Keeps that a commit is wanted; whether the task has sources.
     * @param release Releases what is wanted.
     * @param released Told what each source got.
     */
    SourcePassing(
            final GitHttpServer.Upstream upstream,
            final Consumer<String> prepare,
            final Predicate<String> want,
            final Supplier<List<SourceReleases.Push>> release,
            final Consumer<List<SourceReleases.Push>> released) {
        this.upstream = upstream;
        this.prepare = prepare;
        this.want = want;
        this.releasing =
                Thread.ofVirtual()
                        .name("source-release")
                        .start(
                                () -> {
                                    while (next()) {
                                        try {
                                            final String again = took;
                                            if (!again.isEmpty()) {
                                                want.test(again);
                                                took = "";
                                            }
                                            released.accept(release.get());
                                        } catch (final RuntimeException ex) {
                                            said("releasing the task's sources failed", ex);
                                        }
                                    }
                                });
    }

    /** Waits for a release to be asked for; pushes in between ask for one, of the last. */
    private boolean next() {
        synchronized (turn) {
            while (!open && !ended) {
                try {
                    turn.wait();
                } catch (final InterruptedException ex) {
                    return false;
                }
            }
            final boolean more = open;
            open = false;
            return more;
        }
    }

    @Override
    public void refresh() {
        upstream.refresh();
    }

    @Override
    public @Nullable String passOn(final String ref, final String commit) {
        try {
            prepare.accept(commit);
        } catch (final RuntimeException ex) {
            said("a push was not passed on, since its release could not be kept", ex);
            return "this machine cannot keep what the task's sources are to get; nothing was sent";
        }
        final String refused = upstream.passOn(ref, commit);
        try {
            if (refused != null) {
                prepare.accept("");
            } else {
                // A push later than one that could not be kept takes its place.
                took = "";
                if (!want.test(commit)) {
                    return null;
                }
            }
        } catch (final RuntimeException ex) {
            // What was prepared stays, for this gate or the task's next one to settle.
            took = refused == null ? commit : "";
            said("what became of a push could not be kept", ex);
        }
        if (refused == null) {
            synchronized (turn) {
                open = true;
                turn.notifyAll();
            }
        }
        return refused;
    }

    /** For the gate's log, which a person reads: the kind of failure, never its words. */
    private static void said(final String what, final RuntimeException ex) {
        ProgramLog.failed(
                "porelo: " + what + ": " + ex.getClass().getSimpleName(),
                "the push of a task's source could not be recorded",
                ex);
    }

    /**
     * Releases once more what is still wanted, and waits for it: a task is over right after its
     * last push, and what ends its gate ends the gate's git first, in the middle of a push.
     *
     * @param within How long it may take; what is open then stays wanted.
     */
    void finish(final Duration within) {
        synchronized (turn) {
            open = true;
            ended = true;
            turn.notifyAll();
        }
        try {
            releasing.join(within);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        synchronized (turn) {
            ended = true;
            turn.notifyAll();
        }
        releasing.interrupt();
    }
}
