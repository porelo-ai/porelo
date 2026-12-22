package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.fuin.porelo.app.task.TaskCallRefusal;
import org.fuin.porelo.app.task.TaskCallRules;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.Guard;
import org.fuin.porelo.contracts.http.Handler;
import org.fuin.porelo.contracts.http.MethodNotFound;
import org.fuin.porelo.contracts.http.OperationRoutes;
import org.fuin.porelo.core.project.McpEndpoint;
import org.jspecify.annotations.Nullable;

/**
 * What one task's socket holds its callers to, around every call of every contract it serves: only
 * a call the project's file and the task's recorded rights carry, only the task's own reach, and
 * only answers cut to it.
 *
 * <p>A call the socket does not carry is answered as one that does not exist, on its admission by
 * the cut and once more here, on the file's section this call then keeps to its end: a file that
 * changed between the two looks no different.
 *
 * <p>The rules read what a call names before its request is read, so that a task naming another's
 * work is refused for that and never told which of its fields was malformed.
 */
final class TaskGuard implements DaemonContracts.Rules {

    /** What the file allowed when a call came in, read once and kept for the call's length. */
    static final ScopedValue<McpEndpoint> ALLOWED = ScopedValue.newInstance();

    /** Tells which calls the socket carries for its task. */
    @FunctionalInterface
    interface Carried {

        /**
         * Tells whether a call is carried.
         *
         * @param task The task.
         * @param endpoint The file's section as it reads now.
         * @param operation The call.
         * @return Whether the file allows it and the task's recorded rights hold it.
         */
        boolean carries(Caller.Task task, McpEndpoint endpoint, ContractOperation operation);
    }

    /** Runs a call the rule admitted, or refuses it by throwing. */
    @FunctionalInterface
    interface Rule {

        /**
         * Holds a call.
         *
         * @param task The task its socket established for the call.
         * @param call The call, not read yet.
         * @param answers Where its answers go.
         * @param handler What runs it.
         * @throws IOException If the caller is gone.
         */
        void hold(
                Caller.Task task,
                Call<? extends WireRecord> call,
                Answers<? super WireRecord> answers,
                Handler handler)
                throws IOException;
    }

    /**
     * Cuts the answers of a call to what its task may see. What the task's records say is read
     * again at every answer, never once for the call: a stream outlives a record, and one that is
     * missing or cannot be read takes the narrower cut.
     */
    @FunctionalInterface
    interface Cut {

        /**
         * Returns the answers to run a call with.
         *
         * @param task The task.
         * @param answers Where the cut answers go.
         * @return They.
         */
        Answers<? super WireRecord> of(Caller.Task task, Answers<? super WireRecord> answers);
    }

    private final Caller.Task task;

    private final Supplier<McpEndpoint> endpoint;

    private final Carried carried;

    private final TaskCallRules rules;

    /** The calls with a rule of their own, by name. */
    private final Map<String, Rule> own;

    /** The calls whose answers name others' work, by name. */
    private final Map<String, Cut> cuts;

    /**
     * Constructor.
     *
     * @param task The socket's task.
     * @param endpoint The file's section as it reads now.
     * @param carried Which calls the socket carries.
     * @param rules Which task and project a call may name.
     * @param own The calls with a rule of their own, by name: each holds the call wholly.
     * @param cuts The calls whose answers are cut to the task, by name.
     */
    TaskGuard(
            final Caller.Task task,
            final Supplier<McpEndpoint> endpoint,
            final Carried carried,
            final TaskCallRules rules,
            final Map<String, Rule> own,
            final Map<String, Cut> cuts) {
        this.task = task;
        this.endpoint = endpoint;
        this.carried = carried;
        this.rules = rules;
        this.own = Map.copyOf(own);
        this.cuts = Map.copyOf(cuts);
    }

    @Override
    public <O extends Enum<O> & ContractOperation> OperationRoutes<O> cut(
            final OperationRoutes<O> routes) {
        final Map<String, ContractRoutes.Route> all =
                routes.routes().stream()
                        .collect(
                                Collectors.toUnmodifiableMap(
                                        route -> route.operation().call(), route -> route));
        final Map<String, O> operations = operations(routes);
        return routes.only(
                () -> {
                    final McpEndpoint now = endpoint.get();
                    return operations.entrySet().stream()
                            .filter(
                                    each ->
                                            Objects.requireNonNull(all.get(each.getKey()))
                                                            .allowed()
                                                            .admits(task)
                                                    && carried.carries(task, now, each.getValue()))
                            .map(Map.Entry::getValue)
                            .collect(Collectors.toUnmodifiableSet());
                });
    }

    @SuppressWarnings("unchecked") // a contract's routes hold its own operations alone
    private static <O extends Enum<O> & ContractOperation> Map<String, O> operations(
            final OperationRoutes<O> routes) {
        return routes.routes().stream()
                .map(route -> (O) route.operation())
                .collect(Collectors.toUnmodifiableMap(ContractOperation::call, each -> each));
    }

    @Override
    public <O extends Enum<O> & ContractOperation> Guard<O> guard() {
        return this::around;
    }

    private void around(
            final ContractOperation operation,
            final Call<? extends WireRecord> call,
            final Answers<? super WireRecord> answers,
            final Handler handler)
            throws IOException {
        // The caller this call was handed, never the one the socket was made for.
        if (!(call.caller() instanceof Caller.Task caller)) {
            throw MethodNotFound.of(operation);
        }
        final McpEndpoint now = endpoint.get();
        if (!carried.carries(caller, now, operation)) {
            throw MethodNotFound.of(operation);
        }
        try {
            ScopedValue.where(ALLOWED, now)
                    .call(
                            () -> {
                                admitted(operation, caller, call, answers, handler);
                                return null;
                            });
        } catch (ContractException ex) {
            // A refusal is told the task as an answer is: without the person's sources.
            throw hidden(ex);
        }
    }

    /** Holds a call the socket carries to its rule, where the section it was let in by is bound. */
    private void admitted(
            final ContractOperation operation,
            final Caller.Task caller,
            final Call<? extends WireRecord> call,
            final Answers<? super WireRecord> answers,
            final Handler handler)
            throws IOException {
        final Answers<? super WireRecord> hidden = new HiddenAnswers(answers);
        final Cut cut = cuts.get(operation.call());
        final Answers<? super WireRecord> shown = cut == null ? hidden : cut.of(caller, hidden);
        final Rule rule = own.get(operation.call());
        if (rule == null) {
            held(operation, caller, call);
            handler.handle(call, shown);
        } else {
            rule.hold(caller, call, shown, handler);
        }
    }

    /** Returns a refusal without the addresses of the person's sources, wherever they stand. */
    private static ContractException hidden(final ContractException refusal) {
        final Map<String, Object> parameters = SourceAddresses.hidden(refusal.parameters());
        if (parameters.equals(refusal.parameters())) {
            return refusal;
        }
        final ContractException told =
                new ContractException(refusal.error(), refusal.status(), parameters);
        told.initCause(refusal);
        return told;
    }

    /** Refuses a call that names a task or a project that is not the caller's. */
    private void held(
            final ContractOperation operation,
            final Caller.Task caller,
            final Call<? extends WireRecord> call) {
        final String name = operation.call();
        if (TaskRightsPolicy.HELD.contains(name)
                || "Ecosystems".equals(name) && !named(call, "checkout").isEmpty()) {
            throw TaskRefusals.of(TaskCallRules.heldWhole(caller));
        }
        if (operation.members().contains("task")) {
            // A stop takes its children alone; any other call naming a task, the caller too.
            refuse(rules.own(caller, named(call, "task"), !"Stop".equals(name)));
        }
        if (operation.members().contains("project")
                && !TaskRightsPolicy.ANY_PROJECT.contains(name)) {
            refuse(TaskCallRules.ownProject(caller, named(call, "project")));
        }
    }

    /**
     * Reads what a call names, without reading its request.
     *
     * @param call The call.
     * @param member The member.
     * @return Its text, {@code ""} when the call sent none or one of another type.
     */
    static String named(final Call<? extends WireRecord> call, final String member) {
        final String text = call.text(member);
        return text == null ? "" : text;
    }

    private static void refuse(final @Nullable TaskCallRefusal refusal) {
        if (refusal != null) {
            throw TaskRefusals.of(refusal);
        }
    }

    /**
     * Sends every answer without the addresses of the person's sources, wherever in it they stand:
     * the whole document is walked, so that a member added to a contract is covered as well.
     *
     * @param answers Where they go.
     */
    private record HiddenAnswers(Answers<? super WireRecord> answers)
            implements Answers<WireRecord> {

        @Override
        public boolean streaming() {
            return answers.streaming();
        }

        @Override
        public void more(final WireRecord answer) throws IOException {
            answers.more(new Walked(SourceAddresses.hidden(answer.toDocument())));
        }

        @Override
        public void last(final WireRecord answer) throws IOException {
            answers.last(new Walked(SourceAddresses.hidden(answer.toDocument())));
        }

        @Override
        public boolean open() {
            return answers.open();
        }
    }

    /**
     * An answer's document after the walk.
     *
     * @param toDocument The document.
     */
    private record Walked(Map<String, @Nullable Object> toDocument) implements WireRecord {

        /** Names no value: it is an answer. */
        @Override
        public String toString() {
            return "Walked";
        }
    }
}
