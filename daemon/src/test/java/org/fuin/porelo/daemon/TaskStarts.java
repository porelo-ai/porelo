package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.ChildStartAdmission;
import org.fuin.porelo.app.task.ChildStartRecords;
import org.fuin.porelo.app.task.TaskCallRules;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.project.McpEndpoint;
import org.jspecify.annotations.Nullable;

/**
 * What a task's socket holds a start and a call naming a task to, asked without a socket: a test
 * hands in what runs an admitted start, which on a socket is the daemon's own.
 */
final class TaskStarts {

    /** What runs a start its admission allowed. */
    @FunctionalInterface
    interface Started {
        void with(Caller caller, StartRequest request, Answers<? super WireRecord> answers)
                throws IOException;
    }

    private final TaskGuard.Rule rule;

    private final TaskCallRules rules;

    /** One for the test's life: it holds the places of the starts running now. */
    TaskStarts(final PoreloContext context) {
        this(context, new StartInputs(StartInputs.Parts.of(OfferedFunctions.ALL)));
    }

    /** As a daemon that refuses these inputs holds it. */
    TaskStarts(final PoreloContext context, final StartInputs inputs) {
        final ChildStartRecords records =
                new ChildStartRecords(context, TaskInventory.deriving(context));
        this.rule = new ChildStartRule(context, new ChildStartAdmission(records), inputs);
        this.rules = new TaskCallRules(records);
    }

    /** Asks a start as the task's socket holds it, by a file that says {@code endpoint}. */
    void start(
            final Caller.Task caller,
            final McpEndpoint endpoint,
            final Map<String, Object> members,
            final @Nullable Answers<? super WireRecord> answers,
            final Started started)
            throws IOException {
        final Answers<? super WireRecord> to = answers == null ? new None() : answers;
        ScopedValue.where(TaskGuard.ALLOWED, endpoint)
                .call(
                        () -> {
                            rule.hold(
                                    caller,
                                    new Asked<>(caller, members, null),
                                    to,
                                    (call, admitted) ->
                                            started.with(
                                                    call.caller(),
                                                    (StartRequest) call.request(),
                                                    admitted));
                            return null;
                        });
    }

    /** Refuses a task that is not the caller's own, as a call naming it is refused. */
    void own(final Caller.Task caller, final String task, final boolean itself) {
        final var refused = rules.own(caller, task, itself);
        if (refused != null) {
            throw TaskRefusals.of(refused);
        }
    }

    private static final class None implements Answers<WireRecord> {
        @Override
        public boolean streaming() {
            return false;
        }

        @Override
        public void more(final WireRecord answer) {
            throw new AssertionError("no answer was expected");
        }

        @Override
        public void last(final WireRecord answer) {}

        @Override
        public boolean open() {
            return true;
        }
    }

    /** A start as it came in, read only when it is asked for. */
    private record Asked<R extends WireRecord>(
            Caller caller, Map<String, Object> members, @Nullable StartRequest settled)
            implements Call<R> {

        @Override
        public org.fuin.porelo.contracts.http.@Nullable TraceContext trace() {
            return null;
        }

        @Override
        @SuppressWarnings("unchecked") // the one call asked here is Start
        public R request() {
            return (R) (settled == null ? StartRequest.read(members).orThrow() : settled);
        }

        @Override
        public Set<String> sent() {
            return members.keySet();
        }

        @Override
        public @Nullable String text(final String member) {
            return members.get(member) instanceof String text ? text : null;
        }

        @Override
        public List<String> unknown() {
            return List.of();
        }

        @Override
        public Call<R> with(final R request) {
            return new Asked<>(caller, members, (StartRequest) request);
        }

        @Override
        public <Q extends WireRecord> Call<Q> as(final Class<Q> type) {
            return new Asked<>(caller, members, settled);
        }

        @Override
        public void afterAnswer(final Runnable action) {
            action.run();
        }
    }
}
