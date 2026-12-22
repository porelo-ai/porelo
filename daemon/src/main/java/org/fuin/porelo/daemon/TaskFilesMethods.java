package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.TaskLogMethods.runningTask;
import static org.fuin.porelo.daemon.TaskStartMethods.account;

import java.io.IOException;
import java.util.Base64;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.AgentWake;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.FileNameRefused;
import org.fuin.porelo.contracts.daemon.common.NoSuchTask;
import org.fuin.porelo.contracts.daemon.taskfiles.FileDiffers;
import org.fuin.porelo.contracts.daemon.taskfiles.FileTooLarge;
import org.fuin.porelo.contracts.daemon.taskfiles.HandIn;
import org.fuin.porelo.contracts.daemon.taskfiles.HandInAnswer;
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
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.runtime.ContainerName;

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
        };
    }

    @Override
    public HandInAnswer handIn(final Call<HandInRequest> call) {
        final HandInRequest request = call.request();
        final byte[] part = bytes(request.part());
        // A file for a running task, in parts: a request is one message, so a large file
        // is several calls, and a client on another machine carries bytes, never a
        // path. It reaches the task only whole.
        final String task = runningTask(context, request.task());
        try {
            final HandIns.Progress progress =
                    HandIns.of(context)
                            .part(
                                    task,
                                    request.name(),
                                    request.bytes(),
                                    request.sha256(),
                                    request.offset(),
                                    part,
                                    account());
            final HandInAnswer.Builder answer =
                    HandInAnswer.builder().received(progress.received());
            final HandIns.HandedFile file = progress.file();
            if (file != null) {
                answer.file(TaskAnswers.handedFile(file));
                // Its agent, when it waits at its prompt; otherwise the next message
                // pass tells it.
                call.afterAnswer(() -> new AgentWake(context).announceFiles(task));
            }
            return answer.build();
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
        try {
            return HandInsAnswer.builder()
                    .record(
                            HandIns.of(context).record(task).stream()
                                    .map(TaskFilesMethods::entry)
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

    private static HandIn entry(final HandIns.Entry entry) {
        return HandIn.builder()
                .event(entry.event())
                .file(TaskAnswers.handedFile(entry.file()))
                .build();
    }

    /** What the hand-ins refuse, as the contract's error of that name. */
    private static ContractException refusal(final HandIns.Refused refused) {
        return switch (refused.error()) {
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
