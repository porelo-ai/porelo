package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.CallingAccount.account;
import static org.fuin.porelo.daemon.RunningTasks.runningTask;

import java.io.IOException;
import java.util.Base64;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.AgentWake;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.FileNameRefused;
import org.fuin.porelo.contracts.daemon.common.HandedFile;
import org.fuin.porelo.contracts.daemon.common.NoSuchTask;
import org.fuin.porelo.contracts.daemon.taskfiles.FileDiffers;
import org.fuin.porelo.contracts.daemon.taskfiles.FileTooLarge;
import org.fuin.porelo.contracts.daemon.taskfiles.HandIn;
import org.fuin.porelo.contracts.daemon.taskfiles.HandInAnswer;
import org.fuin.porelo.contracts.daemon.taskfiles.HandInFetchedAnswer;
import org.fuin.porelo.contracts.daemon.taskfiles.HandInFetchedRequest;
import org.fuin.porelo.contracts.daemon.taskfiles.HandInInProgress;
import org.fuin.porelo.contracts.daemon.taskfiles.HandInRequest;
import org.fuin.porelo.contracts.daemon.taskfiles.HandInsAnswer;
import org.fuin.porelo.contracts.daemon.taskfiles.HandInsRequest;
import org.fuin.porelo.contracts.daemon.taskfiles.NoSuchFile;
import org.fuin.porelo.contracts.daemon.taskfiles.Operation;
import org.fuin.porelo.contracts.daemon.taskfiles.PartOutOfOrder;
import org.fuin.porelo.contracts.daemon.taskfiles.TakeBackAnswer;
import org.fuin.porelo.contracts.daemon.taskfiles.TakeBackRequest;
import org.fuin.porelo.contracts.daemon.taskfiles.TaskFilesRoutes;
import org.fuin.porelo.contracts.daemon.taskfiles.TaskFilesServer;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.contracts.http.MethodNotFound;
import org.fuin.porelo.core.project.ContainerName;
import org.jspecify.annotations.Nullable;

/** Serves the contract that hands work in to a task and takes it back. */
final class TaskFilesMethods implements TaskFilesServer {

    private final PoreloContext context;

    /**
     * Constructor.
     *
     * @param context The machine.
     */
    TaskFilesMethods(final PoreloContext context) {
        this.context = context;
    }

    /**
     * Adds this contract to a socket's.
     *
     * @param contracts The socket's contracts.
     * @param server What serves it.
     */
    static void add(final DaemonContracts contracts, final TaskFilesMethods server) {
        contracts.<Operation>add(
                guard -> TaskFilesRoutes.of(server, TaskFilesMethods::allowed, guard));
    }

    /** Whom each call answers. */
    private static Allowed allowed(final Operation operation) {
        return switch (operation) {
            case HAND_IN, TAKE_BACK -> Allowed.OWNER;
            case HAND_INS -> Allowed.OWNER_OR_TASK;
            case HAND_IN_FETCHED -> Allowed.TASK;
        };
    }

    @Override
    public HandInAnswer handIn(final Call<HandInRequest> call) {
        final HandInRequest request = call.request();
        // A file for a running task, in parts: a request is one message, so a large file
        // is several calls, and a client on another machine carries bytes, never a
        // path. It reaches the task only whole.
        final HandIns.Progress progress =
                taken(
                        call,
                        request.task(),
                        request.part(),
                        (handIns, task, part) ->
                                handIns.part(
                                        task,
                                        request.name(),
                                        request.bytes(),
                                        request.sha256(),
                                        request.offset(),
                                        part,
                                        account()));
        return HandInAnswer.builder().received(progress.received()).file(placed(progress)).build();
    }

    @Override
    public HandInFetchedAnswer handInFetched(final Call<HandInFetchedRequest> call) {
        // The task is the socket's own: the request has no place to name one.
        if (!(call.caller() instanceof Caller.Task caller)) {
            throw MethodNotFound.of(Operation.HAND_IN_FETCHED);
        }
        final HandInFetchedRequest request = call.request();
        final HandIns.Progress progress =
                taken(
                        call,
                        caller.task(),
                        request.part(),
                        (handIns, task, part) ->
                                handIns.fetchedPart(
                                        task,
                                        request.name(),
                                        request.bytes(),
                                        request.sha256(),
                                        request.offset(),
                                        part,
                                        account(),
                                        request.from()));
        return HandInFetchedAnswer.builder()
                .received(progress.received())
                .file(placed(progress))
                .build();
    }

    private static @Nullable HandedFile placed(final HandIns.Progress progress) {
        final HandIns.HandedFile file = progress.file();
        return file == null ? null : TaskAnswers.handedFile(file);
    }

    /** Takes a decoded part for a running task. */
    @FunctionalInterface
    private interface Taking {
        HandIns.Progress take(HandIns handIns, String task, byte[] part) throws IOException;
    }

    /** What both ways in share: the part, the running task, the refusals and telling its agent. */
    private HandIns.Progress taken(
            final Call<?> call, final String named, final String base64, final Taking taking) {
        final byte[] part = bytes(base64);
        final String task = runningTask(context, named);
        try {
            final HandIns.Progress progress = taking.take(HandIns.of(context), task, part);
            if (progress.file() != null) {
                // Its agent, when it waits at its prompt; otherwise the next message
                // pass tells it.
                call.afterAnswer(() -> new AgentWake(context).announceFiles(task));
            }
            return progress;
        } catch (final HandIns.Refused refused) {
            throw refusal(refused);
        } catch (final IOException ex) {
            throw new Failed(
                    FileFailure.said(
                            "the file cannot be handed into task " + ContainerName.unprefixed(task),
                            ex));
        }
    }

    /** A part's bytes, judged once every member is read: one of another type is named first. */
    private static byte[] bytes(final String part) {
        try {
            return Base64.getDecoder().decode(part);
        } catch (final IllegalArgumentException notBase64) {
            throw new InvalidParameter("part");
        }
    }

    @Override
    public TakeBackAnswer takeBack(final Call<TakeBackRequest> call) {
        final TakeBackRequest request = call.request();
        final String task = runningTask(context, request.task());
        try {
            return TakeBackAnswer.builder()
                    .file(
                            TaskAnswers.handedFile(
                                    HandIns.of(context).takeBack(task, request.name(), account())))
                    .build();
        } catch (final HandIns.Refused refused) {
            throw refusal(refused);
        } catch (final IOException ex) {
            throw new Failed(
                    FileFailure.said(
                            "the file cannot be taken back from task "
                                    + ContainerName.unprefixed(task),
                            ex));
        }
    }

    @Override
    public HandInsAnswer handIns(final Call<HandInsRequest> call) {
        // Answered for a task that is gone too: the record outlives it, which is what
        // it is for.
        final String task = call.request().task();
        if (!ContainerName.isTask(task)) {
            throw new NoSuchTask(task);
        }
        // A parent reading its child's record is not told the addresses the child fetched from.
        final boolean told =
                !(call.caller() instanceof Caller.Task caller) || caller.task().equals(task);
        try {
            return HandInsAnswer.builder()
                    .record(
                            HandIns.of(context).record(task).stream()
                                    .map(entry -> entry(entry, told))
                                    .toList())
                    .build();
        } catch (final IOException ex) {
            throw new Failed(
                    FileFailure.said(
                            "the hand-ins of task "
                                    + ContainerName.unprefixed(task)
                                    + " cannot be read",
                            ex));
        }
    }

    private static HandIn entry(final HandIns.Entry entry, final boolean told) {
        final HandedFile file = TaskAnswers.handedFile(entry.file());
        return HandIn.builder()
                .event(entry.event())
                .file(told ? file : file.toBuilder().from(null).build())
                .build();
    }

    /** What the hand-ins refuse, as the contract's error of that name. */
    private static ContractException refusal(final HandIns.Refused refused) {
        return switch (refused.error()) {
            case "InvalidParameter" -> new InvalidParameter(text(refused, "parameter"));
            case "FileNameRefused" ->
                    new FileNameRefused(text(refused, "name"), text(refused, "reason"));
            case "FileTooLarge" ->
                    new FileTooLarge(number(refused, "bytes"), number(refused, "limit"));
            case "HandInInProgress" ->
                    new HandInInProgress(
                            text(refused, "name"),
                            number(refused, "received"),
                            number(refused, "bytes"));
            case "PartOutOfOrder" ->
                    new PartOutOfOrder(text(refused, "name"), number(refused, "received"));
            case "FileDiffers" ->
                    new FileDiffers(text(refused, "expected"), text(refused, "actual"));
            case "NoSuchFile" -> new NoSuchFile(text(refused, "task"), text(refused, "name"));
            default ->
                    throw new IllegalStateException(
                            "no error of the contract: " + refused.error(), refused);
        };
    }

    private static String text(final HandIns.Refused refused, final String parameter) {
        return String.valueOf(refused.parameters().get(parameter));
    }

    private static long number(final HandIns.Refused refused, final String parameter) {
        if (refused.parameters().get(parameter) instanceof Number number) {
            return number.longValue();
        }
        throw new IllegalStateException(refused.error() + " gives no " + parameter, refused);
    }
}
