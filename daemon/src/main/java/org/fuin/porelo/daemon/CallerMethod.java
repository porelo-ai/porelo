package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.Map;
import org.fuin.porelo.wire.varlink.Caller;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * A method that is told who makes its call: the few whose answer depends on whether the person or a
 * task asks. Every other method answers the same to each caller its registration lets through.
 */
@FunctionalInterface
interface CallerMethod {

    /**
     * Answers one call.
     *
     * @param parameters The call's parameters.
     * @param replies Where the answer goes.
     * @param caller Who makes the call, as its server established it; never a field of the call.
     * @throws IOException If a reply cannot be sent.
     */
    void call(Map<String, Object> parameters, VarlinkServer.Replies replies, Caller caller)
            throws IOException;

    /**
     * Binds a method to the one caller every call of a server comes from: the person's server
     * answers its owner, a task's socket its task.
     *
     * @param caller The server's caller.
     * @param method The method.
     * @return The method as the server registers it.
     */
    static VarlinkServer.Method bound(final Caller caller, final CallerMethod method) {
        return (parameters, replies) -> method.call(parameters, replies, caller);
    }

    /**
     * Returns the task that makes a call.
     *
     * @param caller The caller.
     * @return Its container name, or {@code null} when the caller is no task.
     */
    static @Nullable String task(final Caller caller) {
        return caller instanceof Caller.Task task ? task.task() : null;
    }
}
