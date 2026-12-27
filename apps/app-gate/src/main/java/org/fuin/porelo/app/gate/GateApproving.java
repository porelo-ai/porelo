package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.SourceReleases;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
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
         * Refuses a push that cannot go into the place its gate forwards to.
         *
         * @param gate The gate.
         * @param name The push.
         * @param branch Where it goes.
         * @param commit The commit the person reviewed.
         * @throws GateException When it cannot; nothing was sent anywhere.
         */
        void placed(GitGate gate, String name, String branch, String commit);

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
         * Sends work the gate passed on already to the sources that have not got it.
         *
         * @param project The project.
         * @param gate The gate.
         * @param name The push.
         * @param commit The commit named.
         * @param by Who asked for it.
         * @return What each source got, or {@code null} when this commit is not one that went on
         *     with a source still open.
         */
        @Nullable List<SourceReleases.Push> left(
                String project, GitGate gate, String name, String commit, Caller by);

        /**
         * Sends the work to the source repositories its task works on.
         *
         * @param project The project.
         * @param gate The gate.
         * @param name The push.
         * @param branch Where the checkout's own work goes next; nothing is sent while that is
         *     refused.
         * @param commit The commit the person reviewed.
         * @param by Who approved it.
         * @return What each source got; none for a task without sources.
         */
        List<SourceReleases.Push> sources(
                String project, GitGate gate, String name, String branch, String commit, Caller by);

        /**
         * Refuses work of a task that goes on in a pull request no longer open from that branch.
         *
         * @param project The project.
         * @param gate The gate.
         * @param name The push.
         * @param branch Where it goes.
         * @throws org.fuin.porelo.gate.GateException When it is not open, or its forge does not
         *     say.
         */
        void pullRequestOpen(String project, GitGate gate, String name, String branch);

        /**
         * Tells whether the work goes to its sources alone, its checkout being one Porelo made.
         *
         * @param project The project.
         * @param gate The gate.
         * @return Whether it does.
         */
        boolean sourcesAlone(String project, GitGate gate, String name);

        /**
         * Names the changed files no repository gets, of work that goes to its sources alone.
         *
         * @param project The project.
         * @param gate The gate.
         * @param name The push.
         * @param commit The commit the person reviewed.
         * @return The files.
         */
        List<String> outside(String project, GitGate gate, String name, String commit);

        /**
         * Clears work that went to its sources alone.
         *
         * @param gate The gate.
         * @param name The push.
         * @param branch The branch it has there.
         * @param commit The commit the person reviewed.
         */
        void released(GitGate gate, String name, String branch, String commit);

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
     * @param sources What each source repository of the task got; none for a task without.
     * @param forwarded Whether the checkout's own repository got the work too.
     * @param outside The changed files no repository got.
     */
    public record Approved(
            @Nullable String pullRequest,
            @Nullable IOException endUnkept,
            List<SourceReleases.Push> sources,
            boolean forwarded,
            List<String> outside) {

        /** Constructor. */
        public Approved {
            sources = List.copyOf(sources);
            outside = List.copyOf(outside);
        }
    }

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
                    public void placed(
                            final GitGate gate,
                            final String name,
                            final String branch,
                            final String commit) {
                        CheckoutPlace.refuse(context, gate, name, branch, commit);
                    }

                    @Override
                    public @Nullable String forward(
                            final GitGate gate,
                            final String name,
                            final String branch,
                            final String commit,
                            final boolean signed) {
                        // Again, right before it is written: a release takes a while.
                        placed(gate, name, branch, commit);
                        return signed
                                ? GateSupport.approveSigned(gate, name, branch, commit)
                                : gate.approve(name, branch, commit);
                    }

                    @Override
                    public @Nullable List<SourceReleases.Push> left(
                            final String project,
                            final GitGate gate,
                            final String name,
                            final String commit,
                            final Caller by) {
                        return SourceApproval.left(context, project, gate, name, commit, by);
                    }

                    @Override
                    public List<SourceReleases.Push> sources(
                            final String project,
                            final GitGate gate,
                            final String name,
                            final String branch,
                            final String commit,
                            final Caller by) {
                        return SourceApproval.release(
                                context, project, gate, name, branch, commit, by);
                    }

                    @Override
                    public void pullRequestOpen(
                            final String project,
                            final GitGate gate,
                            final String name,
                            final String branch) {
                        final GitGate.GoingOn goingOn = gate.goingOn(name);
                        // A person may send the work to a branch of its own instead.
                        if (goingOn != null && goingOn.branch().equals(branch)) {
                            requireOpen(context, RunPlaceCheck.of(context), project, gate, branch);
                        }
                    }

                    @Override
                    public boolean sourcesAlone(
                            final String project, final GitGate gate, final String name) {
                        return SourceApproval.alone(context, project, gate, name);
                    }

                    @Override
                    public List<String> outside(
                            final String project,
                            final GitGate gate,
                            final String name,
                            final String commit) {
                        return SourceApproval.outside(context, project, gate, name, commit);
                    }

                    @Override
                    public void released(
                            final GitGate gate,
                            final String name,
                            final String branch,
                            final String commit) {
                        gate.releasedElsewhere(name, branch, commit);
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

    /** Asks the forge of the gate's repository whether a pull request is open from a branch. */
    static void requireOpen(
            final PoreloContext context,
            final RunPlaceCheck forge,
            final String project,
            final GitGate gate,
            final String branch) {
        final Project known = GateSupport.byName(context, project);
        final String repository =
                known.allRepositories().stream()
                        .filter(
                                each ->
                                        GateSupport.mirror(context, known, each)
                                                .equals(gate.mirror()))
                        .map(Repository::name)
                        .findFirst()
                        .orElse(null);
        try {
            forge.openFrom(RunPlaceCheck.upstream(known, repository), branch, known.reviews());
        } catch (final RunPlaceCheck.Refused ex) {
            throw new GateException(
                    "this work goes on in a pull request from "
                            + branch
                            + ", and "
                            + ex.getMessage()
                            + "; nothing was forwarded, and the work still waits");
        }
    }

    /**
     * Names the changed files of a push that no repository would get.
     *
     * @param context This machine.
     * @param project The project's name.
     * @param gate The gate that holds the push.
     * @param name The push.
     * @param commit Its commit.
     * @return The files; none unless its checkout is one Porelo made.
     */
    public static List<String> outside(
            final PoreloContext context,
            final String project,
            final GitGate gate,
            final String name,
            final String commit) {
        return SourceApproval.outside(context, project, gate, name, commit);
    }

    /**
     * Forwards the push, records it and keeps its end. The task's source repositories get their
     * part first: while one of them has not got it, the push stays pending and can be approved
     * again.
     *
     * @param request The approval.
     * @return What it opened, and whether the end was kept.
     * @throws SourcesNotReleased If a source did not get its part; the push stays pending.
     * @throws org.fuin.porelo.gate.GateException If the gate refused it; nothing was recorded.
     */
    public Approved approve(final Request request) {
        final boolean alone = parts.sourcesAlone(request.project(), request.gate(), request.name());
        final List<String> outside =
                alone
                        ? parts.outside(
                                request.project(), request.gate(), request.name(), request.commit())
                        : List.of();
        final List<SourceReleases.Push> left =
                parts.left(
                        request.project(),
                        request.gate(),
                        request.name(),
                        request.commit(),
                        request.by());
        if (left != null) {
            // Its own branch went when the task pushed; nothing waits here to be forwarded.
            return new Approved(null, null, complete(request, left), !alone, outside);
        }
        parts.pullRequestOpen(request.project(), request.gate(), request.name(), request.branch());
        if (alone && request.signed()) {
            throw new org.fuin.porelo.gate.GateException(
                    "a checkout Porelo made goes nowhere itself, so there is no merge to sign:"
                            + " approve it unsigned");
        }
        if (!alone) {
            // Before any source gets its part: a refusal has then written nothing.
            parts.placed(request.gate(), request.name(), request.branch(), request.commit());
        }
        final List<SourceReleases.Push> sources =
                complete(
                        request,
                        parts.sources(
                                request.project(),
                                request.gate(),
                                request.name(),
                                request.branch(),
                                request.commit(),
                                request.by()));
        final String pullRequest;
        if (alone) {
            parts.released(request.gate(), request.name(), request.branch(), request.commit());
            pullRequest = null;
        } else {
            pullRequest =
                    parts.forward(
                            request.gate(),
                            request.name(),
                            request.branch(),
                            request.commit(),
                            request.signed());
        }
        parts.recorded(
                request.project(),
                request.name(),
                (alone
                                ? "released to its sources"
                                : (request.signed()
                                                ? "signed and forwarded onto "
                                                : "forwarded onto ")
                                        + request.branch())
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
        return new Approved(pullRequest, unkept, sources, !alone, outside);
    }

    private static List<SourceReleases.Push> complete(
            final Request request, final List<SourceReleases.Push> sources) {
        if (!sources.stream().allMatch(SourceReleases.Push::complete)) {
            throw new SourcesNotReleased(request.name(), sources);
        }
        return sources;
    }
}
