package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.util.Objects;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.wire.varlink.Caller;
import org.jspecify.annotations.Nullable;

/**
 * Forwards a reviewed push onto a branch of its upstream, records it and keeps the end for its
 * task: one use case for {@code porelo gate approve} and the daemon's {@code Approve}, which only
 * map to it and from it.
 *
 * <p>The gate's refusals - the push moved since its review, the branch holds other work, the forge
 * refused it - reach the caller as they are thrown, before anything is recorded. Once the push
 * went, an end that cannot be kept is said in the answer, never undone or refused.
 */
public final class GateApproving {

    /** What an approval reaches outside itself: the gate, the event log and the ends. */
    interface Parts {

        /**
         * Forwards the push.
         *
         * @param gate The gate.
         * @param name The push.
         * @param branch Where it goes.
         * @param commit The commit the person reviewed.
         * @param signed Whether it is signed on the way.
         * @return The pull request it opened, or {@code null}.
         */
        @Nullable String forward(
                GitGate gate, String name, String branch, String commit, boolean signed);

        /**
         * Records the approval in the account's event log.
         *
         * @param project The project.
         * @param name The push.
         * @param detail What the log says of it.
         * @param by Who approved it.
         */
        void recorded(String project, String name, String detail, Caller by);

        /**
         * Keeps how the push ended for its task.
         *
         * @param project The project.
         * @param gate The gate.
         * @param name The push.
         * @param commit The commit the person reviewed.
         * @param branch Where it went.
         * @throws IOException If the end cannot be kept.
         */
        void ended(String project, GitGate gate, String name, String commit, String branch)
                throws IOException;
    }

    /**
     * One approval, as an entry point maps it.
     *
     * @param project The project's name.
     * @param gate The gate, opened and held by the caller.
     * @param name The push.
     * @param branch Where it goes.
     * @param commit The full commit the person reviewed; nothing else goes.
     * @param signed Whether it is signed on the way.
     * @param through How the event log names where it came from, a {@link GateCaller} name.
     * @param by Who approved it, as the event log names them.
     */
    public record Request(
            String project,
            GitGate gate,
            String name,
            String branch,
            String commit,
            boolean signed,
            String through,
            Caller by) {

        /** Checks what the record holds. */
        public Request {
            Objects.requireNonNull(project, "project");
            Objects.requireNonNull(gate, "gate");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(branch, "branch");
            Objects.requireNonNull(commit, "commit");
            Objects.requireNonNull(through, "through");
            Objects.requireNonNull(by, "by");
        }
    }

    /**
     * Forwarded and recorded.
     *
     * @param pullRequest The pull request it opened, or {@code null}.
     * @param endUnkept Why its end could not be kept for the task, or {@code null} when it was.
     */
    public record Approved(@Nullable String pullRequest, @Nullable IOException endUnkept) {}

    private final Parts parts;

    GateApproving(final Parts parts) {
        this.parts = Objects.requireNonNull(parts, "parts");
    }

    /**
     * Returns the service over this machine's event log and ends.
     *
     * @param context This machine.
     * @return The service.
     */
    public static GateApproving of(final PoreloContext context) {
        return new GateApproving(
                new Parts() {
                    @Override
                    public @Nullable String forward(
                            final GitGate gate,
                            final String name,
                            final String branch,
                            final String commit,
                            final boolean signed) {
                        return signed
                                ? GateSupport.approveSigned(gate, name, branch, commit)
                                : gate.approve(name, branch, commit);
                    }

                    @Override
                    public void recorded(
                            final String project,
                            final String name,
                            final String detail,
                            final Caller by) {
                        EventLog.record(context, EventLog.APPROVED, project, name, detail, by);
                    }

                    @Override
                    public void ended(
                            final String project,
                            final GitGate gate,
                            final String name,
                            final String commit,
                            final String branch)
                            throws IOException {
                        new GateEnds(context).approved(project, gate, name, commit, branch);
                    }
                });
    }

    /**
     * Forwards the push, records it and keeps its end.
     *
     * @param request The approval.
     * @return What it opened, and whether the end was kept.
     * @throws org.fuin.porelo.gate.GateException If the gate refused it; nothing was recorded.
     */
    public Approved approve(final Request request) {
        final String pullRequest =
                parts.forward(
                        request.gate(),
                        request.name(),
                        request.branch(),
                        request.commit(),
                        request.signed());
        parts.recorded(
                request.project(),
                request.name(),
                (request.signed() ? "signed and forwarded onto " : "forwarded onto ")
                        + request.branch()
                        + ", reviewed at "
                        + request.commit()
                        + request.through(),
                request.by());
        IOException unkept = null;
        try {
            parts.ended(
                    request.project(),
                    request.gate(),
                    request.name(),
                    request.commit(),
                    request.branch());
        } catch (final IOException ex) {
            unkept = ex;
        }
        return new Approved(pullRequest, unkept);
    }
}
