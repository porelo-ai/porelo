package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.HostForgeReviewLending;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.Teardown;
import org.fuin.porelo.app.kernel.TaskPaths;
import org.fuin.porelo.app.messaging.AgentWake;
import org.fuin.porelo.app.model.BuildsNeed;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.HostCentral;
import org.fuin.porelo.app.model.MissingCredential;
import org.fuin.porelo.app.model.TaskBuilds;
import org.fuin.porelo.app.model.TaskSources;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.api.Lending;
import org.fuin.porelo.build.api.PullRequest;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.core.process.AdapterCalls;
import org.fuin.porelo.core.process.ServedTask;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.runtime.RuntimeUnreachable;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * The helper that tells a task what the build of its push did. A task's launch starts it; it asks
 * the forge from the host, with the credential the builds need, and hands each verdict into the
 * task.
 */
@Command(
        name = "watch-builds",
        hidden = true,
        mixinStandardHelpOptions = true,
        description =
                "Runs beside a task: follows what it pushes and hands each build's verdict into"
                        + " /porelo/files. Started by the task's launch.")
public class TaskWatchBuildsCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(
            index = "0",
            paramLabel = "TASK",
            description = "The task, as 'porelo task list' shows it.")
    private String container;

    @Option(
            names = "--branch",
            paramLabel = "<name>",
            required = true,
            description = "The branch the task pushes to.")
    private String branch;

    @Option(
            names = "--upstream",
            paramLabel = "<url>",
            required = true,
            description = "The repository it pushes to, as reached on this machine.")
    private String upstream;

    @Option(
            names = "--forge",
            paramLabel = "<name>",
            required = true,
            description =
                    "The build reader to ask, as the project or host names it under"
                            + " builds.adapter.")
    private String forge;

    @Option(
            names = "--api",
            paramLabel = "<url>",
            description = "The forge's API, when it is not the forge's own.")
    private String api = "";

    @Option(
            names = "--logs",
            paramLabel = "<which>",
            description =
                    "Which jobs' logs reach the task: failure (each failed one) or all. Default:"
                            + " ${DEFAULT-VALUE}")
    private String logs = "failure";

    @Option(
            names = "--builds-only",
            description = "Reads builds alone; the guarded task's gate handles its pull request.")
    private boolean buildsOnly;

    @Option(
            names = "--source",
            paramLabel = "<directory>",
            description =
                    "Follows the builds of the task's source in this directory, as its start"
                            + " recorded it, instead of the checkout's own repository.")
    private String source = TaskBuilds.OWN;

    @Option(
            names = "--from-host",
            description =
                    "The builds come from the host's file: the pull request is opened as the task.")
    private boolean fromHost;

    @Option(
            names = "--address",
            paramLabel = "<url>",
            required = true,
            description =
                    "The builds' instance, as the project or host names it under builds.address.")
    private String address;

    @Option(
            names = "--credential",
            paramLabel = "<id>",
            description =
                    "The credential, by its id, that a person settled on for reading the builds;"
                            + " without it the one that answers what the builds need is used."
                            + " Its value never leaves this process.")
    private @Nullable String credential;

    @Option(
            names = "--run",
            paramLabel = "<mark>",
            description =
                    "The run of the task this follows, as its starter read it; without it, the run"
                            + " the task has when this starts.")
    private @Nullable String run;

    @Option(
            names = "--pid-file",
            paramLabel = "<file>",
            description = "Writes this process's id here, so the poststop hook can reap it.")
    private @Nullable Path pidFile;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    /** Whether nothing can read the builds until a person acts, as the last question found. */
    private boolean unread;

    @Override
    public Integer call() {
        final PrintWriter err = spec.commandLine().getErr();
        final RunMark mark;
        try {
            mark = run == null ? null : new RunMark(run);
        } catch (final IllegalArgumentException ex) {
            err.println("porelo: --run '" + run + "' is no run's mark: " + ex.getMessage());
            err.flush();
            return 64;
        }
        if (source.isEmpty()) {
            return watch(err, "builds", running(context.containers(), container, mark));
        }
        final Path state = context.paths().tasks().containerState(container);
        final TaskSources.Source recorded;
        final int index;
        try {
            final TaskSources sources = TaskSources.recorded(context, container);
            recorded =
                    sources.all().stream()
                            .filter(each -> each.directory().equals(source))
                            .findFirst()
                            .orElse(null);
            index = recorded == null ? -1 : sources.all().indexOf(recorded);
        } catch (org.fuin.porelo.core.project.ProjectException ex) {
            err.println("porelo: " + ex.getMessage());
            return 1;
        }
        if (recorded == null
                || !recorded.address().equals(upstream)
                || !recorded.branch().equals(branch)) {
            err.println("porelo: the task's start recorded no such source");
            return 1;
        }
        final java.util.function.BooleanSupplier runs =
                running(context.containers(), container, mark);
        if (!runs.getAsBoolean() || !Files.isDirectory(state)) {
            // The task ended while this helper came up.
            return 0;
        }
        final String name = "b" + index;
        try {
            // One for one source: a release and a resume can each start it at the same moment.
            return FileLocks.holdingIfFree(
                            state.resolve(name + ".lock"),
                            context.limits(),
                            () -> watch(err, name, runs))
                    .orElse(0);
        } catch (IOException ex) {
            err.println("porelo: " + ex.getMessage());
            return 1;
        }
    }

    /**
     * Tells, at each look, whether the run this watcher follows goes on: only an answer that it
     * ended ends the watcher, and one the runtime could not give is asked again at the next look.
     * Without a mark, the first run the runtime names is the one followed; a task without one has
     * ended.
     *
     * @param containers Where the run is asked.
     * @param container The task.
     * @param given The run's mark, or {@code null} to read it at the first look.
     * @return Whether to look again.
     */
    static java.util.function.BooleanSupplier running(
            final TaskContainers containers,
            final String container,
            final @Nullable RunMark given) {
        final RunMark[] followed = {given};
        return () -> {
            final RunMark mark = followed[0];
            if (mark == null) {
                try {
                    final java.util.Optional<RunMark> found = containers.markOf(container);
                    if (found.isEmpty()) {
                        return false;
                    }
                    followed[0] = found.get();
                    return true;
                } catch (final RuntimeUnreachable ex) {
                    return true;
                }
            }
            return containers.ask(mark) != RunAnswer.ENDED;
        };
    }

    /**
     * Watches until the task ends.
     *
     * @param name Names the reader's socket and the folder its files are made in: short, since a
     *     socket's whole path is.
     * @param runs Whether the task this was started for still runs.
     */
    private int watch(
            final PrintWriter err,
            final String name,
            final java.util.function.BooleanSupplier runs) {
        if (pidFile != null) {
            try {
                org.fuin.porelo.wire.HelperPid.record(pidFile);
            } catch (IOException ex) {
                err.println("porelo: cannot write " + pidFile + ": " + ex.getMessage());
                return 1;
            }
        }
        // Started by hand at a terminal it asks once, as 'porelo vault unlock' would: it reads the
        // credential for as long as it watches. Started for a task it has no terminal and waits for
        // the vault as before.
        context.openIfShut(true, true, err);
        final TaskPaths paths = context.paths().tasks();
        final Path state = paths.containerState(container);
        final AdapterDirectory catalog = new AdapterDirectory(context.paths().adapterRoots());
        try {
            InstalledBuildReader.find(forge, context.paths().adapterRoots());
        } catch (RuntimeException ex) {
            err.println("porelo: " + ex.getMessage());
            unread = true;
            said(paths, String.valueOf(ex.getMessage()));
            return 1;
        }
        final HandIns handIns = HandIns.of(context);
        final Build.Logs policy = Build.Logs.of(logs);
        // Closed by a signal too, not only on return: the reader's close ends its process and
        // removes its socket, which a signal to this helper alone would leave behind.
        // The review service of the same adapter opens the pull request, started at the first
        // opening: an adapter that serves builds alone is still watched.
        final Lending lending = HostForgeReviewLending.forReview(context);
        final ReviewSide review =
                new ReviewSide(
                        () -> new ReviewAdapter(catalog, forge),
                        state.resolve("review.sock"),
                        context.limits(),
                        lending);
        try (InstalledBuildReader reader =
                        new InstalledBuildReader(
                                forge,
                                catalog,
                                state.resolve(name + ".sock"),
                                context.limits(),
                                AdapterCalls.to(forge),
                                lending);
                ReviewSide closingReview = review;
                Teardown closing =
                        Teardown.arm(
                                ServedTask.ending(
                                        () -> {
                                            reader.close();
                                            review.close();
                                        }))) {
            final BuildWatch.Forge asked =
                    new BuildWatch.Forge() {
                        @Override
                        public String head(final String asked) {
                            return reader.head(target(), asked);
                        }

                        @Override
                        public Build build(final String commit) {
                            return reader.build(target(), commit, policy);
                        }

                        @Override
                        public @Nullable PullRequest openPullRequest(final String from) {
                            return fromHost
                                    ? openedThrough(
                                            reader.description(),
                                            review::opening,
                                            pullRequestTarget(),
                                            from)
                                    : projectPullRequest(from, state);
                        }
                    };
            final BuildWatch watch =
                    new BuildWatch(
                            asked,
                            (file, content) ->
                                    handIns.give(container, file, content, HandIns.PORELO),
                            new TaskBuilds(paths),
                            container,
                            HandIns.runOf(paths, container),
                            branch,
                            state.resolve(name),
                            Clock.systemUTC(),
                            duration -> {
                                // After each round, so a verdict and the logs it names arrive
                                // before the line naming them.
                                new AgentWake(context).announceFiles(container);
                                waitFor(
                                        duration,
                                        context.limits().polling(STEP),
                                        () -> vaultStamp(),
                                        step -> Thread.sleep(step.toMillis()));
                            },
                            why -> {
                                err.println(
                                        why.isEmpty()
                                                ? "porelo: the forge answers"
                                                : "porelo: " + why);
                                err.flush();
                                said(paths, why);
                            });
            watch.withLimits(context.limits());
            if (buildsOnly) {
                watch.withoutPullRequests();
            }
            if (!source.isEmpty()) {
                watch.ofSource(source);
            }
            watch.run(() -> Files.isDirectory(state) && runs.getAsBoolean());
            return 0;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return 0;
        } catch (RuntimeException ex) {
            // A reader that will not start or speaks another version: said where a person looks,
            // not only here.
            err.println("porelo: " + ex.getMessage());
            unread = true;
            said(paths, String.valueOf(ex.getMessage()));
            return 1;
        }
    }

    /** What opens a pull request: the adapter's review service, as far as opening goes. */
    interface Opening {

        /**
         * Tells whether the adapter serves a review function.
         *
         * @param function The function, as the contract spells it.
         * @return Whether its describe names it.
         */
        boolean serves(String function);

        /**
         * Opens a pull request, or answers the open one.
         *
         * @param access The API and the token.
         * @param upstream The repository as the project file names it.
         * @param branch The branch.
         * @param title Its title, or null for the newest commit's subject.
         * @return The pull request.
         */
        PullRequest open(
                ForgeAccess access, String upstream, String branch, @Nullable String title);
    }

    /**
     * Opens a task's pull request through the adapter's review service, started only now and only
     * when the build reader's own describe, which is the same executable's, names the review
     * service and its {@code open} function: an adapter that serves builds alone is not started a
     * second time.
     *
     * @param described The adapter's describe, as the build reader got it.
     * @param review Starts the review service.
     * @param at Where and with what.
     * @param branch The branch.
     * @return The pull request; {@code null} when the adapter does not serve {@code open}, which
     *     opens nothing.
     */
    static @Nullable PullRequest openedThrough(
            final org.fuin.porelo.wire.adapter.AdapterDescription described,
            final java.util.function.Supplier<Opening> review,
            final Target at,
            final String branch) {
        if (!described.serves("review", "open")) {
            return null;
        }
        final Opening opening = review.get();
        if (!opening.serves("open")) {
            return null;
        }
        // No title: the adapter takes the newest commit's subject.
        return opening.open(new ForgeAccess(at.api(), at.token()), at.upstream(), branch, null);
    }

    /** Opens through the project's review adapter; a missing function reads no secret. */
    static @Nullable PullRequest openedThrough(
            final java.util.function.Supplier<Opening> review,
            final java.util.function.Supplier<Target> target,
            final String branch) {
        final Opening opening = review.get();
        if (!opening.serves("open")) return null;
        final Target at = target.get();
        return opening.open(new ForgeAccess(at.api(), at.token()), at.upstream(), branch, null);
    }

    /** Resolves once so a project change cannot send a token to the previous adapter. */
    private @Nullable PullRequest projectPullRequest(final String name, final Path state) {
        final var instance = BuildTarget.reviewInstance(context, upstream, container);
        InstalledBuildReader.find(instance.adapter(), context.paths().adapterRoots());
        final AdapterDirectory catalog = new AdapterDirectory(context.paths().adapterRoots());
        try (ReviewSide side =
                new ReviewSide(
                        () -> new ReviewAdapter(catalog, instance.adapter()),
                        state.resolve("review.sock"),
                        context.limits(),
                        HostForgeReviewLending.forReview(context))) {
            return openedThrough(
                    side::opening,
                    () -> BuildTarget.pullRequest(context, upstream, instance),
                    name);
        }
    }

    private record ReviewAdapter(AdapterDirectory catalog, String name) {}

    /** The adapter's review service, started when it is first asked and ended with the watch. */
    private static final class ReviewSide implements AutoCloseable {

        private final java.util.function.Supplier<ReviewAdapter> adapters;

        private final Path socket;

        private final org.fuin.porelo.wire.LimitFactors limits;

        private final Lending lending;

        private @Nullable InstalledReviewReader started;

        ReviewSide(
                final java.util.function.Supplier<ReviewAdapter> adapters,
                final Path socket,
                final org.fuin.porelo.wire.LimitFactors limits,
                final Lending lending) {
            this.adapters = adapters;
            this.socket = socket;
            this.limits = limits;
            this.lending = lending;
        }

        synchronized Opening opening() {
            if (started == null) {
                final ReviewAdapter adapter = adapters.get();
                started =
                        new InstalledReviewReader(
                                adapter.name(),
                                adapter.catalog(),
                                socket,
                                limits,
                                AdapterCalls.to(adapter.name()),
                                lending);
            }
            final InstalledReviewReader reader = started;
            return new Opening() {
                @Override
                public boolean serves(final String function) {
                    return reader.serves(function);
                }

                @Override
                public PullRequest open(
                        final ForgeAccess access,
                        final String upstream,
                        final String branch,
                        final @Nullable String title) {
                    return reader.open(access, upstream, branch, title, null, null);
                }
            };
        }

        @Override
        public synchronized void close() {
            if (started != null) {
                started.close();
                started = null;
            }
        }
    }

    /** How often a wait looks whether the vault changed. */
    static final Duration STEP = Duration.ofSeconds(5);

    /**
     * Waits, but no longer than until the vault changes: a credential replaced after the forge
     * refused it is then asked with at once, not after the wait for a person to fix it.
     *
     * @param total How long to wait at most.
     * @param every How often it looks whether the vault changed.
     * @param stamp What the vault looks like now; any change ends the wait.
     * @param sleep How a step is waited.
     * @throws InterruptedException When the watch is to end.
     */
    static void waitFor(
            final Duration total,
            final Duration every,
            final java.util.function.Supplier<Object> stamp,
            final BuildWatch.Sleeper sleep)
            throws InterruptedException {
        final Object before = stamp.get();
        Duration left = total;
        while (!left.isZero() && !left.isNegative()) {
            final Duration step = left.compareTo(every) < 0 ? left : every;
            sleep.sleep(step);
            left = left.minus(step);
            if (!java.util.Objects.equals(before, stamp.get())) {
                return;
            }
        }
    }

    /** The vault file's last change, or "" when there is none. */
    private Object vaultStamp() {
        try {
            return Files.getLastModifiedTime(context.paths().vault().vaultFile());
        } catch (IOException ex) {
            return "";
        }
    }

    /** What a person has to store, when that is what keeps the builds from being read. */
    private @Nullable MissingCredential missing() {
        try {
            return BuildsNeed.missing(
                    context, builds(), upstream, "restart", HostCentral.ATTRIBUTES);
        } catch (RuntimeException ex) {
            // Said in the sentence beside it.
            return null;
        }
    }

    private void said(final TaskPaths paths, final String problem) {
        try {
            final TaskBuilds builds = new TaskBuilds(paths);
            if (source.isEmpty()) {
                builds.reader(container, forge, problem);
            } else {
                builds.source(
                        container,
                        source,
                        new TaskBuilds.SourceView(
                                forge,
                                problem,
                                unread && !problem.isEmpty(),
                                List.of(),
                                unread && !problem.isEmpty() ? missing() : null));
            }
        } catch (IOException ex) {
            // Only the view is missing it; the log above has it.
        }
    }

    /** The builds this helper follows, as the project or host names them. */
    private Builds builds() {
        return new Builds(forge, address, api, logs, credential);
    }

    /**
     * Returns what a question to the forge carries, the credential that answers the builds' need,
     * read for this one question.
     *
     * @throws BuildWatch.NotNow When no credential answers, the vault is shut or does not hold the
     *     value, which the task is told as it is.
     */
    private Target target() {
        try {
            final Target target = BuildTarget.of(context, upstream, api, builds());
            unread = false;
            return target;
        } catch (BuildWatch.NotNow ex) {
            // A shut vault is opened by itself sooner or later; an entry is not stored by itself.
            unread = ex.reason() != BuildWatch.NotNow.Reason.VAULT_SHUT;
            throw ex;
        } catch (org.fuin.porelo.core.project.ProjectException ex) {
            unread = true;
            throw new BuildWatch.NotNow(
                    BuildWatch.NotNow.Reason.API_REFUSED, String.valueOf(ex.getMessage()));
        }
    }

    /**
     * Returns what opening the task's pull request carries: on a host the task's own forge token,
     * never the builds credential, which there is the person's.
     *
     * @throws BuildWatch.NotNow When the vault is shut, or the task's own token is not kept.
     */
    private Target pullRequestTarget() {
        return BuildTarget.pullRequest(context, upstream, api, fromHost, container);
    }
}
