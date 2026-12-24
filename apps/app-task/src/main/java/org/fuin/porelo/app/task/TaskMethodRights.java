package org.fuin.porelo.app.task;

import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.core.project.McpEndpoint;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * Which methods a task's socket carries: those its project file's section allows, and of the
 * writing ones only those the task's start recorded the right for.
 */
public final class TaskMethodRights {

    /** The method that signs a task's requests to a service. */
    public static final String SIGN_FOR = "SignFor";

    /**
     * The methods the file's signed list alone carries: signing, and which operations of a listed
     * service the task may call.
     */
    public static final Set<String> SIGNED = Set.of(SIGN_FOR, "ToolsGranted");

    /**
     * The methods a task's endpoint may carry beside the reading ones, each only where the task's
     * start recorded its right.
     */
    public static final Set<String> WRITING = EndpointRights.writing();

    private TaskMethodRights() {}

    /**
     * Tells whether a project file's section allows a method: one a task's socket alone carries by
     * its own key, every other by {@code mcp.methods}.
     *
     * @param allowed The section as it reads now.
     * @param method The method, without the interface.
     * @return Whether it does.
     */
    public static boolean fileAllows(final McpEndpoint allowed, final String method) {
        return SIGNED.contains(method)
                ? !allowed.signed().isEmpty()
                : allowed.methods().contains(method);
    }

    /**
     * Tells whether a task's recorded rights carry a method: a writing method only where its start
     * recorded the right, every other one always; a task whose record does not read holds no
     * writing method.
     *
     * @param recorded The parts the task's start recorded, {@code null} when none read; read only
     *     for a writing method.
     * @param method The method, without the interface.
     * @return Whether its rights allow it.
     */
    public static boolean carries(
            final Supplier<@Nullable TaskParts> recorded, final String method) {
        return !WRITING.contains(method) || EndpointRights.carries(recorded.get(), method);
    }
}
