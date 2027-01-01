package org.fuin.porelo.app.gate;

import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.TaskBuilds;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.app.taskstate.TaskHistory;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.GitHttpServer;
import org.fuin.porelo.gate.GitSubprocess;
import org.fuin.porelo.gate.HandedOver;
import org.fuin.porelo.gate.RequiredTrailers;
import org.fuin.porelo.gate.SignedArrivals;
import org.fuin.porelo.gate.TaskToken;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Serves the project's mirror over git smart-HTTP for one task.
 *
 * <p>The agent is given the printed URL and token, and nothing else. It can push, and it cannot
 * reach the upstream: the token authenticates only to this endpoint, only for this task, and the
 * mirror forwards nothing without an explicit approval.
 */
@Command(
        name = "serve",
        mixinStandardHelpOptions = true,
        description = "Serves the project mirror for an agent to push to.")
public class GateServeCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Option(
            names = {"-p", "--project"},
            paramLabel = "<name>",
            required = true,
            description = "Project name, as 'porelo project list' prints it.")
    private String projectName;

    @Option(
            names = {"-r", "--repository"},
            paramLabel = "<name>",
            description = "Which of the project's repositories. Default: the project's own.")
    private @Nullable String repository;

    @Option(
            names = "--upstream",
            paramLabel = "<url>",
            description = "Upstream repository, used only when approving.")
    private @Nullable String upstream;

    @Option(
            names = "--address",
            paramLabel = "<ip>",
            description = "Loopback address to bind. Default: ${DEFAULT-VALUE}")
    private String address = "127.0.0.1";

    @Option(
            names = "--port",
            paramLabel = "<n>",
            description = "Port to bind, or 0 to pick one. Default: ${DEFAULT-VALUE}")
    private int port;

    @Option(
            names = "--pid-file",
            paramLabel = "<file>",
            description = "Writes this process's id here, so the poststop hook can reap it.")
    private @Nullable Path pidFile;

    @Option(
            names = "--ref",
            paramLabel = "<ref>",
            description =
                    "The one ref a push may update, the task's own. Default: any ref under refs/porelo/incoming/.")
    private @Nullable String ref;

    @Option(
            names = "--pinned",
            paramLabel = "<ref>",
            description =
                    "The gate of a task at pinned work: shows only this ref and refuses every push but, with --ref, the task's own.")
    private @Nullable String pinned;

    @Option(
            names = "--pinned-repository",
            paramLabel = "<dir>",
            description =
                    "The reviewer's own repository, holding only what its pin reaches, which a"
                            + " reviewer's gate serves in place of the mirror. Needed with --pinned.")
    private @Nullable Path pinnedRepository;

    @Option(
            names = "--pass-on",
            description =
                    "Passes a push to the task's own ref on to the upstream at once, as its branch, and fetches"
                            + " from the upstream before the agent fetches: an online task's gate. Needs --ref.")
    private boolean passOn;

    @Option(
            names = "--branch",
            paramLabel = "NAME",
            description =
                    "The task's branch at the forge, as its start settled it against the project file of"
                            + " its day; porelo/<task> when not given. Only with --pass-on, and only a name git takes."
                            + " Beside --host-push only for a task that goes on in a pull request, whose branch it is.")
    private @Nullable String branchName;

    @Option(
            names = "--pass-on-within",
            paramLabel = "SECONDS",
            description =
                    "How long a push passed on may wait for the forge, as the task's start settled"
                            + " it from limits.pass_on; the project file's when not given. Only with --pass-on.")
    private @Nullable Integer passOnWithin;

    @Option(
            names = "--reads",
            paramLabel = "TASK",
            split = ",",
            description =
                    "Shows this task, read only, where the named tasks' work landed after their gate"
                            + " forwarded it, and nothing else of theirs. Only with --ref.")
    private java.util.List<String> reads = new java.util.ArrayList<>();

    @Option(
            names = "--host-push",
            paramLabel = "<project>/<repo>",
            description =
                    "On a host: the task's branch, porelo/<task>, is pushed to this repository of the"
                            + " host's forge on its loopback, with the task's own token. Only with --pass-on.")
    private @Nullable String hostPush;

    @Option(
            names = "--trailer",
            paramLabel = "'<key>: <value>'",
            description =
                    "A trailer every commit a push brings to --ref carries, or the push is refused."
                            + " Repeatable; several of one key accept any one of their values. Only with --ref.")
    private java.util.List<String> trailers = new java.util.ArrayList<>();

    @Option(
            names = "--principal",
            paramLabel = "task:<project>:<task>",
            description =
                    "The task's certificate principal. With --signers, every commit a push brings to --ref"
                            + " is judged at its arrival by its signature through the task's certificate.")
    private @Nullable String principal;

    @Option(
            names = "--signers",
            paramLabel = "FILE",
            description =
                    "The certifiers' cert-authority lines, in ssh-keygen's allowed signers format. Only"
                            + " with --principal and --ref.")
    private @Nullable Path signers;

    @Option(
            names = "--no-builds",
            description =
                    "The project follows no builds: a push passed on is told at once that no build"
                            + " of it is reported. A push the gate holds for a person is told so"
                            + " always.")
    private boolean noBuilds;

    @Option(
            names = "--builds-unwatched",
            description =
                    "The project follows builds, but the task's build watch did not start: a push"
                            + " passed on is told at once that no build of it is reported.")
    private boolean buildsUnwatched;

    @Option(
            names = "--no-push",
            description =
                    "The task's start recorded no right to push: every push and every signature"
                            + " is refused before git runs.")
    private boolean noPush;

    @Option(
            names = "--seconds",
            paramLabel = "<n>",
            description = "Stop after this long. Zero means run until killed.")
    private int seconds;

    @Spec private CommandSpec spec;

    /** What the gate's log says of a push by a task without the right, as every missing right. */
    static final String NO_PUSH_SAID = "RightMissing: push (push to the gate)";

    /**
     * The pass-on of a task's gate on a host: a push to the host's forge on its loopback, with the
     * task's token from the vault, read at each push. Nothing is fetched from the forge here: the
     * push alone reaches it.
     */
    private GitHttpServer.Upstream hostPushing(
            final GitGate gate, final Project project, final String ref, final String repository) {
        final String task = ref.substring(GitGate.INCOMING.length());
        final java.util.function.Supplier<java.util.Optional<String>> token =
                forgeToken(context, project.name(), task);
        return new GitHttpServer.Upstream() {
            @Override
            public void refresh() {}

            @Override
            public @Nullable String passOn(String taken, String commit) {
                final HostPush push =
                        new HostPush(context, gate.mirror(), task, repository, token)
                                .within(passingOnWithin(project));
                final GitGate.GoingOn goingOn = gate.goingOn(task);
                return (goingOn == null
                                ? push
                                : push.goingOnIn(
                                        goingOn,
                                        gate.forwarded(task, goingOn.branch()).orElse(null)))
                        .passOn(commit);
            }
        };
    }

    /** Whether an online task's work reached its own branch, or has none to reach. */
    private boolean arrived(
            final Project project,
            final GitGate gate,
            final String ref,
            final @Nullable String branch,
            final String commit) {
        final String task = ref.substring(GitGate.INCOMING.length());
        return SourceApproval.made(context, project.name(), gate)
                || gate.forwarded(
                                task,
                                java.util.Objects.requireNonNull(branch, "a pass-on's branch"))
                        .filter(commit::equals)
                        .isPresent();
    }

    /**
     * A pass-on that sends nothing of a checkout Porelo made: its sources get the work, and it goes
     * nowhere else. Asked at each push, since a gate may serve before its task's start is recorded.
     */
    private GitHttpServer.Upstream unlessMade(
            final Project project,
            final GitGate gate,
            final @Nullable String ref,
            final GitHttpServer.Upstream own) {
        if (ref == null) {
            return own;
        }
        final String task = ref.substring(GitGate.INCOMING.length());
        return new GitHttpServer.Upstream() {
            @Override
            public void refresh() {
                own.refresh();
            }

            @Override
            public @Nullable String passOn(String taken, String commit) {
                if (!SourceApproval.made(context, project.name(), gate)) {
                    return own.passOn(taken, commit);
                }
                return SourceApproval.sourced(gate, task) ? null : SourceApproval.NO_SOURCES;
            }
        };
    }

    /** The pass-on of a task's gate to its upstream, which the service holds. */
    private GitHttpServer.Upstream passingOn(
            final GitGate gate, final @Nullable String ref, final String branch) {
        final GatePassing passing = GatePassing.of(gate, ref, branch);
        return new GitHttpServer.Upstream() {
            @Override
            public void refresh() {
                final String behind = passing.refresh();
                if (!behind.isEmpty()) {
                    ProgramLog.line(behind, "a gate's mirror is behind its upstream");
                }
            }

            @Override
            public @Nullable String passOn(String taken, String commit) {
                return passing.passOn(commit);
            }
        };
    }

    /** Reads each {@code --trailer}, filling {@code into}; says why one is not a trailer. */
    private @Nullable String readTrailers(
            final java.util.Map<String, java.util.List<String>> into) {
        for (final String each : trailers) {
            final int colon = each.indexOf(':');
            if (colon < 0 || !each.startsWith(" ", colon + 1)) {
                return "takes '<key>: <value>', not a text without ': '";
            }
            final String key = each.substring(0, colon);
            final String value = each.substring(colon + 2);
            final String refused = RequiredTrailers.refusal(key, value);
            if (refused != null) {
                return refused;
            }
            final java.util.List<String> values =
                    into.computeIfAbsent(key, ignored -> new java.util.ArrayList<>());
            if (!values.contains(value)) {
                values.add(value);
            }
        }
        return null;
    }

    /** How long a push passed on waits for the forge: as the start settled it, else the file's. */
    private java.time.Duration passingOnWithin(final Project project) {
        return passOnWithin != null
                ? java.time.Duration.ofSeconds(passOnWithin)
                : project.limits().passOn();
    }

    /**
     * Keeps when the task's push was taken, in place of its last push's end, then tells the
     * listener.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param task The task's name, as its push is named at the gate.
     * @param then What is told of the push next, whether or not the end could be forgotten.
     * @return The listener for the server.
     */
    static GitHttpServer.Taken waits(
            final PoreloContext context,
            final String project,
            final String task,
            final GitHttpServer.Taken then) {
        return commit -> {
            try {
                new GateEnds(context).waiting(project, task, commit);
            } catch (java.io.IOException ex) {
                // Said in the gate's log by the server; the push is never refused for it.
                throw new java.io.UncheckedIOException(
                        "when " + task + "'s push was taken could not be kept: " + ex.getMessage(),
                        ex);
            } finally {
                then.taken(commit);
            }
        };
    }

    static GitHttpServer.Signer signing(PoreloContext context, String project, String task) {
        final TaskSecrets secrets = new TaskSecrets(context);
        final TaskIdentity identity = TaskHistory.find(context, project, task);
        return TaskSigner.of(
                project,
                task,
                () -> identity == null ? java.util.Optional.empty() : secrets.signing(identity));
    }

    static java.util.function.Supplier<java.util.Optional<String>> forgeToken(
            PoreloContext context, String project, String task) {
        final TaskSecrets secrets = new TaskSecrets(context);
        final TaskIdentity identity = TaskHistory.find(context, project, task);
        return () -> identity == null ? java.util.Optional.empty() : secrets.forgeToken(identity);
    }

    /**
     * Answers a push that is not built while the task runs, with {@code build-<commit>.txt} handed
     * into its container; the container is looked up at each push, as the signing key is.
     */
    static GitHttpServer.Taken unbuilt(
            final PoreloContext context,
            final String project,
            final String task,
            final String why) {
        return commit -> {
            final TaskIdentity identity = TaskHistory.find(context, project, task);
            if (identity == null) {
                throw new IllegalStateException(
                        "no task " + task + " of " + project + " is recorded");
            }
            final String container = identity.container();
            final HandIns handIns = HandIns.of(context);
            new UnbuiltPush(
                            (name, file) -> handIns.give(container, name, file, HandIns.PORELO),
                            context.paths()
                                    .tasks()
                                    .containerState(container)
                                    .resolve("gate-builds"),
                            java.time.Clock.systemUTC(),
                            why)
                    .taken(commit);
        };
    }

    /**
     * Returns the pid file of the task's build watch, where its start has it write it; {@code null}
     * for a task that is not recorded.
     */
    static @Nullable Path watchPid(
            final PoreloContext context, final String project, final String task) {
        final TaskIdentity identity = TaskHistory.find(context, project, task);
        return identity == null
                ? null
                : context.paths()
                        .tasks()
                        .containerState(identity.container())
                        .resolve(TaskBuilds.HELPER + ".pid");
    }

    private void writePidFile(PrintWriter err) {
        if (pidFile == null) {
            return;
        }
        try {
            org.fuin.porelo.wire.HelperPid.record(pidFile);
        } catch (java.io.IOException ex) {
            err.println("porelo: cannot write " + pidFile + ": " + ex.getMessage());
            err.flush();
        }
    }

    /** Reads a loopback literal, looking no name up; {@code null} for anything else. */
    private static @Nullable InetAddress loopback(final String literal) {
        try {
            final InetAddress read = InetAddress.ofLiteral(literal);
            return read.isLoopbackAddress() ? read : null;
        } catch (final IllegalArgumentException ex) {
            return null;
        }
    }

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() throws Exception {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        if (pinned != null && !GitHttpServer.pinnable(pinned)) {
            // Its value is not repeated: it may hold anything a terminal would act on.
            err.println("porelo: --pinned takes a plain ref name under refs/");
            err.flush();
            return 2;
        }
        final InetAddress bound = loopback(address);
        if (bound == null) {
            // Its value is not repeated, as above.
            err.println(
                    "porelo: --address takes a loopback address, such as 127.0.0.1: a gate is"
                            + " never on the network");
            err.flush();
            return 2;
        }

        try {

            final Project named = GateSupport.byName(context, projectName);
            // The gate of one task serves it in the class its start chose.
            final Project project =
                    ref == null || !ref.startsWith(GitGate.INCOMING)
                            ? named
                            : WorkTarget.classed(
                                    context,
                                    named,
                                    GateSupport.repository(named, repository),
                                    ref.substring(GitGate.INCOMING.length()));
            final String effectiveUpstream =
                    upstream != null ? upstream : System.getenv("PORELO_GATE_UPSTREAM");
            final GitGate gate =
                    GateSupport.gate(
                            context,
                            project,
                            GateSupport.repository(project, repository),
                            effectiveUpstream,
                            null);
            gate.initialize();

            // From the environment when a task started this gate, so the container and the gate
            // agree on it. Never from an argument: a command line is visible in the host's process
            // list, and this token authenticates pushes.
            final String supplied = System.getenv("PORELO_GATE_TOKEN");
            final TaskToken token =
                    supplied == null || supplied.isBlank()
                            ? TaskToken.mint()
                            : new TaskToken(supplied);
            if (passOn && (ref == null || !ref.startsWith(GitGate.INCOMING))) {
                err.println(
                        "porelo: --pass-on needs --ref "
                                + GitGate.INCOMING
                                + "<task>, the one ref passed on");
                err.flush();
                return 2;
            }
            final java.util.Map<String, java.util.List<String>> required =
                    new java.util.LinkedHashMap<>();
            if (!trailers.isEmpty()) {
                final String trailerRefused = readTrailers(required);
                if (trailerRefused != null || ref == null || !ref.startsWith(GitGate.INCOMING)) {
                    // A gate that judged nothing would let work leave without its trailers,
                    // silently.
                    err.println(
                            "porelo: --trailer "
                                    + (trailerRefused != null
                                            ? trailerRefused
                                            : "needs --ref " + GitGate.INCOMING + "<task>"));
                    err.flush();
                    return 2;
                }
            }
            if ((principal == null) != (signers == null)
                    || (principal != null && (ref == null || !ref.startsWith(GitGate.INCOMING)))) {
                // Half of it would serve a task's gate that judges nothing, silently.
                err.println(
                        "porelo: --principal and --signers go together, with --ref "
                                + GitGate.INCOMING
                                + "<task>");
                err.flush();
                return 2;
            }
            if (hostPush != null
                    && (!passOn
                            || !hostPush.matches(
                                    "[A-Za-z0-9_][A-Za-z0-9._-]*/[A-Za-z0-9_][A-Za-z0-9._-]*"))) {
                err.println("porelo: --host-push takes <project>/<repo>, with --pass-on");
                err.flush();
                return 2;
            }
            if (passOnWithin != null
                    && (!passOn
                            || passOnWithin
                                    < org.fuin.porelo.core.project.Limits.SHORTEST_PASS_ON
                                            .toSeconds()
                            || passOnWithin
                                    > org.fuin.porelo.core.project.Limits.LONGEST_PASS_ON
                                            .toSeconds())) {
                err.println("porelo: --pass-on-within takes 10 to 3600 seconds, with --pass-on");
                err.flush();
                return 2;
            }
            gate.passingOnWithin(passingOnWithin(project));
            if (branchName != null && !passOn) {
                err.println("porelo: --branch names where work is passed on; it needs --pass-on");
                err.flush();
                return 2;
            }
            // Not judged by the project file's pattern again: the start settled the branch against
            // the file of its day and recorded it, and a resume after the file changed keeps it.
            // Only that git can name it, since this is what pushes with force to the forge.
            if (branchName != null
                    && !org.fuin.porelo.core.project.BranchScheme.refFormat(branchName)) {
                err.println("porelo: '" + branchName + "' is not a name git takes for a branch");
                err.flush();
                return 2;
            }
            final String branch =
                    passOn
                            ? branchName != null
                                    ? branchName
                                    : "porelo/"
                                            + java.util.Objects.requireNonNull(ref)
                                                    .substring(GitGate.INCOMING.length())
                            : null;
            final GitHttpServer.Upstream through =
                    branch == null
                            ? null
                            : new GoingOnPassing(
                                    gate,
                                    java.util.Objects.requireNonNull(ref)
                                            .substring(GitGate.INCOMING.length()),
                                    branch,
                                    hostPush != null && branchName != null,
                                    hostPush != null
                                            ? hostPushing(gate, project, ref, hostPush)
                                            : unlessMade(
                                                    project,
                                                    gate,
                                                    ref,
                                                    passingOn(gate, ref, branch)));
            if (pinned != null && !changes(pinned, ref)) {
                // Another task's ref would take this task's pushes as that task's work.
                err.println(
                        "porelo: a gate at pinned work (--pinned) takes no --ref but the pinned"
                                + " task's own, and --pass-on only with it");
                err.flush();
                return 2;
            }
            if ((pinned == null) != (pinnedRepository == null)) {
                err.println("porelo: --pinned and --pinned-repository are given together");
                err.flush();
                return 2;
            }
            final SourcePassing sources =
                    through == null
                            ? null
                            : SourceApproval.passing(
                                    context,
                                    project,
                                    GateSupport.repository(project, repository).name(),
                                    gate.mirror(),
                                    java.util.Objects.requireNonNull(ref)
                                            .substring(GitGate.INCOMING.length()),
                                    passingOnWithin(project),
                                    through,
                                    commit ->
                                            arrived(
                                                    project,
                                                    gate,
                                                    java.util.Objects.requireNonNull(ref),
                                                    branch,
                                                    commit));
            // The task's end asks its gate to go, often right after the last push.
            Runtime.getRuntime()
                    .addShutdownHook(
                            Thread.ofPlatform()
                                    .unstarted(
                                            org.fuin.porelo.core.process.ServedTask.ending(
                                                    () -> {
                                                        if (sources != null) {
                                                            sources.finish(
                                                                    passingOnWithin(project)
                                                                            .multipliedBy(2));
                                                        }
                                                    })));
            // One for both listeners: the task's port and the server's behind it.
            final GateCallers callers = GateCallers.of(context.limits(), err);
            try (sources;
                    GitHttpServer server =
                            pinned != null
                                    ? atPinnedWork(
                                            new InetSocketAddress(bound, 0),
                                            callers,
                                            token,
                                            gate,
                                            sources)
                                    : new GitHttpServer(
                                            new InetSocketAddress(bound, 0),
                                            callers,
                                            gate.mirror(),
                                            token,
                                            new GitSubprocess(context.limits()),
                                            ref,
                                            sources,
                                            GitHttpServer.PACE);
                    GateListener listener =
                            GateListener.open(
                                    new InetSocketAddress(bound, port), server.port(), callers)) {
                server.limitedBy(context.limits())
                        .within(
                                org.fuin.porelo.core.process.OwnMemory.ofThisProcess(
                                        context.paths().xdg()));

                if (ref != null && ref.startsWith(GitGate.INCOMING)) {
                    // A task's commit is signed here, never in its container. Read at each
                    // signature: a vault unlocked after the gate started is read then.
                    final String task = ref.substring(GitGate.INCOMING.length());
                    server.signing(signing(context, project.name(), task));
                }
                final String unbuilt =
                        through != null && SourceApproval.made(context, project.name(), gate)
                                ? UnbuiltPush.SOURCES_ALONE
                                : UnbuiltPush.why(through != null, !noBuilds, !buildsUnwatched);
                if (ref != null && ref.startsWith(GitGate.INCOMING) && unbuilt != null) {
                    // No build report comes while the task runs: said at the push, so the agent
                    // does not wait for one.
                    final String task = ref.substring(GitGate.INCOMING.length());
                    server.taking(
                            waits(
                                    context,
                                    project.name(),
                                    task,
                                    unbuilt(context, project.name(), task, unbuilt)));
                } else if (ref != null && ref.startsWith(GitGate.INCOMING)) {
                    // The watch started, and may end while the task runs, its reader failing:
                    // asked at each push, so a push after it is not left waiting either.
                    final String task = ref.substring(GitGate.INCOMING.length());
                    server.taking(
                            waits(
                                    context,
                                    project.name(),
                                    task,
                                    UnbuiltPush.unlessWatched(
                                            () -> watchPid(context, project.name(), task),
                                            unbuilt(
                                                    context,
                                                    project.name(),
                                                    task,
                                                    UnbuiltPush.UNWATCHED))));
                }
                if (ref != null && !reads.isEmpty()) {
                    server.reading(reads);
                }
                final GitHttpServer.@Nullable Arrivals byTrailers =
                        trailers.isEmpty() || ref == null
                                ? null
                                : new RequiredTrailers(
                                                pinnedRepository == null
                                                        ? gate.mirror()
                                                        : pinnedRepository,
                                                required,
                                                GitSubprocess.withoutConfig(context.limits()))
                                        ::judge;
                if (principal != null && signers != null && ref != null) {
                    server.judging(
                            ArrivalRecords.recording(
                                    ArrivalRecords.inOrder(
                                            byTrailers,
                                            pinned == null
                                                    ? signedArrivals(gate, ref, principal, signers)
                                                    : signedOnTop(gate, principal, signers)),
                                    projectName,
                                    ref.substring(ref.lastIndexOf('/') + 1),
                                    ArrivalRecords.held(
                                            context,
                                            projectName,
                                            ref.substring(ref.lastIndexOf('/') + 1)),
                                    ArrivalRecords.inEventLog(context),
                                    java.time.Clock.systemUTC()));
                } else if (ref != null && ref.startsWith(GitGate.INCOMING)) {
                    // No certificate, so nothing can judge: each push is accepted as before, and
                    // its line says it went unsigned rather than reading as judged.
                    server.judging(
                            ArrivalRecords.unjudged(
                                    byTrailers,
                                    projectName,
                                    ref.substring(ref.lastIndexOf('/') + 1),
                                    ArrivalRecords.held(
                                            context,
                                            projectName,
                                            ref.substring(ref.lastIndexOf('/') + 1)),
                                    ArrivalRecords.inEventLog(context),
                                    java.time.Clock.systemUTC()));
                }
                if (noPush) {
                    server.refusingPushes(NO_PUSH_SAID);
                }
                server.start();
                listener.start();
                writePidFile(err);
                out.println("mirror    " + gate.mirror());
                out.println(
                        "mode      "
                                + gate.mode().name().toLowerCase()
                                + (branch == null ? "" : ", passing " + ref + " on as " + branch));
                out.println(
                        "url       http://"
                                + address
                                + ":"
                                + listener.port()
                                + "/"
                                + project.name()
                                + ".git");
                // Not a character of it: this line goes to gate.log, which the daemon streams to
                // whatever is tailing it.
                out.println("token     not shown");
                out.flush();

                if (listener.endedWithin(java.time.Duration.ofSeconds(seconds))) {
                    throw new GateException("the gate's listener failed, so the gate ends");
                }
            }
            return 0;

        } catch (GateException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return ex.exitCode();
        }
    }

    /**
     * The judge of a certified task's commits. What was accepted elsewhere is asked at each push: a
     * task it reads may land more work while this gate serves.
     */
    private GitHttpServer.Arrivals signedArrivals(
            final GitGate gate, final String ref, final String by, final Path allowed) {
        return accepting(
                gate,
                ref.substring(GitGate.INCOMING.length()),
                (old, commit) ->
                        new SignedArrivals(
                                        gate.mirror(),
                                        by,
                                        allowed,
                                        new GitSubprocess(context.limits()),
                                        java.time.Clock.systemUTC())
                                .leavingOut(acceptedElsewhere(gate, ref, reads))
                                .limitedBy(context.limits())
                                .judge(old, commit));
    }

    /**
     * Whether a gate at pinned work is started as it may be: for reading alone, or for the pinned
     * task's own pushes.
     */
    private boolean changes(final String shown, final @Nullable String taken) {
        return taken == null
                ? !passOn
                : taken.startsWith(GitGate.INCOMING)
                        && shown.equals(
                                GitGate.PINNED + taken.substring(GitGate.INCOMING.length()));
    }

    /**
     * Returns the gate of a task at pinned work: one that shows it alone, and one that also takes
     * the task's own pushes, which the host hands over into the mirror once they are judged.
     */
    private GitHttpServer atPinnedWork(
            final InetSocketAddress at,
            final GateCallers callers,
            final TaskToken token,
            final GitGate gate,
            final GitHttpServer.@Nullable Upstream passing)
            throws java.io.IOException {
        final String shown = java.util.Objects.requireNonNull(pinned);
        final Path served = java.util.Objects.requireNonNull(pinnedRepository);
        final GitSubprocess git = new GitSubprocess(context.limits());
        final String own = ref;
        if (own == null) {
            return GitHttpServer.reviewing(at, callers, served, token, git, shown);
        }
        final String task = own.substring(GitGate.INCOMING.length());
        final GitHttpServer.Upstream then =
                principal == null
                        ? passing
                        : new RecordedArrival(gate, task, () -> pinnedHead(git), passing);
        return GitHttpServer.changing(
                at,
                callers,
                served,
                token,
                git,
                shown,
                own,
                new HandedOver(context.runner(), served, gate.mirror(), task, then));
    }

    /**
     * The judge of a certified task's commits on top of the work it is pinned to: that work is
     * somebody else's and is left out, never recorded as judged; every commit above it is the
     * task's own.
     */
    private GitHttpServer.Arrivals signedOnTop(
            final GitGate gate, final String by, final Path allowed) {
        final Path served = java.util.Objects.requireNonNull(pinnedRepository);
        final GitSubprocess git = new GitSubprocess(context.limits());
        return (old, commit) -> {
            final boolean judged = !SignedArrivals.ZERO.equals(old) && gate.accepted(old);
            return new SignedArrivals(served, by, allowed, git, java.time.Clock.systemUTC())
                    .leavingOut(java.util.List.of(pinnedHead(git)))
                    .limitedBy(context.limits())
                    .judge(judged ? old : SignedArrivals.ZERO, commit);
        };
    }

    /** Returns the full id of the work the task is pinned to, which the running gate shows. */
    private String pinnedHead(final GitSubprocess git) {
        try {
            return new String(
                            git.runOrFail(
                                    java.util.List.of(
                                            "--git-dir",
                                            java.util.Objects.requireNonNull(pinnedRepository)
                                                    .toString(),
                                            "rev-parse",
                                            "--verify",
                                            pinned + "^{commit}"),
                                    new byte[0]),
                            java.nio.charset.StandardCharsets.US_ASCII)
                    .strip();
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /**
     * Has the gate keep each commit whose whole push it accepted, once the mirror holds it and
     * before it goes on or waits; never one above work nobody accepted, which another task would
     * leave out of its own check with it.
     *
     * @param gate The gate.
     * @param task The task that pushes.
     * @param head The work the task is pinned to.
     * @param then Where the work goes on to, or {@code null} for work that waits.
     */
    record RecordedArrival(
            GitGate gate,
            String task,
            java.util.function.Supplier<String> head,
            GitHttpServer.@Nullable Upstream then)
            implements GitHttpServer.Upstream {

        /** {@inheritDoc} */
        @Override
        public void refresh() {
            // The task reads its pin.
        }

        /** {@inheritDoc} */
        @Override
        public @Nullable String passOn(final String ref, final String commit) {
            if (gate.accepted(head.get())) {
                gate.recordAccepted(task, commit);
            }
            return then == null ? null : then.passOn(ref, commit);
        }
    }

    /**
     * Returns a signature judge that has the gate keep each commit whose whole push it accepted,
     * before that push goes on or waits. What the ref held before counts as judged only when the
     * gate accepted that very commit: a gate that ended while it judged leaves the ref unjudged.
     *
     * @param gate The gate.
     * @param task The task that pushes.
     * @param signatures The judge.
     * @return A judge answering as {@code signatures} does.
     */
    static GitHttpServer.Arrivals accepting(
            final GitGate gate, final String task, final GitHttpServer.Arrivals signatures) {
        return (old, commit) -> {
            final boolean judged = !SignedArrivals.ZERO.equals(old) && gate.accepted(old);
            final String refused = signatures.judge(judged ? old : SignedArrivals.ZERO, commit);
            final String own = refused == null ? checkoutsBase(gate, task) : null;
            // What was left out unjudged below it is not accepted with it.
            if (refused == null && (own == null || gate.accepted(own))) {
                gate.recordAccepted(task, commit);
            }
            return refused;
        };
    }

    /**
     * Returns the commit a task started from where the person's checkout stood on a task's branch.
     * The person's own commits may be in it, which no task signs; the host took it itself.
     */
    private static @Nullable String checkoutsBase(final GitGate gate, final String task) {
        final TaskBase base = TaskBase.waiting(gate.mirror(), task);
        return base != null && base.tasksBranchCheckedOut()
                ? gate.commitAt(GitGate.BASE + task)
                : null;
    }

    /**
     * Returns the commits the served task brings without their being its own: its base, and where
     * the tasks it was started to read landed, each only when that very commit was accepted or is
     * on the main branch; the head of the pull request it goes on in, which the upstream holds; and
     * the base the host took from the person's checkout.
     *
     * @param gate The gate.
     * @param ref The ref the task pushes to.
     * @param reads The tasks whose landed work it reads.
     * @return Their full ids; none for any other task.
     * @throws GateException When one could not be looked up, so that the push is refused.
     */
    static java.util.List<String> acceptedElsewhere(
            final GitGate gate, final String ref, final java.util.List<String> reads) {
        final java.util.Set<String> commits = new java.util.LinkedHashSet<>();
        final String served =
                ref.startsWith(GitGate.INCOMING) ? ref.substring(GitGate.INCOMING.length()) : null;
        final String base = served == null ? null : gate.commitAt(GitGate.BASE + served);
        if (base != null) {
            commits.add(base);
        }
        // A name that is no task's reveals nothing, so nothing of it is left out either.
        reads.stream()
                .filter(task -> task.matches(Project.TASK_NAME_PATTERN))
                .flatMap(task -> gate.landed(task).stream())
                .forEach(landed -> commits.add(landed.commit()));
        final GitGate.GoingOn goingOn = served == null ? null : gate.goingOn(served);
        final String head = goingOn == null ? null : goingOn.head();
        final String own = served == null ? null : checkoutsBase(gate, served);
        return commits.stream()
                .filter(
                        commit ->
                                commit.equals(head) || commit.equals(own) || gate.accepted(commit))
                .toList();
    }
}
