package org.fuin.porelo.app.egress;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.AccountOwner;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.Teardown;
import org.fuin.porelo.clearance.Blocked;
import org.fuin.porelo.clearance.ClearanceException;
import org.fuin.porelo.clearance.ClearanceHub;
import org.fuin.porelo.clearance.ClearanceJournal;
import org.fuin.porelo.clearance.ClearancePrompt;
import org.fuin.porelo.clearance.ClearanceRequest;
import org.fuin.porelo.clearance.ClearanceService;
import org.fuin.porelo.clearance.Decision;
import org.fuin.porelo.clearance.DesktopPrompt;
import org.fuin.porelo.clearance.Verdict;
import org.fuin.porelo.shield.BlockedConnection;
import org.fuin.porelo.shield.NftRuleset;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Watches a container's blocked connections and asks the operator about each new destination.
 *
 * <p><strong>This runs on the host, not inside the container's namespaces, and that split is
 * forced.</strong> Reading NFLOG needs {@code CAP_NET_ADMIN} in the container's network namespace,
 * which means entering the operator's user namespace through {@code podman unshare}. Inside that
 * namespace the process believes it is uid 0, and dbus-java's EXTERNAL authentication sends that
 * uid to the session bus - which sees the real uid and refuses. So the reader runs in the namespace
 * and reports events as line JSON, and the part that talks to the operator stays out here where it
 * can authenticate.
 *
 * <p>An allow is added to the live nftables set, so the agent's next attempt succeeds. Reloading
 * the ruleset instead would drop conntrack state and kill every connection it already had open.
 *
 * <p>The two halves talk HTTP over a Unix socket rather than a pipe. A pipe has exactly one reader,
 * and these events are interesting to more than one thing: the prompt, a terminal watching along,
 * later a GUI. {@code Subscribe} exists for those, and it is why the transport is a protocol rather
 * than a stream of lines.
 */
@Command(
        name = "watch",
        mixinStandardHelpOptions = true,
        description = "Prompts for each blocked connection and allows the ones you approve.")
public class ShieldWatchCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** Why no watcher runs over a runtime that tells no process of its tasks. */
    private static final String NO_PROCESSES =
            org.fuin.porelo.app.base.RuntimeRole.PROCESSES.refusal("a clearance watcher");

    /** The machine, whose event log each decision goes to. */
    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Option(
            names = "--project",
            paramLabel = "<name>",
            required = true,
            description = "Project name, shown in the prompt.")
    private String project;

    @Option(
            names = "--task",
            paramLabel = "<name>",
            description = "Task name, shown in the prompt beside the project.")
    private String task = "";

    @Option(
            names = org.fuin.porelo.shield.TaskEntry.PID,
            paramLabel = "<n>",
            required = true,
            description = "Host process id of the container's init process.")
    private long containerPid;

    @Option(
            names = org.fuin.porelo.shield.TaskEntry.PID_STARTED,
            paramLabel = "<instant>",
            required = true,
            description = "Start instant of the container's process, in ISO-8601 form.")
    private String pidStarted;

    /** The run --pid and --pid-started name, read once, or as a test hands it. */
    private org.fuin.porelo.shield.@Nullable TaskEntry given;

    /**
     * Wraps the reader's command in the run's network, asked right before; a test supplies its
     * reader.
     */
    java.util.function.BiFunction<
                    org.fuin.porelo.shield.TaskEntry,
                    List<String>,
                    java.util.Optional<List<String>>>
            namespace = org.fuin.porelo.shield.TaskEntry::inNetwork;

    @Option(
            names = "--container",
            paramLabel = "<name>",
            description =
                    "The task's container, whose block an allow changes. Without it an allow is"
                            + " decided but not applied, and said so.")
    private @Nullable String container;

    @Option(
            names = "--group",
            paramLabel = "<n>",
            description = "NFLOG group to bind. Default: ${DEFAULT-VALUE}")
    private int group = NftRuleset.NFLOG_GROUP;

    /** When each open question runs out, by the key the hub deduplicates on. */
    private final java.util.Map<String, String> deadlines =
            new java.util.concurrent.ConcurrentHashMap<>();

    @Option(
            names = "--timeout",
            paramLabel = "<seconds>",
            description = "How long to wait for an answer. Default: ${DEFAULT-VALUE}")
    private int timeoutSeconds = 60;

    @Option(names = "--deny-all", description = "Answers every prompt with Deny, without asking.")
    private boolean denyAll;

    @Option(names = "--allow-all", description = "Answers every prompt with Allow, without asking.")
    private boolean allowAll;

    @Option(
            names = "--count",
            paramLabel = "<n>",
            description = "Stop after this many decisions. Zero means run until killed.")
    private int count;

    @Option(
            names = "--socket",
            paramLabel = "<path>",
            description =
                    "Where to create the clearance socket. Default: in an owner-only directory of"
                            + " its own under the temporary directory.")
    private @Nullable Path socket;

    @Option(
            names = "--events",
            paramLabel = "<file>",
            description =
                    "Follows an events file the reader hook is writing, instead of starting"
                            + " a reader. Use this when the container already has one.")
    private @Nullable Path events;

    @Option(
            names = "--pid-file",
            paramLabel = "<file>",
            description = "Writes this process's id here, so the poststop hook can reap it.")
    private @Nullable Path pidFile;

    @Option(
            names = "--journal",
            paramLabel = "<file>",
            description =
                    "Where decisions are recorded and read back from. Default: beside the"
                            + " clearance socket.")
    private @Nullable Path journal;

    @Option(
            names = "--host-address",
            paramLabel = "<address>",
            description =
                    "The address the task reaches this host at. Never asked about or allowed, like"
                            + " every IPv4 link-local address.")
    private @Nullable String hostAddress;

    @Spec private CommandSpec spec;

    /** The task's block, where a test hands one; otherwise the machine's. */
    private org.fuin.porelo.shield.@Nullable EgressEnforcement enforcement;

    /**
     * Acts on a task's block through the given enforcement instead of the machine's.
     *
     * @param enforcement The enforcement.
     * @return This command.
     */
    ShieldWatchCommand enforcedBy(final org.fuin.porelo.shield.EgressEnforcement enforcement) {
        this.enforcement = enforcement;
        return this;
    }

    /**
     * Follows the run a test hands, instead of the one --pid and --pid-started name.
     *
     * @param run The run.
     * @return This command.
     */
    ShieldWatchCommand following(final org.fuin.porelo.shield.TaskEntry run) {
        this.given = run;
        return this;
    }

    /**
     * Returns the block of the run this watcher follows, rebuilt by its mark: never by the
     * container's name again, so an answer that comes after the task was started again under the
     * same name applies to nothing.
     *
     * @return The handle an allow goes through.
     * @throws RuntimeException If the run ended or cannot be confirmed.
     */
    private org.fuin.porelo.shield.Enforced confirmed() {
        final String task = container;
        if (task == null) {
            throw new org.fuin.porelo.shield.EnforcementException(
                    "this watcher was not told its task's container");
        }
        final org.fuin.porelo.runtime.container.RunMark run =
                process()
                        .mark()
                        .orElseThrow(
                                () ->
                                        new org.fuin.porelo.shield.EnforcementException(
                                                "the run of "
                                                        + task
                                                        + " this watcher follows has ended or"
                                                        + " cannot be confirmed"));
        final org.fuin.porelo.shield.EgressEnforcement by =
                enforcement == null ? context.enforcement() : enforcement;
        return by.enforced(task, run)
                .orElseThrow(
                        () ->
                                new org.fuin.porelo.shield.EnforcementException(
                                        "the run of " + task + " this watcher follows has ended"));
    }

    /**
     * Reads the grant sequence a question is raised at, under the task's grant lock, which is
     * released again before the question is put: never held across a person's answer.
     *
     * @return The task's grant sequence now.
     * @throws java.io.UncheckedIOException The lock or the sequence could not be read.
     */
    long grantSequence() {
        final Path state = socketDirectory();
        try {
            return underGrantLock(state, () -> org.fuin.porelo.wire.GrantedNames.sequence(state));
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException("cannot read the task's grant sequence", ex);
        }
    }

    /** How long a wait on the task's grant lock may take before it is said. */
    private static final Duration SLOW_GRANT_LOCK = Duration.ofSeconds(3);

    /**
     * Runs something under the task's grant lock, never making its state directory again, and says
     * a wait on it that took longer than {@link #SLOW_GRANT_LOCK}: the hub's other questions wait
     * behind it while the daemon's withdrawal runs its firewall calls.
     *
     * @param <T> What it answers.
     * @param state The task's state directory.
     * @param locked What runs under the lock.
     * @return Its answer.
     * @throws IOException Locking, reading or writing failed.
     */
    private <T> T underGrantLock(Path state, org.fuin.porelo.app.base.FileLocks.Locked<T> locked)
            throws IOException {
        final long waiting = System.nanoTime();
        return org.fuin.porelo.app.base.FileLocks.holdingInside(
                state.resolve(org.fuin.porelo.wire.GrantedNames.LOCK),
                () -> {
                    final Duration waited = Duration.ofNanos(System.nanoTime() - waiting);
                    if (waited.compareTo(SLOW_GRANT_LOCK) > 0) {
                        final PrintWriter err = spec.commandLine().getErr();
                        err.println(
                                "porelo: waited "
                                        + waited.toSeconds()
                                        + " s for the task's grant lock");
                        err.flush();
                    }
                    return locked.run();
                });
    }

    /**
     * Applies an allow and records it under the task's grant lock, which the daemon's widen and
     * narrow hold too: a withdrawal of the name comes wholly before it or wholly after it.
     *
     * <p>An allow with a name is checked again first. One that follows a grant needs the grant
     * still there; one that follows a person's answer needs no withdrawal covering the name after
     * the question was raised. Either kind refused applies and records nothing. An allow without a
     * name, and one for a name never granted, is applied as it always was.
     *
     * @param address The address to allow.
     * @param name The name it was resolved from, or {@code null}.
     * @param raised The grant sequence the question was raised at, or {@link ClearanceHub#GRANTED}.
     * @return Whether it was applied or a withdrawal overtook it.
     * @throws java.io.UncheckedIOException The lock or the grant records could not be read, the
     *     task's state directory among them; nothing was applied.
     */
    ClearanceHub.AllowResult applyAllowance(String address, @Nullable String name, long raised) {
        final Path state = socketDirectory();
        try {
            return underGrantLock(
                    state,
                    () -> {
                        if (name != null
                                && (raised == ClearanceHub.GRANTED
                                        ? !org.fuin.porelo.wire.GrantedNames.covers(state, name)
                                        : org.fuin.porelo.wire.GrantedNames.withdrawnAfter(
                                                state, name, raised))) {
                            return ClearanceHub.AllowResult.WITHDRAWN;
                        }
                        final PrintWriter out = spec.commandLine().getOut();
                        final PrintWriter err = spec.commandLine().getErr();
                        try {
                            final org.fuin.porelo.shield.Destination destination =
                                    org.fuin.porelo.shield.Destination.host(address);
                            // First the run: a late answer for one that ended writes nothing, and
                            // a pair written for it would hold a later run's withdrawal back.
                            final org.fuin.porelo.shield.Enforced handle = confirmed();
                            // Written down before the allow, at the one moment both are known,
                            // and kept when the allow or its check afterwards fails: an allow that
                            // reached the firewall but could not be confirmed may be open, and a
                            // withdrawal removes only what the record names. Resolving the name
                            // again later to find out what to withdraw was rejected: a CDN, GeoDNS
                            // or plain round-robin answers Porelo and the container differently,
                            // and the addresses that differ are exactly the ones left open.
                            // Once per pair: a resume replays the allow, and the record would
                            // otherwise grow with every restart.
                            if (name != null
                                    && !org.fuin.porelo.wire.GrantedAddresses.forName(state, name)
                                            .contains(destination.address())) {
                                try {
                                    org.fuin.porelo.wire.GrantedAddresses.add(
                                            state, name, destination.address());
                                } catch (IOException ex) {
                                    // Not allowed then: an address no record names is one a
                                    // withdrawal of the name would leave open.
                                    throw new org.fuin.porelo.shield.EnforcementException(
                                            "could not record that it is "
                                                    + name
                                                    + ", so a withdrawal could not remove it: "
                                                    + ex.getMessage());
                                }
                            }
                            handle.allow(destination);
                            out.println("allowed   " + address);
                            out.flush();
                        } catch (RuntimeException ex) {
                            // Never silent: an allow that did not take effect leaves the person
                            // believing they unblocked something they did not.
                            err.println(
                                    "porelo: DECIDED ALLOW BUT COULD NOT APPLY IT for "
                                            + address
                                            + ": "
                                            + ex.getMessage());
                            err.flush();
                        }
                        return ClearanceHub.AllowResult.APPLIED;
                    });
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException("cannot apply and record the task's allow", ex);
        }
    }

    @Override
    public Integer call() {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        // Before any socket or pid file is made: a watcher enters the task's network namespace,
        // which a runtime that tells no process of its tasks never gives.
        if (context.processes().isEmpty()) {
            err.println("porelo: " + NO_PROCESSES);
            err.flush();
            return 69;
        }
        // Before any socket or pid file is made: a value that is no instant is a usage error.
        try {
            process();
        } catch (java.time.DateTimeException ex) {
            err.println(
                    "porelo: --pid-started '"
                            + pidStarted
                            + "' is not an ISO-8601 instant: "
                            + ex.getMessage());
            err.flush();
            return 64;
        }

        Process reader = null;
        try (AutoCloseable prompt = prompt()) {

            final java.util.concurrent.atomic.AtomicInteger decisions =
                    new java.util.concurrent.atomic.AtomicInteger();
            final java.util.concurrent.CountDownLatch enough =
                    new java.util.concurrent.CountDownLatch(1);

            final ClearanceJournal record =
                    eventLogged(new ClearanceJournal(journalPath()), context);

            final ClearanceHub hub =
                    new ClearanceHub(
                            project,
                            task,
                            // Said once, not per question: a desktop that cannot be reached
                            // stays unreachable, and the hub keeps each question open for a
                            // client instead.
                            request -> {
                                try {
                                    return ((ClearancePrompt) prompt).ask(request);
                                } catch (ClearanceException ex) {
                                    if (!toldNoDesktop) {
                                        toldNoDesktop = true;
                                        err.println(
                                                "porelo: "
                                                        + ex.getMessage()
                                                        + " - each question waits "
                                                        + timeoutSeconds
                                                        + " s for an answer from porelo or an"
                                                        + " interface");
                                        err.flush();
                                    }
                                    throw ex;
                                }
                            },
                            this::applyAllowance);
            hub.questionSequence(this::grantSequence);
            // Nothing decided, so not journaled; said here, and its question ends with a fresh
            // deadline the next time it is asked.
            hub.onWithdrawn(
                    overtaken -> {
                        deadlines.remove(overtaken.key());
                        out.println(
                                "withdrawn "
                                        + overtaken.shown()
                                        + "  its name was withdrawn first, so nothing was allowed");
                        out.flush();
                    });

            // So the task can say it is waiting for a person: written when the question is put and
            // removed when it ends, the prompt and any hold after it, which is the work's own
            // signal - a quiet task is not a waiting one, and anything inferred from a clock would
            // be wrong in the direction that costs the most.
            final org.fuin.porelo.wire.Waiting waiting =
                    new org.fuin.porelo.wire.Waiting(socketDirectory());
            hub.onAsking(waiting::asking, waiting::answered);
            if (prompt instanceof DesktopPrompt) {
                // A click at the account's desktop is its owner's own answer; a fixed answer, or
                // no desktop at all, names nobody.
                hub.promptAnsweredBy(AccountOwner.current());
            }
            hub.holdFor(Duration.ofSeconds(Math.max(0, timeoutSeconds)));

            hub.onDecision(
                    decision -> {
                        out.println(
                                "decided   "
                                        + decision.verdict().name().toLowerCase(Locale.ROOT)
                                        + "  "
                                        + decision.shown()
                                        + "  by "
                                        + decision.source());
                        out.flush();
                        try {
                            record.record(decision);
                        } catch (ClearanceException ex) {
                            // Never silent, for the same reason an allow that did not take effect
                            // is not: the audit record is what says a destination was refused
                            // rather than never asked about, and a gap in it is invisible from the
                            // file itself.
                            err.println(
                                    "porelo: DECIDED "
                                            + decision.verdict().name().toLowerCase(Locale.ROOT)
                                            + " FOR "
                                            + decision.shown()
                                            + " BUT COULD NOT RECORD IT: "
                                            + ex.getMessage());
                            err.flush();
                        }
                        if (count > 0 && decisions.incrementAndGet() >= count) {
                            enough.countDown();
                        }
                    });

            // Asked afresh on every event: a grant is made while the task runs, usually seconds
            // after an agent was refused something, so a list read at start would never hold the
            // one that matters.
            hub.granted(name -> org.fuin.porelo.wire.GrantedNames.covers(socketDirectory(), name));

            // The firewall opens only the ports Porelo serves on the host; an allow would open the
            // rest. A cloud's metadata service is link-local too.
            hub.unasked(BlockedConnection.neverAsked(hostAddress));

            // Before anything is followed. A resumed task re-reads the events file from the start,
            // so a destination decided in the previous run reaches the hub again within seconds -
            // and without its decisions back, that is a second prompt for a question the operator
            // has already answered, or a second chance for an agent whose first attempt was
            // refused.
            final List<Decision> earlier = record.read();
            out.println(
                    "journal   "
                            + record.file()
                            + (earlier.isEmpty()
                                    ? ""
                                    : ", taking back " + earlier.size() + " decisions"));
            out.flush();
            hub.restore(earlier);

            // Closed by a signal too, not only on return: a socket left behind reads as a live
            // watcher.
            try (ClearanceService service = new ClearanceService(socketPath(), hub);
                    Teardown closing =
                            Teardown.arm(
                                    org.fuin.porelo.core.process.ServedTask.ending(
                                            service::close))) {

                service.start();
                out.println("clearance " + service.socketPath());

                writePidFile(err);

                if (events != null) {
                    // The reader hook already started one inside the container and is appending to
                    // this file. Starting a second reader would bind the same NFLOG group twice and
                    // split the events between them.
                    out.println("following " + events + " for project " + project);
                    out.flush();
                    follow(hub, service, out, err, enough);
                } else {
                    reader = startReader(service.socketPath());
                    out.println("watching  NFLOG group " + group + " for project " + project);
                    out.flush();
                    if (count > 0) {
                        enough.await();
                    } else {
                        reader.waitFor();
                    }
                }
            }
            return 0;

        } catch (ClearanceException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        } catch (Exception ex) {
            err.println("porelo: " + ex);
            err.flush();
            return 70;
        } finally {
            if (reader != null) {
                reader.destroy();
            }
        }
    }

    /**
     * Turns one line of the reader's output into a decision.
     *
     * @return The verdict, or {@code null} if the line was not an event.
     */
    private @Nullable Verdict handle(
            ClearanceHub hub, ClearanceService service, String line, PrintWriter err) {
        try {
            if (!(org.fuin.porelo.contracts.base.Json.parseExact(line)
                    instanceof java.util.Map<?, ?> event)) {
                return null;
            }
            final String destination = String.valueOf(event.get("destination"));
            final String protocol = String.valueOf(event.get("protocol"));
            final int port;
            try {
                port = org.fuin.porelo.wire.WholeNumbers.wholeIntOr(event.get("port"), "port", 0);
            } catch (IllegalArgumentException ex) {
                // Said, and left unanswered: the shield denies what nobody allowed.
                err.println("porelo: a shield event is refused: " + ex.getMessage());
                err.flush();
                return null;
            }
            // The start's own probe of the network block, which reaches for these on purpose: never
            // a question, and nothing a subscriber is shown. Answered by the record the host wrote
            // before the probe ran, for the time it ran, so a watcher replaying the events later
            // reads the same.
            if (probesOwn(socketDirectory(), protocol, destination, port, event.get("at"))) {
                return null;
            }
            // A bare address is not something an operator can judge. The resolver logged what it
            // answered, which is the only place to turn the number back into the name the agent
            // asked for; the address stays visible because the decision is about it.
            final String name =
                    events == null
                            ? null
                            : org.fuin.porelo.shield.ResolvedNames.lookup(
                                            events.resolveSibling("dnsmasq.log"), destination)
                                    .orElse(null);
            final String shownAddress = port == 0 ? destination : destination + ":" + port;
            final String shown =
                    name == null
                            ? shownAddress
                            : name + (port == 0 ? "" : ":" + port) + " (" + destination + ")";
            final Blocked blocked = new Blocked(destination, port, protocol, shown, name);

            // Published before it is decided: a subscriber - a terminal watching, or the daemon
            // carrying prompts to an interface - wants the question, and the line below blocks
            // until somebody answers it.
            //
            // Rebuilt rather than forwarded, and it carries the key: a client answering this has to
            // name the same destination the hub deduplicates on, and deriving that from three
            // separate fields at the far end is a rule in two places that can drift. The resolved
            // name comes with it, because an address alone is not something an operator can judge.
            // An answered destination is not a question. The retries of a dropped connection keep
            // arriving here long after somebody decided, and publishing them left an interface
            // showing a settled question with buttons under it - the client cannot tell the two
            // apart, because on the wire they are the same event. Answered here rather than there,
            // so every client gets it right rather than each one guarding.
            if (hub.settled(blocked.key()) || hub.neverAsked(destination)) {
                // Never a question either: the hub denies it without asking, and its decision is
                // what subscribers see.
                return hub.handle(blocked);
            }

            hub.prepare(blocked);
            final java.util.Map<String, Object> prompt = new java.util.LinkedHashMap<>();
            prompt.put("key", blocked.key());
            prompt.put("destination", destination);
            prompt.put("address", destination);
            prompt.put("protocol", protocol);
            prompt.put("port", port);
            prompt.put("name", name == null ? "" : name);
            prompt.put("shown", shown);
            prompt.put("project", project);
            // Carried through rather than left out. The IDL declares both on Prompt and this event
            // had neither, so an interface reading them off an open question got nothing and had to
            // substitute the moment it happened to see the event - which is its own clock answering
            // a question about this machine's.
            prompt.put("at", String.valueOf(event.get("at")));
            prompt.put("prefix", String.valueOf(event.get("prefix")));
            // When this watcher gives up, as a moment rather than a length. Computed here because
            // the timeout lives here: one that differs per watcher, or is changed by --timeout,
            // then arrives already applied instead of being arithmetic a client does on a number it
            // assumed. Measured from now rather than from 'at': 'at' is when the connection was
            // blocked, and the wait starts when the question is asked, which is the line below. A
            // reader that has fallen behind would otherwise publish a deadline already in the past.
            // Per question, not per packet. A dropped connection is retried, so the same key is
            // published again and again while one question is open - the hub records its verdict
            // before asking precisely so a burst does not ask twice. Recomputing here would hand a
            // countdown a fresh minute on every retry, so it would never visibly run out: wrong in
            // the direction that costs. Measured on the VM, four events for one destination inside
            // five seconds.
            //
            // Keyed by the same key the hub deduplicates on, so the two cannot disagree about what
            // one question is. It grows with distinct destinations, exactly as the hub's own map
            // does, and a watcher lives as long as its task.
            prompt.put(
                    "deadline",
                    timeoutSeconds <= 0
                            ? ""
                            : deadlines.computeIfAbsent(
                                    blocked.key(),
                                    ignored ->
                                            java.time.Instant.now()
                                                    .plusSeconds(timeoutSeconds)
                                                    .toString()));
            service.publish(prompt);

            return hub.handle(blocked);
        } catch (java.io.UncheckedIOException ex) {
            // The task's grant lock or records cannot be read, its state directory gone among
            // them: no allow can be ordered against a withdrawal, so this watcher ends, loudly.
            throw ex;
        } catch (RuntimeException ex) {
            // A line the reader could not have produced is not worth stopping for; a partially
            // written last line is normal when following a file that is still being appended to.
            return null;
        }
    }

    /**
     * Tells whether a refused connection is one the start's probe of the network block made on
     * purpose, within the time it ran.
     *
     * @param stateDirectory Where the task's record of its probes is.
     * @param protocol The connection's protocol.
     * @param destination Its destination.
     * @param port Its port.
     * @param at When it was stopped, as the event says; an event that does not say is taken as
     *     stopped now.
     * @return Whether it is the probe's.
     */
    static boolean probesOwn(
            final Path stateDirectory,
            final String protocol,
            final String destination,
            final int port,
            final @Nullable Object at) {
        java.time.Instant when;
        try {
            when =
                    at == null
                            ? java.time.Instant.now()
                            : java.time.Instant.parse(String.valueOf(at));
        } catch (java.time.format.DateTimeParseException ex) {
            when = java.time.Instant.now();
        }
        return org.fuin.porelo.shield.ProbeWindows.covers(
                stateDirectory, protocol, destination, port, when);
    }

    /**
     * Returns where decisions are recorded.
     *
     * <p>Beside the socket only when nothing said otherwise, which is the case for a watcher
     * started by hand. A task's own watcher is pointed at the state directory instead: everything
     * beside the socket is under the runtime directory, which {@code task stop --remove} deletes
     * and the kernel clears at logout, and a record of what an agent tried to reach that goes when
     * the task goes is not an audit record.
     *
     * @return The journal file.
     */
    private Path journalPath() {
        return journal != null ? journal : socketPath().resolveSibling("clearance.jsonl");
    }

    private Path socketDirectory() {
        // Absolute, so it has a parent even when --socket was given as a bare file name.
        return java.util.Objects.requireNonNull(
                socketPath().toAbsolutePath().getParent(),
                "an absolute socket path has a directory");
    }

    /** The socket made when none was named, once per run. */
    private @Nullable Path madeSocket;

    private Path socketPath() {
        if (socket != null) {
            return socket;
        }
        if (madeSocket == null) {
            // An owner-only directory of its own, never a fixed name in the shared temporary
            // directory: the journal lies beside the socket and its allows are taken back at start,
            // so a file another account put there first was decided as if this one had.
            try {
                madeSocket =
                        java.nio.file.Files.createTempDirectory(
                                        "porelo-clearance-" + containerPid + "-")
                                .resolve("clearance.sock");
            } catch (final IOException ex) {
                throw new java.io.UncheckedIOException(
                        "cannot make a directory for the clearance socket", ex);
            }
        }
        return madeSocket;
    }

    private void writePidFile(PrintWriter err) {
        if (pidFile == null) {
            return;
        }
        try {
            org.fuin.porelo.wire.HelperPid.record(pidFile);
        } catch (IOException ex) {
            // Not fatal: it only means poststop cannot reap this process, and the runtime directory
            // is cleared at logout anyway.
            err.println("porelo: cannot write " + pidFile + ": " + ex.getMessage());
            err.flush();
        }
    }

    /**
     * Follows an events file the reader hook is appending to.
     *
     * <p>A file rather than a socket, because the two ends have different lifetimes: the reader
     * starts with the container and the watcher may be started, stopped and restarted while the
     * task runs. Re-reading from the beginning on start is deliberate - a destination decided
     * before the watcher existed should still be applied.
     */
    private void follow(
            ClearanceHub hub,
            ClearanceService service,
            PrintWriter out,
            PrintWriter err,
            java.util.concurrent.CountDownLatch enough)
            throws IOException, InterruptedException {

        final Path file =
                java.util.Objects.requireNonNull(events, "followed only when --events names one");
        if (followUntil(file, line -> handle(hub, service, line, err), ended(process()), enough)) {
            out.println(
                    "the task's run this watcher follows ("
                            + process()
                            + ") has ended; this watcher ends with it");
            out.flush();
        }
    }

    /**
     * Follows an events file until enough was decided or the container's process is gone.
     *
     * <p>Nothing else ends a watcher but a signal from whoever holds its pid file - the poststop
     * hook, {@code task stop}, {@code task remove}. When that never came (the hook not run, the pid
     * file overwritten or removed with the task's state), a watcher that waited only for it went on
     * following a file nobody wrote to any more, for good.
     *
     * @param file The events file.
     * @param handle What each whole line is given to.
     * @param gone Whether the task's run has ended.
     * @param enough Counted down once enough was decided.
     * @return {@code true} when it ended because the task's run was over.
     * @throws IOException If the file cannot be read.
     * @throws InterruptedException If interrupted while waiting.
     */
    static boolean followUntil(
            final Path file,
            final java.util.function.Consumer<String> handle,
            final java.util.function.BooleanSupplier gone,
            final java.util.concurrent.CountDownLatch enough)
            throws IOException, InterruptedException {
        long position = 0;
        while (enough.getCount() > 0) {
            final Read read = linesFrom(file, position);
            read.lines().forEach(handle);
            position = read.position();
            // Asked after the read, so what the container wrote before it ended is still handled.
            if (gone.getAsBoolean()) {
                return true;
            }
            if (enough.await(1, java.util.concurrent.TimeUnit.SECONDS)) {
                return false;
            }
        }
        return false;
    }

    /**
     * Returns whether the run a watcher follows has ended, asked anew at each look.
     *
     * @param run The run its starter named.
     * @return {@code true} only once the runtime answers that the run ended - stopped, gone, or
     *     started again as another run; a look the runtime could not answer is asked again at the
     *     next one.
     */
    static java.util.function.BooleanSupplier ended(final org.fuin.porelo.shield.TaskEntry run) {
        return () -> run.ask() == org.fuin.porelo.runtime.container.RunAnswer.ENDED;
    }

    /**
     * What one look at the events file found.
     *
     * @param lines The lines new since the last look.
     * @param position Where the next look starts.
     */
    record Read(List<String> lines, long position) {}

    /**
     * Reads the whole lines of an events file past a byte position.
     *
     * <p>A line without its line end is still being written: it is left for the next look, which
     * starts where the last whole line ended.
     *
     * @param file The events file.
     * @param position The byte where the last look ended.
     * @return The new whole lines, and where the next look starts.
     * @throws IOException If the file cannot be read.
     */
    static Read linesFrom(final Path file, final long position) throws IOException {
        if (!java.nio.file.Files.exists(file)) {
            return new Read(List.of(), position);
        }
        final byte[] added;
        try (java.nio.channels.SeekableByteChannel channel =
                java.nio.file.Files.newByteChannel(file)) {
            channel.position(position);
            added = java.nio.channels.Channels.newInputStream(channel).readAllBytes();
        }
        final List<String> lines = new java.util.ArrayList<>();
        int start = 0;
        for (int at = 0; at < added.length; at++) {
            if (added[at] == '\n') {
                lines.add(
                        new String(
                                        added,
                                        start,
                                        at - start,
                                        java.nio.charset.StandardCharsets.UTF_8)
                                .stripTrailing());
                start = at + 1;
            }
        }
        return new Read(List.copyOf(lines), position + start);
    }

    /**
     * Returns the run --pid and --pid-started name, read the first time it is asked: the run of
     * --container whose process it is, or without --container that process alone.
     *
     * @return The run the starter found.
     * @throws java.time.DateTimeException If --pid-started is no instant.
     */
    private org.fuin.porelo.shield.TaskEntry process() {
        org.fuin.porelo.shield.TaskEntry found = given;
        if (found == null) {
            final String task = container;
            final org.fuin.porelo.runtime.container.TaskProcesses processes =
                    context.processes()
                            .orElseThrow(
                                    () ->
                                            new org.fuin.porelo.shield.EnforcementException(
                                                    NO_PROCESSES));
            found =
                    task == null
                            ? org.fuin.porelo.shield.TaskEntry.given(
                                    processes, containerPid, pidStarted)
                            : org.fuin.porelo.shield.TaskEntry.given(
                                    context.containers(),
                                    processes,
                                    task,
                                    containerPid,
                                    pidStarted);
            given = found;
        }
        return found;
    }

    Process startReader(Path clearanceSocket) throws IOException {
        // The reader is this same binary, re-invoked inside the namespace. One artifact, and the
        // reader is therefore always the same version as the watcher.
        final String self =
                ProcessHandle.current()
                        .info()
                        .command()
                        .orElseThrow(
                                () -> new IOException("Cannot determine the path of this binary"));
        final org.fuin.porelo.shield.TaskEntry run = process();
        final List<String> reading =
                new java.util.ArrayList<>(
                        List.of(
                                self,
                                "shield",
                                "read",
                                "--group",
                                String.valueOf(group),
                                "--report-to",
                                clearanceSocket.toString()));
        // It waits once it joined, until the run it entered is confirmed.
        reading.addAll(run.option(org.fuin.porelo.shield.TaskEntry.PID));
        reading.addAll(run.option(org.fuin.porelo.shield.TaskEntry.PID_STARTED));
        final List<String> command =
                namespace
                        .apply(run, reading)
                        .orElseThrow(
                                () ->
                                        new IOException(
                                                "the task's run is no longer the one this watcher"
                                                        + " follows, or cannot be confirmed; the"
                                                        + " reader was not started"));
        final Process reader =
                new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        // Its output passes on to this watcher's, its line that it joined told apart.
        final java.util.concurrent.atomic.AtomicBoolean joined =
                new java.util.concurrent.atomic.AtomicBoolean();
        Thread.ofPlatform()
                .name("porelo-reader-output")
                .daemon(true)
                .start(() -> passOn(reader.getInputStream(), joined));
        final java.util.Optional<org.fuin.porelo.shield.JoinGate.Refused> refused =
                org.fuin.porelo.shield.JoinGate.release(
                        run, reader, joined::get, READER_PATIENCE, context.limits());
        if (refused.isPresent()) {
            throw new IOException(
                    "the task's run is no longer the one this watcher follows, or cannot be"
                            + " confirmed; the reader was not released, since "
                            + refused.get());
        }
        // Asked once more after the release, as before the gate: a run that ended meanwhile
        // takes its reader with it.
        if (run.ask() != org.fuin.porelo.runtime.container.RunAnswer.RUNS) {
            if (!org.fuin.porelo.wire.HelperPid.end(
                    reader.toHandle(), Duration.ZERO, context.limits())) {
                throw new IOException(
                        "the task's run is no longer the one this watcher follows, or cannot be"
                                + " confirmed; the reader could not be stopped");
            }
            throw new IOException(
                    "the task's run is no longer the one this watcher follows, or cannot be"
                            + " confirmed; the reader was stopped");
        }
        return reader;
    }

    /** How long the reader has to join the task's network. */
    private static final Duration READER_PATIENCE = Duration.ofSeconds(20);

    /** Passes the reader's output on to this watcher's, and notes the line that it joined. */
    private static void passOn(
            final java.io.InputStream from,
            final java.util.concurrent.atomic.AtomicBoolean joined) {
        try (java.io.BufferedReader lines =
                new java.io.BufferedReader(
                        new java.io.InputStreamReader(
                                from, java.nio.charset.StandardCharsets.UTF_8))) {
            String line = lines.readLine();
            while (line != null) {
                if (!joined.get() && org.fuin.porelo.shield.JoinGate.JOINED.equals(line)) {
                    joined.set(true);
                } else {
                    System.out.println(line);
                }
                line = lines.readLine();
            }
        } catch (final IOException ex) {
            // The reader ended; its end is the watcher's to see.
        }
    }

    private AutoCloseable prompt() {
        if (allowAll || denyAll) {
            return new FixedPrompt(allowAll ? Verdict.ALLOW : Verdict.DENY);
        }
        try {
            return new DesktopPrompt(Duration.ofSeconds(timeoutSeconds));
        } catch (ClearanceException ex) {
            // No session bus at all is a headless machine, not a reason to have no watcher: the
            // questions are still put to porelo and an interface, and only the desktop is missing.
            return new NoDesktop(String.valueOf(ex.getMessage()));
        }
    }

    /** Whether the desktop's failure was said already. */
    private volatile boolean toldNoDesktop;

    /** A desktop that could not be reached: every question is left to a client. */
    private static final class NoDesktop implements ClearancePrompt, AutoCloseable {

        private final String why;

        private NoDesktop(String why) {
            this.why = why;
        }

        @Override
        public Verdict ask(ClearanceRequest request) {
            throw new ClearanceException(why);
        }

        @Override
        public void close() {
            // Nothing to release.
        }
    }

    /** Answers every question the same way, without asking anyone. */
    private static final class FixedPrompt implements ClearancePrompt, AutoCloseable {

        private final Verdict verdict;

        private FixedPrompt(Verdict verdict) {
            this.verdict = verdict;
        }

        @Override
        public Verdict ask(ClearanceRequest request) {
            return verdict;
        }

        @Override
        public void close() {
            // Nothing to release.
        }
    }

    /**
     * Returns the journal writing each decision into the account's event log as well: a connection
     * allowed or denied while the task ran is a change of what it may reach. A decision a caller
     * answered names them there.
     *
     * @param journal The task's clearance journal.
     * @param context The machine.
     * @return The same journal, writing to both.
     */
    static ClearanceJournal eventLogged(
            final ClearanceJournal journal, final PoreloContext context) {
        return new ClearanceJournal(journal.file()) {
            @Override
            public void record(final org.fuin.porelo.clearance.Decision decision) {
                super.record(decision);
                final String detail =
                        decision.verdict().name().toLowerCase(java.util.Locale.ROOT)
                                + " "
                                + decision.protocol()
                                + " "
                                + decision.destination()
                                + (decision.port() == 0 ? "" : ":" + decision.port())
                                + " ("
                                + decision.source()
                                + ")";
                // Named only when a caller gave the answer; what nobody answered names nobody.
                final org.fuin.porelo.contracts.http.Caller by = decision.by();
                if (by == null) {
                    EventLog.record(
                            context,
                            EventLog.CLEARANCE,
                            decision.project(),
                            decision.task(),
                            detail);
                } else {
                    EventLog.record(
                            context,
                            EventLog.CLEARANCE,
                            decision.project(),
                            decision.task(),
                            detail,
                            by);
                }
            }
        };
    }
}
