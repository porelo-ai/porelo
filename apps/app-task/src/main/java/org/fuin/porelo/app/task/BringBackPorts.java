package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.function.Supplier;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.task.TaskLaunch.CredentialRefusal;
import org.fuin.porelo.app.task.TaskLaunch.PartsRefused;
import org.fuin.porelo.app.taskstate.HostDirectories.HostDirectoryRefused;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.wire.TaskProfile;
import org.jspecify.annotations.Nullable;

/**
 * What bringing back a task asks of the launch it belongs to: the parts of a start that stay with
 * the launch, because the start of a new task needs them too, and what the launch keeps while it
 * runs. Narrow on purpose: the bring-back never reaches the launch itself.
 */
interface BringBackPorts {

    /**
     * Where the installed agents come from.
     *
     * @return The supplier; each answer is the caller's to close.
     */
    Supplier<InstalledAgents> installedAgents();

    /**
     * Where the start's stages are kept.
     *
     * @return The steps.
     */
    StartSteps steps();

    /**
     * Says whether the key the program starting the task drew names it: then the start is always a
     * new task, never one brought back.
     *
     * @return {@code true} for a drawn key.
     */
    boolean certifiedAhead();

    /**
     * Keeps what a refused credential check recorded, or forgets it.
     *
     * @param refusal What it recorded, or {@code null} for nothing.
     */
    void credentialRefusal(@Nullable CredentialRefusal refusal);

    /**
     * Keeps why the task's directory of this host refused it.
     *
     * @param refusal The refusal.
     */
    void hostDirectoryRefused(HostDirectoryRefused refusal);

    /**
     * Takes the container a task name gives for the task it is of, saying so as a notice.
     *
     * @param project The project.
     * @param notices Where the notice goes.
     * @return The request the start goes on with.
     */
    LaunchRequest adopt(Project project, StartNotices notices);

    /**
     * Returns the container the request's task has in a project.
     *
     * @param project The project.
     * @return The container's name.
     */
    String startContainer(Project project);

    /**
     * Returns the text an attended task's agent takes as its session's first turn.
     *
     * @return The text, or {@code null} for any other start.
     */
    @Nullable String opening();

    /**
     * Says whether a start without a prompt runs an unattended task's agent from its inbox.
     *
     * @param container The task's container.
     * @return {@code true} when it does.
     */
    boolean continuesFromInbox(String container);

    /**
     * Says whether the start runs its agent with nobody attached.
     *
     * @return {@code true} when it does.
     */
    boolean runsUnattended();

    /**
     * Reads the account's holds on starts that apply to this one.
     *
     * @param unattended Whether the start runs its agent with nobody attached: every hold applies
     *     to it, and to an attended start only the host's hold for the reason down.
     * @return The line a refused start says, or {@code null} when nothing is held.
     */
    @Nullable String held(boolean unattended);

    /**
     * Reserves the task's name against another start.
     *
     * @param project The project.
     * @param container The task's container.
     * @param err Where the vault is asked for.
     * @throws IOException When the reservation cannot be written.
     */
    void reserveTask(Project project, String container, PrintWriter err) throws IOException;

    /**
     * Keeps the branch the task was started from.
     *
     * @param base What its record says, or {@code null}.
     */
    void startingBranch(@Nullable TaskBase base);

    /**
     * Gives a task brought back its recorded parts and place, and says what refuses that. A place
     * it moves to is written by {@link #placeMoved}.
     *
     * @param project The project's name.
     * @param container The task's container.
     * @return What refuses it, or {@code null} when it comes back at what it was made at.
     * @throws IOException When its record cannot be read.
     */
    @Nullable String broughtBackAt(String project, String container) throws IOException;

    /**
     * Records the place {@link #broughtBackAt} let the task move to, if any.
     *
     * @param container The task's container.
     * @throws IOException When it cannot be written.
     */
    void placeMoved(String container) throws IOException;

    /**
     * Returns why the start was refused for its parts.
     *
     * @return The refusal, or {@code null} when it was not refused for them.
     */
    @Nullable PartsRefused partsRefused();

    /**
     * Returns what a task's start recorded.
     *
     * @param container The task's container.
     * @return The record, or {@code null} where there is none.
     */
    @Nullable TaskProfile keptProfile(String container);

    /**
     * Checks the credentials of a task brought back: those its record names, or those its project
     * and the start name, and says what refuses it as notices.
     *
     * @param project The project.
     * @param worked The repository it works on, or {@code null} when its project names none.
     * @param profile Its record, or {@code null} where there is none.
     * @param container The task's container.
     * @param reporter Where a refusal is said.
     * @return The reason it was refused, or {@code null} when its credentials are ready.
     * @throws org.fuin.porelo.agent.api.AgentException When its agent cannot be asked.
     * @throws org.fuin.porelo.core.project.ProjectException When its project cannot say.
     */
    @Nullable StartRefusal credentialsRefused(
            Project project,
            @Nullable Repository worked,
            @Nullable TaskProfile profile,
            String container,
            LaunchReporter reporter);

    /**
     * Checks the model credential that serves a task that is up, before its agent is run again in
     * it, and says what refuses it as notices. Nothing else its project names is asked about: the
     * task runs with what it was given.
     *
     * @param profile Its record.
     * @param container The task's container.
     * @param reporter Where a refusal is said.
     * @return The reason it was refused, or {@code null} when its agent may run.
     */
    @Nullable StartRefusal servingCredentialRefused(
            TaskProfile profile, String container, LaunchReporter reporter);

    /**
     * Makes sure podman will run Porelo's hooks.
     *
     * @param notices Where a repair and a refusal are said.
     * @return {@code true} if a task may start.
     */
    boolean hooksReady(StartNotices notices);

    /**
     * Says when a stopped task's recorded repository settings differ from the file now.
     *
     * @param projectFile The project file.
     * @param project The project's name.
     * @param repository The repository it works on.
     * @param notices Where the line goes.
     */
    void settingsMovedOn(
            Path projectFile, String project, Repository repository, StartNotices notices);

    /**
     * Makes a task's mailbox and guide ready.
     *
     * @param project The project.
     * @param container The task's container.
     * @throws IOException When they cannot be made.
     */
    void informed(Project project, String container) throws IOException;

    /**
     * Begins the run of a task brought back at a pull request or at another task's waiting push.
     *
     * @param container The task's container.
     * @param place Its place.
     */
    void beginRun(String container, RunPlace place);

    /**
     * Says why nothing would end a task that ends by itself once nothing of it is held.
     *
     * @return The refusal, or {@code null} when the daemon that ends it answers.
     */
    @Nullable String unwatched();

    /**
     * Moves a task's container to the pinned head of the push its run reads.
     *
     * @param container The task's container.
     * @param place Its place.
     * @return What went wrong, or {@code null} when it is there.
     */
    @Nullable String atPinnedHead(String container, RunPlace place);

    /**
     * Wraps an error writer so the start's steps keep every line printed to it as a refusal.
     *
     * @param err The writer.
     * @return The wrapped writer.
     */
    PrintWriter reporting(PrintWriter err);

    /**
     * Keeps the claim another start holds on the task's name.
     *
     * @param taken The refusal.
     */
    void nameTaken(TaskReservations.ContainerNameTaken taken);

    /**
     * The task this start brings back and no other.
     *
     * @return It as it was checked, or {@code null} for whichever has the request's name.
     */
    @Nullable CheckedTask again();

    /**
     * Returns why a start whose vault cannot be read is refused.
     *
     * @return The reason.
     */
    StartRefusal reservationVaultRefusal();

    /** Releases the reservation of the task's name. */
    void releaseReservation();

    /** Says that the task's container is started again from here on. */
    default void bringsUp() {}
}
