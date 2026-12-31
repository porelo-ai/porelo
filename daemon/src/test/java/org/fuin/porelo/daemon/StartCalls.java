package org.fuin.porelo.daemon;

import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.OwnPullRequests;
import org.fuin.porelo.app.gate.RunPlaceCheck;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.StartAsked;
import org.fuin.porelo.app.task.StartAsks;
import org.fuin.porelo.contracts.daemon.taskcontrol.CanStartRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.http.Caller;
import org.jspecify.annotations.Nullable;

/**
 * A start's steps as the tests call them with the fields of a call: each call is read as the daemon
 * reads it, into its request record, and a field refused on the way is answered as the daemon
 * answers it, {@code InvalidParameter} naming the field.
 */
final class StartCalls {

    private StartCalls() {}

    private static StartRequest start(final Map<String, Object> fields) {
        return ContractCalls.refusing(
                () -> {
                    StartAsks.refuseGone(fields.keySet());
                    return ContractCalls.read(StartRequest::read, fields);
                });
    }

    private static StartAsked asking(final Map<String, Object> fields) {
        return ContractCalls.refusing(() -> StartAsked.of(start(fields)));
    }

    private static CanStartRequest canStart(final Map<String, Object> fields) {
        return ContractCalls.refusing(
                () -> {
                    StartAsks.refuseGone(fields.keySet());
                    return ContractCalls.read(CanStartRequest::read, fields);
                });
    }

    static LaunchRequest request(
            final Map<String, Object> fields, final PoreloContext context, final Caller caller) {
        final StartRequest start = start(fields);
        return ContractCalls.refusing(
                () ->
                        TaskRequestMapper.request(
                                start, context, TaskRequestMapper.unnamed(start, context), caller));
    }

    static LaunchRequest request(
            final Map<String, Object> fields,
            final PoreloContext context,
            final org.fuin.porelo.app.task.TaskNames.@Nullable Chosen unnamed,
            final Caller caller) {
        return ContractCalls.refusing(
                () -> TaskRequestMapper.request(start(fields), context, unnamed, caller));
    }

    static org.fuin.porelo.app.task.StartCheck.Result canStart(
            final PoreloContext context,
            final Map<String, Object> fields,
            final @Nullable Path projectFile) {
        return ContractCalls.refusing(
                () ->
                        TaskStartMethods.checked(
                                context,
                                canStart(fields),
                                StartAsks.of(canStart(fields)),
                                projectFile));
    }

    static void canStartAt(
            final PoreloContext context, final Map<String, Object> fields, final Path projectFile) {
        ContractCalls.refusing(
                () -> {
                    TaskStartMethods.canStartAt(
                            context, StartAsks.of(canStart(fields)), projectFile);
                    return true;
                });
    }

    static StartParts taken(
            final PoreloContext context,
            final Map<String, Object> fields,
            final Path projectFile,
            final String task,
            final @Nullable String repository) {
        return ContractCalls.refusing(
                () ->
                        RunPlaces.taken(
                                context,
                                StartAsks.of(start(fields)),
                                projectFile,
                                task,
                                repository));
    }

    static StartParts taken(
            final PoreloContext context,
            final Map<String, Object> fields,
            final Path projectFile,
            final String task,
            final @Nullable String repository,
            final RunPlaceCheck.Forges forges,
            final RunPlaceCheck.PullRequestStarts starts) {
        return ContractCalls.refusing(
                () ->
                        RunPlaces.taken(
                                context,
                                StartAsks.of(start(fields)),
                                projectFile,
                                task,
                                repository,
                                forges,
                                starts));
    }

    static StartParts taken(
            final PoreloContext context,
            final Map<String, Object> fields,
            final Path projectFile,
            final String task,
            final @Nullable String repository,
            final RunPlaceCheck.Forges forges,
            final OwnPullRequests own,
            final org.fuin.porelo.app.model.GoesOnIn.Reader pullRequests,
            final RunPlaceCheck.PullRequestStarts starts) {
        return ContractCalls.refusing(
                () ->
                        RunPlaces.taken(
                                context,
                                StartAsks.of(start(fields)),
                                projectFile,
                                task,
                                repository,
                                forges,
                                own,
                                pullRequests,
                                starts));
    }

    static org.fuin.porelo.gate.review.TaskParts.Asked asked(final Map<String, Object> fields) {
        return ContractCalls.refusing(() -> asking(fields).asks().parts());
    }

    static @Nullable String noAgentRefused(final Map<String, Object> fields) {
        return asking(fields).noAgentRefusal();
    }

    static @Nullable String wrongUse(final Map<String, Object> fields) {
        return ContractCalls.refusing(() -> asking(fields).wrongUse());
    }

    static @Nullable String callerKey(final Map<String, Object> fields) {
        return ContractCalls.refusing(() -> asking(fields).callerKeyGiven());
    }

    static @Nullable String certifiedAhead(final Map<String, Object> fields) {
        return start(fields).certifiedAhead();
    }

    static @Nullable String certifiedAheadRefused(final Map<String, Object> fields) {
        return asking(fields).certifiedAheadRefusal();
    }
}
