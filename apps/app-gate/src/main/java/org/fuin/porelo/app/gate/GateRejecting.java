package org.fuin.porelo.app.gate;

import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.PersonNote;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.review.ReviewStore;
import org.fuin.porelo.gate.review.ReviewWriter;
import org.fuin.porelo.wire.varlink.Caller;
import org.jspecify.annotations.Nullable;

/**
 * Discards a waiting push that a person judged, and tells the task it came from: one use case for
 * {@code porelo gate reject} and the daemon's {@code Reject}, which only map to it and from it.
 *
 * <p>Work the upstream already has is refused unless the caller forces it, and a forced discard is
 * recorded as one of work already upstream: a record saying "discarded" of work that is live says
 * the opposite of what happened. A review that cannot be looked up never stops the discard; the
 * task is told without its threads.
 */
public final class GateRejecting {

    /** What a reject reaches outside itself: the upstream's records, the review, the gate, ends. */
    interface Parts {

        /**
         * Returns whether the upstream already has a push's work, as the watch last measured it.
         *
         * @param project The project.
         * @param repository Its repository the gate is for.
         * @param name The push.
         * @return Whether the upstream has it.
         */
        boolean upstreamHas(Project project, Repository repository, String name);

        /**
         * Reads the push's review before its ref is gone.
         *
         * @param project The project.
         * @param repository Its repository the gate is for.
         * @param gate The gate.
         * @param name The push.
         * @return Its open threads, as the task is told them.
         */
        PersonNote.Rejected waiting(
                Project project, Repository repository, GitGate gate, String name);

        /**
         * Deletes the push's ref.
         *
         * @param gate The gate.
         * @param name The push.
         * @param upstreamHas Whether the upstream has it.
         * @param force Whether the caller forced it.
         */
        void discard(GitGate gate, String name, boolean upstreamHas, boolean force);

        /**
         * Records the reject, keeps the end for the task and tells it.
         *
         * @param project The project.
         * @param name The push.
         * @param detail What the event log says of it.
         * @param rejected The review read before the discard.
         * @param reason The person's words, or {@code null}.
         * @param by Who rejected it.
         * @return What was kept and told.
         */
        PushRejection.Outcome kept(
                Project project,
                String name,
                String detail,
                PersonNote.Rejected rejected,
                @Nullable String reason,
                Caller by);
    }

    /**
     * One reject, as an entry point maps it.
     *
     * @param project The project.
     * @param repository Its repository the gate is for.
     * @param gate The gate, opened and held by the caller.
     * @param name The push.
     * @param force Whether work already upstream is discarded anyway.
     * @param reason The person's words for the task, or {@code null}.
     * @param through How the event log names where it came from, a {@link GateCaller} name.
     * @param by Who rejected it, as the event log names them.
     */
    public record Request(
            Project project,
            Repository repository,
            GitGate gate,
            String name,
            boolean force,
            @Nullable String reason,
            String through,
            Caller by) {

        /** Checks what the record holds. */
        public Request {
            Objects.requireNonNull(project, "project");
            Objects.requireNonNull(repository, "repository");
            Objects.requireNonNull(gate, "gate");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(through, "through");
            Objects.requireNonNull(by, "by");
        }
    }

    /** What a reject answered. */
    public sealed interface Answer permits AlreadyUpstream, Discarded {}

    /**
     * Refused: the upstream has the work and the caller did not force it. Nothing was discarded.
     */
    public record AlreadyUpstream() implements Answer {}

    /**
     * Discarded, recorded, and the task told as the outcome says.
     *
     * @param outcome What was kept and told.
     */
    public record Discarded(PushRejection.Outcome outcome) implements Answer {}

    private final Parts parts;

    GateRejecting(final Parts parts) {
        this.parts = Objects.requireNonNull(parts, "parts");
    }

    /**
     * Returns the service over this machine's records, with the review's store and writer.
     *
     * @param context This machine.
     * @param store The review's threads.
     * @param writer Writes the open ones as SARIF.
     * @return The service.
     */
    public static GateRejecting of(
            final PoreloContext context, final ReviewStore store, final ReviewWriter writer) {
        return new GateRejecting(
                new Parts() {
                    @Override
                    public boolean upstreamHas(
                            final Project project, final Repository repository, final String name) {
                        return GateSupport.alreadyUpstream(context, project, repository)
                                .contains(name);
                    }

                    @Override
                    public PersonNote.Rejected waiting(
                            final Project project,
                            final Repository repository,
                            final GitGate gate,
                            final String name) {
                        return PersonNote.Rejected.waitingIn(
                                context, project, repository, gate, name);
                    }

                    @Override
                    public void discard(
                            final GitGate gate,
                            final String name,
                            final boolean upstreamHas,
                            final boolean force) {
                        gate.reject(name, upstreamHas, force);
                    }

                    @Override
                    public PushRejection.Outcome kept(
                            final Project project,
                            final String name,
                            final String detail,
                            final PersonNote.Rejected rejected,
                            final @Nullable String reason,
                            final Caller by) {
                        return PushRejection.byOwner(
                                context, project, name, detail, rejected, reason, by, store,
                                writer);
                    }
                });
    }

    /**
     * Discards the push, unless the upstream has it and the caller did not force it.
     *
     * @param request The reject.
     * @return What it answered.
     * @throws org.fuin.porelo.gate.GateException If the gate cannot delete the ref.
     */
    public Answer reject(final Request request) {
        final boolean upstreamHas =
                parts.upstreamHas(request.project(), request.repository(), request.name());
        if (upstreamHas && !request.force()) {
            return new AlreadyUpstream();
        }
        // Read before the ref is gone: the review's threads belong to the commit that waited. A
        // lookup that fails never stops the reject.
        PersonNote.Rejected rejected;
        try {
            rejected =
                    parts.waiting(
                            request.project(),
                            request.repository(),
                            request.gate(),
                            request.name());
        } catch (final RuntimeException ex) {
            rejected = PersonNote.Rejected.unreadable(ex);
        }
        parts.discard(request.gate(), request.name(), upstreamHas, request.force());
        // The end is kept before the task is told, so a note that cannot be written loses none.
        final PushRejection.Outcome outcome =
                parts.kept(
                        request.project(),
                        request.name(),
                        (upstreamHas ? "discarded, already upstream" : "discarded")
                                + request.through(),
                        rejected,
                        request.reason(),
                        request.by());
        return new Discarded(outcome);
    }
}
