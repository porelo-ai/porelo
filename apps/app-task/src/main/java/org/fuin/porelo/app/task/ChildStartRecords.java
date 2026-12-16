package org.fuin.porelo.app.task;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.ProjectSource;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.wire.TaskProfile;
import org.jspecify.annotations.Nullable;

/**
 * The machine's task records as a child's start and a task's calls read them, each read at the
 * call.
 */
public final class ChildStartRecords implements ChildStartAdmission.Records, TaskCallRules.Tasks {

    private final PoreloContext context;
    private final TaskInventory inventory;

    /**
     * Constructor over the machine and its listing of tasks.
     *
     * @param context The machine.
     * @param inventory Its tasks, as the runtime lists them.
     */
    public ChildStartRecords(final PoreloContext context, final TaskInventory inventory) {
        this.context = context;
        this.inventory = inventory;
    }

    /**
     * Returns a task's record: where the running task keeps it, or else where it is kept across a
     * reboot, before a resume puts it back.
     *
     * @param context The machine.
     * @param container The task's container.
     * @return It, or {@code null} when none reads.
     */
    public static @Nullable TaskProfile profile(
            final PoreloContext context, final String container) {
        final TaskProfile profile =
                TaskProfile.readFrom(context.paths().tasks().containerState(container));
        return profile != null
                ? profile
                : TaskProfile.readFrom(context.paths().tasks().taskRecord(container));
    }

    @Override
    public TaskIdentities.Result lookup(final String task, final @Nullable String project) {
        return new TaskIdentities(context).lookup(task, project);
    }

    @Override
    public @Nullable TaskParts parts(final String task) {
        return EndpointRights.recorded(context, task);
    }

    @Override
    public ChildStartAdmission.@Nullable Made made(final String container) {
        final TaskProfile profile = profile(context, container);
        return profile == null
                ? null
                : new ChildStartAdmission.Made(profile.parent(), profile.agent(), profile.model());
    }

    @Override
    public @Nullable String parentOf(final String container) {
        final TaskProfile profile = profile(context, container);
        return profile == null ? null : profile.parent();
    }

    @Override
    public Set<String> runningChildren(final String caller) {
        final Set<String> children = new HashSet<>();
        for (final TaskInventory.Task task : inventory.tasks()) {
            if (!task.running()) {
                continue;
            }
            final TaskProfile profile =
                    TaskProfile.readFrom(context.paths().tasks().containerState(task.name()));
            if (profile != null
                    && caller.equals(profile.parent())
                    && new TaskIdentities(context).lookup(task.name(), null)
                            instanceof TaskIdentities.Found) {
                children.add(task.name());
            }
        }
        return children;
    }

    @Override
    public boolean reserved(final String project, final String name) throws IOException {
        return new TaskReservations(context).tasks(project).contains(name);
    }

    /**
     * {@inheritDoc}
     *
     * <p>As the launch makes it. A project that cannot be read, or a name too long for one, gets
     * the old spelling here: the start refuses it, and until then it only keys the starts in
     * flight.
     */
    @Override
    public String container(
            final String project, final String name, final @Nullable String shortName) {
        try {
            return TaskRunner.of(context)
                    .containerName(
                            ProjectReader.read(ProjectSource.require(context, project)),
                            name,
                            shortName);
        } catch (ProjectException | IllegalArgumentException unreadable) {
            return ContainerName.contract(project, name);
        }
    }
}
