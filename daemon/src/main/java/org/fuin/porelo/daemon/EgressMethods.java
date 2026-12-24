package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.clearanceSocket;
import static org.fuin.porelo.daemon.PoreloDaemon.projectFile;
import static org.fuin.porelo.daemon.PoreloDaemon.subscribe;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.base.AccountOwner;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.egress.EgressControl;
import org.fuin.porelo.app.egress.Reach;
import org.fuin.porelo.app.egress.RunningEgress;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.RunningClearance;
import org.fuin.porelo.clearance.Backlog;
import org.fuin.porelo.clearance.ClearanceService;
import org.fuin.porelo.contracts.daemon.clearance.ClearanceClient;
import org.fuin.porelo.contracts.daemon.clearance.VerdictAnswer;
import org.fuin.porelo.contracts.daemon.clearance.VerdictRequest;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.NoSuchTask;
import org.fuin.porelo.contracts.daemon.egress.DecideAnswer;
import org.fuin.porelo.contracts.daemon.egress.DecideRequest;
import org.fuin.porelo.contracts.daemon.egress.EgressAnswer;
import org.fuin.porelo.contracts.daemon.egress.EgressHost;
import org.fuin.porelo.contracts.daemon.egress.EgressRequest;
import org.fuin.porelo.contracts.daemon.egress.EgressRoutes;
import org.fuin.porelo.contracts.daemon.egress.EgressServer;
import org.fuin.porelo.contracts.daemon.egress.EgressSet;
import org.fuin.porelo.contracts.daemon.egress.NarrowTaskAnswer;
import org.fuin.porelo.contracts.daemon.egress.NarrowTaskRequest;
import org.fuin.porelo.contracts.daemon.egress.NoClearance;
import org.fuin.porelo.contracts.daemon.egress.Operation;
import org.fuin.porelo.contracts.daemon.egress.PromptsAnswer;
import org.fuin.porelo.contracts.daemon.egress.PromptsRequest;
import org.fuin.porelo.contracts.daemon.egress.ReachAnswer;
import org.fuin.porelo.contracts.daemon.egress.ReachRequest;
import org.fuin.porelo.contracts.daemon.egress.ReachRow;
import org.fuin.porelo.contracts.daemon.egress.Scope;
import org.fuin.porelo.contracts.daemon.egress.ScopeRequired;
import org.fuin.porelo.contracts.daemon.egress.SetClearanceAnswer;
import org.fuin.porelo.contracts.daemon.egress.SetClearanceRequest;
import org.fuin.porelo.contracts.daemon.egress.SetEgressAnswer;
import org.fuin.porelo.contracts.daemon.egress.SetEgressRequest;
import org.fuin.porelo.contracts.daemon.egress.SetsAnswer;
import org.fuin.porelo.contracts.daemon.egress.SetsRequest;
import org.fuin.porelo.contracts.daemon.egress.WidenTaskAnswer;
import org.fuin.porelo.contracts.daemon.egress.WidenTaskRequest;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.core.process.SocketClients;
import org.jspecify.annotations.Nullable;

/**
 * Serves egress, the shield and clearance.
 *
 * <p>Every running task already serves its own prompts on its own socket - the watcher's contract
 * Clearance. This is the one socket an interface talks to instead of discovering and connecting to
 * each of them, and it is where lag actually costs something: a prompt expires while a client
 * polls, and the task stays blocked.
 */
final class EgressMethods implements EgressServer {

    private final PoreloContext context;

    private final TaskInventory inventory;

    private EgressMethods(final PoreloContext context, final TaskInventory inventory) {
        this.context = context;
        this.inventory = inventory;
    }

    /**
     * Adds the contract.
     *
     * @param contracts What the socket serves.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     */
    static void add(
            final DaemonContracts contracts,
            final PoreloContext context,
            final TaskInventory inventory) {
        final EgressMethods methods = new EgressMethods(context, inventory);
        contracts.<Operation>add(
                guard ->
                        EgressRoutes.of(
                                methods,
                                operation ->
                                        switch (operation) {
                                            case SETS, REACH -> Allowed.OWNER_OR_TASK;
                                            case DECIDE,
                                                    EGRESS,
                                                    NARROW_TASK,
                                                    PROMPTS,
                                                    SET_CLEARANCE,
                                                    SET_EGRESS,
                                                    WIDEN_TASK ->
                                                    Allowed.OWNER;
                                        },
                                guard));
    }

    @Override
    public SetsAnswer sets(final Call<SetsRequest> call) throws IOException {
        // What a chooser offers. Scanned rather than listed anywhere: a set an operator
        // added is a file they dropped in a directory, and it has to appear without
        // anything being rebuilt.
        final var directory = context.paths().egress().egressSets();
        return SetsAnswer.builder()
                .sets(
                        directory.all().values().stream()
                                .map(
                                        set ->
                                                EgressSet.builder()
                                                        .name(set.name())
                                                        .label(set.label())
                                                        .domains(set.domains())
                                                        .build())
                                .toList())
                .locations(directory.locations().stream().map(Path::toString).toList())
                .build();
    }

    @Override
    public EgressAnswer egress(final Call<EgressRequest> call) throws IOException {
        final EgressRequest request = call.request();
        final Path file = projectFile(request.project(), context);
        final EgressControl egress = new EgressControl(context);
        // Which repository's view of it. A repository's grants are ADDED to the
        // project's, so asking without one answers the project-level set - true of
        // every repository - and asking with one answers that plus what it adds.
        final String repository = given(request.repository());
        // Absent, not empty: an empty agent name is not a request for the default - it
        // is a request for an agent called nothing, which is refused.
        final String named = given(request.agent());
        return EgressAnswer.builder()
                .hosts(hosts(egress.reachable(file, repository, named)))
                // The names only, as the contract has always carried them; now the project's
                // too.
                .refused(List.copyOf(egress.refusals(file, repository, named).keySet()))
                // What a repository's own files in 'default' took away from it.
                .removed(egress.removed(file, repository))
                .build();
    }

    @Override
    public SetEgressAnswer setEgress(final Call<SetEgressRequest> call) throws IOException {
        final SetEgressRequest request = call.request();
        final EgressControl.Effect effect =
                new EgressControl(context)
                        .apply(
                                projectFile(request.project(), context),
                                // Only to be found: what a task may reach is the
                                // project's, whichever repository it works on.
                                given(request.repository()),
                                new EgressControl.Change(
                                        orNone(request.addSets()),
                                        orNone(request.removeSets()),
                                        orNone(request.addDomains()),
                                        orNone(request.removeDomains())),
                                Boolean.TRUE.equals(request.dryRun()));
        if (effect.outcome() == EgressControl.Outcome.BY_HAND) {
            // Porelo changes no project file: the person writes the section, and the
            // message names the file and holds the section.
            throw new Failed(String.valueOf(effect.detail()));
        }
        return SetEgressAnswer.builder()
                .outcome(effect.outcome().name())
                .opens(hosts(effect.opens()))
                .closes(hosts(effect.closes()))
                .cost(orEmpty(effect.cost()))
                .detail(orEmpty(effect.detail()))
                .entry(effect.entry())
                .build();
    }

    @Override
    public NarrowTaskAnswer narrowTask(final Call<NarrowTaskRequest> call) throws IOException {
        // The scope is required here for the same reason it is for widening, and the
        // mistake it prevents is worse in this direction: narrowing only the run when
        // somebody meant the project too leaves the next task starting with the host
        // still open.
        scopeSaid(call);
        final NarrowTaskRequest request = call.request();
        final RunningEgress.Withdrawal taken =
                new RunningEgress(context)
                        .narrow(
                                request.task(),
                                request.domains(),
                                scope(request.scope()),
                                Boolean.TRUE.equals(request.dryRun()));
        return NarrowTaskAnswer.builder()
                .outcome(taken.outcome().name())
                .closes(taken.closes())
                .addresses(taken.addresses())
                .persisted(taken.persisted())
                .detail(orEmpty(taken.detail()))
                .build();
    }

    @Override
    public WidenTaskAnswer widenTask(final Call<WidenTaskRequest> call) throws IOException {
        // The scope is read without a default on purpose: "this run only" and "this run
        // and the project" are different intentions, and a client that did not say
        // which one it meant must not have one chosen for it.
        scopeSaid(call);
        final WidenTaskRequest request = call.request();
        final RunningEgress.Effect effect =
                new RunningEgress(context)
                        .widen(
                                request.task(),
                                request.domains(),
                                scope(request.scope()),
                                Boolean.TRUE.equals(request.dryRun()));
        return WidenTaskAnswer.builder()
                .outcome(effect.outcome().name())
                .opens(effect.opens())
                .persisted(effect.persisted())
                .detail(orEmpty(effect.detail()))
                .build();
    }

    @Override
    public ReachAnswer reach(final Call<ReachRequest> call) throws IOException {
        final Reach reach = new Reach(context);
        final String task = given(call.request().task());
        // A task that is not there is refused: answering the machine's rows for it
        // would claim it holds nothing beyond them.
        final List<Reach.Row> rows =
                task == null
                        ? reach.machine()
                        : reach.of(task).orElseThrow(() -> new NoSuchTask(task));
        return new ReachAnswer(rows.stream().map(EgressMethods::row).toList());
    }

    /** Sets the mode, recording the change as the account's own. */
    @Override
    public SetClearanceAnswer setClearance(final Call<SetClearanceRequest> call)
            throws IOException {
        final SetClearanceRequest request = call.request();
        final RunningClearance.Result result =
                RunningClearance.set(
                        context,
                        request.task(),
                        request.mode(),
                        Boolean.TRUE.equals(request.dryRun()),
                        new PrintWriter(new StringWriter(), true),
                        AccountOwner.current());
        return SetClearanceAnswer.builder()
                .outcome(result.outcome().name())
                .was(result.was())
                .now(result.now())
                .detail(result.detail())
                .build();
    }

    @Override
    public void prompts(
            final Call<PromptsRequest> call, final Answers<? super PromptsAnswer> answers)
            throws IOException {
        final Backlog events = new Backlog(1024);
        final Map<String, Thread> watching = new ConcurrentHashMap<>();
        try {
            while (answers.open()) {
                subscribe(context, inventory, events, watching);
                final Map<String, Object> event =
                        events.poll(
                                PoreloDaemon.promptInterval(context.limits()).toMillis(),
                                TimeUnit.MILLISECONDS);
                if (event != null) {
                    answers.more(prompt(event));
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

    /** Answers a prompt, handing the watcher its caller with the verdict. */
    @Override
    public DecideAnswer decide(final Call<DecideRequest> call) throws IOException {
        final DecideRequest request = call.request();
        final Path clearance = clearanceSocket(context, request.task());
        if (clearance == null) {
            // A task that is not running has no watcher, so there is nobody to tell.
            // Said plainly rather than accepted and dropped: an answer that goes
            // nowhere leaves the operator believing they unblocked something.
            throw new NoClearance(request.task());
        }
        final VerdictAnswer answer;
        try (HttpClient client =
                SocketClients.of(
                        new HttpClient.Settings(clearance, context.limits().call(), null))) {
            answer =
                    new ClearanceClient(client)
                            .verdict(
                                    VerdictRequest.builder()
                                            .key(request.key())
                                            .address(request.address())
                                            // Only an allow sent as true lets anything through.
                                            .allow(Boolean.TRUE.equals(request.allow()))
                                            .by(ClearanceService.by(AccountOwner.current()))
                                            .build(),
                                    Limits.within(context.limits().call()));
        }
        // The watcher's own words for an answer it did not take, a withdrawal of the name
        // among them: dropped, an interface could only say "not taken" without why. One line,
        // escaped, since a client shows it as it stands.
        final String reason = answer.error();
        return DecideAnswer.builder()
                .ok(answer.ok())
                .reason(
                        answer.ok() || reason == null || reason.isBlank()
                                ? null
                                : TerminalText.line(reason.strip()))
                .build();
    }

    /**
     * Refuses a scope sent as "" by its own name, before anything else of the request is read: a
     * scope is never chosen for a caller.
     */
    private static void scopeSaid(final Call<?> call) {
        final String said = call.text("scope");
        if (said != null && said.isEmpty()) {
            throw new ScopeRequired();
        }
    }

    private static RunningEgress.Scope scope(final Scope said) {
        return switch (said) {
            case RUN -> RunningEgress.Scope.RUN;
            case RUN_AND_PROJECT -> RunningEgress.Scope.RUN_AND_PROJECT;
        };
    }

    /** An event of a watcher, as {@link PoreloDaemon#subscribe} hands it on. */
    private static PromptsAnswer prompt(final Map<String, Object> event) {
        return PromptsAnswer.read(event).orThrow();
    }

    /** One row, an absent value left out. */
    private static ReachRow row(final Reach.Row row) {
        return ReachRow.builder()
                .part(row.part().name())
                .subject(row.subject())
                .bound(row.bound())
                .kind(row.kind().name())
                .machine(row.machine())
                .task(row.task())
                .build();
    }

    /** One entry per host, in the order they were granted. */
    private static List<EgressHost> hosts(final Map<String, String> origins) {
        return origins.entrySet().stream()
                .map(
                        entry ->
                                EgressHost.builder()
                                        .host(entry.getKey())
                                        .origin(entry.getValue())
                                        .build())
                .toList();
    }

    private static @Nullable String given(final @Nullable String said) {
        return said == null || said.isEmpty() ? null : said;
    }

    private static List<String> orNone(final @Nullable List<String> names) {
        return names == null ? List.of() : names;
    }

    private static String orEmpty(final @Nullable String text) {
        return text == null ? "" : text;
    }
}
