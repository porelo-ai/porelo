package org.fuin.porelo.gate;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.BranchScheme;
import org.jspecify.annotations.Nullable;

/**
 * A bare mirror an agent pushes into, and from which nothing leaves unreviewed.
 *
 * <p>The agent never has the upstream's credentials and never reaches the upstream: it pushes to
 * this mirror over a local HTTP endpoint. Forwarding is a separate, explicit act by the operator.
 *
 * <p><strong>Agent pushes land under {@code refs/porelo/incoming/}, never on a branch.</strong> A
 * push to {@code refs/heads/main} would make the mirror's own branches move under the operator
 * while they are reading them, and would let an agent rewrite history that had already been
 * reviewed. Incoming refs are inert: nothing reads them but the review command.
 */
public class GitGate {

    /** Namespace every agent push lands in. */
    public static final String INCOMING = "refs/porelo/incoming/";

    /**
     * Where a judged task's push lands while its judge decides, one ref per task: only once it is
     * judged does the task's {@link #INCOMING} ref move, so that ref never holds work nobody
     * judged, even when the gate ends in between. As long as {@link #INCOMING}, so a push's
     * commands are renamed in place. Hidden from every task; nothing but the push reads it.
     */
    public static final String ARRIVING = "refs/porelo/arriving/";

    /**
     * Where work rescued from a task waits for a person, one ref per task. Apart from {@link
     * #INCOMING}, so that no task's ref reaches it whatever the task is named: nobody judged its
     * signatures, and a task named like a rescue took that work as its own.
     */
    public static final String RESCUES = "refs/porelo/rescued/";

    /**
     * Returns the ref a name of waiting work stands for: work rescued from task {@code t}, named
     * {@code t}{@link #RESCUED}, waits under {@link #RESCUES}, every other under {@link #INCOMING}.
     *
     * @param name The name a person reviews it by.
     * @return The ref.
     */
    public static String refOf(final String name) {
        return name.endsWith(RESCUED) && name.length() > RESCUED.length()
                ? RESCUES + name.substring(0, name.length() - RESCUED.length())
                : INCOMING + name;
    }

    /**
     * Returns the name a person reviews a ref's waiting work by, the reverse of {@link #refOf}.
     *
     * @param ref The ref.
     * @return The name, or {@code null} for a ref that holds no waiting work, or a task's own ref
     *     whose name would stand for another task's rescued work.
     */
    public static @Nullable String nameOf(final String ref) {
        if (ref.startsWith(RESCUES) && ref.length() > RESCUES.length()) {
            return ref.substring(RESCUES.length()) + RESCUED;
        }
        if (ref.startsWith(INCOMING) && ref.length() > INCOMING.length()) {
            final String name = ref.substring(INCOMING.length());
            return refOf(name).equals(ref) ? name : null;
        }
        return null;
    }

    /**
     * The state a reviewer's run reads, one ref per task: {@code <task>} at the pinned head. Shown
     * only to that reviewer's gate, hidden from every other task's.
     */
    public static final String PINNED = "refs/porelo/pinned/";

    /** Private ownership records, hidden from every task's Git endpoint. */
    public static final String FORWARDED = "refs/porelo/forwarded/";

    /**
     * Where a task's work landed, by the branch it was forwarded to: {@code <task>/<branch>} at the
     * forwarded commit. Hidden from every task but a reader started naming that task.
     */
    public static final String LANDED = "refs/porelo/landed/";

    /**
     * The landed work a task was started on, under the task's own name. The gate writes it from a
     * landed record as the task starts and shows it to that task alone; no push may name it.
     */
    public static final String BASE = "refs/porelo/base/";

    /**
     * The commits the gate accepted, one ref each, named by the commit: a push the signature judge
     * accepted whole, or what an approval landed. Hidden from every task; no push may name it.
     */
    static final String ACCEPTED = "refs/porelo/accepted/";

    /**
     * The branch a task goes on in, as {@code <task>/<upstream and branch, hashed>/<branch>} at the
     * head it started from. Hidden from every task.
     */
    static final String GOING_ON = "refs/porelo/going-on/";

    /**
     * What a task's branch held at the upstream when its work was refused there, one ref per task:
     * shown to that task alone, so it can bring its work up to date. No push may name it.
     */
    public static final String MOVED = "refs/porelo/moved/";

    /**
     * Where a task's work landed.
     *
     * @param branch The branch it was forwarded to.
     * @param commit The commit forwarded there.
     */
    public record Landed(String branch, String commit) {}

    /**
     * After a task's own ref: where what it never handed back is rescued to when the task is
     * removed - beside its reviewed work, never in it.
     */
    public static final String RESCUED = org.fuin.porelo.core.project.Project.RESCUED_SUFFIX;

    /**
     * Beside the mirror's refs, never served: a directory holding, per task, the commit a host's
     * pass-on last pushed to the host's forge, which the next push of that task leases on.
     */
    public static final String HOST_PUSHED = "porelo-host-pushed";

    /**
     * Ends the name, in {@link #HOST_PUSHED}, of what keeps that a task's last pass-on to its
     * host's forge ended with the forge not holding it or not saying: {@code .<task>} and this.
     */
    public static final String HOST_PUSH_UNSETTLED = ".unsettled";

    /**
     * Returns the lock a host's pass-on holds while it reads, pushes and records a branch, beside
     * the records in {@link #HOST_PUSHED}: one a branch, whichever task's name pushes there.
     *
     * @param mirror The mirror.
     * @param branch The forge branch, {@code porelo/<task>} or a pull request's.
     * @return The lock file.
     */
    public static Path hostPushLock(final Path mirror, final String branch) {
        return mirror.resolve(HOST_PUSHED)
                .resolve("." + branch.replaceFirst("^porelo/", "").replace('/', ':') + ".lock");
    }

    /** Holds a lock file while something runs, as the host's pass-on holds it. */
    @FunctionalInterface
    public interface HostPushLock {

        /** What runs while the lock is held. */
        @FunctionalInterface
        interface Locked {

            /**
             * Runs.
             *
             * @throws java.io.IOException Reading or writing failed.
             */
            void run() throws java.io.IOException;
        }

        /**
         * Runs something while holding the lock.
         *
         * @param lock The lock file, made if it is not there.
         * @param locked What runs.
         * @throws java.io.IOException Locking, reading or writing failed.
         */
        void holding(Path lock, Locked locked) throws java.io.IOException;
    }

    /**
     * Returns this gate holding the given lock while it forgets a host's record of a task's last
     * pass-on, so that no pass-on records a newer one between its check and its delete.
     *
     * @param lock How the lock a host's pass-on takes is held.
     * @return This gate.
     */
    public GitGate lockingHostPushes(final HostPushLock lock) {
        this.hostPushLock = lock;
        return this;
    }

    /**
     * Returns this gate holding the given lock while it brings its mirror up to the upstream's, so
     * that two refreshes of one mirror never work on each other's answer.
     *
     * @param lock How the lock is held; the wait for it ends when its thread is interrupted.
     * @return This gate.
     */
    public GitGate lockingRefreshes(final HostPushLock lock) {
        this.refreshLock = lock;
        return this;
    }

    private final MirrorAccess access;

    private final GitRefusals refusals;

    private final MirrorRepository repository;

    private final MirrorBackup backup;

    private final PendingReviewReader reader;

    private final PendingReadings readings;

    private final LandedRefs landedRefs;

    private final Forwarder forwarder;

    private final Path mirror;

    private final GateMode mode;

    @Nullable private final String upstreamUrl;

    private BranchScheme taskBranches = BranchScheme.DEFAULT;

    /** Where a credential for a remote comes from. Nothing, until a caller that has one says so. */
    private GitCredentials lending = GitCredentials.NONE;

    private @Nullable HostPushLock hostPushLock;

    private @Nullable HostPushLock refreshLock;

    private @Nullable PullRequests pullRequests;

    /** Whether approved work goes into a person's checkout. */
    private volatile boolean checkout;

    /** How long a push passed on to the upstream may wait for it. */
    private java.time.Duration passOnLimit = org.fuin.porelo.core.project.Limits.DEFAULT_PASS_ON;

    /** How long the gate asks after a push the forge did not answer, at most. */
    private java.time.Duration askingAfter = ASKING_AFTER;

    /** How long the upstream's host may take for its first answer. */
    private volatile java.time.Duration firstAnswer =
            org.fuin.porelo.core.process.FirstAnswer.LIMIT;

    /** What one git that reads waiting work may take; none before {@link #limitedBy}. */
    private BoundedGit.@Nullable Limit reviewLimit;

    /**
     * Returns this gate with its own limits, of time and of what reading waiting work may take,
     * under the account's factors.
     *
     * @param limits The factors.
     * @return This gate.
     */
    public GitGate limitedBy(final org.fuin.porelo.wire.LimitFactors limits) {
        this.askingAfter = askingAfter(limits);
        this.firstAnswer = org.fuin.porelo.core.process.FirstAnswer.limit(limits);
        this.reviewLimit = HeldGit.limit(limits);
        return this;
    }

    /**
     * Returns how long the gate asks after a push the forge did not answer, at most.
     *
     * @param limits The factors.
     * @return {@link #ASKING_AFTER} under {@code services}.
     */
    static java.time.Duration askingAfter(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.services(ASKING_AFTER);
    }

    /** Opens or reuses the review of a successfully pushed branch. */
    @FunctionalInterface
    public interface PullRequests {

        /**
         * Returns the review's address, refusing if the forge cannot open it.
         *
         * @param task The task whose reviewed work was pushed.
         * @param branch The pushed branch.
         * @param subject The pushed commit's subject.
         * @return The pull request's address.
         */
        String open(String task, String branch, String subject);
    }

    /**
     * Requires a forge review before a pushed approval leaves the pending queue.
     *
     * @param reviews The forge's pull requests.
     * @return This gate.
     */
    public GitGate pullRequests(PullRequests reviews) {
        pullRequests = reviews;
        return this;
    }

    /**
     * Says that approved work goes into a person's checkout, where no commit is ever replaced: the
     * person may already stand on it.
     *
     * @return This gate.
     */
    public GitGate intoCheckout() {
        checkout = true;
        return this;
    }

    /**
     * Constructor for a gate whose mirror is seeded from the upstream it forwards to.
     *
     * @param runner Runs git.
     * @param mirror Directory of the bare mirror.
     * @param mode What the gate may do.
     * @param upstreamUrl Upstream to forward to, or {@code null} if there is none.
     */
    public GitGate(CommandRunner runner, Path mirror, GateMode mode, @Nullable String upstreamUrl) {
        this(runner, mirror, mode, upstreamUrl, upstreamUrl);
    }

    /**
     * Constructor.
     *
     * <p>The two URLs are separate because a mirror may be seeded from a checkout on this machine,
     * which is never where an approved push should be forwarded.
     *
     * @param runner Runs git.
     * @param mirror Directory of the bare mirror.
     * @param mode What the gate may do.
     * @param upstreamUrl Upstream to forward to, or {@code null} if there is none.
     * @param seedUrl Repository the mirror is first cloned from, or {@code null} to start empty.
     */
    public GitGate(
            CommandRunner runner,
            Path mirror,
            GateMode mode,
            @Nullable String upstreamUrl,
            @Nullable String seedUrl) {
        this.mirror = mirror;
        this.mode = mode;
        this.upstreamUrl = upstreamUrl;
        access = new MirrorAccess(runner, mirror, () -> firstAnswer);
        refusals = new GitRefusals(mirror, upstreamUrl);
        repository =
                new MirrorRepository(
                        access,
                        mode,
                        upstreamUrl,
                        seedUrl,
                        () -> lending,
                        () -> taskBranches,
                        () -> refreshLock);
        backup = new MirrorBackup(access, repository);
        reader =
                new PendingReviewReader(access, this::passesOn, () -> readBound, () -> reviewLimit);
        readings = new PendingReadings(access, repository, reader);
        landedRefs = new LandedRefs(access, upstreamUrl, () -> lending, reader, () -> hostPushLock);
        forwarder =
                new Forwarder(
                        access,
                        mode,
                        upstreamUrl,
                        () -> lending,
                        () -> passOnLimit,
                        () -> askingAfter,
                        reader,
                        landedRefs,
                        refusals,
                        () -> forwardRefused,
                        this::openReview,
                        () -> pullRequests != null,
                        () -> checkout);
    }

    /** Opens the review through the caller's {@link PullRequests}, when it gave one. */
    private @Nullable String openReview(
            final String task, final String branch, final String subject) {
        final PullRequests reviews = pullRequests;
        return reviews == null ? null : reviews.open(task, branch, subject);
    }

    /**
     * Returns this gate keeping the task branches a project's scheme names out of the mirror.
     *
     * <p>A task's work reaches the forge under such a name, so another task's would come back into
     * the mirror every task fetches from; a person's own branches stay.
     *
     * @param scheme How the project names its tasks' branches; {@code porelo/<task>} by default.
     * @return This gate.
     */
    private @Nullable String forwardRefused;

    /**
     * Returns this gate ending a push it passes on, or an approval forwards, when the upstream has
     * not taken it within the limit, which the agent or the person approving is then told: the
     * agent's own push waits for it, and holds one of the gate's slots meanwhile.
     *
     * @param limit The project's {@code limits.pass_on}, two minutes unless it says otherwise.
     * @return This gate.
     */
    public GitGate passingOnWithin(final java.time.Duration limit) {
        this.passOnLimit = limit;
        return this;
    }

    public GitGate taskBranches(final BranchScheme scheme) {
        this.taskBranches = scheme;
        return this;
    }

    private java.util.function.@Nullable Predicate<String> passedOn;

    /**
     * Returns this gate asking for each push whether it was passed on as it came, in place of its
     * mode: such a push waits for nobody, only its rescue does.
     *
     * @param passes Whether the push of a name is such a task's.
     * @return This gate.
     */
    public GitGate passedOn(final java.util.function.Predicate<String> passes) {
        this.passedOn = passes;
        return this;
    }

    /**
     * Tells whether a task's push waits for nobody here.
     *
     * @param push The push's name.
     * @return Whether it was passed on as it came.
     */
    public boolean passesOn(final String push) {
        final java.util.function.Predicate<String> each = passedOn;
        return each == null ? mode == GateMode.ONLINE : each.test(push);
    }

    /**
     * Returns this gate refusing to forward anything, for the given reason; what stays on this
     * machine still works.
     *
     * @param why Why nothing may go upstream from here.
     * @return This gate.
     */
    public GitGate refusingForward(final String why) {
        this.forwardRefused = why;
        return this;
    }

    /**
     * Returns this gate with a credential to reach the upstream with.
     *
     * <p>Only the commands that talk to a real remote use it. Everything else here is local to this
     * machine and has nothing to authenticate to.
     *
     * @param lending Where a credential for a URL comes from.
     * @return This gate.
     */
    public GitGate using(final GitCredentials lending) {
        this.lending = lending;
        return this;
    }

    /**
     * Returns the mirror directory.
     *
     * @return Mirror path.
     */
    public Path mirror() {
        return mirror;
    }

    /**
     * Returns the mode.
     *
     * @return Gate mode.
     */
    public GateMode mode() {
        return mode;
    }

    /**
     * Creates the bare mirror if it is not there, cloning the seed when one is configured.
     *
     * @throws GateException If the mirror cannot be created.
     */
    public void initialize() {
        initialize(Runnable::run);
    }

    /**
     * As {@link #initialize()}, for a caller that makes several mirrors and copies one at a time.
     *
     * @param copying Runs the copy, once the seed's host has answered, so a silent one keeps no
     *     other copy waiting; never called where the mirror is there.
     * @throws GateException If the host does not answer or the mirror cannot be created.
     */
    public void initialize(final java.util.function.Consumer<Runnable> copying) {
        repository.initialize(copying);
    }

    /**
     * Returns this gate taking that its upstream's host left a question unanswered a moment ago, so
     * whoever waited for it does not wait again: each question fails at once, as that one did.
     *
     * @param limit How long the host was waited for.
     * @return This gate.
     */
    public GitGate leftUnanswered(final java.time.Duration limit) {
        access.leftUnanswered(limit);
        return this;
    }

    /**
     * Brings the mirror's branches up to the upstream's, before a task starts from them.
     *
     * <p><strong>A mirror is cloned from the upstream once, and approved work goes back to the
     * upstream, never into the mirror.</strong> So without this the mirror's {@code main} stayed
     * where it was cloned: the next task started from the old base, without the change approved
     * before it, and its own forward was then refused as no fast-forward (found walking a real
     * repository, 2026-10-01). The branches are taken as the upstream has them; what tasks pushed
     * waits under {@code refs/porelo/incoming/}, which this does not touch.
     *
     * <p>Only where the mirror was cloned from the upstream it forwards to, and never in an {@code
     * offline} project, which reaches no upstream. Never fatal: a task can still start from what
     * the mirror holds, and is told so.
     *
     * @return "" when it is up to date or has nothing to follow; otherwise what could not be done,
     *     to say.
     */
    public String refresh() {
        return repository.refresh();
    }

    /**
     * As {@link #refresh()}, for a reader that takes the newest or nothing.
     *
     * @throws GateException When the upstream could not be asked, saying why.
     */
    public void refreshOrFail() {
        repository.refreshOrFail();
    }

    /**
     * How many commits the upstream's main branch holds that a commit lacks.
     *
     * @param commits The number, or {@code null} when it is not known.
     * @param why Why it is not known, or {@code null}.
     */
    public record Behind(@Nullable Integer commits, @Nullable String why) {}

    /**
     * Says how far a commit is behind the upstream's main branch, as this gate's last {@link
     * #refresh} found it.
     *
     * @param commit The full commit, which the mirror holds.
     * @return The number, or why it is not known: nothing is guessed from an older copy.
     */
    public Behind behind(final String commit) {
        return repository.behind(commit);
    }

    /**
     * Brings one branch of a mirror the person's checkout seeded up to the checkout's, when a task
     * starts from that checkout.
     *
     * <p>A project with no upstream has its mirror cloned once from the checkout, and {@link
     * #refresh()} follows only an upstream: a start that said it started from the checkout gave the
     * task the commit the mirror was first cloned at (found when the red main of 2026-11-14 scanned
     * an earlier scenario's tree). Fast-forward only: a mirror ahead of the checkout (one reset
     * since, or another checkout of the same project) is never moved back; that, a diverged branch
     * or a fetch that fails keeps the mirror's, and is said with git's reason. A task's branch is
     * never brought in, as {@link #refresh()} keeps it out of the mirror every task fetches from.
     *
     * <p>A gate that forwards to an upstream is left to {@link #refresh()}, whatever the project's
     * class; one with none follows its checkout, which is on this machine, offline too.
     *
     * @param checkout The checkout's top directory.
     * @param branch The branch the task starts from, without {@code refs/heads/}.
     * @return "" when the mirror holds the checkout's commit now, or has nothing to follow;
     *     otherwise the sentence to say.
     */
    public String followCheckout(final Path checkout, final String branch) {
        return repository.followCheckout(checkout, branch);
    }

    /**
     * Says why an online task may not pass its work on as a branch: the upstream holds it already,
     * so a push with force would replace someone else's work, or the project's pattern matches the
     * upstream's default branch, so the mirror would hide it from every task.
     *
     * <p>Asked once, at the start, with the upstream's own answer and nothing cached.
     *
     * @param branch The task's branch, without {@code refs/heads/}.
     * @return Why it is refused, or {@code null}; {@code null} too for a gate with no upstream.
     */
    public @Nullable String taken(final String branch) {
        return taken(branch, false);
    }

    /**
     * As {@link #taken(String)}, for work that may go on from a branch that is there.
     *
     * @param branch The branch the work would go to.
     * @param goesOnFromIt Whether a branch the upstream holds already is no refusal.
     * @return Why it is taken, or {@code null}.
     */
    public @Nullable String taken(final String branch, final boolean goesOnFromIt) {
        return repository.taken(branch, goesOnFromIt);
    }

    /**
     * Returns where the mirror was cloned from.
     *
     * <p>Recorded by {@code git clone --bare} itself, so it is the mirror that answers rather than
     * any configuration that might since have changed.
     *
     * @return The seed URL, or {@code null} for a mirror that was created empty.
     */
    /**
     * Returns the mirror's branches and the commit each names, to tell what a refresh moved.
     *
     * @return Branch name to commit; empty for a mirror with no branch yet.
     */
    public java.util.Map<String, String> branches() {
        return repository.branches();
    }

    /**
     * Where approved work lands in a checkout that is its own source: never brought back as a
     * branch of the gate.
     */
    static final String APPROVED = "refs/heads/porelo/";

    @Nullable
    public String seededFrom() {
        return repository.seededFrom();
    }

    /**
     * Returns the refs an agent has pushed and nobody has reviewed.
     *
     * @return Incoming refs, without the namespace prefix.
     */
    public List<String> pending() {
        return reader.pending();
    }

    /**
     * Work of one task that waits for a release.
     *
     * @param task The task's name, that of the task it was rescued from for rescued work.
     * @param commits How many commits it holds that were sent nowhere, or {@code null} for a push
     *     that is no commit.
     */
    public record Unreleased(String task, @Nullable Long commits) {}

    /**
     * Returns what waits for a release with its number of commits, for a caller about to remove the
     * mirror. Unlike {@link #pending()} it fails where git could not read a ref, and leaves out a
     * push whose every commit a branch has or this gate sent on.
     *
     * @return The waiting work.
     * @throws GateException When the mirror cannot be read whole.
     */
    public List<Unreleased> unreleased() {
        return reader.unreleased();
    }

    /**
     * Returns the pending pushes with the information needed to judge them, oldest first.
     *
     * <p>Ordered by age rather than by name, because the oldest is the one most likely to have been
     * forgotten, and a forgotten queue is how a gate turns into a rubber stamp.
     *
     * @return Pending pushes.
     */
    public List<PendingPush> pendingDetail() {
        return reader.pendingDetail();
    }

    /**
     * Writes a bundle holding everything in the mirror, including the pending pushes.
     *
     * <p>A git bundle rather than a copy of the directory: it is a single file, it is verifiable
     * with {@code git bundle verify}, and it can be cloned from directly. A tarball of a live
     * repository can catch it mid-write.
     *
     * @param bundle Where to write it.
     * @throws GateException If the bundle cannot be written.
     */
    public void backup(Path bundle) {
        backup.backup(bundle);
    }

    /**
     * Tells whether a bundle is intact.
     *
     * @param bundle The bundle.
     * @return {@code true} if git can verify it.
     */
    public boolean verifyBackup(Path bundle) {
        return backup.verifyBackup(bundle);
    }

    /**
     * Restores a mirror from a bundle.
     *
     * <p>Refuses to write over an existing mirror. Restoring in place would silently discard
     * whatever the agent has pushed since the backup, which is precisely the work an operator
     * restoring a backup is least able to reconstruct.
     *
     * @param bundle The bundle to restore from.
     * @throws GateException If the mirror already exists or the bundle is unusable.
     */
    public void restore(Path bundle) {
        backup.restore(bundle);
    }

    /**
     * Tells whether a ref exists in the mirror.
     *
     * @param ref Ref name.
     * @return {@code true} if git can resolve it.
     */
    public boolean resolves(String ref) {
        return reader.resolves(ref);
    }

    /**
     * Returns the commit a ref holds in the mirror.
     *
     * @param ref Ref name.
     * @return The commit in full, or {@code null} when the mirror has no such ref.
     * @throws GateException When git could not be asked.
     */
    public @Nullable String commitAt(String ref) {
        return reader.commitAt(ref);
    }

    /**
     * Tells whether a commit is in another's history in the mirror: the same commit, or one of its
     * ancestors.
     *
     * @param commit The later commit, in full.
     * @param ancestor The commit asked about, in full.
     * @return {@code true} only when git says so; a commit not written in full, one the mirror
     *     lacks, or a git that cannot answer is {@code false}.
     */
    public boolean contains(String commit, String ancestor) {
        return reader.contains(commit, ancestor);
    }

    /**
     * Returns what an incoming ref would change, as a patch.
     *
     * <p>A mirror that was created empty has no branch to compare against, so the first review of
     * every new project would otherwise fail with a git error about an ambiguous argument. When the
     * base is missing the whole history is shown, from nothing to the ref, which is the right
     * answer: all of it is new, and every commit {@link #log} lists is in it.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param against Ref to compare against, or {@code null} for the whole history of the ref.
     * @return Unified diff.
     */
    public String review(String name, @Nullable String against) {
        return reader.review(name, against);
    }

    /**
     * The blob ids of a pending push's files, and the object format they are in.
     *
     * @param format {@code sha1} or {@code sha256}, as the mirror reports it.
     * @param byPath Each asked path the push holds, with its blob id.
     */
    public record Blobs(String format, java.util.Map<String, String> byPath) {}

    /**
     * Returns the blob id of each named file as the pending push holds it.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param paths Paths in the repository; one the push does not hold is left out.
     * @return The ids, by path.
     */
    public Blobs blobs(String name, java.util.Collection<String> paths) {
        return reader.blobs(name, paths);
    }

    /**
     * Returns file blobs from the captured revision, even if another push has arrived.
     *
     * @param waiting The captured commit.
     * @param paths Paths to read.
     * @return The ids, by path.
     */
    public Blobs blobs(Waiting waiting, java.util.Collection<String> paths) {
        return reader.blobs(waiting, paths);
    }

    /**
     * Returns what an incoming ref would change, ranked by what reading it is worth, and the patch
     * in that order.
     *
     * <p>Over the same range as {@link #review}. Renames are shown as a removal and an addition, so
     * a file moved into a place that runs - a workflow directory - is ranked by where it arrives.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param against Ref to compare against, or {@code null} for the whole history of the ref.
     * @return The ranked files and the patch.
     */
    public ReviewRanking.Review rankedReview(String name, @Nullable String against) {
        return reader.rankedReview(name, against);
    }

    /**
     * Returns a ranked review with raw and end-of-line-whitespace-ignoring counts.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param against Ref to compare against, or {@code null} for the whole history of the ref.
     * @param ignoreLineEndings Whether the patch ignores whitespace at line endings.
     * @return The ranked files and the patch, over the same range as {@link #review}.
     */
    public ReviewRanking.Review rankedReview(
            String name, @Nullable String against, boolean ignoreLineEndings) {
        return reader.rankedReview(name, against, ignoreLineEndings);
    }

    /**
     * Returns the ranked patch for one captured revision.
     *
     * @param waiting The captured commit.
     * @param against The captured base, or {@code null} for the whole history to the commit, as
     *     {@link #log(Waiting, String)} lists it.
     * @param ignoreLineEndings Whether the patch ignores whitespace at line endings.
     * @return The ranked files and patch from the same objects.
     * @throws GateException If {@code against} names nothing in the mirror.
     */
    public ReviewRanking.Review rankedReview(
            Waiting waiting, @Nullable String against, boolean ignoreLineEndings) {
        return reader.rankedReview(waiting, against, ignoreLineEndings);
    }

    /**
     * Returns the ranked patch for one captured revision, with the paths a forge's adapter and the
     * project file name as CI definitions ranked dangerous.
     *
     * @param waiting The captured commit.
     * @param against The captured base, or {@code null} for the whole history to the commit.
     * @param ignoreLineEndings Whether the patch ignores whitespace at line endings.
     * @param ciPaths Where CI definitions sit: an entry ending in "/" is a directory from the
     *     repository's root, any other entry a file name matched in every directory.
     * @return The ranked files and patch from the same objects.
     * @throws GateException If {@code against} names nothing in the mirror.
     */
    public ReviewRanking.Review rankedReview(
            Waiting waiting,
            @Nullable String against,
            boolean ignoreLineEndings,
            java.util.Collection<String> ciPaths) {
        return reader.rankedReview(waiting, against, ignoreLineEndings, ciPaths);
    }

    /**
     * Who made a commit and what its message says of its help.
     *
     * <p>Every field is the agent's own bytes, so each is cut to a length a Pending reply can carry
     * for every task at once: {@value #LONGEST_FIELD} code points for the subject, a maker and each
     * trailer, {@value #MOST_TRAILERS} trailers, {@value #LONGEST_MESSAGE} code points of message.
     *
     * @param commit In full.
     * @param subject The message's first line.
     * @param author {@code name <email>}, as git has it.
     * @param committer {@code name <email>}, as git has it.
     * @param trailers The message's trailer lines, unfolded, as git reads them.
     * @param message The whole message, or {@code null} when git's answer could not be matched to
     *     the commits one by one.
     */
    public record Made(
            String commit,
            String subject,
            String author,
            String committer,
            List<String> trailers,
            @Nullable String message) {

        /** Kept a copy. */
        public Made {
            trailers = List.copyOf(trailers);
        }

        /** What it holds, in characters, as a review's bound counts it. */
        long size() {
            long size = commit.length() + subject.length() + author.length() + committer.length();
            for (final String trailer : trailers) {
                size += trailer.length();
            }
            return message == null ? size : size + message.length();
        }
    }

    /** The most code points kept of a subject, a maker or one trailer. */
    public static final int LONGEST_FIELD = 1000;

    /** The most trailers kept of one commit. */
    public static final int MOST_TRAILERS = 50;

    /** The most code points kept of one commit's message. */
    public static final int LONGEST_MESSAGE = 16 * 1024;

    static final java.util.regex.Pattern COMMIT_ID =
            java.util.regex.Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    /**
     * Returns each commit of a pending push with its makers, newest first, over the range {@link
     * #log} shows.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param against Ref to compare against, or {@code null} for the whole history of the ref.
     * @return One per commit.
     * @throws GateException If git's answer does not have the shape it guarantees, rather than a
     *     list that could miss a commit or name the wrong maker.
     */
    public List<Made> made(String name, @Nullable String against) {
        return reader.made(name, against);
    }

    /**
     * Returns the makers and messages belonging to the captured review.
     *
     * @param waiting The captured commit.
     * @param against The captured base, or {@code null} for the whole history.
     * @return Each commit, newest first.
     * @throws GateException If {@code against} names nothing in the mirror.
     */
    public List<Made> made(Waiting waiting, @Nullable String against) {
        return reader.made(waiting, against);
    }

    /**
     * How many commits one {@code git log} of a review reads at most. A command's output is kept
     * only up to a bound, its start cut away beyond it, so a long history is read in windows of
     * commits that each stay under it, and a window that still comes back cut is read again halved.
     */
    static final int LOG_WINDOW = 5_000;

    /**
     * The most one review reads of its commits and its log together, in characters, and again of
     * its patch and its lists of changed files together: an agent can push a history or a change of
     * any size, and the daemon holding it is shared.
     */
    static final long READ_BOUND = 256L * 1024 * 1024;

    /**
     * What this gate's reviews read at most: half for the commits, half for the log, and all of it
     * for the patch and the file lists.
     */
    private long readBound = READ_BOUND;

    /**
     * Returns this gate with another bound on what one review reads.
     *
     * @param bound The most characters of commits and log together, and of the patch and the file
     *     lists together.
     * @return This gate.
     */
    GitGate readingAtMost(final long bound) {
        this.readBound = bound;
        return this;
    }

    /**
     * Returns this gate with another limit on each git that reads waiting work.
     *
     * @param limit The limit.
     * @return This gate.
     */
    GitGate readingWithin(final BoundedGit.Limit limit) {
        this.reviewLimit = limit;
        return this;
    }

    /**
     * Returns the head commit of a pending push with its makers.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @return It, or {@code null} when the ref is not a commit or git's answer cannot be trusted.
     */
    public @Nullable Made madeHead(String name) {
        return reader.madeHead(name);
    }

    /**
     * Returns the commits an incoming ref adds.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param against Ref to compare against, or {@code null} to list the whole history of the ref.
     * @return One line per commit.
     */
    public String log(String name, @Nullable String against) {
        return reader.log(name, against);
    }

    /**
     * Tells whether a branch is one a task's work is pushed to, by the project's scheme.
     *
     * @param branch The branch's short name.
     * @return Whether it is.
     */
    public boolean taskBranch(final String branch) {
        return repository.taskBranch("refs/heads/" + branch);
    }

    /**
     * Captures a default comparison base so every part of a review uses the same objects.
     *
     * <p>For a base Porelo chose: a mirror made empty has none, and its review is the whole
     * history. A base a person named goes through {@link #namedBase} instead, which refuses one
     * that names nothing.
     *
     * @param against Ref to compare against, or {@code null}.
     * @return Its full commit, or {@code null} when no base exists.
     */
    public @Nullable String reviewBase(@Nullable String against) {
        return reader.reviewBase(against);
    }

    /**
     * Captures a comparison base a person or a client named, refusing one the mirror does not hold.
     *
     * <p>Taken as no base, a mistyped or unfetched branch showed less than the work: the review
     * fell back to another range and still offered the approval.
     *
     * @param against The ref or commit named.
     * @return Its full commit.
     * @throws GateException If it names no commit in the mirror.
     */
    public String namedBase(String against) {
        return reader.namedBase(against);
    }

    /**
     * Returns the log belonging to the captured review.
     *
     * @param waiting The captured commit.
     * @param against The captured base, or {@code null} for the whole history.
     * @return One full commit id and subject per line.
     */
    public String log(Waiting waiting, @Nullable String against) {
        return reader.log(waiting, against);
    }

    /**
     * Materialises an incoming ref into a working copy somebody can open.
     *
     * <p><strong>This exists so the safe way is also the convenient one.</strong> The unsafe path -
     * fetch the agent's branch into your own checkout and push it - is two ordinary git commands
     * and needs no privilege, so nothing prevents it. What can be changed is which path is easier,
     * and an accident of convenience is only ever fixed by convenience.
     *
     * <p><strong>Safe by construction rather than by warning:</strong>
     *
     * <ul>
     *   <li><strong>The only remote is the mirror.</strong> There is nowhere to push except back to
     *       the gate, so a push from here cannot reach the upstream by mistake - it is not a
     *       restriction that can be forgotten, it is an address that is not there.
     *   <li><strong>{@code core.hooksPath} points at an empty directory</strong>, so no hook runs
     *       in this copy whatever put one there. An agent's work is about to be opened in an editor
     *       that runs git on it, and a hook is code that runs without being read.
     *   <li><strong>It is a detached checkout of the ref</strong>, not a branch, so nothing here
     *       looks like work in progress that somebody should continue.
     * </ul>
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param into Directory to create. Must not exist.
     * @return The full commit id actually checked out.
     * @throws GateException If the ref is not there, or the copy cannot be made.
     */
    public String checkout(String name, Path into) {
        return readings.checkout(name, into);
    }

    /**
     * Writes the tree of the mirror's main into a new directory, as files and nothing else.
     *
     * <p>For a task that reads its project: what it is given is what was reviewed, so only the
     * branch the mirror's HEAD names - the upstream's default, as a task's clone chooses - or
     * {@code refs/heads/main} when HEAD names none or a task's, and never what tasks pushed under
     * {@link #INCOMING}. A tree, not a clone: without a {@code .git} nothing in it is a repository
     * git would run hooks or config of.
     *
     * <p>Streamed from {@code git archive} into {@code tar}, never through a file: the directory
     * written into is the one a task is given, so a file beside a copy would double what it takes
     * on disk, clash with a repository of that name, and stay where the task sees it whenever its
     * deletion failed. Run without the system's or the account's git configuration, so no filter or
     * attribute file of this machine's changes what is written.
     *
     * @param into Directory to create. Must not exist.
     * @return The commit written.
     * @throws GateException If the mirror has no main, or it cannot be written.
     */
    public String readMain(final Path into) {
        return readings.readMain(into);
    }

    /**
     * Forwards the commit a person reviewed to the upstream.
     *
     * <p>The only method besides {@link #approveSigned} that sends anything off the machine, and it
     * is never called by anything the agent can reach. The task's gate stays up while a person
     * reads, so the ref can move under them: forwarding the ref as it stood at the approval sent a
     * push made after the review, unseen, and deleting it afterwards destroyed one that landed in
     * between. So the commit the person read is named, always, and is the one that goes; the ref is
     * removed only while it still points at what went.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param branch Upstream branch to push to.
     * @param reviewed The full id of the commit the person reviewed.
     * @return The pull request's address, or {@code null} without a forge review.
     * @throws GateException If the mode forbids forwarding, no upstream is configured, no commit is
     *     named, or the ref moved since the review.
     */
    public @Nullable String approve(String name, String branch, String reviewed) {
        return forwarder.approve(name, branch, reviewed);
    }

    /**
     * Refuses what an approval would refuse before it sends anything, for work that goes to more
     * repositories than this one: none of them gets what this one cannot take.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param branch Upstream branch to push to.
     * @param reviewed The full id of the commit the person reviewed.
     * @throws GateException As {@link #approve} throws it.
     */
    public void refuseUnforwardable(final String name, final String branch, final String reviewed) {
        forwarder.refuseUnforwardable(name, branch, reviewed);
    }

    /**
     * Binds the next approval to work that goes to other repositories alone, as {@link
     * #refuseUnforwardable} does for work that goes to the upstream too.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param reviewed The full id of the commit the person reviewed.
     * @throws GateException If the mode forbids forwarding, or the ref moved since the review.
     */
    public void bindReviewed(final String name, final String reviewed) {
        forwarder.bindReviewed(name, reviewed);
    }

    /**
     * Clears reviewed work once the repositories it is for have it; the upstream gets nothing.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param branch The branch it has there.
     * @param reviewed The full id of the commit the person reviewed.
     * @throws GateException If nothing is pending under that name, or it moved and was not bound.
     */
    public void releasedElsewhere(final String name, final String branch, final String reviewed) {
        forwarder.releasedElsewhere(name, branch, reviewed);
    }

    /**
     * Returns the last commit this gate forwarded for a task to one branch of its upstream, as its
     * private record keeps it; reads only.
     *
     * @param task The task's name.
     * @param branch The upstream branch.
     * @return The commit in full, or empty when this gate forwarded nothing of the task there.
     */
    public java.util.Optional<String> forwarded(String task, String branch) {
        return landedRefs.forwarded(task, branch);
    }

    /**
     * Returns the first of {@code <branch>-2}, {@code -3}, ... the upstream does not hold, for a
     * person whose approve met earlier work: a suggestion, never a force over the branch that is
     * taken.
     *
     * @param taken The branch that holds earlier work.
     * @return The next free branch; {@code <taken>-2} when the upstream cannot be asked.
     */
    public String nextFreeBranch(String taken) {
        return landedRefs.nextFreeBranch(taken);
    }

    /**
     * Records that a task's work landed on a branch.
     *
     * @param task The task's name.
     * @param branch The branch it was forwarded to.
     * @param commit The commit forwarded.
     */
    public void recordLanded(String task, String branch, String commit) {
        landedRefs.recordLanded(task, branch, commit);
    }

    /**
     * Says where a task's work landed.
     *
     * @param task The task's name.
     * @return One entry per branch, none while its work waits or when it never landed.
     */
    public List<Landed> landed(String task) {
        return landedRefs.landed(task);
    }

    /**
     * Says where a task's work landed by reading the mirror's files, with no git process: a fleet
     * view asks for every task twice a second.
     *
     * @param mirror The bare mirror, which need not exist.
     * @param task The task's name; anything that is no plain name has nothing.
     * @return One entry per branch, sorted by branch, as {@link #landed(String)} says them.
     */
    public static List<Landed> landedIn(Path mirror, String task) {
        return LandedRefs.landedIn(mirror, task);
    }

    /**
     * Forgets where an earlier task of this name landed its work and what this gate sent for it,
     * and nothing else of it: a new task of the name has landed nothing, its row and a reader
     * naming it would otherwise take the earlier task's work for its own, and its approval or push
     * would replace the commits of the earlier task's open pull request. The task's own ref stays,
     * which in a guarded project may hold work nobody reviewed yet.
     *
     * @param name The task's name, without the namespace prefix.
     */
    public void forgetLanded(String name) {
        landedRefs.forgetLanded(name);
    }

    /**
     * Finds the landed work a new task would start on, by reading the mirror's files alone.
     *
     * @param mirror The bare mirror of the task's repository.
     * @param task The new task.
     * @param from The task whose landed work it is.
     * @param branch The branch it landed on, or {@code null} when it landed on one.
     * @param commit The commit expected there, or {@code null} for whatever is there.
     * @return The branch and the commit.
     * @throws LandedBaseRefused When there is none, the start does not say which, or it moved.
     */
    public static Landed landedBase(
            final Path mirror,
            final String task,
            final String from,
            final @Nullable String branch,
            final @Nullable String commit) {
        return LandedRefs.baseIn(mirror, task, from, branch, commit);
    }

    /**
     * Keeps a landed commit as the base of a new task for that task's life, whatever becomes of the
     * task it is from.
     *
     * @param task The new task.
     * @param commit The full commit, as {@link #landedBase} found it.
     */
    public void keepBase(final String task, final String commit) {
        landedRefs.keepBase(task, commit);
    }

    /**
     * Takes the commit a branch of the person's checkout stands at, once, as the base of a new task
     * and for it alone. The branch itself never enters the mirror, whatever its name.
     *
     * @param task The new task, which has no base yet.
     * @param checkout The checkout's top directory.
     * @param branch The branch, without {@code refs/heads/}.
     * @return The full commit the base holds.
     * @throws GateException When the commit could not be taken whole, or the task has a base.
     */
    public String keepCheckoutsBase(final String task, final Path checkout, final String branch) {
        return landedRefs.keepCheckoutsBase(task, checkout, branch);
    }

    /**
     * Takes a base back that {@link #keepBase} kept for a start that was refused after it, only
     * while it is still that commit.
     *
     * @param task The task that did not start.
     * @param commit The full commit its start kept.
     */
    public void takeBackBase(final String task, final String commit) {
        landedRefs.takeBackBase(task, commit);
    }

    /**
     * The branch of an open pull request a task goes on in.
     *
     * @param branch The branch, which alone gets the task's work.
     * @param head The full commit the task started from.
     */
    public record GoingOn(String branch, String head) {}

    /**
     * Starts a task on the head of a pull request's branch: fetches that branch alone as the task's
     * base, and keeps where the task's work goes and what it may replace there.
     *
     * @param task The new task.
     * @param branch The pull request's branch.
     * @param head The full commit its forge answered.
     * @throws GateException.PullRequestMoved When the branch does not hold that very commit;
     *     nothing is kept.
     */
    public void goOnIn(final String task, final String branch, final String head) {
        landedRefs.goOnIn(task, branch, head);
    }

    /**
     * Keeps that the head a task started from is somebody else's work in every way: no work of the
     * task, what a removal rescued included, goes to that branch without it.
     *
     * @param task The task's name.
     * @param branch The branch of the pull request.
     * @param head The head the task started from.
     */
    public void keepsStartingHead(final String task, final String branch, final String head) {
        landedRefs.recordTheirs(task, branch, head);
    }

    /**
     * Takes back what {@link #goOnIn} and {@link #keepsStartingHead} kept for a start that was
     * refused after them.
     *
     * @param task The task's name.
     * @param branch The branch.
     * @param head The head.
     */
    public void takeBackGoingOn(final String task, final String branch, final String head) {
        landedRefs.takeBackGoingOn(task, branch, head);
    }

    /**
     * Returns the branch a task goes on in.
     *
     * @param name The task's name, or that of its rescued work.
     * @return The branch and the starting commit, or {@code null} for a task with a branch of its
     *     own.
     * @throws GateException When the record is there and cannot be read.
     */
    public @Nullable GoingOn goingOn(final String name) {
        return landedRefs.goingOn(name);
    }

    /**
     * Keeps a push the upstream did not take as the task's rescued work, which waits for a person.
     *
     * @param task The task.
     * @param commit The full commit.
     */
    public void keepRefused(final String task, final String commit) {
        landedRefs.keepRefused(task, commit);
    }

    /**
     * Drops what {@link #keepRefused} kept, when what went to the upstream since contains it.
     *
     * @param task The task.
     * @param commit The full commit that went.
     */
    public void dropRefusedIn(final String task, final String commit) {
        landedRefs.dropRefusedIn(task, commit);
    }

    /**
     * Returns the ref that keeps the landed work a task was started on.
     *
     * @param task The task.
     * @return The ref in full, or {@code null} for a task that started on a branch.
     */
    public @Nullable String baseRef(final String task) {
        return landedRefs.baseRef(task);
    }

    /**
     * Keeps that the gate accepted a commit: the signature judge the whole push that brought it, or
     * a person the work it lands.
     *
     * @param commit The full commit.
     */
    public void recordAccepted(final String commit) {
        landedRefs.recordAccepted(commit);
    }

    /**
     * Keeps that a task's work was accepted, unless it stands on a part of the pull request the
     * task goes on in that nobody accepted.
     *
     * @param name The task's name, or that of its rescued work.
     * @param commit The full commit.
     */
    public void recordAccepted(final String name, final String commit) {
        landedRefs.recordAccepted(name, commit);
    }

    /**
     * Whether the gate accepted this very commit, or the mirror's main branch holds it. Nothing is
     * inferred from a commit before or after it.
     *
     * @param commit The full commit, which the mirror holds.
     * @return Whether it does.
     * @throws GateException When git could not say.
     */
    public boolean accepted(final String commit) {
        return landedRefs.accepted(commit);
    }

    /**
     * Forgets the base an earlier task of this name was started on, and the branch it went on in.
     *
     * @param task The name a new task takes.
     */
    public void forgetBase(final String task) {
        landedRefs.forgetBase(task);
    }

    /**
     * Forgets a removed task's base, unless work of it still waits to be reviewed against it.
     *
     * @param task The removed task.
     */
    public void releaseBase(final String task) {
        landedRefs.releaseBase(task);
    }

    /**
     * Forgets the ref a task left at its gate: for an {@code online} task, whose push went on and
     * so waits for nobody, when it is removed or a new task of its name starts. Its rescue stays:
     * that work never went on, and waits. A new task of the same name otherwise met the old ref,
     * its plain push was refused with git's "fetch first", and an agent that followed the hint
     * pulled a removed task's work into its own.
     *
     * <p>What a host's pass-on last pushed for the name goes with it: a new task of the name would
     * otherwise lease its first push on the removed task's commit, refused as stale for good once
     * the forge's branch was deleted. Where it landed stays until a new task takes the name ({@link
     * #forgetLanded}).
     *
     * <p>Only the commit read at the start is deleted: a push that arrives under the name meanwhile
     * stays at the gate, and what was sent for the task and the host's record of its last pass-on
     * go only as they stood when that commit was read, so a newer push passed on meanwhile keeps
     * both. A push that arrived before the delete is refused, and nothing else of the task is
     * forgotten.
     *
     * @param name The task's name, without the namespace prefix.
     * @throws GateException.NewerPush If a newer push arrived under the name before the delete.
     */
    public void forget(String name) {
        landedRefs.forget(name);
    }

    /**
     * Captures the full commit and subject waiting under a task's name, in every gate mode.
     *
     * @param name The task's name, without the namespace prefix.
     * @return The work, or {@code null} when no ref of that name exists.
     */
    public @Nullable Waiting waiting(String name) {
        return reader.waiting(name);
    }

    /**
     * Refuses a commit that is not the one waiting under a name, in the words an approval refuses
     * it.
     *
     * @param name The task's name, without the namespace prefix.
     * @param reviewed The full id of the commit the person reviewed.
     * @throws GateException If no commit is named, it is not named in full, or another one waits.
     */
    public void requireReviewed(String name, String reviewed) {
        forwarder.reviewedCommit(name, reviewed);
    }

    /**
     * A task's work that waits at the gate, in full.
     *
     * @param commit The commit it holds.
     * @param subject Its subject line.
     */
    public record Waiting(String commit, String subject) {
        /** Refuses anything that could select a different object when used by Git. */
        public Waiting {
            if (!COMMIT_ID.matcher(commit).matches()) {
                throw new GateException("name the reviewed commit in full");
            }
        }
    }

    /**
     * Returns the work of a task's name that waits at the gate, for a start refused by name.
     *
     * @param name The task's name, without the namespace prefix.
     * @return The work, or {@code null} when nothing of that name waits.
     */
    public @org.jspecify.annotations.Nullable Waiting waitingWork(String name) {
        return reader.waitingWork(name);
    }

    /**
     * Returns the work rescued from a task of that name that waits at the gate, in every class.
     *
     * @param name The task's name, without the namespace prefix.
     * @return The work, or {@code null} when none was rescued or it is decided.
     */
    public @Nullable Waiting rescuedWork(final String name) {
        return reader.waiting(name + RESCUED);
    }

    /**
     * Gives the upstream a task's work at once, as an {@code online} task's gate does while the
     * agent's push runs.
     *
     * <p>Onto the task's own branch, and only as a fast-forward: without the task's name nothing
     * tells its earlier work from anybody else's, so nothing is replaced. With the key the host
     * lends for the upstream; the container never holds it.
     *
     * @param branch The branch at the upstream, without {@code refs/heads/}.
     * @param commit What it is to point at.
     * @return {@code null} when the upstream took it, else why not: what it said when it refused,
     *     or that it did not answer within the gate's limit.
     */
    public @org.jspecify.annotations.Nullable String passOn(String branch, String commit) {
        return forwarder.passOn(branch, commit);
    }

    /**
     * Gives the upstream a task's work at once, as {@link #passOn(String, String)} does, and keeps
     * what went there as an approval keeps it: a pull request open from that branch is the task's
     * own work, at that head. An agent that rebases replaces what this gate put there for the same
     * task, and nothing else.
     *
     * @param task The task's name, or {@code null} when the push names none: nothing is kept.
     * @param branch The branch at the upstream, without {@code refs/heads/}.
     * @param commit What it is to point at.
     * @return {@code null} when the upstream took it, else why not.
     */
    public @org.jspecify.annotations.Nullable String passOn(
            @org.jspecify.annotations.Nullable String task, String branch, String commit) {
        return forwarder.passOn(task, branch, commit);
    }

    /**
     * Says why a push to the upstream failed in the forge's own words - its {@code remote:} lines
     * and each refused ref - on one line, else in git's, never with Porelo's git command line, the
     * mirror's path, a key file's path or an address's credential.
     *
     * @param failed The failed push.
     * @return The sentence.
     */
    String refusal(final CommandException failed) {
        return refusals.refusal(failed);
    }

    /**
     * How long the gate asks after a push the forge did not answer, at most: it was slow already,
     * and a shorter pass-on limit holds here too.
     */
    private static final java.time.Duration ASKING_AFTER = java.time.Duration.ofSeconds(30);

    /**
     * Returns why nothing can be forwarded from this gate at all, before any push is looked at.
     *
     * <p>So that no hint offers an approval that will be refused: a review in an offline project,
     * or one without an upstream, says this instead of the approve command.
     *
     * @return Why, or {@code null} when this gate can forward.
     */
    public @Nullable String forwardRefusal() {
        return forwarder.forwardRefusal();
    }

    /**
     * Returns where an approval from this gate goes.
     *
     * @return The address, or {@code null} when it forwards nowhere.
     */
    public @Nullable String forwardsTo() {
        return forwarder.forwardsTo();
    }

    /**
     * Captures the work a person may approve under a name: what waits there now, refused as an
     * approval would refuse it, before anybody is asked or shown a command to run.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @return The work, with its full commit.
     * @throws GateException If nothing can be forwarded from this gate, or nothing of that name is
     *     pending.
     */
    public Waiting approvable(String name) {
        return forwarder.approvable(name);
    }

    /**
     * Captures the work pending under a name, in this gate's sense of pending: in an {@code online}
     * gate only a rescued push waits.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @return The work, with its full commit.
     * @throws GateException If nothing of that name is pending, naming what is.
     */
    public Waiting pendingWork(String name) {
        return reader.pendingWork(name);
    }

    /**
     * Forwards the commit a person reviewed to the upstream as a merge commit signed by the person
     * approving.
     *
     * <p><strong>For what the project's configuration is made of</strong> - a machine's enrolment,
     * say: every machine accepts a configuration only when its commit is signed with the project's
     * key, which is a person's, never a machine's. Approving otherwise only pushes the reviewed
     * commit, unsigned. Here the reviewed work is merged onto the upstream branch with {@code git
     * merge --no-ff -S}, in a scratch clone, so git signs with the key the person's own git is set
     * up to sign with - an ssh-agent included - and the machine never holds it. A merge that comes
     * out unsigned is not pushed.
     *
     * <p>See {@link #approve(String, String, String)} for why the commit is named: the merge is
     * made of that commit alone, and a push that arrives while the upstream is fetched is {@link
     * GateException.MovedSinceReview}, as before.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param branch Upstream branch to merge onto and push to.
     * @param scratch An empty directory to merge in; removed afterwards by the caller.
     * @param reviewed The full id of the commit the person reviewed.
     * @return The pull request's address, or {@code null} without a forge review.
     * @throws GateException If the mode forbids forwarding, no upstream is configured, no commit is
     *     named, the ref moved since the review, the merge cannot be made or signed, or the push is
     *     refused.
     */
    public @Nullable String approveSigned(
            String name, String branch, Path scratch, String reviewed) {
        return forwarder.approveSigned(name, branch, scratch, reviewed);
    }

    /**
     * The largest bundle {@link #bundle} hands out: the daemon's answer holds at most 8 MiB, 64 KiB
     * of it are left for what stands around the bundle, and base64 takes four bytes for three.
     */
    public static final long BUNDLE_LIMIT = (8L * 1024 * 1024 - 64 * 1024) / 4 * 3;

    /**
     * Writes pending work as a git bundle, for somebody who merges it elsewhere - a person who
     * signs the merge on their own computer. Only what no branch in the mirror holds yet, so work
     * on a new branch never carries history the mirror already has; the whole history only when the
     * mirror has no branch at all. A commit a branch already holds goes as itself alone.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param into The bundle file to write.
     * @return The bundle's size in bytes.
     * @throws GateException If nothing is pending under that name, or the bundle cannot be written.
     */
    public long bundle(String name, Path into) {
        return readings.bundle(name, into);
    }

    /**
     * What {@link #landed} found.
     *
     * @param landed Whether the pending work is on the branch, and the pending ref was cleared.
     * @param commit The pending commit.
     * @param detail Why not, in words; empty when it landed.
     */
    public record Landing(boolean landed, String commit, String detail) {}

    /**
     * Clears pending work that somebody merged elsewhere - a person's signed merge pushed from
     * their own computer - once, and only once, the upstream's branch holds it.
     *
     * <p>Never recorded as rejected, which is what {@link #reject} says: the work went, just not
     * through here.
     *
     * <p>Only the commit that was checked is cleared: a push or rescue that arrives under the name
     * while it is checked stays waiting for its own review, and the answer says it did not land.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param branch The upstream branch it was merged onto.
     * @return Whether it landed, and why not when it did not.
     * @throws GateException If nothing is pending under that name, or the checked commit could not
     *     be cleared.
     */
    public Landing landed(String name, String branch) {
        return forwarder.landed(name, branch);
    }

    /**
     * Discards an incoming ref without forwarding it, only while it holds the commit the rejection
     * was read from.
     *
     * <p><strong>Refused when the upstream already has the work.</strong> A push made by hand does
     * what {@code approve} does to the upstream and not what it does to the queue, so the ref stays
     * behind. Somebody tidying up then marks it discarded while the code is live - the record says
     * the opposite of what happened, which is the dangerous one of the three things a hand push
     * breaks. Whoever means it says {@code force}.
     *
     * <p>Only the commit the person reviewed is discarded: a push that arrived since waits for its
     * own review.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param reviewed The full commit the person reviewed, as {@link #waiting} answered it.
     * @param alreadyUpstream Whether the upstream is known to have this work.
     * @param force Whether to discard it anyway.
     * @throws GateException If it is upstream and force was not given, the commit is not written in
     *     full, the ref holds no commit, or the ref could not be deleted.
     * @throws GateException.NewerPushWaits If the ref no longer holds that commit, or is gone:
     *     nothing was discarded.
     */
    public void reject(
            final String name,
            final String reviewed,
            final boolean alreadyUpstream,
            final boolean force) {
        forwarder.reject(name, reviewed, alreadyUpstream, force);
    }

    /**
     * Discards an incoming ref only while it still points at the commit given, as a task's reject
     * does: a push that moved since is a commit nobody judged, and stays.
     *
     * <p>No force and no rescued ref: what a person rescued is theirs to decide, and the upstream
     * having the work is the caller's to have refused before.
     *
     * @param name Incoming ref name, without the namespace prefix.
     * @param commit The full commit the ref must still point at.
     * @throws GateException If the name is no plain push name or is rescued, the commit is not
     *     written in full, or the ref is gone or points elsewhere; nothing was deleted.
     */
    public void rejectAt(String name, String commit) {
        forwarder.rejectAt(name, commit);
    }

    /**
     * Removes the mirror, so a restore has somewhere to write.
     *
     * <p><strong>Irreversible, and the caller has to have earned it.</strong> Unreviewed pushes
     * exist only here - not on the upstream, not in a workspace, not in the bundle - so this
     * destroys the only copy of whatever was waiting. {@link #restore(Path)} deliberately refuses
     * to write over a mirror rather than calling this itself.
     */
    public void deleteMirror() {
        repository.deleteMirror();
    }
}
