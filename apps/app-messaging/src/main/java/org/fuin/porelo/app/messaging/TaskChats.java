package org.fuin.porelo.app.messaging;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.model.ProjectMembers;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.wire.TaskProfile;
import org.jspecify.annotations.Nullable;

/** Which conversation a task takes part in, and which transport keeps it. */
public final class TaskChats {

    private TaskChats() {}

    /**
     * Returns the conversation a task's start named, from its state and then from its durable
     * record, which a removal takes last.
     *
     * @param context The machine.
     * @param project The task's project, verified by the caller.
     * @param container The task.
     * @return It, or {@code null} for a task started without one, or whose record names none that
     *     reads: such a task takes part in no conversation.
     */
    public static @Nullable Chat of(
            final PoreloContext context, final String project, final String container) {
        TaskProfile profile =
                TaskProfile.readFrom(context.paths().tasks().containerState(container));
        if (profile == null) {
            profile = TaskProfile.readFrom(context.paths().tasks().taskRecord(container));
        }
        final String name = profile == null ? null : profile.conversation();
        if (name == null) {
            return null;
        }
        try {
            return new Chat(project, name);
        } catch (final IllegalArgumentException ex) {
            // Fail closed: a record somebody changed names no conversation, never another's.
            return null;
        }
    }

    /**
     * Returns the transports a project's conversations are kept on: those the project names, else
     * the one installed transport that keeps conversations, so a project without settings of its
     * own has them too.
     *
     * @param project The project.
     * @param installed Reads the installed transports that keep conversations, by name; asked only
     *     when the project names none.
     * @return Their schemes; empty when there is none, or more than one and none is named.
     */
    static List<String> schemes(
            final Project project, final java.util.function.Supplier<List<String>> installed) {
        if (!project.mail().conversations().isEmpty()) {
            return List.copyOf(project.mail().conversations());
        }
        final List<String> found = installed.get();
        return found.size() == 1 ? found : List.of();
    }

    /**
     * Returns what a project says to the transport its conversations are on: nothing for one whose
     * file and host say nothing, where the transport uses this machine's own server.
     *
     * @param context The machine.
     * @param project The project.
     * @param scheme The transport.
     * @return The settings.
     * @throws ProjectMembers.Withheld When what is placed of the project does not read.
     */
    public static Map<String, Object> settings(
            final PoreloContext context, final Project project, final String scheme)
            throws ProjectMembers.Withheld {
        try {
            return ProjectMembers.settings(context, project, scheme);
        } catch (final ProjectMembers.NoConversation ex) {
            return Map.of();
        }
    }

    /**
     * Returns what a project says to the transport to take down what an older start made of its
     * conversation, never refusing a file that still declares settings for it.
     *
     * @param context The machine.
     * @param project The project.
     * @param scheme The transport.
     * @return The settings.
     * @throws ProjectMembers.Withheld When what is placed of the project does not read.
     */
    public static Map<String, Object> leaving(
            final PoreloContext context, final Project project, final String scheme)
            throws ProjectMembers.Withheld {
        try {
            return ProjectMembers.leaving(context, project, scheme);
        } catch (final ProjectMembers.NoConversation ex) {
            return Map.of();
        }
    }

    /**
     * Returns the transports a project's conversations are kept on, on this machine.
     *
     * @param context The machine.
     * @param project The project.
     * @return Their schemes, empty when none keeps them.
     */
    public static List<String> schemes(final PoreloContext context, final Project project) {
        return schemes(
                project,
                () ->
                        installed(
                                context.runner(),
                                TransportDirectory.of(context.paths().messaging()),
                                context.limits()));
    }

    /** Returns the installed transports whose describe says they keep conversations. */
    static List<String> installed(
            final org.fuin.porelo.core.process.CommandRunner runner,
            final TransportDirectory transports,
            final org.fuin.porelo.wire.LimitFactors limits) {
        final List<String> found = new ArrayList<>();
        for (final Map.Entry<String, java.nio.file.Path> each : transports.byName().entrySet()) {
            if (TransportDescription.of(runner, each.getValue(), limits)
                    .takes(TransportConversations.CONVERSATIONS)) {
                found.add(each.getKey());
            }
        }
        return found;
    }
}
