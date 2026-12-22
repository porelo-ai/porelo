package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.TaskBuilds;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.BuildRefused;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.LendingRefused;
import org.fuin.porelo.build.api.PullRequest;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * Follows every commit a task pushes to its branch and hands each build's verdict into the task as
 * it changes, and a failing job's log beside it. The task asks nothing and holds no forge
 * credential: this runs on the host, as a helper of the task's launch.
 *
 * <p>A verdict is final only once no workflow of the commit runs or waits, and even then the commit
 * stays watched: a workflow that starts later, such as a Build started by hand after a check that
 * finished first, is followed again and replaces the file. A finished commit is asked every {@link
 * #SETTLED} and left alone {@link #DEADLINE} after its last change; an unfinished one at the
 * deadline, said; every one when the task stops.
 */
public final class BuildWatch {

    /**
     * How often the forge is asked: often enough that a verdict arrives soon, seldom enough for a
     * shared limit.
     */
    static final Duration POLL = Duration.ofSeconds(20);

    /** How long one commit's build is waited for. */
    static final Duration DEADLINE = Duration.ofHours(2);

    /**
     * How often a commit whose verdict is final is asked again, for a workflow that starts later.
     */
    static final Duration SETTLED = Duration.ofMinutes(2);

    /**
     * How long a forge may take to show a build of a commit just pushed before "no build" is said.
     */
    static final Duration GRACE = Duration.ofMinutes(2);

    /**
     * How long to wait after a refusal a person has to fix: a replaced credential is then used
     * without a restart.
     */
    static final Duration REFUSED = Duration.ofMinutes(10);

    private final Forge forge;

    private final Delivery delivery;

    private final TaskBuilds builds;

    private final String container;

    private final String run;

    private final String branch;

    private final Path scratch;

    private final Clock clock;

    private final Sleeper sleeper;

    private final java.util.function.Consumer<String> trouble;

    /**
     * What {@link #trouble} was told last; {@code null} before the first round, so a clean start is
     * said too.
     */
    private @Nullable String troubleSaid;

    /** The commits being watched, by sha, oldest push first. */
    private final Map<String, Watched> watched = new LinkedHashMap<>();

    /** Where the branch pointed when last asked; a change is a push. */
    private @Nullable String head;

    /** Whether this run of the task pushed: only then is there a pull request to open. */
    private boolean pushed;

    /**
     * Whether the pull request is settled - open, or the reader opens none - so it is not asked
     * again.
     */
    private boolean pullRequestSettled;

    private boolean opensPullRequests = true;

    /** The directory whose source is watched, or the checkout's own repository. */
    private String source = TaskBuilds.OWN;

    /** {@link #POLL} under the account's factors. */
    private Duration poll = POLL;

    /** {@link #DEADLINE} under the account's factors. */
    private Duration deadline = DEADLINE;

    /** {@link #SETTLED} under the account's factors. */
    private Duration settledPoll = SETTLED;

    /** {@link #GRACE} under the account's factors. */
    private Duration grace = GRACE;

    /** {@link #REFUSED} under the account's factors. */
    private Duration refusedWait = REFUSED;

    /** When a pull request the forge would not open may be asked for again. */
    private @Nullable Instant pullRequestAgain;

    /** The forge, as the watch asks it: the reader and the token behind it. */
    public interface Forge {

        /**
         * Returns where the task's branch points.
         *
         * @param branch The branch.
         * @return The sha; "" when the forge has no such branch.
         * @throws BuildRefused When the forge would not answer.
         */
        String head(String branch);

        /**
         * Returns what a commit's build did.
         *
         * @param commit The sha.
         * @return The build.
         * @throws BuildRefused When the forge would not answer.
         */
        Build build(String commit);

        /**
         * Opens the pull request from the task's branch, or answers the one already open.
         *
         * @param branch The branch.
         * @return It; {@code null} when the forge's reader opens none.
         * @throws BuildRefused When the forge would not answer or not open it.
         */
        default @Nullable PullRequest openPullRequest(final String branch) {
            return null;
        }
    }

    /**
     * Porelo cannot ask the forge yet, for a reason on this machine rather than the forge's: the
     * vault is shut, or does not hold the entry. The task is told why, and the watch asks again at
     * the next round.
     */
    public static final class NotNow extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /** Why the credential is unavailable on this machine. */
        public enum Reason {
            /** The vault cannot be read. */
            VAULT_SHUT,
            /** The readable vault does not contain the named entry. */
            ENTRY_MISSING,
            /** The instance's API is refused for the token, whatever the vault holds. */
            API_REFUSED
        }

        private final Reason reason;

        /**
         * Returns why the credential is unavailable.
         *
         * @return The named reason.
         */
        public Reason reason() {
            return reason;
        }

        /**
         * Constructor with a named reason.
         *
         * @param reason Why the credential is unavailable.
         * @param why What a person has to do.
         */
        public NotNow(final Reason reason, final String why) {
            super(why);
            this.reason = reason;
        }

        /**
         * Constructor.
         *
         * @param why What a person has to do.
         */
        public NotNow(final String why) {
            this(Reason.VAULT_SHUT, why);
        }
    }

    /** Hands a file into the task, as Porelo. */
    @FunctionalInterface
    public interface Delivery {

        /**
         * Hands it in.
         *
         * @param name Its name in {@code /porelo/files}.
         * @param file Its content.
         * @return What the task holds now.
         * @throws IOException When it could not be placed.
         */
        HandIns.HandedFile give(String name, Path file) throws IOException;
    }

    /** Waits, so a test need not. */
    @FunctionalInterface
    public interface Sleeper {

        /**
         * Waits.
         *
         * @param duration How long.
         * @throws InterruptedException When the watch is to end.
         */
        void sleep(Duration duration) throws InterruptedException;
    }

    /** One commit being watched, and the verdict the task was last given for it. */
    private static final class Watched {

        private final Instant pushed;

        private @Nullable Build told;

        private Instant since;

        /** Since when its build has waited for a verdict: its push, or the run that reopened it. */
        private Instant opened;

        /** When it was last asked while final, or {@code null} while it is not. */
        private @Nullable Instant settled;

        /** When what the task was told of it last changed. */
        private Instant changed;

        /** What was last written down of it, so a change of its runs alone is recorded on it. */
        private TaskBuilds.@Nullable Seen seen;

        Watched(final Instant pushed) {
            this.pushed = pushed;
            this.since = pushed;
            this.opened = pushed;
            this.changed = pushed;
        }
    }

    /**
     * Constructor.
     *
     * @param forge What is asked.
     * @param delivery How a file reaches the task.
     * @param builds Where verdicts are written down.
     * @param container The task.
     * @param run Its current run's container id.
     * @param branch The branch it pushes to.
     * @param scratch A directory of the task's own state, for the files before they are handed in.
     * @param clock What time it is.
     * @param sleeper How to wait.
     * @param trouble Told what keeps the watch from asking the forge each time it changes, and ""
     *     once it asks again.
     */
    public BuildWatch(
            final Forge forge,
            final Delivery delivery,
            final TaskBuilds builds,
            final String container,
            final String run,
            final String branch,
            final Path scratch,
            final Clock clock,
            final Sleeper sleeper,
            final java.util.function.Consumer<String> trouble) {
        this.forge = forge;
        this.delivery = delivery;
        this.builds = builds;
        this.container = container;
        this.run = run;
        this.branch = branch;
        this.scratch = scratch;
        this.clock = clock;
        this.sleeper = sleeper;
        this.trouble = trouble;
    }

    /**
     * Puts the watch's waits under the account's time factors: how often it asks, after a refusal
     * too, under {@code polling}, how long it waits for a forge under {@code services}.
     *
     * @param limits The factors.
     * @return This watch.
     */
    public BuildWatch withLimits(final org.fuin.porelo.wire.LimitFactors limits) {
        poll = limits.polling(POLL);
        settledPoll = limits.polling(SETTLED);
        deadline = limits.services(DEADLINE);
        grace = limits.services(GRACE);
        refusedWait = limits.polling(REFUSED);
        return this;
    }

    /**
     * Leaves pull requests to the guarded task's gate and delivers builds alone.
     *
     * @return This watch.
     */
    public BuildWatch withoutPullRequests() {
        opensPullRequests = false;
        return this;
    }

    /**
     * Watches the branch of one of the task's sources: its verdicts are kept and handed in under
     * its directory, and where its branch points first is a push already, since a release is what
     * starts this watch.
     *
     * @param directory The source's directory.
     * @return This watch.
     */
    public BuildWatch ofSource(final String directory) {
        source = directory;
        return withoutPullRequests();
    }

    /**
     * Watches until the task stops.
     *
     * @param running Whether the task still runs, asked before every round.
     * @throws InterruptedException When the watch is to end.
     */
    public void run(final BooleanSupplier running) throws InterruptedException {
        resume();
        while (running.getAsBoolean()) {
            sleeper.sleep(round());
        }
    }

    /**
     * Asks the forge once about the branch and every commit being watched, and hands in what
     * changed.
     *
     * @return How long to wait before the next round.
     */
    Duration round() {
        try {
            follow(forge.head(branch));
            pullRequest();
            for (final Map.Entry<String, Watched> each : List.copyOf(watched.entrySet())) {
                build(each.getKey(), each.getValue());
            }
            troubled("");
            return poll;
        } catch (BuildRefused ex) {
            return refused(ex);
        } catch (NotNow ex) {
            troubled(String.valueOf(ex.getMessage()));
            tellAll(Build.unknown(String.valueOf(ex.getMessage())));
            return poll;
        } catch (LendingRefused ex) {
            // Nothing was sent. A removal under way ends by itself, so it is asked again as a forge
            // that does not answer is; an address refused waits as a refused credential does.
            final String why = "the forge was not asked: " + ex.getMessage();
            troubled(why);
            tellAll(Build.unknown(why));
            return ex.exitCode() == 77 ? refusedWait : poll;
        } catch (BuildReaderException ex) {
            // The installation, not the forge: every commit waiting says so, and the watch tries
            // again later.
            troubled("Porelo cannot read builds: " + ex.getMessage());
            tellAll(Build.unknown("Porelo cannot read builds: " + ex.getMessage()));
            return refusedWait;
        }
    }

    /**
     * Says what keeps the watch from asking, once each time it changes. Beside the verdicts,
     * because before the first push no commit is followed and a verdict would reach nobody: the
     * vault shut at a task's start was said nowhere.
     */
    private void troubled(final String why) {
        if (!why.equals(troubleSaid)) {
            troubleSaid = why;
            trouble.accept(why);
        }
    }

    /**
     * Takes up the commits this run already watched, so a resumed task is not told twice or told
     * nothing.
     */
    private void resume() {
        String last = null;
        try {
            for (final TaskBuilds.Seen seen : builds.record(container, source)) {
                if (!seen.run().equals(run)) {
                    continue;
                }
                last = seen.commit();
                final Watched each =
                        watched.computeIfAbsent(seen.commit(), any -> new Watched(clock.instant()));
                each.told =
                        new Build(
                                seen.verdict(),
                                seen.jobs().stream()
                                        .map(
                                                job ->
                                                        new Build.Job(
                                                                job.name(),
                                                                job.result(),
                                                                null,
                                                                job.run(),
                                                                job.failedTests(),
                                                                job.url()))
                                        .toList(),
                                seen.detail(),
                                seen.runs().stream()
                                        .map(
                                                each2 ->
                                                        new Build.Run(
                                                                each2.name(),
                                                                each2.result(),
                                                                each2.event(),
                                                                each2.id()))
                                        .toList());
                each.seen = seen;
                // Still followed: a workflow may start later, and its verdict is the task's. Its
                // last line decides: a commit that ran again after a final verdict is not settled.
                each.settled = seen.finished() && !anyRunning(seen.runs()) ? clock.instant() : null;
            }
        } catch (IOException ex) {
            // Nothing to take up: the watch starts from where the branch points now.
        }
        head = last;
        pushed = last != null;
    }

    /**
     * A head that moved is a push: the first answer is where the branch was before the task pushed
     * anything.
     */
    private void follow(final String now) {
        if (head == null && source.isEmpty()) {
            head = now;
            return;
        }
        if (!now.isEmpty() && !now.equals(head)) {
            head = now;
            pushed = true;
            watched.putIfAbsent(now, new Watched(clock.instant()));
        }
    }

    /**
     * Opens the pull request from the task's branch once the task pushed, so the person who alone
     * approves never has to be its author. Its own refusals are its own: the builds are still told,
     * and it is asked again after {@link #REFUSED}.
     */
    private void pullRequest() {
        final Instant now = clock.instant();
        if (!opensPullRequests
                || !pushed
                || pullRequestSettled
                || pullRequestAgain != null && now.isBefore(pullRequestAgain)) {
            return;
        }
        try {
            PullRequest asked;
            try {
                asked = forge.openPullRequest(branch);
            } catch (FunctionNotSupported ex) {
                // The adapter's describe named open and it still refuses it: the same as one that
                // never did, settled and said once.
                asked = null;
            }
            final PullRequest opened = asked;
            pullRequestSettled = true;
            if (opened == null) {
                builds.pullRequest(
                        container,
                        "",
                        "this forge's adapter does not serve the review function open; open one"
                                + " from "
                                + branch
                                + " as another forge account than the person who approves it");
                return;
            }
            Directories.create(scratch);
            handIn(
                    "pull-request.txt",
                    ("branch: " + branch + "\nurl: " + opened.url() + "\n")
                            .getBytes(StandardCharsets.UTF_8));
            builds.pullRequest(container, opened.url(), "");
        } catch (BuildRefused | BuildReaderException | ForgeReviewRefused | LendingRefused ex) {
            pullRequestSettled = false;
            pullRequestAgain = now.plus(refusedWait);
            final String why =
                    ex instanceof BuildRefused refused ? refused.detail() : ex.getMessage();
            try {
                builds.pullRequest(
                        container, "", "the forge did not open the pull request: " + why);
            } catch (IOException written) {
                // Said at the next try; the builds go on.
            }
        } catch (NotNow ex) {
            // Its own credential missing is the pull request's trouble alone: the builds are still
            // told, and it is asked again later.
            pullRequestSettled = false;
            pullRequestAgain = now.plus(refusedWait);
            try {
                builds.pullRequest(
                        container, "", "the pull request is not opened: " + ex.getMessage());
            } catch (IOException written) {
                // Said at the next try; the builds go on.
            }
        } catch (IOException | HandIns.Refused ex) {
            // Not written down or not handed in: asked again next round, and the forge answers the
            // open one.
            pullRequestSettled = false;
        }
    }

    private void build(final String commit, final Watched each) {
        final Instant now = clock.instant();
        if (each.settled != null) {
            if (now.isAfter(each.changed.plus(deadline))) {
                watched.remove(commit);
                return;
            }
            if (now.isBefore(each.settled.plus(settledPoll))) {
                return;
            }
        }
        final Build build = forge.build(commit);
        if (Build.UNKNOWN.equals(build.verdict()) && now.isBefore(each.pushed.plus(grace))) {
            return;
        }
        if (Build.UNKNOWN.equals(build.verdict()) && each.settled != null) {
            // A forge that shows no build of a final commit any more has not started one: the
            // task keeps the verdict it has, asked again at the next settled round.
            each.settled = now;
            return;
        }
        // A failure while another workflow still runs is not final either: its rounds stay at 20 s
        // until the deadline.
        final boolean pending = !build.finished() || running(build);
        if (pending && each.settled != null) {
            // A workflow started after the verdict was final: followed like a new push.
            each.opened = now;
        }
        if (pending && now.isAfter(each.opened.plus(deadline))) {
            if (!build.finished()) {
                tell(
                        commit,
                        each,
                        Build.unknown(
                                "no verdict within "
                                        + deadline.toHours()
                                        + " hours; Porelo stopped"
                                        + " waiting for this build (last: "
                                        + build.verdict()
                                        + ")"));
            }
            // A final verdict stands: only the workflow beside it is no longer followed.
            watched.remove(commit);
            return;
        }
        final boolean told = tell(commit, each, build);
        // Nor is a verdict the task was not told final: the next round hands it in again.
        each.settled = told && !pending ? now : null;
    }

    /** What a run's result is while it is not finished, as the forges spell it. */
    static final java.util.Set<String> NOT_FINISHED =
            java.util.Set.of("queued", "waiting", "pending", "requested", "in_progress", "running");

    private static boolean anyRunning(final List<TaskBuilds.Run> runs) {
        return runs.stream().anyMatch(run -> NOT_FINISHED.contains(run.result()));
    }

    private static boolean running(final Build build) {
        return build.runs().stream().anyMatch(run -> NOT_FINISHED.contains(run.result()));
    }

    private Duration refused(final BuildRefused ex) {
        final String why =
                switch (ex.reason()) {
                    case RATE_LIMITED ->
                            "the forge's rate limit is reached; Porelo asks again when it resets: ";
                    case CREDENTIAL_REFUSED ->
                            "the forge refused the credential the project names for builds: ";
                    case NO_SUCH_REPOSITORY ->
                            "the forge shows the credential no such repository: ";
                    case UNREACHABLE -> "the forge did not answer: ";
                };
        troubled(why + ex.detail());
        tellAll(Build.unknown(why + ex.detail()));
        return switch (ex.reason()) {
            // Compared as durations: the poll in whole seconds lost its fraction of a second.
            case RATE_LIMITED -> {
                final Duration reset = Duration.ofSeconds(ex.retryAfterSeconds());
                yield reset.compareTo(poll) > 0 ? reset : poll;
            }
            case CREDENTIAL_REFUSED, NO_SUCH_REPOSITORY -> refusedWait;
            case UNREACHABLE -> poll;
        };
    }

    private void tellAll(final Build build) {
        for (final Map.Entry<String, Watched> each : List.copyOf(watched.entrySet())) {
            // A final verdict stands: why the forge cannot be asked now does not undo it.
            if (each.getValue().settled == null) {
                tell(each.getKey(), each.getValue(), build);
            }
        }
    }

    /**
     * Hands a verdict in when it differs from the one the task has; the logs first, so the verdict
     * names files.
     *
     * @return Whether the task now has this build: unchanged, or handed in.
     */
    private boolean tell(final String commit, final Watched each, final Build build) {
        if (each.told != null
                && each.told.verdict().equals(build.verdict())
                && same(each.told.jobs(), build.jobs())
                && each.told.detail().equals(build.detail())) {
            if (each.told.runs().equals(build.runs())) {
                return true;
            }
            if (running(build) || !running(each.told)) {
                // Only its runs changed: written down for the tile, never handed in, so the
                // agent is not woken for a workflow moving from queued to running.
                final TaskBuilds.Seen seen = each.seen;
                if (seen == null) {
                    return true;
                }
                final TaskBuilds.Seen moved =
                        new TaskBuilds.Seen(
                                seen.commit(),
                                seen.verdict(),
                                seen.jobs(),
                                seen.since(),
                                seen.detail(),
                                seen.run(),
                                runs(build));
                try {
                    builds.write(container, source, moved);
                    each.seen = moved;
                    each.told =
                            new Build(
                                    each.told.verdict(),
                                    each.told.jobs(),
                                    each.told.detail(),
                                    build.runs());
                } catch (IOException ex) {
                    // Written down at the next round.
                }
                return true;
            }
            // The last run the task was told is running ended: handed in, so the task's file does
            // not keep it running, and the commit settles only once the task has it.
        }
        final Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        if (each.told == null || !each.told.verdict().equals(build.verdict())) {
            each.since = now;
        }
        final String base = TaskBuilds.fileName(source, commit);
        try {
            Directories.create(scratch);
            final List<TaskBuilds.Job> jobs = new java.util.ArrayList<>();
            for (final Build.Job job : build.jobs()) {
                final byte[] tail = job.log();
                TaskBuilds.Log log = null;
                if (tail != null) {
                    final HandIns.HandedFile handed =
                            handIn(base + "-" + (jobs.size() + 1) + ".log", tail);
                    log = new TaskBuilds.Log(handed.name(), handed.bytes(), handed.sha256());
                }
                jobs.add(
                        new TaskBuilds.Job(
                                job.name(),
                                job.result(),
                                log,
                                job.run(),
                                job.failedTests(),
                                job.url()));
            }
            final TaskBuilds.Seen seen =
                    new TaskBuilds.Seen(
                            commit,
                            build.verdict(),
                            jobs,
                            each.since.toString(),
                            build.detail(),
                            run,
                            runs(build));
            handIn(base + ".txt", TaskBuilds.file(source, seen).getBytes(StandardCharsets.UTF_8));
            builds.write(container, source, seen);
            each.seen = seen;
            each.told = build;
            each.changed = clock.instant();
            return true;
        } catch (IOException | HandIns.Refused ex) {
            // Not told: the next round tries again, since 'told' still holds what the task has.
            return false;
        }
    }

    /** Metadata may arrive after the verdict; a log's bytes alone do not change the answer. */
    private static boolean same(final List<Build.Job> told, final List<Build.Job> now) {
        return told.stream()
                .map(BuildWatch::withoutLog)
                .toList()
                .equals(now.stream().map(BuildWatch::withoutLog).toList());
    }

    private static Build.Job withoutLog(final Build.Job job) {
        return new Build.Job(
                job.name(), job.result(), null, job.run(), job.failedTests(), job.url());
    }

    private static List<TaskBuilds.Run> runs(final Build build) {
        return build.runs().stream()
                .map(run -> new TaskBuilds.Run(run.name(), run.result(), run.event(), run.id()))
                .toList();
    }

    /**
     * Hands content in through a file of the task's own state that is gone again after: Porelo
     * keeps no copy.
     */
    private HandIns.HandedFile handIn(final String name, final byte[] content) throws IOException {
        final Path file = scratch.resolve(name);
        try {
            Files.write(file, content);
            return delivery.give(name, file);
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
