package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Path;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.jspecify.annotations.Nullable;

/**
 * The git endpoint a task pushes to: where it binds, where the firewall must let the container
 * reach it, and whether the two agree.
 *
 * <p>Split out of {@code TaskRunCommand} after {@link CredentialWiring}. The three questions here
 * are one decision seen from three sides, and getting them out of step is a push that hangs until
 * it times out - which is what happened when the address was a constant and podman answered with
 * something else.
 */
final class GateWiring {

    private final PoreloContext context;

    private final CredentialWiring.Recorder recorder;

    private final Path projectFile;

    private final @Nullable String upstream;

    /** Which repository of the project this gate serves, or {@code null} for the project's own. */
    private final @Nullable String repository;

    /** The tasks whose landed work this task was started to read. */
    private java.util.List<String> reads = java.util.List.of();

    /**
     * Has the task's gate show it, read only, where the named tasks' work landed.
     *
     * @param tasks The tasks it reads.
     * @return This wiring.
     */
    GateWiring reading(final java.util.List<String> tasks) {
        this.reads = java.util.List.copyOf(tasks);
        return this;
    }

    /** The trailers each commit of the task carries, by name; empty for none. */
    private java.util.Map<String, java.util.List<String>> trailers = java.util.Map.of();

    /**
     * Has the task's gate refuse a push whose commits do not each carry, for every key, a trailer
     * line with one of its values.
     *
     * @param required The accepted values by trailer name, or empty for none.
     * @return This wiring.
     */
    GateWiring requiring(final java.util.Map<String, java.util.List<String>> required) {
        this.trailers = required;
        return this;
    }

    /**
     * Reads the trailers a gate was started with from its recorded command line.
     *
     * @param command The gate's command line.
     * @return The accepted values by trailer name; empty for none.
     */
    static java.util.Map<String, java.util.List<String>> recordedTrailers(
            final java.util.List<String> command) {
        final java.util.Map<String, java.util.List<String>> read = new java.util.LinkedHashMap<>();
        for (final String each : command) {
            if (!each.startsWith(TRAILER)) {
                continue;
            }
            final String line = each.substring(TRAILER.length());
            final int colon = line.indexOf(": ");
            if (colon > 0) {
                read.computeIfAbsent(line.substring(0, colon), key -> new java.util.ArrayList<>())
                        .add(line.substring(colon + 2));
            }
        }
        return read;
    }

    private static final String TRAILER = "--trailer=";

    /**
     * Whether the task reads another task's work, whose gate shows its pinned ref and takes nothing
     * but, with the right to push, the task's own.
     */
    private boolean reviewer;

    /**
     * Says whether the task reads another task's work.
     *
     * @param reviews Whether its recorded workspace is another task's work.
     * @return This wiring.
     */
    GateWiring reviewer(final boolean reviews) {
        this.reviewer = reviews;
        return this;
    }

    /** Starts the gate; a start that may be interrupted gives its own. */
    private final HelperStarts.Starter starter;

    /** The gate's option for a task whose start recorded no right to push. */
    static final String NO_PUSH = "--no-push";

    /** Whether the task's start recorded the right to push to its gate. */
    private boolean pushes = true;

    /**
     * Says whether the task may push to its gate.
     *
     * @param may Whether its recorded rights hold the push.
     * @return This wiring.
     */
    GateWiring pushing(final boolean may) {
        this.pushes = may;
        return this;
    }

    /** Whether a build watch reports on what this gate passes on. */
    private boolean followsBuilds = true;

    /**
     * Says whether the builds of what this gate passes on are followed: where they are not, the
     * gate tells the task at its push that no build report comes.
     *
     * @param follows Whether a build watch runs for the task.
     * @return This wiring.
     */
    GateWiring followingBuilds(final boolean follows) {
        this.followsBuilds = follows;
        return this;
    }

    /** Whether the task's build watch started, where its project follows builds. */
    private boolean watchesBuilds = true;

    /**
     * Says whether the task's build watch started: where it did not, a project that follows builds
     * is told nothing of them, and the gate says so at the push as for one that follows none.
     *
     * @param watched Whether the watch started.
     * @return This wiring.
     */
    GateWiring watchingBuilds(final boolean watched) {
        this.watchesBuilds = watched;
        return this;
    }

    /**
     * Constructor with what the run decided.
     *
     * @param context Where podman and the paths come from.
     * @param recorder Where the gate process is recorded, so a resumed task starts it again.
     * @param projectFile The project file this task runs from.
     * @param upstream Value of {@code --upstream}, or {@code null}.
     */
    GateWiring(
            PoreloContext context,
            CredentialWiring.Recorder recorder,
            Path projectFile,
            @Nullable String upstream) {
        this(context, recorder, projectFile, upstream, null);
    }

    /**
     * Constructor naming the repository this gate is for.
     *
     * @param context Where podman and the paths come from.
     * @param recorder Where the gate process is recorded, so a resumed task starts it again.
     * @param projectFile The project file this task runs from.
     * @param upstream Value of {@code --upstream}, or {@code null}.
     * @param repository Which repository of the project, or {@code null} for its own.
     */
    GateWiring(
            PoreloContext context,
            CredentialWiring.Recorder recorder,
            Path projectFile,
            @Nullable String upstream,
            @Nullable String repository) {
        this(context, recorder, projectFile, upstream, repository, ProcessBuilder::start);
    }

    /** As the other constructor, with what starts the gate. */
    GateWiring(
            PoreloContext context,
            CredentialWiring.Recorder recorder,
            Path projectFile,
            @Nullable String upstream,
            @Nullable String repository,
            HelperStarts.Starter starter) {
        this.starter = starter;
        this.context = context;
        this.recorder = recorder;
        this.projectFile = projectFile;
        this.upstream = upstream;
        this.repository = repository;
    }

    /**
     * Returns the command that serves a task's gate: apart from starting it, so what it is told is
     * checked without a {@code porelo} on the machine to start.
     *
     * @param project The task's project.
     * @param bind Where the gate listens.
     * @param port Its port.
     * @param state The task's runtime state.
     * @param taskName The task's own name.
     * @param repository Which repository of the project, or {@code null} for its own.
     * @param forgeBranch The task's branch at the forge, or {@code null} for {@code porelo/<task>}.
     * @return The command.
     */
    static java.util.List<String> serving(
            final org.fuin.porelo.core.project.Project project,
            final String bind,
            final int port,
            final java.nio.file.Path state,
            final String taskName,
            final @Nullable String repository,
            final @Nullable String forgeBranch) {
        return serving(project, bind, port, state, taskName, repository, forgeBranch, null);
    }

    /**
     * What a certified task's gate judges its arrivals by.
     *
     * @param principal The task's certificate principal, {@code task:<project>:<task>}.
     * @param signers The file of the certifiers' {@code cert-authority} lines.
     * @param hostRepository The repository on the host's own forge, {@code <project>/<repo>}, the
     *     host pushes the task's branch to, or {@code null} off a host.
     * @param goesOnIn The branch of the pull request the task goes on in, or {@code null} for one
     *     of its own.
     */
    record Certified(
            String principal,
            java.nio.file.Path signers,
            @Nullable String hostRepository,
            @Nullable String goesOnIn) {

        /**
         * A certified task off a host.
         *
         * @param principal The principal.
         * @param signers The signers file.
         */
        Certified(String principal, java.nio.file.Path signers) {
            this(principal, signers, null, null);
        }
    }

    /**
     * Returns the command that serves a task's gate, judging a certified task's arrivals.
     *
     * @param project The task's project.
     * @param bind Where the gate listens.
     * @param port Its port.
     * @param state The task's runtime state.
     * @param taskName The task's own name.
     * @param repository Which repository of the project, or {@code null} for its own.
     * @param forgeBranch The task's branch at the forge, or {@code null} for {@code porelo/<task>}.
     * @param certified What its arrivals are judged by, or {@code null} for a task with no
     *     certificate.
     * @return The command.
     */
    static java.util.List<String> serving(
            final org.fuin.porelo.core.project.Project project,
            final String bind,
            final int port,
            final java.nio.file.Path state,
            final String taskName,
            final @Nullable String repository,
            final @Nullable String forgeBranch,
            final @Nullable Certified certified) {
        return serving(
                project,
                bind,
                port,
                state,
                taskName,
                repository,
                forgeBranch,
                certified,
                java.util.List.of());
    }

    /**
     * Returns the command that serves a task's gate, showing it where the tasks it reads landed.
     *
     * @param project The task's project.
     * @param bind Where the gate listens.
     * @param port Its port.
     * @param state The task's runtime state.
     * @param taskName The task's own name.
     * @param repository Which repository of the project, or {@code null} for its own.
     * @param forgeBranch The task's branch at the forge, or {@code null} for {@code porelo/<task>}.
     * @param certified What its arrivals are judged by, or {@code null}.
     * @param reads The tasks whose landed work it reads; none for every other task.
     * @return The command.
     */
    static java.util.List<String> serving(
            final org.fuin.porelo.core.project.Project project,
            final String bind,
            final int port,
            final java.nio.file.Path state,
            final String taskName,
            final @Nullable String repository,
            final @Nullable String forgeBranch,
            final @Nullable Certified certified,
            final java.util.List<String> reads) {
        return serving(
                project,
                bind,
                port,
                state,
                taskName,
                repository,
                forgeBranch,
                certified,
                reads,
                true);
    }

    /**
     * Returns the command that serves a task's gate, telling it whether the builds of what it
     * passes on are followed.
     *
     * @param project The task's project.
     * @param bind Where the gate listens.
     * @param port Its port.
     * @param state The task's runtime state.
     * @param taskName The task's own name.
     * @param repository Which repository of the project, or {@code null} for its own.
     * @param forgeBranch The task's branch at the forge, or {@code null} for {@code porelo/<task>}.
     * @param certified What its arrivals are judged by, or {@code null}.
     * @param reads The tasks whose landed work it reads; none for every other task.
     * @param followsBuilds Whether a build watch reports on what it passes on.
     * @return The command.
     */
    static java.util.List<String> serving(
            final org.fuin.porelo.core.project.Project project,
            final String bind,
            final int port,
            final java.nio.file.Path state,
            final String taskName,
            final @Nullable String repository,
            final @Nullable String forgeBranch,
            final @Nullable Certified certified,
            final java.util.List<String> reads,
            final boolean followsBuilds) {
        return serving(
                project,
                bind,
                port,
                state,
                taskName,
                repository,
                forgeBranch,
                certified,
                reads,
                followsBuilds,
                true);
    }

    /**
     * Returns the command that serves a task's gate, telling it whether the builds of what it
     * passes on are followed and whether the task's build watch started.
     *
     * @param project The task's project.
     * @param bind Where the gate listens.
     * @param port Its port.
     * @param state The task's runtime state.
     * @param taskName The task's own name.
     * @param repository Which repository of the project, or {@code null} for its own.
     * @param forgeBranch The task's branch at the forge, or {@code null} for {@code porelo/<task>}.
     * @param certified What its arrivals are judged by, or {@code null}.
     * @param reads The tasks whose landed work it reads; none for every other task.
     * @param followsBuilds Whether the project follows the builds of what it passes on.
     * @param watched Whether the task's build watch started.
     * @param trailers The accepted values by trailer name, or empty for none.
     * @return The command.
     */
    static java.util.List<String> serving(
            final org.fuin.porelo.core.project.Project project,
            final String bind,
            final int port,
            final java.nio.file.Path state,
            final String taskName,
            final @Nullable String repository,
            final @Nullable String forgeBranch,
            final @Nullable Certified certified,
            final java.util.List<String> reads,
            final boolean followsBuilds,
            final boolean watched,
            final java.util.Map<String, java.util.List<String>> trailers) {
        final java.util.List<String> command =
                new java.util.ArrayList<>(
                        java.util.List.of(
                                PoreloBinary.path(),
                                "gate",
                                "serve",
                                // The NAME, because that is what 'gate serve' takes now. It
                                // resolves on its own side, and by the time this runs the launch
                                // has recorded where the file is - so the gate and the task cannot
                                // end up reading two different files.
                                "--project",
                                project.name(),
                                "--address",
                                bind,
                                "--port",
                                String.valueOf(port),
                                "--pid-file",
                                state.resolve("gate.pid").toString(),
                                // The one ref this task may push to: nothing else in the mirror is
                                // the task's to move.
                                "--ref",
                                org.fuin.porelo.gate.GitGate.INCOMING + taskName));
        if (project.securityClass() == org.fuin.porelo.core.project.SecurityClass.ONLINE) {
            // An online task's push goes on to the upstream at once, from here, with the host's
            // key; its container holds none.
            command.add("--pass-on");
            // As the start settled it, with the repository's own file: the gate reads the
            // project's file alone, and a resumed task waits as it did.
            command.add("--pass-on-within");
            command.add(String.valueOf(project.limits().passOn().toSeconds()));
            if (certified != null && certified.hostRepository() != null) {
                // On a host, the task's branch is porelo/<task> on the host's forge, unless it goes
                // on in a pull request's.
                command.add("--host-push");
                command.add(certified.hostRepository());
                if (certified.goesOnIn() != null) {
                    command.add("--branch");
                    command.add(certified.goesOnIn());
                }
            } else if (forgeBranch != null && !forgeBranch.equals("porelo/" + taskName)) {
                // On the recorded command line too, so a resumed task passes on where it did.
                command.add("--branch");
                command.add(forgeBranch);
            }
            if (!followsBuilds) {
                // On the recorded command line too: a resumed task's pushes are answered as before.
                command.add("--no-builds");
            } else if (!watched) {
                // Followed, but nothing reports them: told at the push as well, and on the recorded
                // command line, which a resume sets again by whether the watch is recorded.
                command.add(BUILDS_UNWATCHED);
            }
        }
        if (certified != null) {
            // On the recorded command line too: a resumed task's gate judges as it did.
            command.add("--principal");
            command.add(certified.principal());
            command.add("--signers");
            command.add(certified.signers().toString());
        }
        if (!reads.isEmpty()) {
            // On the recorded command line too: a resumed reader is shown what it was started to
            // read, and nothing more.
            command.add("--reads");
            command.add(String.join(",", reads));
        }
        // On the recorded command line too, so a resumed task's gate judges as it did; joined to
        // its option, so the value is never read as an option of its own.
        trailers.forEach(
                (key, values) ->
                        values.forEach(value -> command.add(TRAILER + key + ": " + value)));
        if (repository != null) {
            // On the recorded command line, so that resuming the task brings back a gate on the
            // same mirror. A resumed task that served the project's own repository instead would
            // offer the agent a different history under the same URL.
            command.add("--repository");
            command.add(repository);
        }
        return command;
    }

    /**
     * Returns the command that serves the gate of a task given no work.
     *
     * @param project The task's project.
     * @param bind Where the gate listens.
     * @param port Its port.
     * @param state The task's runtime state.
     * @param taskName The task's own name.
     * @param repository Which repository of the project, or {@code null} for its own.
     * @param forgeBranch The task's branch at the forge, or {@code null} for {@code porelo/<task>}.
     * @param certified What its arrivals are judged by, or {@code null}.
     * @param reads The tasks whose landed work it reads; none for every other task.
     * @param followsBuilds Whether the project follows the builds of what it passes on.
     * @param watched Whether the task's build watch started.
     * @return The command.
     */
    static java.util.List<String> serving(
            final org.fuin.porelo.core.project.Project project,
            final String bind,
            final int port,
            final java.nio.file.Path state,
            final String taskName,
            final @Nullable String repository,
            final @Nullable String forgeBranch,
            final @Nullable Certified certified,
            final java.util.List<String> reads,
            final boolean followsBuilds,
            final boolean watched) {
        return serving(
                project,
                bind,
                port,
                state,
                taskName,
                repository,
                forgeBranch,
                certified,
                reads,
                followsBuilds,
                watched,
                java.util.Map.of());
    }

    /**
     * Returns the command that serves a reviewer's gate: its pinned ref alone, from its own
     * repository, read only, and nothing passed on, judged or read beside it.
     *
     * @param project The task's project.
     * @param bind Where the gate listens.
     * @param port Its port.
     * @param state The task's runtime state.
     * @param served The task's own repository, which its pins replace.
     * @param taskName The task's own name, which names its pinned ref.
     * @param repository Which repository of the project, or {@code null} for its own.
     * @return The command.
     */
    static java.util.List<String> reviewing(
            final org.fuin.porelo.core.project.Project project,
            final String bind,
            final int port,
            final java.nio.file.Path state,
            final java.nio.file.Path served,
            final String taskName,
            final @Nullable String repository) {
        final java.util.List<String> command =
                new java.util.ArrayList<>(
                        java.util.List.of(
                                PoreloBinary.path(),
                                "gate",
                                "serve",
                                "--project",
                                project.name(),
                                "--address",
                                bind,
                                "--port",
                                String.valueOf(port),
                                "--pid-file",
                                state.resolve("gate.pid").toString(),
                                "--pinned",
                                org.fuin.porelo.gate.GitGate.PINNED + taskName,
                                // Its own repository, never the shared mirror the pin is taken
                                // from.
                                "--pinned-repository",
                                served.toString()));
        if (repository != null) {
            // On the recorded command line, so a resumed reviewer reads the same mirror.
            command.add("--repository");
            command.add(repository);
        }
        return command;
    }

    /** The gate's option for a task whose project follows builds and whose watch did not start. */
    static final String BUILDS_UNWATCHED = "--builds-unwatched";

    /**
     * Returns a gate's recorded command line, told whether the task's build watch runs: only a gate
     * that passes on at once in a project that follows builds is told.
     *
     * @param command The gate's command as recorded.
     * @param watched Whether the task's build watch is among its helpers.
     * @return The command to start it with.
     */
    static java.util.List<String> watching(
            final java.util.List<String> command, final boolean watched) {
        final java.util.List<String> result = new java.util.ArrayList<>(command);
        result.remove(BUILDS_UNWATCHED);
        if (!watched && result.contains("--pass-on") && !result.contains("--no-builds")) {
            result.add(BUILDS_UNWATCHED);
        }
        return java.util.List.copyOf(result);
    }

    /**
     * Returns the command of the gate of a task that may change the work it is pinned to: a
     * reviewer's, which also takes the task's own ref and judges what arrives there as every gate
     * does.
     *
     * @param pinned The command {@link #reviewing} gives.
     * @param own The command {@link #serving} gives for the same task.
     * @return The command.
     */
    static java.util.List<String> changing(
            final java.util.List<String> pinned, final java.util.List<String> own) {
        final java.util.List<String> command = new java.util.ArrayList<>(own);
        final int shown = pinned.indexOf("--pinned");
        // Both name its repository; the pinned part alone is what a gate of own work lacks.
        command.addAll(pinned.subList(shown, shown + 4));
        return java.util.List.copyOf(command);
    }

    /**
     * How long a helper given up on has to go when asked, before it is killed: the one grace in
     * {@link org.fuin.porelo.wire.HelperPid#GRACE}, which doctor's throwaway task gives as well.
     */
    static final java.time.Duration HELPER_GRACE = org.fuin.porelo.wire.HelperPid.GRACE;

    /**
     * The address the git gate binds: {@link org.fuin.porelo.runtime.LoopbackMapping} maps it into
     * the task, and a machine where it cannot refuses the start.
     */
    static final String GATE_BIND = "127.0.0.1";

    /** How long the gate's reachability check in the container may take. */
    static final java.time.Duration REACHABILITY_PATIENCE = java.time.Duration.ofSeconds(20);

    /**
     * Starts the task's gate and waits until it has recorded its pid.
     *
     * @return Whether the gate came up; one that did not is stopped again, and the start fails.
     */
    boolean startGate(
            TaskRunner runner,
            TaskWorkspace workspace,
            String container,
            String taskName,
            org.fuin.porelo.core.project.Project project,
            @org.jspecify.annotations.Nullable String forgeBranch,
            @org.jspecify.annotations.Nullable Certified certified,
            PrintWriter out,
            PrintWriter err) {

        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        final java.util.List<String> pinned =
                reviewer
                        ? reviewing(
                                project,
                                GATE_BIND,
                                workspace.port(),
                                state,
                                context.paths().tasks().pinnedRepository(container),
                                taskName,
                                repository)
                        : null;
        final java.util.List<String> command;
        if (pinned != null && !pushes) {
            command = pinned;
        } else {
            final java.util.List<String> own =
                    serving(
                            project,
                            GATE_BIND,
                            workspace.port(),
                            state,
                            taskName,
                            repository,
                            forgeBranch,
                            certified,
                            reads,
                            followsBuilds,
                            watchesBuilds,
                            trailers);
            if (!pushes) {
                // On the recorded command line too: a resumed task's gate refuses as it did.
                own.add(NO_PUSH);
            }
            command = pinned == null ? own : changing(pinned, own);
        }

        try {
            final ProcessBuilder builder =
                    new ProcessBuilder(
                                    org.fuin.porelo.core.process.HelperScope.command(
                                            container, "gate", command))
                            .redirectErrorStream(true)
                            .redirectOutput(RunLog.into(state.resolve("gate.log")));
            builder.environment()
                    .put(
                            "PORELO_GATE_TOKEN",
                            java.util.Objects.requireNonNull(
                                            workspace.token(), "a gated workspace has a token")
                                    .value());
            if (upstream != null) {
                builder.environment().put("PORELO_GATE_UPSTREAM", upstream);
            }
            final Process started = starter.start(HelperStarts.traced("gate", builder));
            recorder.record(
                    "gate",
                    command,
                    java.util.Map.copyOf(
                            builder.environment().entrySet().stream()
                                    .filter(entry -> entry.getKey().startsWith("PORELO_GATE_"))
                                    .collect(
                                            java.util.stream.Collectors.toMap(
                                                    java.util.Map.Entry::getKey,
                                                    java.util.Map.Entry::getValue))),
                    TaskHelpers.AFTER);
            // Until it recorded its pid nothing that cleans up can find it, and the task it
            // serves has no gate: a start that went on answered success without one.
            final HelperWait wait = new HelperWait(started, context.limits());
            if (!wait.recorded(state.resolve("gate.pid"))) {
                final String failed = wait.failed("porelo: the git gate did not come up");
                // Signalled is not yet gone: the start answers once it no longer runs, killed
                // when it did not go when asked.
                org.fuin.porelo.wire.HelperPid.end(
                        started.toHandle(),
                        context.limits().machines(HELPER_GRACE),
                        context.limits());
                err.println(
                        HelperLogEnd.afterCredentials(
                                failed,
                                state.resolve("gate.log"),
                                0,
                                CredentialWiring.vaultValues(context),
                                java.util.List.of(builder.environment().get("PORELO_GATE_TOKEN"))));
                err.flush();
                return false;
            }
            out.println("gate      " + workspace.url(project));
            final String mismatch = gateReachability(runner, container);
            if (mismatch != null) {
                err.println("porelo: " + mismatch);
                err.flush();
            }
            out.flush();
            return true;
        } catch (java.io.IOException ex) {
            err.println("porelo: could not start the git gate: " + ex.getMessage());
            err.flush();
            return false;
        }
    }

    /**
     * Asks the container where it reaches this host, and compares that with the address the
     * firewall was told to allow.
     *
     * <p>The start asked podman before it made anything; this is what the task itself sees. Where
     * the two disagreed the only symptom was a push that hung for two minutes and then failed to
     * connect. Cheap to check, so it is checked.
     *
     * @param container Container name.
     * @return {@code null} if the gate is reachable, otherwise a message saying why not, or why
     *     that is not known.
     */
    @Nullable String gateReachability(TaskRunner runner, String container) {
        try {
            final java.nio.file.Path out = java.nio.file.Files.createTempFile("porelo-hosts", "");
            try {
                final org.fuin.porelo.runtime.container.CommandOutcome outcome =
                        runner.execute(
                                container,
                                java.util.Map.of(),
                                java.util.List.of("cat", "/etc/hosts"),
                                out,
                                context.limits().machines(REACHABILITY_PATIENCE));
                if (outcome.notEnded() != null) {
                    return "whether the task reaches the git gate could not be read"
                            + WorkspaceSetup.unended(outcome);
                }
                if (!outcome.done()) {
                    return null;
                }
                return TaskWorkspace.verify(java.nio.file.Files.readString(out), "git gate");
            } finally {
                java.nio.file.Files.deleteIfExists(out);
            }
        } catch (java.io.IOException ex) {
            return null;
        }
    }
}
