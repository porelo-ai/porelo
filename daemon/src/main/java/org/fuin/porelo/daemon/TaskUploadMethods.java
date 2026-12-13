package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.TaskLogMethods.runningTask;
import static org.fuin.porelo.daemon.TaskStartMethods.account;

import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/** Registers and answers the methods that hand work in to a task and take it back. */
final class TaskUploadMethods {

    private TaskUploadMethods() {}

    /** Answers {@code HandIn}. */
    static void handleHandIn(
            PoreloContext context,
            org.fuin.porelo.app.task.HandInRequest request,
            TypedMethods.Malformed malformed,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // A file for a running task, in parts: a reply is one message, so a large file
        // is several calls, and a client on another machine carries bytes, never a
        // path. It reaches the task only whole.
        final String task = runningTask(context, request.task());
        malformed.raise();
        final byte[] part = request.decoded();
        try {
            final org.fuin.porelo.app.model.HandIns.Progress progress =
                    org.fuin.porelo.app.model.HandIns.of(context)
                            .part(
                                    task,
                                    request.name(),
                                    request.bytes(),
                                    request.sha256(),
                                    request.offset(),
                                    part,
                                    account());
            final Map<String, Object> reply = new java.util.LinkedHashMap<>();
            reply.put("received", progress.received());
            if (progress.file() != null) {
                reply.put("file", progress.file().asMap());
            }
            replies.last(reply);
            if (progress.file() != null) {
                // Its agent, when it waits at its prompt; otherwise the next message
                // pass tells it.
                new org.fuin.porelo.app.messaging.AgentWake(context).announceFiles(task);
            }
        } catch (org.fuin.porelo.app.model.HandIns.Refused refused) {
            throw new VarlinkException(INTERFACE + "." + refused.error(), refused.parameters());
        } catch (java.io.IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said(
                                    "the file cannot be handed into task "
                                            + ContainerName.unprefixed(task),
                                    ex)));
        }
    }

    /** Answers {@code TakeBack}. */
    static void handleTakeBack(
            PoreloContext context,
            org.fuin.porelo.app.task.TakeBackRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String task = runningTask(context, request.task());
        try {
            replies.last(
                    Map.of(
                            "file",
                            org.fuin.porelo.app.model.HandIns.of(context)
                                    .takeBack(task, request.name(), account())
                                    .asMap()));
        } catch (org.fuin.porelo.app.model.HandIns.Refused refused) {
            throw new VarlinkException(INTERFACE + "." + refused.error(), refused.parameters());
        } catch (java.io.IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said(
                                    "the file cannot be taken back from task "
                                            + ContainerName.unprefixed(task),
                                    ex)));
        }
    }

    /** Answers {@code HandIns}. */
    static void handleHandIns(
            PoreloContext context,
            org.fuin.porelo.app.task.TaskRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // Answered for a task that is gone too: the record outlives it, which is what
        // it is for.
        final String task = request.task();
        if (!ContainerName.isTask(task)) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        try {
            replies.last(
                    Map.of(
                            "record",
                            org.fuin.porelo.app.model.HandIns.of(context).record(task).stream()
                                    .map(org.fuin.porelo.app.model.HandIns.Entry::asMap)
                                    .toList()));
        } catch (java.io.IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said(
                                    "the hand-ins of task "
                                            + ContainerName.unprefixed(task)
                                            + " cannot be read",
                                    ex)));
        }
    }

    /** Registers this part's methods. */
    static void register(VarlinkServer server, PoreloContext context) {
        TypedMethods.registerDeferring(
                server,
                TaskRequests.HAND_IN,
                org.fuin.porelo.app.task.HandInRequest::malformed,
                Allowed.OWNER,
                (caller, request, malformed, replies) ->
                        handleHandIn(context, request, malformed, replies));

        TypedMethods.register(
                server,
                TaskRequests.TAKE_BACK,
                Allowed.OWNER,
                (caller, request, replies) -> handleTakeBack(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.HAND_INS,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleHandIns(context, request, replies));
    }
}
