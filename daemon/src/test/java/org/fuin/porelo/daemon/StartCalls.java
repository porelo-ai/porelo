package org.fuin.porelo.daemon;

import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.OwnPullRequests;
import org.fuin.porelo.app.gate.RunPlaceCheck;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.task.CanStartRequest;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.StartRequest;
import org.fuin.porelo.wire.varlink.Caller;
import org.jspecify.annotations.Nullable;

/**
 * A start's steps as the tests call them with the fields of a call: each call is read as the daemon
 * reads it, into its request record, and a field refused on the way is answered as the daemon
 * answers it, {@code InvalidParameter} naming the field.
 */
final class StartCalls {

    private StartCalls() {}

    private interface Step<T> {
        T run();
    }

    private static <T> T judged(final Step<T> step) {
        try {
            return step.run();
        } catch (final BadRequest bad) {
            throw TypedMethods.invalid(bad);
        }
    }

    static LaunchRequest request(
            final Map<String, Object> fields, final PoreloContext context, final Caller caller) {
        return judged(() -> TaskRequestMapper.request(StartRequest.from(fields), context, caller));
    }

    static LaunchRequest request(
            final Map<String, Object> fields,
            final PoreloContext context,
            final org.fuin.porelo.app.task.TaskNames.@Nullable Chosen unnamed,
            final Caller caller) {
        return judged(
                () ->
                        TaskRequestMapper.request(
                                StartRequest.from(fields), context, unnamed, caller));
    }

    static org.fuin.porelo.app.task.StartCheck.Result canStart(
            final PoreloContext context,
            final Map<String, Object> fields,
            final @Nullable Path projectFile) {
        return judged(
                () ->
                        TaskStartMethods.canStart(
                                context, CanStartRequest.from(fields), projectFile));
    }

    static void canStartAt(
            final PoreloContext context, final Map<String, Object> fields, final Path projectFile) {
        judged(
                () -> {
                    TaskStartMethods.canStartAt(context, CanStartRequest.from(fields), projectFile);
                    return null;
                });
    }

    static StartParts taken(
            final PoreloContext context,
            final Map<String, Object> fields,
            final Path projectFile,
            final String task,
            final @Nullable String repository) {
        return judged(
                () ->
                        RunPlaces.taken(
                                context, StartRequest.from(fields), projectFile, task, repository));
    }

    static StartParts taken(
            final PoreloContext context,
            final Map<String, Object> fields,
            final Path projectFile,
            final String task,
            final @Nullable String repository,
            final RunPlaceCheck.Forges forges,
            final RunPlaceCheck.PullRequestStarts starts) {
        return judged(
                () ->
                        RunPlaces.taken(
                                context,
                                StartRequest.from(fields),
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
        return judged(
                () ->
                        RunPlaces.taken(
                                context,
                                StartRequest.from(fields),
                                projectFile,
                                task,
                                repository,
                                forges,
                                own,
                                pullRequests,
                                starts));
    }

    static org.fuin.porelo.gate.review.TaskParts.Asked asked(final Map<String, Object> fields) {
        return judged(() -> RunPlaces.asked(StartRequest.from(fields)));
    }

    static @Nullable String noAgentRefused(final Map<String, Object> fields) {
        return judged(() -> StartRequest.from(fields).noAgentRefusal());
    }

    static @Nullable String callerKey(final Map<String, Object> fields) {
        return judged(() -> StartRequest.from(fields).callerKeyGiven());
    }

    static @Nullable String certifiedAhead(final Map<String, Object> fields) {
        return judged(() -> StartRequest.from(fields).certifiedAheadGiven());
    }

    static @Nullable String certifiedAheadRefused(final Map<String, Object> fields) {
        return judged(() -> StartRequest.from(fields).certifiedAheadRefusal());
    }
}
