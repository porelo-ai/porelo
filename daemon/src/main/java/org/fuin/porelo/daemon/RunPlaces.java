package org.fuin.porelo.daemon;

import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.OwnPullRequests;
import org.fuin.porelo.app.gate.RunPlaceCheck;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.task.StartAsks;
import org.fuin.porelo.app.task.TaskBranch;
import org.fuin.porelo.contracts.daemon.common.GatePush;
import org.fuin.porelo.contracts.daemon.common.NoPullRequest;
import org.fuin.porelo.contracts.daemon.common.NoSuchPullRequest;
import org.fuin.porelo.contracts.daemon.common.NotTheTasksPush;
import org.fuin.porelo.contracts.daemon.common.Place;
import org.fuin.porelo.contracts.daemon.common.PlaceUnreadable;
import org.fuin.porelo.contracts.daemon.common.UnknownForge;
import org.fuin.porelo.contracts.daemon.common.VaultLocked;
import org.fuin.porelo.contracts.daemon.taskcontrol.ForgeCredentialRefused;
import org.fuin.porelo.contracts.daemon.taskcontrol.ForgeRateLimited;
import org.fuin.porelo.contracts.daemon.taskcontrol.NotACheckout;
import org.fuin.porelo.contracts.daemon.taskcontrol.PageCursorRefused;
import org.fuin.porelo.contracts.daemon.taskcontrol.PullRequestEnded;
import org.fuin.porelo.contracts.daemon.taskcontrol.ReviewKeepsClass;
import org.fuin.porelo.contracts.daemon.taskcontrol.ReviewWorking;
import org.fuin.porelo.contracts.daemon.taskcontrol.SeveralReviews;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRuleBroken;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * Takes the parts and place a Start or CanStart names, and refuses one its task cannot work with,
 * before anything is made: the call's fields read here, checked by {@link RunPlaceCheck} as {@code
 * porelo task start} checks its options.
 */
final class RunPlaces {

    private RunPlaces() {}

    /**
     * Returns what reads the pull request a start goes on in, a forge that cannot be read answered
     * as for a place.
     *
     * @param context The machine.
     * @return The reader, throwing {@link ContractException} for such a forge.
     */
    static org.fuin.porelo.app.model.GoesOnIn.Reader pullRequests(final PoreloContext context) {
        return (project, repository, address) -> {
            try {
                return org.fuin.porelo.app.gate.PullRequestToGoOnIn.of(context)
                        .read(project, repository, address);
            } catch (RunPlaceCheck.Refused refused) {
                throw refusal(refused.refusal());
            }
        };
    }

    /**
     * Returns the parts and place a start names, with the check every start asks.
     *
     * @param context The machine.
     * @param asked What the start asks.
     * @param projectFile The start's project file.
     * @param task The task's name within the project.
     * @param repository The task's repository, or {@code null} when the start names none.
     * @return The parts and place.
     * @throws ContractException As the form below.
     */
    static StartParts taken(
            final PoreloContext context,
            final StartRequest asked,
            final Path projectFile,
            final String task,
            final @Nullable String repository) {
        return taken(context, StartAsks.of(asked), projectFile, task, repository);
    }

    /**
     * Returns the parts and place a start names, with the check every start asks.
     *
     * @param context The machine.
     * @param parameters What the call asks.
     * @param projectFile The start's project file.
     * @param task The task's name within the project.
     * @param repository The task's repository, or {@code null} when the start names none.
     * @return The parts and place.
     * @throws ContractException As {@link #taken(PoreloContext, StartAsks, Path, String, String,
     *     RunPlaceCheck.Forges, RunPlaceCheck.PullRequestStarts)}.
     */
    static StartParts taken(
            final PoreloContext context,
            final StartAsks parameters,
            final Path projectFile,
            final String task,
            final @Nullable String repository) {
        return taken(
                context,
                parameters,
                projectFile,
                task,
                repository,
                RunPlaceCheck.of(context),
                pullRequests(context));
    }

    /**
     * Returns the parts and place a start names, checked against the task it starts.
     *
     * <p>Every refusal stands whether the task runs or not: a task that stops before its launch
     * looks would otherwise start with parts or at a place it was refused. A running task asked for
     * what it may have answers as it does without them.
     *
     * @param context The machine.
     * @param parameters What the call asks.
     * @param projectFile The start's project file.
     * @param task The task's name within the project.
     * @param repository The task's repository, or {@code null} when the start names none.
     * @param forges This machine's forges, adapters and vault, for a pull request's place.
     * @param starts Told of a start at a pull request once its checks passed.
     * @return The parts and place.
     * @throws ContractException {@code InvalidParameter}, {@code StartRuleBroken}, {@code
     *     PlaceUnreadable}, {@code UnknownForge}, {@code NoPullRequest} or {@code NotTheTasksPush}.
     */
    static StartParts taken(
            final PoreloContext context,
            final StartAsks parameters,
            final Path projectFile,
            final String task,
            final @Nullable String repository,
            final RunPlaceCheck.Forges forges,
            final RunPlaceCheck.PullRequestStarts starts) {
        return taken(
                context,
                parameters,
                projectFile,
                task,
                repository,
                new RunPlaceCheck(context, forges, starts),
                pullRequests(context));
    }

    /**
     * Returns the parts and place a start names, a task's own pull request found as given.
     *
     * @param context The machine.
     * @param parameters What the call asks.
     * @param projectFile The start's project file.
     * @param task The task's name within the project.
     * @param repository The task's repository, or {@code null} when the start names none.
     * @param forges This machine's forges, adapters and vault, for a pull request's place.
     * @param own Finds a task's own pull request, open from its branch.
     * @param pullRequests Reads the pull request a start goes on in.
     * @param starts Told of a start at a pull request once its checks passed.
     * @return The parts and place.
     * @throws ContractException As the other forms.
     */
    static StartParts taken(
            final PoreloContext context,
            final StartAsks parameters,
            final Path projectFile,
            final String task,
            final @Nullable String repository,
            final RunPlaceCheck.Forges forges,
            final OwnPullRequests own,
            final org.fuin.porelo.app.model.GoesOnIn.Reader pullRequests,
            final RunPlaceCheck.PullRequestStarts starts) {
        return taken(
                context,
                parameters,
                projectFile,
                task,
                repository,
                new RunPlaceCheck(context, forges, own, starts),
                pullRequests);
    }

    private static StartParts taken(
            final PoreloContext context,
            final StartAsks parameters,
            final Path projectFile,
            final String task,
            final @Nullable String repository,
            final RunPlaceCheck check,
            final org.fuin.porelo.app.model.GoesOnIn.Reader pullRequests) {
        final TaskParts.Asked asked = parameters.parts();
        final RunPlaceCheck.Place place = place(parameters);
        final Once recorded = new Once(() -> recorded(context, projectFile, task));
        // An existing task is checked at the repository and branch it recorded, whatever the call
        // names (the launch refuses a mismatch), never at the ones its parameters would make for
        // a new task. A pull request's address uses neither but to find the task's own.
        final TaskBranch.@Nullable Recorded named =
                place != null && !(place instanceof RunPlaceCheck.Place.PullRequest)
                        ? recorded.get()
                        : null;
        final String placeRepository =
                named != null && named.repository() != null ? named.repository() : repository;
        try {
            return check.taken(
                    projectFile,
                    task,
                    placeRepository,
                    asked,
                    parameters.carriesCredentials(),
                    parameters.clearanceAsked(),
                    place,
                    () -> {
                        final TaskBranch.@Nullable Recorded found = recorded.get();
                        return found != null && found.branch() != null
                                ? found.branch()
                                : branch(
                                        context.projectReader(),
                                        parameters,
                                        projectFile,
                                        task,
                                        placeRepository,
                                        pullRequests);
                    },
                    () -> {
                        final TaskBranch.@Nullable Recorded found = recorded.get();
                        // An existing task without parts that read is never taken for a new one.
                        return found == null
                                ? null
                                : found.parts() != null ? found.parts() : TaskParts.unrecorded();
                    });
        } catch (RunPlaceCheck.Refused refused) {
            throw refusal(refused.refusal());
        }
    }

    /** Looks an existing task up once, and only when asked: it lists the runtime's containers. */
    private static final class Once implements Supplier<TaskBranch.@Nullable Recorded> {

        private final Supplier<TaskBranch.@Nullable Recorded> lookup;

        private boolean asked;

        private TaskBranch.@Nullable Recorded found;

        Once(final Supplier<TaskBranch.@Nullable Recorded> lookup) {
            this.lookup = lookup;
        }

        @Override
        public TaskBranch.@Nullable Recorded get() {
            if (!asked) {
                found = lookup.get();
                asked = true;
            }
            return found;
        }
    }

    /** What an existing task recorded; a lookup that cannot be read refuses the start. */
    private static TaskBranch.@Nullable Recorded recorded(
            final PoreloContext context, final Path projectFile, final String task) {
        try {
            return TaskBranch.recorded(context, projectFile, task);
        } catch (TaskBranch.Unreadable unreadable) {
            final RunPlaceCheck.Refusal refusal =
                    RunPlaceCheck.unreadable(
                            org.fuin.porelo.gate.review.PlaceUnreadable.Reason.UNREACHABLE,
                            String.valueOf(unreadable.getMessage()));
            throw refusal(refusal);
        }
    }

    /** The task's branch as the launch settles it from the same call, or null when it does not. */
    private static @Nullable String branch(
            final ProjectReader projectReader,
            final StartAsks parameters,
            final Path projectFile,
            final String task,
            final @Nullable String repository,
            final org.fuin.porelo.app.model.GoesOnIn.Reader pullRequests) {
        final String goesOnIn;
        try {
            goesOnIn = parameters.goesOnInAsked();
        } catch (BadRequest malformed) {
            // Refused where the start asks for it.
            return null;
        }
        try {
            if (goesOnIn != null) {
                final org.fuin.porelo.core.project.Project project =
                        projectReader.read(projectFile);
                return pullRequests
                        .read(
                                project,
                                org.fuin.porelo.app.model.GateSupport.repository(
                                        project, repository),
                                goesOnIn)
                        .branch();
            }
            return TaskBranch.of(
                    projectReader,
                    projectFile,
                    repository,
                    task,
                    parameters.values(),
                    parameters.branchAsked());
        } catch (ContractException | BadRequest ex) {
            // A forge that is not known or cannot be read, answered as for a place; a member the
            // start refuses too.
            throw ex;
        } catch (RuntimeException | org.fuin.porelo.app.model.GoesOnIn.Refused ex) {
            // Values the launch refuses are refused by it, in its own words.
            return null;
        }
    }

    /** What the check refuses, as the contract's error of that name. */
    static ContractException refusal(final RunPlaceCheck.Refusal refusal) {
        final String error = refusal.error();
        return switch (error) {
            case "InvalidParameter" -> new InvalidParameter(text(refusal, "parameter"));
            case "StartRuleBroken" ->
                    new StartRuleBroken(text(refusal, "rule"), text(refusal, "detail"));
            case "PlaceUnreadable" ->
                    new PlaceUnreadable(text(refusal, "reason"), text(refusal, "detail"));
            case "UnknownForge" -> new UnknownForge(text(refusal, "host"));
            case "NoPullRequest" -> new NoPullRequest(text(refusal, "branch"));
            case "NoSuchPullRequest" -> new NoSuchPullRequest(text(refusal, "url"));
            case "NotACheckout" ->
                    new NotACheckout(text(refusal, "checkout"), text(refusal, "detail"));
            case "ForgeCredentialRefused" ->
                    new ForgeCredentialRefused(text(refusal, "host"), text(refusal, "detail"));
            case "ForgeRateLimited" ->
                    new ForgeRateLimited(
                            text(refusal, "host"),
                            refusal.fields().get("retryAfter") instanceof Long seconds
                                    ? seconds
                                    : null,
                            text(refusal, "detail"));
            case "VaultLocked" -> new VaultLocked();
            case "PageCursorRefused" -> new PageCursorRefused(text(refusal, "detail"));
            case "PullRequestEnded" ->
                    new PullRequestEnded(text(refusal, "url"), text(refusal, "detail"));
            case "ReviewWorking" ->
                    new ReviewWorking(text(refusal, "task"), text(refusal, "detail"));
            case "ReviewKeepsClass" ->
                    new ReviewKeepsClass(
                            text(refusal, "task"),
                            text(refusal, "securityClass"),
                            text(refusal, "detail"));
            case "SeveralReviews" ->
                    new SeveralReviews(
                            text(refusal, "url"),
                            refusal.fields().get("tasks") instanceof java.util.List<?> tasks
                                    ? tasks.stream().map(String::valueOf).toList()
                                    : java.util.List.of(),
                            text(refusal, "detail"));
            case "NotTheTasksPush" -> new NotTheTasksPush(text(refusal, "head"));
            default -> throw new IllegalStateException("no error of the contract: " + error);
        };
    }

    private static String text(final RunPlaceCheck.Refusal refusal, final String parameter) {
        return String.valueOf(refusal.fields().get(parameter));
    }

    /** The pull request's address a start names as its place, or {@code null}. */
    static @Nullable String pullRequestNamed(final StartAsks parameters) {
        final Place given = parameters.placeAsked();
        return given == null ? null : given.pullRequest();
    }

    /** The place as given, with exactly one field set, or {@code null} when none was given. */
    private static RunPlaceCheck.@Nullable Place place(final StartAsks parameters) {
        final Place given = parameters.placeAsked();
        if (given == null) {
            return null;
        }
        final String url = given.pullRequest();
        if (url != null) {
            return new RunPlaceCheck.Place.PullRequest(url);
        }
        if (given.ownPullRequest() != null) {
            return new RunPlaceCheck.Place.OwnPullRequest();
        }
        final GatePush push = Objects.requireNonNull(given.gatePush(), "one is set");
        final String commit = push.commit();
        if (commit != null && !RunPlaceCheck.Place.GatePush.fullCommit(commit)) {
            throw new InvalidParameter("place");
        }
        return new RunPlaceCheck.Place.GatePush(push.repository(), push.name(), commit);
    }
}
