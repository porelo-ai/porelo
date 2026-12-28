package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.fuin.porelo.app.account.LocalGit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.OnlineStart;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.project.AddressCredential;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.SourceInputs;
import org.fuin.porelo.gate.SubtreeHistory;
import org.jspecify.annotations.Nullable;

/**
 * Finds the sources of the repository a task starts on and checks each, for a start and for the
 * question whether one could.
 *
 * <p>An offline project releases nothing, so none of its sources is asked or recorded.
 */
public final class SourceStart {

    private SourceStart() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * What a start found.
     *
     * @param start The commit the task starts from, or "" where no source is asked.
     * @param checks One for each source; none for a repository without subtrees.
     * @param warnings What a person should know although the start goes on.
     */
    public record Found(String start, List<SourceChecks.Check> checks, List<String> warnings) {

        /** Nothing to ask and nothing to say. */
        static final Found NOTHING = new Found("", List.of(), List.of());

        /** Constructor. */
        public Found {
            checks = List.copyOf(checks);
            warnings = List.copyOf(warnings);
        }
    }

    /**
     * Checks the sources of the commit a task starts from, once its mirror holds it.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param mirror The repository's mirror.
     * @param base The branch the task starts from.
     * @param ref The ref of the mirror that holds it.
     * @param branch The task's branch.
     * @param makesCheckout Whether this start made the checkout from its sources.
     * @return What was found; nothing for a start in a local checkout.
     */
    public static Found of(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final Path mirror,
            final TaskBase base,
            final String ref,
            final String branch,
            final boolean makesCheckout) {
        if (project.securityClass() == SecurityClass.OFFLINE
                || !makesCheckout && WorkTarget.intoCheckout(context, project, repository)) {
            return Found.NOTHING;
        }
        final SubtreeHistory.Reading reading = read(context, mirror, ref);
        final Path checkout = base.checkout();
        // Asked anew: a start never goes on what an earlier question heard.
        return found(
                context,
                project,
                repository,
                reading,
                // What the gate kept is all the start takes, whatever the branch holds by now.
                checkout == null || base.kept()
                        ? null
                        : read(context, checkout, SourceInputs.branch(base.branch())),
                checkout,
                branch,
                CheckParts.UNWRITTEN,
                KeptAnswers.Reading.NONE);
    }

    /**
     * Checks them before anything is made, from what this machine already has: the repository on
     * its disk, else the mirror.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param from The branch asked to start from, or {@code null}.
     * @param landed The landed commit to start on, which the mirror holds, or {@code null}.
     * @param branch The task's branch, or {@code null} while the task has no name.
     * @param kept What the sources answered a moment ago.
     * @return What was found; nothing where neither is there yet, which the start then finds.
     */
    public static Found before(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final @Nullable String from,
            final @Nullable String landed,
            final @Nullable String branch,
            final KeptAnswers.Reading kept) {
        if (WorkTarget.intoCheckout(context, project, repository)) {
            // Approved work comes back into the checkout, and the person pushes each directory on.
            return Found.NOTHING;
        }
        final SubtreeHistory.Reading reading = here(context, project, repository, from, landed);
        if (reading == null) {
            return Found.NOTHING;
        }
        return found(
                context,
                project,
                repository,
                reading,
                null,
                null,
                branch,
                CheckParts.WRITTEN,
                kept);
    }

    /**
     * Says whether a repository is made of subtrees, from what this machine already has of its
     * starting branch. Asks no source.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @return Whether it is; {@code false} where this machine has nothing of it yet.
     */
    static boolean ofSubtrees(
            final PoreloContext context, final Project project, final Repository repository) {
        return madeOfSubtrees(context, project, repository, null);
    }

    /**
     * As {@link #ofSubtrees}, of the starting branch and of a commit its mirror holds.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param commit The commit a task starts from.
     * @return Whether either is.
     */
    static boolean ofSubtreesAt(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final String commit) {
        return madeOfSubtrees(context, project, repository, null)
                || madeOfSubtrees(context, project, repository, commit);
    }

    private static boolean madeOfSubtrees(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final @Nullable String commit) {
        final SubtreeHistory.Reading reading = here(context, project, repository, null, commit);
        return reading != null && !reading.subtrees().isEmpty();
    }

    /** What this machine has of the commit a start is made from; none where it has nothing yet. */
    private static SubtreeHistory.@Nullable Reading here(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final @Nullable String from,
            final @Nullable String landed) {
        if (project.securityClass() == SecurityClass.OFFLINE) {
            return null;
        }
        final String given = repository.upstream();
        final String upstream =
                given != null && given.startsWith("file:///")
                        ? given.substring("file://".length())
                        : given;
        final Path place;
        if (landed == null && upstream != null && SourceInputs.isLocal(upstream)) {
            place = Path.of(upstream);
        } else if (UpstreamProbe.mirrored(context, project, repository)) {
            place = GateSupport.mirror(context, project, repository);
        } else {
            return null;
        }
        final String base = from != null ? from : project.baseBranch();
        return read(
                context,
                place,
                landed != null ? landed : base == null ? "HEAD" : SourceInputs.branch(base));
    }

    private static SubtreeHistory.Reading read(
            final PoreloContext context, final Path place, final String revision) {
        return new SubtreeHistory(context.runner(), place).read(revision);
    }

    private static Found found(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final SubtreeHistory.Reading base,
            final SubtreeHistory.@Nullable Reading checkout,
            final @Nullable Path at,
            final @Nullable String branch,
            final CheckParts lines,
            final KeptAnswers.Reading kept) {
        final List<String> warnings = new ArrayList<>();
        for (final String directory : base.unproven()) {
            warnings.add(
                    "'"
                            + SourceInputs.shown(directory)
                            + "' is named a subtree by a commit git subtree did not make: its"
                            + " changes go to this repository alone");
        }
        if (base.shallow()) {
            warnings.add(
                    "the history here is cut, so a subtree taken before the cut is not seen and its"
                            + " changes go to this repository alone; git fetch --unshallow brings"
                            + " the rest");
        }
        if (base.subtrees().isEmpty() && (checkout == null || checkout.subtrees().isEmpty())) {
            return new Found(base.commit(), List.of(), warnings);
        }
        final List<Path> places = new ArrayList<>();
        if (at != null) {
            places.add(at);
        }
        final Path from = OnlineStart.checkout(context, project, repository);
        if (from != null && !places.contains(from)) {
            // What the person confirmed in the checkout holds for its online tasks too.
            places.add(from);
        }
        places.add(SubtreeSources.place(context, project, repository));
        final List<String> own = new ArrayList<>();
        for (final Path place : places) {
            own.add(place.toString());
            final String origin = origin(context, place);
            if (!origin.isEmpty()) {
                own.add(origin);
            }
        }
        final String upstream = repository.upstream();
        if (upstream != null) {
            own.add(upstream);
        }
        final Function<String, SourceChecks.@Nullable Confirmed> confirmed =
                confirmed(context, places);
        final SourceChecks.Asked asked = new SourceChecks.Asked(base, checkout, own, branch);
        return new Found(
                base.commit(),
                new SourceChecks(
                                SourceChecks.Parts.of(
                                        context, project.name(), repository.name(), confirmed),
                                lines,
                                kept)
                        .of(asked),
                warnings);
    }

    /** The address the person took, for the checkout they start from or else for the repository. */
    private static Function<String, SourceChecks.@Nullable Confirmed> confirmed(
            final PoreloContext context, final List<Path> places) {
        final SubtreeSources sources = new SubtreeSources(context);
        return directory -> {
            for (final Path place : places) {
                final SubtreeSources.Kept kept = sources.kept(place, directory);
                if (kept != null) {
                    return new SourceChecks.Confirmed(kept.address(), kept.branch(), kept.build());
                }
            }
            return null;
        };
    }

    /** Only compared: "" for none and for one whose password cannot be told apart. */
    private static String origin(final PoreloContext context, final Path place) {
        final CommandResult origin =
                context.runner().run(LocalGit.config("remote.origin.url").in(place));
        return origin.successful()
                ? java.util.Objects.requireNonNullElse(
                        AddressCredential.without(origin.standardOutput()), "")
                : "";
    }
}
