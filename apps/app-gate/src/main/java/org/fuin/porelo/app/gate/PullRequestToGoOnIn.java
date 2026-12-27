package org.fuin.porelo.app.gate;

import java.net.URI;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.GoesOnIn;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.review.ForgeInstance;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.PullRequestState;
import org.jspecify.annotations.Nullable;

/**
 * Reads the open pull request a new task goes on in, and refuses one whose branch is not the
 * project's own to go on in. Makes nothing.
 */
public final class PullRequestToGoOnIn implements GoesOnIn.Reader {

    /** Reads a pull request with its source, the read credential lent for the call. */
    @FunctionalInterface
    interface Facts {

        /**
         * Reads it.
         *
         * @param instance The forge instance it is at.
         * @param ref The pull request.
         * @return Its facts with the branch it comes from.
         * @throws PlaceUnreadable When the vault lends nothing or the forge does not answer.
         */
        AdapterForgeReview.Sourced read(ForgeInstance instance, PullRequestRef ref)
                throws PlaceUnreadable;
    }

    /** Reads which branch is a repository's default one, and where the pull request's stands. */
    @FunctionalInterface
    interface DefaultBranch {

        /**
         * Reads it.
         *
         * @param project The project.
         * @param repository The repository.
         * @param upstream Its address.
         * @param beside The pull request's branch.
         * @return Both, or empty when they cannot be read.
         */
        Optional<UpstreamProbe.Heads> of(
                Project project, Repository repository, String upstream, String beside);
    }

    private final RunPlaceCheck.Forges forges;

    private final Facts facts;

    private final DefaultBranch defaults;

    /**
     * Constructor.
     *
     * @param forges This machine's forges, adapters and vault.
     * @param facts Reads a pull request.
     * @param defaults Reads a repository's default branch.
     */
    PullRequestToGoOnIn(
            final RunPlaceCheck.Forges forges, final Facts facts, final DefaultBranch defaults) {
        this.forges = Objects.requireNonNull(forges, "forges");
        this.facts = Objects.requireNonNull(facts, "facts");
        this.defaults = Objects.requireNonNull(defaults, "defaults");
    }

    /**
     * Returns this machine's reader.
     *
     * @param context The machine.
     * @return It.
     */
    public static PullRequestToGoOnIn of(final PoreloContext context) {
        return new PullRequestToGoOnIn(
                RunPlaceCheck.Forges.of(context),
                (instance, ref) ->
                        AdapterForgeReview.of(context, instance.adapter())
                                .sourced(
                                        ref,
                                        MachineTaskRights.lend(
                                                context, instance.need(ref.url(), "read", null))),
                (project, repository, upstream, beside) ->
                        UpstreamProbe.heads(
                                context,
                                GateSupport.credentials(context, project.name(), repository.name()),
                                upstream,
                                beside));
    }

    /**
     * {@inheritDoc}
     *
     * @throws RunPlaceCheck.Refused As for a place, when the forge is not known or cannot be read.
     */
    @Override
    public GoesOnIn read(final Project project, final Repository repository, final String address)
            throws GoesOnIn.Refused {
        final PullRequestRef ref = PullRequestRef.of(URI.create(address));
        final @Nullable String upstream = RunPlaceCheck.upstream(project, repository.name());
        if (upstream == null || !RunPlaceCheck.within(project, upstream, ref)) {
            throw never(ref, "is not one of the repository " + repository.name());
        }
        final ForgeInstance instance =
                RunPlaceCheck.forge(forges, ref.url(), ref.forge(), project.reviews());
        return judged(project, repository, upstream, ref, sourced(instance, ref));
    }

    /**
     * Returns the pull request a new task of {@code default} may change code at, and for an online
     * one the branch its commits go to.
     *
     * @param project The project, in the class the start chose.
     * @param repository The repository, which the pull request is known to be one of.
     * @param ref The pull request.
     * @param instance Its forge.
     * @return Both.
     * @throws GoesOnIn.Refused When an online task's commits cannot go to its branch.
     * @throws RunPlaceCheck.Refused When the forge cannot be read.
     */
    StartParts.Changes changes(
            final Project project,
            final Repository repository,
            final PullRequestRef ref,
            final ForgeInstance instance)
            throws GoesOnIn.Refused {
        final AdapterForgeReview.Sourced found = sourced(instance, ref);
        final WorkTarget.PullRequest from =
                new WorkTarget.PullRequest(
                        ref.url().toString(), found.sourceOwner(), found.branch());
        if (project.securityClass() != SecurityClass.ONLINE) {
            return new StartParts.Changes(from, null);
        }
        final @Nullable String upstream = RunPlaceCheck.upstream(project, repository.name());
        if (upstream == null) {
            throw never(ref, "is at a repository without an address to push to");
        }
        return new StartParts.Changes(from, judged(project, repository, upstream, ref, found));
    }

    private AdapterForgeReview.Sourced sourced(
            final ForgeInstance instance, final PullRequestRef ref) {
        try {
            return facts.read(instance, ref);
        } catch (PlaceUnreadable ex) {
            throw unreadable(ex, ref);
        }
    }

    /** Refuses a pull request whose branch no task's work may go to. */
    private GoesOnIn judged(
            final Project project,
            final Repository repository,
            final String upstream,
            final PullRequestRef ref,
            final AdapterForgeReview.Sourced found)
            throws GoesOnIn.Refused {
        if (found.facts().state() != PullRequestState.OPEN) {
            throw new GoesOnIn.Refused(
                    said(
                            ref,
                            found.facts().state() == PullRequestState.MERGED
                                    ? "is merged"
                                    : "is closed"),
                    true);
        }
        final @Nullable String branch = found.branch();
        final @Nullable String owner = found.sourceOwner();
        if (branch == null || owner == null) {
            throw never(ref, "comes from a branch its forge does not say, or not whose it is");
        }
        if (!owner.equalsIgnoreCase(owner(upstream))) {
            throw never(ref, "comes from a fork, whose branch is not this project's to push to");
        }
        final Optional<UpstreamProbe.Heads> heads =
                defaults.of(project, repository, upstream, branch);
        if (heads.isEmpty()) {
            throw new RunPlaceCheck.Refused(
                    RunPlaceCheck.unreadable(
                            PlaceUnreadable.Reason.UNREACHABLE,
                            "the default branch of "
                                    + repository.name()
                                    + " could not be read at its upstream"));
        }
        if (branch.equals(heads.get().main())) {
            throw never(ref, "comes from '" + branch + "', the repository's default branch");
        }
        final String head = found.facts().head();
        if (!head.equals(heads.get().beside())) {
            throw GoesOnIn.Refused.moved(
                    String.valueOf(
                            new GateException.PullRequestMoved(branch, head, heads.get().beside())
                                    .getMessage()));
        }
        return new GoesOnIn(branch, head);
    }

    /** The owner of a repository: its path at the forge before its own name. */
    private static String owner(final String upstream) {
        final String path = RunPlaceCheck.path(upstream.strip());
        return path.substring(0, Math.max(0, path.lastIndexOf('/')));
    }

    private static GoesOnIn.Refused never(final PullRequestRef ref, final String why) {
        return new GoesOnIn.Refused(said(ref, why), false);
    }

    private static String said(final PullRequestRef ref, final String why) {
        return "no task can go on in the pull request " + ref.url() + ": it " + why;
    }

    private static RunPlaceCheck.Refused unreadable(
            final PlaceUnreadable refused, final PullRequestRef ref) {
        return new RunPlaceCheck.Refused(
                refused.reason() == PlaceUnreadable.Reason.NO_SUCH_PULL_REQUEST
                        ? RunPlaceCheck.Refusal.unavailable(
                                "NoSuchPullRequest",
                                Map.of("url", ref.url().toString()),
                                String.valueOf(refused.getMessage()))
                        : RunPlaceCheck.unreadable(
                                refused.reason(), String.valueOf(refused.getMessage())));
    }
}
