package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.Objects;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.GateAddress;
import org.fuin.porelo.app.gate.GateNaming;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.task.TaskCallRefusal;
import org.fuin.porelo.app.task.TaskCallRules;
import org.fuin.porelo.app.task.TaskCallScope;
import org.fuin.porelo.app.task.TaskPushPlace;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.daemon.gate.NoSuchPush;
import org.fuin.porelo.contracts.daemon.gate.ReviewPageRequest;
import org.fuin.porelo.contracts.daemon.gate.ReviewRequest;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.Handler;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
import org.jspecify.annotations.Nullable;

/**
 * Holds {@code Pending}, {@code Review} and {@code ReviewPage} to the gate push that is the
 * caller's recorded place, as {@link TaskPushPlace} decides: {@code Pending} shows that push's row
 * alone, the other two answer only for that push, at the commit it waits with, and {@code Review}
 * is handed the base the rule checked, by its commit, never the name again.
 */
final class GatePlaceRule {

    private final PoreloContext context;

    /**
     * Constructor.
     *
     * @param context The machine.
     */
    GatePlaceRule(final PoreloContext context) {
        this.context = context;
    }

    /** Holds {@code Pending}. */
    void pending(
            final Caller.Task caller,
            final Call<? extends WireRecord> call,
            final Answers<? super WireRecord> answers,
            final Handler handler)
            throws IOException {
        handler.handle(
                call, TaskAnswerCuts.onlyAt(place(caller, scope(call), call::request), answers));
    }

    /** Holds {@code Review}. */
    void review(
            final Caller.Task caller,
            final Call<? extends WireRecord> call,
            final Answers<? super WireRecord> answers,
            final Handler handler)
            throws IOException {
        atItsPush(
                "Review",
                caller,
                call,
                call::request,
                (push, admitted) -> {
                    // Handed its request as read, its base the commit checked, never the name
                    // again: a ref moved since would read past it.
                    final Call<ReviewRequest> review = call.as(ReviewRequest.class);
                    handler.handle(
                            push.base() == null
                                    ? review
                                    : review.with(
                                            review.request().toBuilder()
                                                    .against(push.base())
                                                    .build()),
                            admitted);
                },
                answers);
    }

    /** Holds {@code ReviewPage}. */
    void reviewPage(
            final Caller.Task caller,
            final Call<? extends WireRecord> call,
            final Answers<? super WireRecord> answers,
            final Handler handler)
            throws IOException {
        atItsPush(
                "ReviewPage",
                caller,
                call,
                // In the order the call itself refuses: its part before a position left out.
                () -> GateAsked.page(call.as(ReviewPageRequest.class)),
                (push, admitted) -> handler.handle(call, admitted),
                answers);
    }

    /** Runs a call the rule admitted to a push. */
    @FunctionalInterface
    private interface Admitted {
        void run(TaskPushPlace.AtPush push, Answers<? super WireRecord> answers) throws IOException;
    }

    private void atItsPush(
            final String name,
            final Caller.Task caller,
            final Call<? extends WireRecord> call,
            final Runnable reading,
            final Admitted admitted,
            final Answers<? super WireRecord> answers)
            throws IOException {
        final TaskCallScope scope = scope(call);
        final RunPlace place = place(caller, scope, reading);
        final GateOpener opener =
                new GateOpener(
                        new GateAddress(scope.project(), scope.upstream(), scope.repository()));
        final TaskPushPlace.AtPush push =
                switch (TaskPushPlace.admit(name, place, scope, opener)) {
                    case TaskPushPlace.Refused refused -> throw TaskRefusals.of(refused.refusal());
                    case TaskPushPlace.AtPush at -> at;
                };
        final GitGate gate = opener.opened();
        try {
            admitted.run(push, TaskAnswerCuts.ofCommit(push.head(), answers));
        } catch (GateException ex) {
            if (gate.waiting(push.name()) == null) {
                throw new NoSuchPush();
            }
            throw ex;
        }
    }

    /** The caller's place as far as the call reaches it, once the call is its own project's. */
    private @Nullable RunPlace place(
            final Caller.Task caller, final TaskCallScope scope, final Runnable reading) {
        final TaskCallRefusal refusal = TaskCallRules.ownProject(caller, scope.project());
        if (refusal != null) {
            throw TaskRefusals.of(refusal);
        }
        // Read before the gate is: a repository or an upstream of another type reads as none in
        // the scope, which names the caller's own place.
        reading.run();
        return TaskPushPlace.place(
                caller, RunPlace.recordedPlace(context, caller.task()), scope.repository());
    }

    /** What the call names, read without its request. */
    private static TaskCallScope scope(final Call<? extends WireRecord> call) {
        return new TaskCallScope(
                TaskGuard.named(call, "task"),
                TaskGuard.named(call, "project"),
                TaskGuard.named(call, "name"),
                TaskGuard.named(call, "against"),
                TaskGuard.named(call, "commit"),
                call.text("repository"),
                call.text("upstream"),
                TaskGuard.named(call, "checkout"));
    }

    /**
     * Opens the caller's gate when the place's rule first asks it, not before: a call naming
     * another push is refused before the project's file or the upstream is read.
     */
    private final class GateOpener implements Supplier<TaskPushPlace.Gate> {

        private final GateNaming named;
        private @Nullable GitGate gate;

        GateOpener(final GateNaming named) {
            this.named = named;
        }

        @Override
        public TaskPushPlace.Gate get() {
            final GitGate opened = GateOpening.gate(named, context);
            gate = opened;
            return pushesOf(opened);
        }

        /** The gate the rule asked, once it admitted the call. */
        GitGate opened() {
            return Objects.requireNonNull(gate, "the rule admits no push unasked");
        }
    }

    /** The caller's gate, as the place's rule asks it. */
    private static TaskPushPlace.Gate pushesOf(final GitGate gate) {
        return new TaskPushPlace.Gate() {
            @Override
            public @Nullable String waiting(final String name) {
                final GitGate.Waiting waiting = gate.waiting(name);
                return waiting == null ? null : waiting.commit();
            }

            @Override
            public String namedBase(final String against) {
                return gate.namedBase(against);
            }

            @Override
            public boolean contains(final String head, final String base) {
                return gate.contains(head, base);
            }
        };
    }
}
