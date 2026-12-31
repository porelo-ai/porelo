package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Enrolls the task in the project's conversations and records, in its state directory, who started
 * it, where it runs and what it reads.
 *
 * <p>What it makes is recorded where today's clean-up reads it: that the start began to enroll
 * before the conversations are asked, that the task is enrolled once they answered, and that its
 * caller key was made. The two refusals after the task's state exists are cleaned up here, as the
 * start did, since nothing else ends them.
 */
final class Enrolling implements LaunchStep<EnrollingAsked, Enrolled> {

    /**
     * Why the conversations did not take the task in.
     *
     * @param vaultNeeded Whether the vault could not lend what a transport borrows.
     * @param detail The line a person reads.
     * @param beingTakenOut Whether a part of the installation the conversation needs is being taken
     *     out.
     */
    record Unreachable(boolean vaultNeeded, String detail, boolean beingTakenOut) {

        /**
         * Why, where no part of the installation is being taken out.
         *
         * @param vaultNeeded Whether the vault could not lend what a transport borrows.
         * @param detail The line a person reads.
         */
        Unreachable(final boolean vaultNeeded, final String detail) {
            this(vaultNeeded, detail, false);
        }
    }

    /**
     * What reading the project's repositories came to.
     *
     * @param secretsRefused Whether the secret check refused what it read.
     * @param readable The repositories that could be read.
     * @param unanswered Whether each one with an address was left out because its host did not
     *     answer: a start without a network comes up all the same.
     */
    record Reading(boolean secretsRefused, List<String> readable, boolean unanswered) {}

    /** What the step takes from the launch and from the machine. */
    interface Ports {

        /** Keeps that the start began to enroll, before the conversations are asked. */
        void enrolling();

        /**
         * Takes the task into the project's conversations.
         *
         * @param project The project.
         * @param container The task's container name.
         * @param agent The agent's name, or {@code null}.
         * @return Why it was not taken in, or {@code null} when it was.
         */
        @Nullable Unreachable enroll(
                Project project,
                String container,
                @Nullable String conversation,
                @Nullable String agent);

        /**
         * Keeps the project the task was taken into.
         *
         * @param project The project.
         * @param inConversations Whether the task has an account at the transport to retire.
         */
        void enrolledIn(Project project, boolean inConversations);

        /** Keeps that the caller key's claim was made good. */
        void callerKeyMade();

        /**
         * Keeps the place the task's run was recorded with.
         *
         * @param place The place, or {@code null} for none.
         */
        void recordedPlace(@Nullable RunPlace place);

        /**
         * Records the branch the task starts from, in its state and for its gate.
         *
         * @param state The task's state directory.
         * @param workspace The task's workspace.
         * @throws IOException When it cannot be written.
         */
        void recordStartingBranch(Path state, TaskWorkspace workspace) throws IOException;

        /**
         * Reads the repositories the task reads into its directory.
         *
         * @param project The project.
         * @param repository The repository the task works on.
         * @param container The task's container name.
         * @param readOnly Whether the task reads its one repository only.
         * @return What was read.
         * @throws IOException When it cannot be read.
         */
        Reading read(Project project, Repository repository, String container, boolean readOnly)
                throws IOException;

        /**
         * Says how the start ended and takes back what it made.
         *
         * @param refused The refusal.
         * @return It, for the start to end with.
         */
        StartResult cleanedUpAfter(StartResult.Refused refused);
    }

    private final PoreloContext context;

    private final StartSteps steps;

    private final AgentSelection agentSelection;

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param context Where the task's state is kept.
     * @param steps Where the start's progress is kept.
     * @param agentSelection The launch's agent choice.
     * @param ports What it takes from the launch and from the machine.
     */
    Enrolling(
            final PoreloContext context,
            final StartSteps steps,
            final AgentSelection agentSelection,
            final Ports ports) {
        this.context = context;
        this.steps = steps;
        this.agentSelection = agentSelection;
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<Enrolled> run(final EnrollingAsked input, final StartNotices notices)
            throws IOException {
        final RepositorySettled settled = input.open().settled();
        final LaunchRequest request = settled.request();
        final Project project = settled.project();
        final String container = input.container();
        final TaskWorkspace workspace = input.workspace();
        final InstalledAgent selected = agentSelection.select(input.open().agents());

        // Into the project's conversations before anything exists, and after every other
        // refusal: a task whose messages reach nobody is refused here, as a credential nobody
        // can reach is - and enrolled earlier, a start refused afterwards for something else
        // left its account at the transport with nothing to retire it. A task that reads
        // another task's work takes part in none, by the parts this start names: its record
        // is written only below.
        ports.enrolling();
        final Unreachable unreachable =
                ports.enroll(
                        project,
                        container,
                        request.conversation(),
                        selected == null ? null : selected.definition().name());
        if (unreachable != null) {
            return new StepOutcome.Refused<>(
                    new StartResult.Refused(
                            unreachable.vaultNeeded()
                                    ? StartRefusal.VAULT_NEEDED
                                    : unreachable.beingTakenOut()
                                            ? StartRefusal.CONVERSATION_BEING_TAKEN_OUT
                                            : StartRefusal.CONVERSATIONS_UNREACHABLE,
                            List.of(unreachable.detail()),
                            true));
        }
        ports.enrolledIn(
                project, request.conversation() != null && !ReviewerStart.reviewing(input.parts()));

        // The state directory has to exist before anything writes into it. start() also creates
        // it, but the credential proxy needs it first: it writes its socket, its token and its
        // pid there, and it has to be listening before the container exists.
        final Path state = context.paths().tasks().containerState(container);
        Directories.create(state);
        // First, so a start that fails from here on is still found by its caller's key.
        TaskInventory.writeCallerKey(state, input.callerKey());
        TaskInventory.writeReadableName(state, input.readable());
        final CallerKeyClaims.Held claimed = input.callerKeyClaim();
        if (claimed != null) {
            claimed.made();
            ports.callerKeyMade();
        }
        // Beside the key: a task with a gate works at a push, one without has no place at all.
        final RunPlace place =
                request.gatedAtStart()
                        ? input.runPlace() != null
                                ? input.runPlace()
                                : new RunPlace(
                                        input.parts(),
                                        RunPlace.otherThanOwn(
                                                project.name(),
                                                input.workedOn() == null
                                                        ? null
                                                        : input.workedOn().name()),
                                        request.task())
                        : null;
        ports.recordedPlace(place);
        RunPlace.record(context, container, place, input.parts());
        WorkTarget.forget(context, container);
        if (workspace != null) {
            ports.recordStartingBranch(state, workspace);
        }
        steps.recordIn(state);
        if (request.reads()) {
            // Written by the host before the container exists, which mounts it read only: once
            // enrolled, so a start refused here is ended as every other refused start is. A
            // task made read only is given its one repository the same way, into a directory
            // of its own kind. One that reads them all reads those this machine carries.
            steps.started(StartStep.Step.WORKSPACE);
            final Repository repository = settled.repository();
            final Reading reading = ports.read(project, repository, container, request.readOnly());
            if (reading.secretsRefused()) {
                // The check said what it found.
                return new StepOutcome.Ended<>(
                        ports.cleanedUpAfter(
                                new StartResult.Refused(
                                        StartRefusal.SECRETS_FOUND, List.of(), false)));
            }
            if (reading.readable().isEmpty() && !reading.unanswered()) {
                return new StepOutcome.Ended<>(
                        ports.cleanedUpAfter(
                                new StartResult.Refused(
                                        StartRefusal.NOTHING_TO_READ,
                                        List.of(
                                                TaskLaunch.nothingToRead(
                                                        request.readOnly(),
                                                        repository.name(),
                                                        project.name())),
                                        true)));
            }
        }
        steps.started(StartStep.Step.IMAGE);
        return new StepOutcome.GoOn<>(new Enrolled(selected));
    }
}
