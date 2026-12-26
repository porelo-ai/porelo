package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.model.DefaultNamed;
import org.fuin.porelo.app.model.HostCentral;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/**
 * Settles the repository a task works on, and, for a start that makes something, reserves the task
 * and checks its credentials.
 *
 * <p>The reservation is taken before the credentials are checked, and what takes it back is added
 * to the start's {@link LaunchUndo}, so a start refused afterwards releases it. Exceptions the
 * reservation raises are not caught here: the launch answers them.
 */
final class RepositorySettling implements LaunchStep<ProjectRead, RepositorySettled> {

    /** What the step takes from the launch besides the reservation. */
    interface Ports {

        /**
         * Chooses the repository the task works on.
         *
         * @param project The project.
         * @return The repository.
         * @throws ProjectException When none was named or none of that name exists.
         */
        Repository chosenRepository(Project project);

        /**
         * Says whether this machine hosts the project's checkouts, so a new task starts on
         * central's newest main.
         *
         * @return {@code true} on a host.
         */
        boolean hostPresent();

        /**
         * Says whether the host's central state is taken as holding the newest main.
         *
         * @return {@code true} when nothing of the host's copy is checked.
         */
        boolean centralUpToDate();

        /**
         * Finds where the host keeps a project.
         *
         * @param name The project's name.
         * @return The place, or {@code null} for a project the host does not carry.
         * @throws IOException When the host's record does not read.
         */
        OrganizationProjects.@Nullable Placed placed(String name) throws IOException;

        /**
         * Returns what has the host follow central now.
         *
         * @return The follow.
         */
        CentralFreshness.Follow follow();

        /**
         * Finds the project of the organization that names a repository of {@code default}.
         *
         * @param repository The repository's name.
         * @return What names it, or {@code null}.
         */
        DefaultNamed.@Nullable Named namedIn(String repository);

        /**
         * Returns who is asked whether to take a repository out of {@code default}.
         *
         * @return The offer.
         */
        Offer leaving();

        /**
         * Keeps that the repository leaves {@code default} once the start is through.
         *
         * @param repository The repository's name.
         */
        void leaveDefault(String repository);

        /**
         * Says whether the line about a repository of {@code default} was said already.
         *
         * @return {@code true} when it was.
         */
        boolean namedInDefaultSaid();

        /** Keeps that the line about a repository of {@code default} was said. */
        void namedInDefaultSaying();

        /**
         * Checks the credentials of a new start, saying what refuses it.
         *
         * @param project The project.
         * @param file The project's file.
         * @param repository The repository.
         * @return Why the start is refused, or {@code null} when its credentials are ready.
         * @throws ProjectException When the repository's own settings are refused.
         */
        @Nullable StartRefusal credentialRefusal(Project project, Path file, Repository repository);

        /**
         * Remembers where a project's file is.
         *
         * @param name The project's name.
         * @param file The absolute path of its file.
         */
        void remember(String name, Path file);

        /**
         * Returns the request as it stands, which the key's claim may have changed.
         *
         * @return The request.
         */
        LaunchRequest request();
    }

    /** What reserves the task for a start and takes the reservation back. */
    interface Reserving {

        /**
         * Claims the caller's key and draws the key a start takes from the stock, reserving the
         * name of the key it draws before the draw; the key's release must cover the repository
         * settled here.
         *
         * @param project The project.
         * @param repository The repository the start is settled on.
         * @return Whether it reserved the task's name, as a draw does.
         * @throws IOException When the claim cannot be made.
         */
        boolean claimAndDraw(Project project, Repository repository) throws IOException;

        /**
         * Reserves the task's name.
         *
         * @param project The project.
         * @throws IOException When the reservation cannot be made.
         */
        void reserve(Project project) throws IOException;

        /** Takes back what the claim, the draw and the reservation hold; safe to call twice. */
        void release();
    }

    private final Ports ports;

    private final Reserving reserving;

    private final LaunchUndo undo;

    /**
     * Creates the step.
     *
     * @param ports What it reads of the launch.
     * @param reserving What reserves the task.
     * @param undo Where it adds what takes the reservation back.
     */
    RepositorySettling(final Ports ports, final Reserving reserving, final LaunchUndo undo) {
        this.ports = ports;
        this.reserving = reserving;
        this.undo = undo;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<RepositorySettled> run(final ProjectRead input, final StartNotices notices)
            throws IOException {
        final Project project = input.project();
        final Path projectFile = input.projectFile();
        // After the task name and before the image, the plan and the dry run. Which repository the
        // work is for is the first thing about a task, and finding out later means finding out
        // somewhere else; the name is checked first only because a caller who got both wrong should
        // hear about what they typed before what they left out.
        final Repository repository;
        try {
            repository = ports.chosenRepository(project);
        } catch (ProjectException ex) {
            return refused(StartRefusal.WRONG_USE, String.valueOf(ex.getMessage()));
        }
        if (ports.hostPresent()) {
            // A new task starts on central's newest main: the host follows first, and a copy
            // still behind refuses the start.
            final String behind = centralRefusal(project, repository);
            if (behind != null) {
                return refused(StartRefusal.CENTRAL_BEHIND, behind);
            }
        }
        if (DefaultProject.is(project.name()) && !ports.namedInDefaultSaid()) {
            // Once, however often a refused start is tried again on this launch.
            ports.namedInDefaultSaying();
            sayNamedInDefault(notices, repository.name());
        }

        if (!input.request().dryRun()) {
            // Added before the claim: a claim or a draw that went through is taken back when the
            // reservation after it fails.
            undo.add(reserving::release);
            if (!reserving.claimAndDraw(project, repository)) {
                reserving.reserve(project);
            }
            try {
                final StartRefusal credential =
                        ports.credentialRefusal(project, projectFile, repository);
                if (credential != null) {
                    return new StepOutcome.Refused<>(
                            new StartResult.Refused(credential, java.util.List.of(), false));
                }
            } catch (ProjectException ex) {
                // The repository's own settings, as the dry run refuses them before its preview.
                return refused(StartRefusal.SETTINGS_REFUSED, String.valueOf(ex.getMessage()));
            }
            ports.remember(project.name(), projectFile.toAbsolutePath());
        }
        return new StepOutcome.GoOn<>(
                new RepositorySettled(ports.request(), project, projectFile, repository));
    }

    private static StepOutcome<RepositorySettled> refused(
            final StartRefusal reason, final String line) {
        return new StepOutcome.Refused<>(
                new StartResult.Refused(reason, java.util.List.of(line), false));
    }

    private @Nullable String centralRefusal(final Project project, final Repository repository) {
        if (ports.centralUpToDate()) {
            return null;
        }
        final OrganizationProjects.Placed placed;
        try {
            placed = ports.placed(project.name());
        } catch (IOException ex) {
            return "this host's record of " + project.name() + " does not read: " + ex.getMessage();
        }
        if (placed == null) {
            // Not carried by this host's organization: no copy of central to be behind.
            return null;
        }
        return CentralFreshness.refusal(
                ports.follow(),
                HostCentral.published(),
                project,
                placed,
                repository,
                Instant.now());
    }

    /**
     * Says, once and not as a failure, that a project of the organization names this repository of
     * {@code default} and how it is taken out, and asks a person who can answer.
     */
    private void sayNamedInDefault(final StartNotices notices, final String repository) {
        final DefaultNamed.@Nullable Named named = ports.namedIn(repository);
        if (named == null) {
            return;
        }
        notices.notice(Notice.said("named          " + named.said()));
        notices.flush();
        final Offer leaving = ports.leaving();
        if (!ports.request().dryRun()
                && leaving != Offer.NOBODY
                && leaving.confirm(
                        "'" + named.project() + "' names '" + repository + "'",
                        "Take it out of '"
                                + DefaultProject.NAME
                                + "' once this start is through and no task of it works on"
                                + " it? This start goes on in '"
                                + DefaultProject.NAME
                                + "' either way",
                        "",
                        true)) {
            ports.leaveDefault(repository);
        }
    }
}
