package org.fuin.porelo.app.messaging;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.jspecify.annotations.Nullable;

/** The exact task names used both to hand out a message and to wake its recipient. */
final class TaskRecipients {

    private TaskRecipients() {}

    static boolean names(
            final String container,
            final @Nullable String task,
            final List<String> displays,
            final String to) {
        return !to.isEmpty() && (to.equals(container) || to.equals(task) || displays.contains(to));
    }

    /** The runtime's task containers as the pass on this thread read them once. */
    private static final ThreadLocal<List<org.fuin.porelo.runtime.ContainerSummary>> LISTED =
            new ThreadLocal<>();

    /**
     * Runs work with the task containers read once for every lookup in it: a pass looked each
     * mailbox's task up with a podman call of its own, several times a mailbox.
     *
     * @param listed The containers, as {@code taskCandidates} lists them.
     * @param work The work.
     * @return What it returns.
     */
    static <T> T within(
            final List<org.fuin.porelo.runtime.ContainerSummary> listed,
            final java.util.function.Supplier<T> work) {
        LISTED.set(listed);
        try {
            return work.get();
        } finally {
            LISTED.remove();
        }
    }

    /**
     * Looks a task up as {@link TaskIdentities#lookup(String, String)} does, against the containers
     * the pass on this thread read, when one did.
     *
     * @param context The machine.
     * @param given The container's or the task's name.
     * @param project The project, or {@code null}.
     * @return What was found.
     */
    static TaskIdentities.Result lookup(
            PoreloContext context, String given, @Nullable String project) {
        final List<org.fuin.porelo.runtime.ContainerSummary> listed = LISTED.get();
        final TaskIdentities identities = new TaskIdentities(context);
        return listed == null
                ? identities.lookup(given, project)
                : identities.lookup(given, project, listed);
    }

    static @Nullable TaskIdentity identity(
            PoreloContext context, String container, @Nullable String project) {
        return lookup(context, container, project) instanceof TaskIdentities.Found found
                ? found.identity()
                : null;
    }

    static @Nullable String task(PoreloContext context, String container, String project) {
        final TaskIdentity identity = identity(context, container, project);
        return identity == null ? null : identity.task();
    }

    /** A recorded display wins; an earlier enrollment borrows only an unclaimed derived name. */
    static List<String> displays(
            final @Nullable String task, final String container, final Map<String, String> room) {
        final String recorded = room.get(container);
        if (recorded != null) {
            return List.of(recorded);
        }
        final String derived = TransportLifecycle.agentName(task);
        return derived == null || room.containsValue(derived) ? List.of() : List.of(derived);
    }
}
