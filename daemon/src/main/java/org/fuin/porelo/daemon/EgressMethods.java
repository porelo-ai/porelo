package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.PoreloDaemon.clearanceSocket;
import static org.fuin.porelo.daemon.PoreloDaemon.projectFile;
import static org.fuin.porelo.daemon.PoreloDaemon.subscribe;
import static org.fuin.porelo.daemon.VarlinkParameters.empty;
import static org.fuin.porelo.daemon.VarlinkParameters.flag;
import static org.fuin.porelo.daemon.VarlinkParameters.strings;
import static org.fuin.porelo.daemon.VarlinkParameters.text;
import static org.fuin.porelo.daemon.WireRows.hosts;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.egress.EgressControl;
import org.fuin.porelo.app.egress.RunningEgress;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.clearance.ClearanceService;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * The daemon's methods for egress, the shield and clearance.
 *
 * <p>One class per area, so a change to one area's methods is a change to its own file; {@link
 * PoreloDaemon} only says which areas there are.
 *
 * <p>Every running task already serves its own prompts on its own socket - the watcher's
 * 'org.fuin.porelo.Clearance1'. This is the one socket an interface talks to instead of discovering
 * and connecting to each of them, and it is where lag actually costs something: a prompt expires
 * while a client polls, and the task stays blocked.
 */
final class EgressMethods {

    private EgressMethods() {}

    /**
     * Returns one row as {@code ReachRow} carries it, an absent value left out.
     *
     * @param row The row.
     * @return Its fields.
     */
    private static Map<String, Object> row(org.fuin.porelo.app.egress.Reach.Row row) {
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("part", row.part().name());
        fields.put("subject", row.subject());
        fields.put("bound", row.bound());
        fields.put("kind", row.kind().name());
        if (row.machine() != null) {
            fields.put("machine", row.machine());
        }
        if (row.task() != null) {
            fields.put("task", row.task());
        }
        return fields;
    }

    /**
     * Registers this area's methods.
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param control The daemon's one task control.
     */
    @SuppressWarnings("unused")
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control) {

        server.method(
                "Sets",
                Allowed.OWNER_OR_TASK,
                (caller, parameters, replies) -> handleSets(context, parameters, replies));

        server.method(
                "Egress",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleEgress(context, parameters, replies));

        server.method(
                "SetEgress",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleSetEgress(context, parameters, replies));

        server.method(
                "NarrowTask",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleNarrowTask(context, parameters, replies));

        server.method(
                "WidenTask",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleWidenTask(context, parameters, replies));

        server.method(
                "Reach",
                Allowed.OWNER_OR_TASK,
                (caller, parameters, replies) -> handleReach(context, parameters, replies));

        server.method(
                "SetClearance",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        handleSetClearance(
                                context,
                                parameters,
                                replies,
                                org.fuin.porelo.app.base.AccountOwner.current()));

        server.method(
                "Prompts",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        handlePrompts(context, inventory, parameters, replies));

        server.method(
                "Decide",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        handleDecide(
                                context,
                                parameters,
                                replies,
                                org.fuin.porelo.app.base.AccountOwner.current()));
    }

    /** Answers {@code Sets}. */
    private static void handleSets(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // What a chooser offers. Scanned rather than listed anywhere: a set an operator
        // added is a file they dropped in a directory, and it has to appear without
        // anything being rebuilt.
        final var directory = context.paths().egress().egressSets();
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put(
                "sets",
                directory.all().values().stream()
                        .map(
                                set ->
                                        Map.<String, Object>of(
                                                "name",
                                                set.name(),
                                                "label",
                                                set.label(),
                                                "domains",
                                                set.domains()))
                        .toList());
        answer.put("locations", directory.locations().stream().map(Path::toString).toList());
        replies.last(answer);
    }

    /** Answers {@code Egress}. */
    private static void handleEgress(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final Path file = projectFile(parameters, context);
        final EgressControl egress = new EgressControl(context);
        // Which repository's view of it. A repository's grants are ADDED to the
        // project's, so asking without one answers the project-level set - true of
        // every repository - and asking with one answers that plus what it adds.
        final String repository = text(parameters, "repository");
        // Absent, not empty: a ?string that was not sent arrives as "" here, and an
        // empty agent name is not a request for the default - it is a request for an
        // agent called nothing, which is refused. Measured over the wire on the first
        // call.
        final String agent = text(parameters, "agent");
        final String named = agent.isEmpty() ? null : agent;
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put(
                "hosts",
                hosts(egress.reachable(file, repository.isEmpty() ? null : repository, named)));
        // The names only, as the contract has always carried them; now the project's
        // too.
        answer.put(
                "refused",
                List.copyOf(
                        egress.refusals(file, repository.isEmpty() ? null : repository, named)
                                .keySet()));
        // What a repository's own files in 'default' took away from it.
        answer.put("removed", egress.removed(file, repository.isEmpty() ? null : repository));
        replies.last(answer);
    }

    /** Answers {@code SetEgress}. */
    private static void handleSetEgress(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final EgressControl.Effect effect =
                new EgressControl(context)
                        .apply(
                                projectFile(parameters, context),
                                // Only to be found: what a task may reach is the
                                // project's, whichever repository it works on.
                                empty(parameters, "repository"),
                                new EgressControl.Change(
                                        strings(parameters, "addSets"),
                                        strings(parameters, "removeSets"),
                                        strings(parameters, "addDomains"),
                                        strings(parameters, "removeDomains")),
                                flag(parameters, "dryRun"));
        if (effect.outcome() == EgressControl.Outcome.BY_HAND) {
            // Porelo changes no project file: the person writes the section, and the
            // message names the file and holds the section.
            throw new VarlinkException(
                    INTERFACE + ".Failed", Map.of("message", String.valueOf(effect.detail())));
        }
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("outcome", effect.outcome().name());
        answer.put("opens", hosts(effect.opens()));
        answer.put("closes", hosts(effect.closes()));
        answer.put("cost", effect.cost() == null ? "" : effect.cost());
        answer.put("detail", effect.detail() == null ? "" : effect.detail());
        if (effect.entry() != null) {
            answer.put("entry", effect.entry());
        }
        replies.last(answer);
    }

    /** Answers {@code NarrowTask}. */
    private static void handleNarrowTask(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // The scope is required here for the same reason it is for widening, and the
        // mistake it prevents is worse in this direction: narrowing only the run when
        // somebody meant the project too leaves the next task starting with the host
        // still open.
        final String scope = text(parameters, "scope");
        if (scope.isEmpty()) {
            throw new VarlinkException(INTERFACE + ".ScopeRequired", Map.of());
        }
        final RunningEgress.Withdrawal taken =
                new RunningEgress(context)
                        .narrow(
                                text(parameters, "task"),
                                strings(parameters, "domains"),
                                "RUN_AND_PROJECT".equalsIgnoreCase(scope)
                                        ? RunningEgress.Scope.RUN_AND_PROJECT
                                        : RunningEgress.Scope.RUN,
                                flag(parameters, "dryRun"));
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("outcome", taken.outcome().name());
        answer.put("closes", taken.closes());
        answer.put("addresses", taken.addresses());
        answer.put("persisted", taken.persisted());
        answer.put("detail", taken.detail() == null ? "" : taken.detail());
        replies.last(answer);
    }

    /** Answers {@code WidenTask}. */
    private static void handleWidenTask(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // The scope is read without a default on purpose: "this run only" and "this run
        // and the project" are different intentions, and a client that did not say
        // which one it meant must not have one chosen for it.
        final String scope = text(parameters, "scope");
        if (scope.isEmpty()) {
            throw new VarlinkException(INTERFACE + ".ScopeRequired", Map.of());
        }
        final RunningEgress.Effect effect =
                new RunningEgress(context)
                        .widen(
                                text(parameters, "task"),
                                strings(parameters, "domains"),
                                "RUN_AND_PROJECT".equalsIgnoreCase(scope)
                                        ? RunningEgress.Scope.RUN_AND_PROJECT
                                        : RunningEgress.Scope.RUN,
                                flag(parameters, "dryRun"));
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("outcome", effect.outcome().name());
        answer.put("opens", effect.opens());
        answer.put("persisted", effect.persisted());
        answer.put("detail", effect.detail() == null ? "" : effect.detail());
        replies.last(answer);
    }

    /** Answers {@code Reach}. */
    private static void handleReach(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String task = text(parameters, "task");
        final org.fuin.porelo.app.egress.Reach reach =
                new org.fuin.porelo.app.egress.Reach(context);
        // A task that is not there is refused: answering the machine's rows for it
        // would claim it holds nothing beyond them.
        final List<org.fuin.porelo.app.egress.Reach.Row> rows =
                task.isEmpty()
                        ? reach.machine()
                        : reach.of(task)
                                .orElseThrow(
                                        () ->
                                                new VarlinkException(
                                                        INTERFACE + ".NoSuchTask",
                                                        Map.of("task", task)));
        replies.last(Map.of("rows", rows.stream().map(EgressMethods::row).toList()));
    }

    /** Answers {@code SetClearance}, recording the change as its caller's. */
    private static void handleSetClearance(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies,
            org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {

        final java.io.StringWriter said = new java.io.StringWriter();
        final org.fuin.porelo.app.task.RunningClearance.Result result =
                org.fuin.porelo.app.task.RunningClearance.set(
                        context,
                        text(parameters, "task"),
                        text(parameters, "mode"),
                        flag(parameters, "dryRun"),
                        new PrintWriter(said, true),
                        caller);
        replies.last(
                Map.of(
                        "outcome",
                        result.outcome().name(),
                        "was",
                        result.was(),
                        "now",
                        result.now(),
                        "detail",
                        result.detail()));
    }

    /** Answers {@code Prompts}. */
    private static void handlePrompts(
            PoreloContext context,
            TaskInventory inventory,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        if (!replies.streaming()) {
            // Answering a stream once would look like it worked and then deliver
            // nothing ever again. The watcher's own Subscribe refuses the same way.
            throw new VarlinkException(INTERFACE + ".StreamRequired", Map.of("method", "Prompts"));
        }
        final org.fuin.porelo.clearance.Backlog events =
                new org.fuin.porelo.clearance.Backlog(1024);
        final Map<String, Thread> watching = new java.util.concurrent.ConcurrentHashMap<>();
        try {
            while (replies.open()) {
                subscribe(context, inventory, events, watching);
                final Map<String, Object> event =
                        events.poll(
                                PoreloDaemon.promptInterval(context.limits()).toMillis(),
                                TimeUnit.MILLISECONDS);
                if (event != null) {
                    replies.more(event);
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            // The client left, so nothing needs these any more. Each subscription is a
            // connection to another process; leaving them open would accumulate one per
            // client that ever watched.
            watching.values().forEach(Thread::interrupt);
        }
    }

    /** Answers {@code Decide}, handing the watcher its caller with the verdict. */
    private static void handleDecide(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies,
            org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {

        final String task = text(parameters, "task");
        final Path clearance = clearanceSocket(context, task);
        if (clearance == null) {
            // A task that is not running has no watcher, so there is nobody to tell.
            // Said plainly rather than accepted and dropped: an answer that goes
            // nowhere leaves the operator believing they unblocked something.
            throw new VarlinkException(INTERFACE + ".NoClearance", Map.of("task", task));
        }
        try (VarlinkClient client = new VarlinkClient(clearance, context.limits())) {
            final Map<String, Object> answer =
                    client.call(
                            ClearanceService.INTERFACE + ".Verdict",
                            Map.of(
                                    "key",
                                    text(parameters, "key"),
                                    "address",
                                    text(parameters, "address"),
                                    "allow",
                                    flag(parameters, "allow"),
                                    "by",
                                    ClearanceService.by(caller)));
            final boolean ok = Boolean.TRUE.equals(answer.get("ok"));
            // The watcher's own words for an answer it did not take, a withdrawal of the name
            // among them: dropped, an interface could only say "not taken" without why. One line,
            // escaped, since a client shows it as it stands.
            final Object error = answer.get("error");
            replies.last(
                    ok || !(error instanceof String reason) || reason.isBlank()
                            ? Map.of("ok", ok)
                            : Map.of(
                                    "ok",
                                    Boolean.FALSE,
                                    "reason",
                                    org.fuin.porelo.app.base.TerminalText.line(reason.strip())));
        }
    }
}
