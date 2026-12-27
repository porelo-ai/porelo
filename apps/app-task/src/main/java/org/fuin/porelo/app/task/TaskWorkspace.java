package org.fuin.porelo.app.task;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.TaskToken;
import org.jspecify.annotations.Nullable;

/**
 * The git gate serving one task, and the settings a container needs to use it.
 *
 * <p>The agent gets a working copy cloned from Porelo's mirror and a token that only Porelo
 * accepts. It never sees the upstream and never holds a credential for it: a push reaches {@code
 * refs/porelo/incoming/}, where nothing reads it but the operator.
 *
 * <p><strong>The gate binds loopback.</strong> A task container has its own network namespace, so
 * its loopback is not the host's; what bridges the two is {@link
 * org.fuin.porelo.runtime.LoopbackMapping}, which Porelo applies to the containers it starts
 * itself. The firewall rule generated alongside narrows it further: the container may reach this
 * port on this address and nothing else.
 */
public class TaskWorkspace {

    /** Where the working copy is mounted inside the container. */
    public static final String MOUNT = "/workspace";

    /**
     * Address a rootless container reaches the host on, as podman maps {@link
     * #containerVisibleHost()} in the container's {@code /etc/hosts}.
     */
    private static final String GATE_ADDRESS =
            org.fuin.porelo.runtime.ContainerDescription.HOST_LOOPBACK;

    /** The gate: every class has one, and an online task's passes its push on at once. */
    private final GitGate gate;

    /** The gate's token. */
    private final TaskToken token;

    private final String host;

    /** The gate's port, once {@link #listensOn} said it; zero before. */
    private int port;

    /**
     * Which of the project's repositories the agent has open, or {@code null} for its own.
     *
     * <p>Only the path the gate is asked for. A task works on exactly one repository, so the name
     * is fixed when the workspace is opened and never changes underneath the container.
     */
    private final @Nullable String repository;

    /**
     * The name the agent goes by on this repository, the author of the task's commits, or {@code
     * null} for the project's own.
     */
    private final @Nullable String goesBy;

    /** The task's certificate line, once its start has one: every commit is then signed. */
    private volatile @Nullable String certificate;

    /**
     * Prepares the settings for one task's gate.
     *
     * <p>Does not start a server. The gate has to outlive {@code task run} - which either returns
     * or replaces itself with a shell - so it runs as its own process, and this only decides the
     * port and the token they will share.
     *
     * @param gate The project's gate.
     * @param host Address the container reaches the host on.
     */
    private TaskWorkspace(
            GitGate gate, String host, @Nullable String repository, @Nullable String goesBy) {
        this.repository = repository;
        this.goesBy = goesBy;
        this.gate = gate;
        this.host = host;
        this.token = TaskToken.mint();
        gate.initialize();
        // Before the task clones its workspace from the mirror: what was approved and forwarded
        // since is its base.
        this.refreshed = gate.refresh();
    }

    /** What bringing the mirror up to its upstream could not do, or "". */
    private final String refreshed;

    /**
     * Returns what bringing the mirror up to its upstream could not do, for the start to say.
     *
     * @return The sentence, or "" when the mirror is up to date or follows nothing.
     */
    public String refreshed() {
        return refreshed;
    }

    /**
     * A workspace whose remote is the gate on this machine.
     *
     * <p>What {@code offline} and {@code guarded} projects get: the agent never learns the upstream
     * URL, and nothing it pushes leaves the machine until an operator approves it.
     *
     * @param gate The project's gate.
     * @param host Address the container reaches the host on.
     * @return A gated workspace.
     */
    public static TaskWorkspace gated(GitGate gate, String host) {
        return new TaskWorkspace(gate, host, null, null);
    }

    /**
     * A workspace on one named repository of a project, served by that repository's gate.
     *
     * @param repository Which repository the agent has open.
     * @param gate That repository's gate.
     * @param host Address the container reaches the host on.
     * @return A gated workspace.
     */
    public static TaskWorkspace gated(
            org.fuin.porelo.core.project.Repository repository, GitGate gate, String host) {
        return new TaskWorkspace(gate, host, repository.name(), repository.goesBy());
    }

    private @Nullable TaskBase base;

    /** Selects the branch whose committed history the workspace starts from. */
    public void startingFrom(TaskBase chosen) {
        base = chosen;
    }

    /**
     * Returns the port the gate will listen on.
     *
     * @return Port number.
     */
    public int port() {
        if (port == 0) {
            throw new IllegalStateException("the gate's port is not chosen yet");
        }
        return port;
    }

    /**
     * Returns the token the gate and the container share.
     *
     * @return The task token.
     */
    public TaskToken token() {
        return token;
    }

    /**
     * Tells the workspace the port its gate will listen on, chosen and held with the task's others.
     *
     * @param chosen The port.
     */
    void listensOn(final int chosen) {
        port = chosen;
    }

    /**
     * Returns the URL the container clones from and pushes to.
     *
     * @param project The project.
     * @return Gate URL.
     */
    public String url(Project project) {
        // The repository's name rather than the project's, because that is what the agent has open.
        // With one repository the two are the same string, so nothing that reads a URL today sees a
        // change.
        return "http://"
                + host
                + ":"
                + port()
                + "/"
                + (repository == null ? project.name() : repository)
                + ".git";
    }

    /**
     * Returns the environment a container needs to use the gate.
     *
     * <p>The token goes in through {@code GIT_CONFIG_*} rather than a file: a file in the image
     * would outlive the task, and a URL with credentials in it lands in every git error message.
     *
     * @param project The project.
     * @param taskName Name of the task, which is also the ref the agent pushes to.
     * @return Variables to set in the container.
     */
    public Map<String, String> environment(Project project, String taskName) {
        final Map<String, String> environment =
                new LinkedHashMap<>(
                        TaskSigning.gitEnvironment(
                                "http://" + host + ":" + port() + "/", token.value(), certificate));
        environment.put("PORELO_REMOTE_URL", url(project));
        if (base != null) {
            environment.put("PORELO_BASE_BRANCH", base.branch());
            if (base.kept()) {
                environment.put("PORELO_BASE_REF", base.ref(taskName));
            }
        }
        // A push goes to a ref no branch points at, so nothing an operator is reading moves
        // underneath them. An online task's gate passes it on as porelo/<task> at the upstream at
        // once; a guarded one's keeps it for approval.
        environment.put("PORELO_TASK_REF", GitGate.INCOMING + taskName);
        // The task's commits are authored by the name its agent goes by, so a reviewer reads who
        // wrote them; the address stays agent@localhost.
        environment.put(
                "PORELO_GIT_NAME", goesBy == null ? project.ownRepository().goesBy() : goesBy);
        return Map.copyOf(environment);
    }

    /**
     * Has every commit of the task signed through its gate, with its certificate.
     *
     * @param line The task's certificate line.
     */
    public void certified(String line) {
        this.certificate = line;
    }

    /**
     * Returns the git configuration that hands the gate its token, and nobody else.
     *
     * <p>Scoped to the gate's URL: an unscoped {@code http.extraHeader} goes with every HTTPS
     * request git makes, so a fetch from a declared forge carried the gate's token there.
     *
     * @param gate The gate's base URL, ending in a slash.
     * @param token The token the gate and the container share.
     * @return {@code GIT_CONFIG_*} variables.
     */
    static Map<String, String> gateCredential(String gate, String token) {
        return Map.of(
                "GIT_CONFIG_COUNT",
                "1",
                "GIT_CONFIG_KEY_0",
                "http." + gate + ".extraHeader",
                "GIT_CONFIG_VALUE_0",
                "Authorization: Basic "
                        + Base64.getEncoder()
                                .encodeToString(
                                        ("porelo:" + token).getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * Returns the shell that prepares the working copy inside the container.
     *
     * <p>Run as a command rather than baked into the image: the gate's port changes per task, and
     * an image carrying a URL would be wrong the moment it was reused.
     *
     * <p><strong>Fetching is not checking out.</strong> This used to stop after the fetch, which
     * filled {@code .git} and left the working tree empty - so every task began in a directory
     * holding nothing but {@code .git}, and an agent asked to change a project could not see one
     * file of it. Reported from a machine where {@code ls -alF} in the workspace showed exactly
     * that.
     *
     * <p><strong>Only when there is no {@code HEAD} yet.</strong> The checkout is guarded on an
     * unborn branch rather than on an empty directory, because the same command runs again when a
     * task is resumed: a workspace with commits in it, or with work the agent has not committed,
     * must not be reset to what the mirror holds. An empty mirror leaves {@code HEAD} unborn and
     * the workspace empty, which is right - that is a project with no history yet.
     *
     * @param limits The account's time factors, which the fetch's time follows.
     * @return Command and arguments.
     */
    public java.util.List<String> cloneCommand(final org.fuin.porelo.wire.LimitFactors limits) {
        return java.util.List.of("sh", "-c", cloneScript(fetchSeconds(limits)));
    }

    /**
     * Returns how long the workspace's first fetch may take, {@link #FETCH_SECONDS} under the
     * account's {@code services} factor.
     *
     * @param limits The account's time factors.
     * @return Whole seconds, rounded up.
     */
    static int fetchSeconds(final org.fuin.porelo.wire.LimitFactors limits) {
        return Math.toIntExact(
                (limits.services(java.time.Duration.ofSeconds(FETCH_SECONDS)).toMillis() + 999)
                        / 1000);
    }

    /**
     * Returns the script {@link #cloneCommand} runs.
     *
     * <p>Separate and static so a test can run it against a mirror on this machine with real git,
     * rather than asserting that a string contains the words it hopes for. What this script does to
     * a workspace that already holds work is the part worth testing, and no assertion about its
     * text could establish it.
     *
     * @return The shell script.
     */
    static String cloneScript() {
        return cloneScript(FETCH_SECONDS);
    }

    /**
     * Returns the shell that moves a reviewer's workspace to the head its run was just pinned to.
     *
     * <p>The workspace is made before its run is pinned, and a later run is pinned anew while the
     * workspace stays: without this, a reviewer never stood at the pull request's head. The branch
     * is the one {@link #cloneScript} names a pinned start's, the reviewer's own.
     *
     * <p>A task that may push works on {@code porelo/<task>}, which moves to a new head only when
     * nothing of its own is on it: work it committed or left uncommitted stays where it is, and the
     * new head is there to be merged as {@code refs/remotes/porelo/pinned}. What the task starts
     * from counts as handed in, so only its own commits are asked about when it goes.
     *
     * @return Command and arguments, run as the agent's user.
     */
    static java.util.List<String> pinnedHeadCommand() {
        return java.util.List.of(
                "sh",
                "-c",
                "set -e; cd "
                        + MOUNT
                        + "; git fetch -q porelo; "
                        + "if [ -z \"${PORELO_TASK_REF:-}\" ]; then"
                        + " git checkout -q -B pinned porelo/pinned; exit 0; fi; "
                        + "task=\"${PORELO_TASK_REF#refs/porelo/incoming/}\"; "
                        + "if ! git rev-parse -q --verify HEAD >/dev/null; then "
                        + OWN_BRANCH_AT_PIN
                        + "elif git merge-base --is-ancestor HEAD refs/remotes/porelo/pinned; then"
                        + " git merge -q --ff-only refs/remotes/porelo/pinned"
                        + " || echo 'the workspace holds changes and stays where it is'; "
                        + "else echo 'the workspace holds work of its own and stays where it is';"
                        + " fi");
    }

    /** Checks out the branch of {@code $task} at the pinned head, which is where it starts. */
    private static final String OWN_BRANCH_AT_PIN =
            "git checkout -q --no-track -B \"porelo/$task\" refs/remotes/porelo/pinned; "
                    + "git update-ref \"refs/remotes/porelo/incoming/$task\" HEAD; ";

    /** What the script prints when its fetch fails, with the fetch's exit code after it. */
    static final String FETCH_FAILED = "porelo-fetch-failed";

    /**
     * Returns why the workspace's fetch failed, from what its script printed.
     *
     * @param said The script's output.
     * @param fetchSeconds How long the fetch was given.
     * @return A sentence for the person starting the task, or {@code null} when the fetch did not
     *     fail.
     */
    static @Nullable String fetchProblem(final String said, final int fetchSeconds) {
        final java.util.regex.Matcher failed =
                java.util.regex.Pattern.compile(FETCH_FAILED + " (\\d+)").matcher(said);
        if (!failed.find()) {
            return null;
        }
        return "124".equals(failed.group(1))
                ? "its remote did not answer within "
                        + fetchSeconds
                        + " seconds - is it reachable from the task, on"
                        + " the port its address names?"
                : "fetching from its remote failed (exit " + failed.group(1) + ")";
    }

    /** What the script puts before each of the last lines git said when its fetch failed. */
    static final String FETCH_SAID = "porelo-fetch-said";

    /**
     * The push URL of a reviewer's clone: no address git can reach, which names why when a push is
     * tried.
     */
    static final String NO_PUSH = "porelo-reviewer-pushes-nothing:";

    /** What the script prints before the commit a new workspace starts from. */
    static final String STARTED_FROM = "porelo-started-from";

    /**
     * Returns the commit a new workspace started from, from what its script printed: the mirror's
     * branch can move between the start's checks and the clone.
     *
     * @param said The script's output.
     * @return The full commit, or {@code null} when the script checked none out.
     */
    static @Nullable String startedFrom(final String said) {
        final java.util.regex.Matcher started =
                java.util.regex.Pattern.compile(
                                "(?m)^" + STARTED_FROM + " ([0-9a-f]{40}|[0-9a-f]{64})$")
                        .matcher(said);
        return started.find() ? started.group(1) : null;
    }

    /** What the script prints when the workspace holds no commit when it is done. */
    static final String EMPTY = "porelo-workspace-empty";

    /**
     * How long the workspace's first fetch from its remote may take before the task starts without
     * it.
     */
    static final int FETCH_SECONDS = 60;

    /**
     * Returns the script, with the time its fetch may take.
     *
     * @param fetchSeconds How long the fetch may take.
     * @return The shell script.
     */
    static String cloneScript(final int fetchSeconds) {
        return "set -e; cd "
                + MOUNT
                + "; "
                + "if [ ! -d .git ]; then git init -q -b main .; "
                + "git remote add porelo \"$PORELO_REMOTE_URL\"; fi; "
                // The gate is the origin too, so a check that names origin/main finds it; a push
                // there goes where one to porelo goes, set below. Added to a workspace from before,
                // and set again where it named something else: the task reaches nothing else, and
                // a fetch of it failed the whole fetch. A branch both remotes have is checked out
                // under the gate's name.
                + "if git remote get-url origin >/dev/null 2>&1;"
                + " then git remote set-url origin \"$PORELO_REMOTE_URL\";"
                + " else git remote add origin \"$PORELO_REMOTE_URL\"; fi; "
                + "git config checkout.defaultRemote porelo; "
                // Where the work of the tasks this one was started to read landed: its gate shows
                // a reader only those, and every other task nothing, so the same line serves all.
                + "git config --get-all remote.origin.fetch 2>/dev/null | grep -q '/landed/'"
                + " || git config --add remote.origin.fetch"
                + " '+refs/porelo/landed/*:refs/remotes/origin/landed/*'; "
                // A reviewer's gate shows its pinned ref, fetched under a name of its own; without
                // the right to push its clone has no push URL, so nothing it does looks like
                // handing work in.
                + "if [ -n \"${PORELO_PINNED_REF:-}\" ]; then "
                + "  spec=\"+$PORELO_PINNED_REF:refs/remotes/porelo/pinned\"; "
                + "  git config --get-all remote.porelo.fetch | grep -qxF -- \"$spec\""
                + " || git config --add remote.porelo.fetch \"$spec\"; "
                + "  if [ -z \"${PORELO_TASK_REF:-}\" ]; then git config remote.porelo.pushurl "
                + NO_PUSH
                + "; git config remote.origin.pushurl "
                + NO_PUSH
                + "; fi; fi; "
                // Within a limit, where the image has 'timeout': a remote that never answers - an
                // ssh port dropped on the way - held the launch for its whole time, with nothing
                // said. What became of it is printed for the launch to report; the task starts
                // without the remote either way. A reviewer's gate serves only its pinned
                // repository, which a first start makes after the workspace and fetches with the
                // pin: its failing here is no fault to report.
                + "if command -v timeout >/dev/null 2>&1; then timeout "
                + fetchSeconds
                + " git fetch -q --multiple porelo origin; "
                + "else git fetch -q --multiple porelo origin; fi >/dev/null 2>.git/porelo-fetch.err && fetched=1 || { rc=$?;"
                + " if [ -z \"${PORELO_PINNED_REF:-}\" ]; then echo \""
                + FETCH_FAILED
                + " $rc\"; tail -n 5 .git/porelo-fetch.err | sed 's/^/"
                + FETCH_SAID
                + " /'; fi; }; "
                + "if ! git rev-parse HEAD >/dev/null 2>&1; then "
                // Which branch the mirror calls its own, asked rather than assumed: a repository
                // seeded from a checkout on 'master' has no 'main' at all. Asks the remote again,
                // so only after a fetch that reached it.
                + "  if [ -n \"${fetched:-}\" ]; then git remote set-head porelo -a >/dev/null 2>&1 || true; fi; "
                + "  start=$(git symbolic-ref -q --short refs/remotes/porelo/HEAD"
                + " 2>/dev/null || true); "
                + "  if [ -n \"${PORELO_BASE_REF:-}\" ]; then start=; "
                // Work another task landed is on no branch of the gate: its one ref is fetched by
                // name, and the branch it landed on names the checkout's.
                + "    if command -v timeout >/dev/null 2>&1; then timeout "
                + fetchSeconds
                + " git fetch -q porelo \"$PORELO_BASE_REF\"; "
                + "    else git fetch -q porelo \"$PORELO_BASE_REF\"; fi"
                + " || { echo 'starting commit unavailable' >&2; exit 65; }; "
                + "    git checkout -q -B \"$PORELO_BASE_BRANCH\" FETCH_HEAD; "
                + "  elif [ -n \"${PORELO_BASE_BRANCH:-}\" ]; then start=\"porelo/$PORELO_BASE_BRANCH\"; "
                + "git rev-parse -q --verify \"$start^{commit}\" >/dev/null || { echo 'starting branch unavailable' >&2; exit 65; }; fi; "
                // A reviewer starts from its pinned state, or from nothing while none is pinned.
                + "  if [ -n \"${PORELO_PINNED_REF:-}\" ]; then start=;"
                + " if git rev-parse -q --verify refs/remotes/porelo/pinned >/dev/null; then"
                + " if [ -z \"${PORELO_TASK_REF:-}\" ]; then start=porelo/pinned; else"
                + " task=\"${PORELO_TASK_REF#refs/porelo/incoming/}\"; "
                + OWN_BRANCH_AT_PIN
                + "fi; fi; fi; "
                // A task on its own branch at the pinned state already stands where it starts.
                + "  if [ -z \"$start\" ] && [ -z \"${PORELO_BASE_REF:-}\" ]"
                + " && ! git rev-parse -q --verify HEAD >/dev/null 2>&1; then "
                + "    for candidate in porelo/main porelo/master; do "
                + "      if git rev-parse -q --verify \"$candidate\" >/dev/null; then "
                + "        start=$candidate; break; fi; done; fi; "
                + "  if [ -n \"$start\" ]; then "
                + "    git checkout -q -B \"${start#porelo/}\" \"$start\"; fi; "
                + "  if [ -z \"${PORELO_PINNED_REF:-}\" ] && git rev-parse -q --verify HEAD >/dev/null 2>&1; then echo \""
                + STARTED_FROM
                + " $(git rev-parse HEAD)\"; fi; fi; "
                + "git config user.name \"${PORELO_GIT_NAME:-agent}\"; "
                + "git config user.email \"${PORELO_GIT_EMAIL:-agent@localhost}\"; "
                // So that a bare 'git push' goes where the work is meant to go. Without it the
                // branch tracks porelo/main - checking out from a remote-tracking branch sets that
                // up - and 'git push' lands in the mirror on refs/heads/main: it reports success,
                // and nothing ever appears for review. A push that silently misses the gate is the
                // failure this whole product exists to prevent, and it was one obvious command
                // away. Said for the launch: a workspace with nothing in it after a fetch that
                // failed has nothing to work on; a reviewer's has nothing until its pin.
                + "if [ -z \"${PORELO_PINNED_REF:-}\" ] && ! git rev-parse -q --verify HEAD >/dev/null 2>&1; then echo \""
                + EMPTY
                + "\"; fi; "
                + "if [ -n \"$PORELO_TASK_REF\" ]; then "
                + "  git config remote.porelo.push \"HEAD:$PORELO_TASK_REF\"; "
                + "  git config remote.origin.push \"HEAD:$PORELO_TASK_REF\"; "
                + "  git config remote.pushDefault porelo; "
                // A push goes to the task's own ref, a pull comes from the branch the task started
                // from. The gate advertises its branches and never an incoming ref, so a branch
                // tracking its own ref made every 'git pull' fail; 'git status' counts against the
                // gate's branch, which moves only when work is approved. The task's ref is still
                // mapped, by a pattern that matches it alone, so porelo/incoming/<task> names what
                // was handed in; for a task on its remote, refs/heads/* maps it already.
                + "  case \"$PORELO_TASK_REF\" in refs/porelo/incoming/*) "
                + "    tracked=\"refs/remotes/porelo/incoming/${PORELO_TASK_REF#refs/porelo/incoming/}\"; "
                + "    spec=\"+$PORELO_TASK_REF*:$tracked*\"; "
                + "    git config --get-all remote.porelo.fetch | grep -qxF -- \"$spec\" || git config --add remote.porelo.fetch \"$spec\"; "
                // And for a push to origin, so what it hands in is counted as handed in.
                + "    git config --get-all remote.origin.fetch | grep -qxF -- \"$spec\" || git config --add remote.origin.fetch \"$spec\";; "
                + "  refs/heads/*) tracked=\"refs/remotes/porelo/${PORELO_TASK_REF#refs/heads/}\";; "
                + "  *) tracked=;; esac; "
                + "  branch=$(git symbolic-ref -q --short HEAD || true); "
                + "  if [ -n \"$tracked\" ] && [ -n \"$branch\" ] && git rev-parse -q --verify HEAD >/dev/null; then "
                + "    merge=\"$PORELO_TASK_REF\"; "
                + "    case \"$PORELO_TASK_REF\" in refs/porelo/incoming/*) "
                + "      base=\"${PORELO_BASE_BRANCH:-$branch}\"; "
                + "      if git rev-parse -q --verify \"refs/remotes/porelo/$base\" >/dev/null; then merge=\"refs/heads/$base\"; else merge=; fi;; esac; "
                + "    if [ -n \"$merge\" ]; then "
                + "      git config \"branch.$branch.remote\" porelo; git config \"branch.$branch.merge\" \"$merge\"; fi; "
                // Where nothing was handed in yet, the start is.
                + "    git rev-parse -q --verify \"$tracked\" >/dev/null || git update-ref \"$tracked\" HEAD; fi; fi";
    }

    /**
     * Every git call of the rescue names the git directory and the work tree itself, so a {@code
     * core.worktree} in the agent's repository cannot point it at another directory.
     */
    private static final String GIT = "git --git-dir=" + MOUNT + "/.git --work-tree=" + MOUNT + " ";

    /** The status the rescue reads: untracked files shown whatever the agent's config says. */
    private static final String STATUS =
            GIT + "-c core.fsmonitor=false -c status.showUntrackedFiles=all status --porcelain";

    /**
     * Returns the shell that pushes whatever the agent committed, committing what it left
     * uncommitted so that nothing is left behind.
     *
     * <p>Static because it depends on nothing but the mount point and the environment already in
     * the container: a task being rescued has no workspace object left to ask.
     *
     * <p><strong>Committing comes first, and an empty workspace exits non-zero.</strong> A project
     * with no commit yet has no {@code HEAD}, and the earlier order asked for one before it
     * committed - so a task whose agent had created files in a repository that never had an initial
     * commit printed "nothing to push", exited zero, and was then removed as rescued. Measured: the
     * ref never reached the mirror and the files went with the container. Committing first creates
     * that initial commit, and the only way out without a {@code HEAD} now fails, because a caller
     * that removes a container on success must not be told success for nothing.
     *
     * <p><strong>Runs as the container's agent user, never as its root or on the host.</strong> The
     * workspace is the agent's to write, so a hook, filter, fsmonitor, {@code sshCommand},
     * credential helper or {@code insteadOf} it planted runs with only the rights the agent already
     * has: the caller hands this to {@code TaskCommands.ask}, which execs as the agent with no
     * capabilities. A test fails the build if a call site hands it to anything else. It pushes to
     * the address the environment names, with no hook and no monitor, but the agent's own url
     * rewrite still applies to that address, so a zero exit does not say the gate has the work: the
     * caller asks the gate's mirror.
     *
     * <p>A failed status, add or commit ends the script non-zero, the workspace must be clean once
     * committed, and the last line printed is the commit pushed, which the caller compares to the
     * gate's ref.
     *
     * <p>Every git call names the git directory and work tree itself, and a tracked file marked
     * assume-unchanged or skip-worktree ends the script non-zero with a message of its own, since
     * its changes cannot be seen. <strong>What git is told to ignore is not taken</strong>: files
     * matched by a {@code .gitignore}, {@code info/exclude} or {@code core.excludesFile}, and the
     * content of a nested repository, stay in the container. That is the agent's own choice.
     *
     * @return Command and arguments.
     */
    public static java.util.List<String> pushCommand() {
        return java.util.List.of(
                "sh",
                "-c",
                "set -e; cd "
                        + MOUNT
                        + "; "
                        // Changes to a file git is told to assume unchanged would be missed.
                        + "tags=$("
                        + GIT
                        + "-c core.fsmonitor=false ls-files -v); "
                        + "if printf '%s\\n' \"$tags\" | grep -Eq '^([a-z]|S) '; then "
                        + "echo 'tracked files are marked assume-unchanged or skip-worktree,"
                        + " so their changes cannot be seen and the work cannot be taken' >&2;"
                        + " exit 5; fi; "
                        // Each step is a statement of its own: inside an && list or a $( ) a
                        // failure does not end a script under set -e, and the push would send the
                        // old HEAD with exit 0.
                        + "changed=$("
                        + STATUS
                        + "); "
                        + "if [ -n \"$changed\" ]; then "
                        // Porelo's own commit: it carries no agent trailer, and no hook runs
                        // for it - neither Porelo's, which runs the agent's command, nor one the
                        // agent's repository names.
                        + GIT
                        + "-c core.fsmonitor=false add -A; "
                        + GIT
                        + "-c core.hooksPath=/dev/null -c core.fsmonitor=false commit"
                        + " --no-verify -q -m \"agent: uncommitted work\""
                        + " || { echo 'nothing could be committed' >&2; exit 6; }; fi; "
                        + "left=$("
                        + STATUS
                        + "); "
                        + "[ -z \"$left\" ] || { echo 'the work was committed but the workspace is"
                        + " still not clean' >&2; exit 4; }; "
                        + "if "
                        + GIT
                        + "rev-parse HEAD >/dev/null 2>&1; then "
                        + "head=$("
                        + GIT
                        + "rev-parse HEAD); "
                        + GIT
                        + "-c core.hooksPath=/dev/null -c core.fsmonitor=false push -q"
                        + " \"$PORELO_REMOTE_URL\" HEAD:\"$PORELO_TASK_REF\"; "
                        + "printf '%s\\n' \"$head\"; "
                        + "else echo 'nothing to push'; exit 3; fi");
    }

    /**
     * Returns the gate.
     *
     * @return The gate.
     */
    public GitGate gate() {
        return gate;
    }

    /**
     * Returns the address a rootless container reaches the host on.
     *
     * <p>Not the bridge gateway: with pasta, which podman uses by default for rootless containers,
     * the gateway is unreachable from inside and this name resolves to a link-local address that is
     * not. Measured rather than assumed - 10.88.0.1, 10.0.2.2 and the host's LAN address were all
     * unreachable from a container on this machine.
     *
     * @return Host name as seen from a container.
     */
    public static String containerVisibleHost() {
        return "host.containers.internal";
    }

    /**
     * Returns the address the firewall must allow for the gate.
     *
     * <p>A constant, not a lookup: {@link #containerVisibleHost()} is a name podman writes into the
     * container's {@code /etc/hosts}, so it does not resolve on the host at all. Resolving it here
     * threw {@link java.net.UnknownHostException} on every run, the gate rule was silently left out
     * of the ruleset, and every push from a task hung until it timed out.
     *
     * <p>{@link HostNetwork} refuses a start where podman answers another one, and {@link
     * #verify(String)} checks it against what the container sees, once the container is up.
     *
     * @return Address of the host as seen from inside a task container.
     */
    public static String gateAddress() {
        return GATE_ADDRESS;
    }

    /**
     * Checks the address the firewall was opened for against what a running container sees.
     *
     * @param hosts Content of the container's {@code /etc/hosts}.
     * @param service What the task reaches there, as the message names it.
     * @return {@code null} if the mapping is as expected, otherwise a message naming the
     *     difference.
     */
    public static @Nullable String verify(String hosts, String service) {
        final String expected = gateAddress();
        for (final String line : hosts.split("\n")) {
            final String entry = line.strip();
            if (entry.isEmpty() || entry.startsWith("#")) {
                continue;
            }
            final String[] fields = entry.split("\\s+");
            for (int i = 1; i < fields.length; i++) {
                if (containerVisibleHost().equals(fields[i])) {
                    return expected.equals(fields[0])
                            ? null
                            : "the container reaches this host at "
                                    + fields[0]
                                    + ", not "
                                    + expected
                                    + "; the "
                                    + service
                                    + " is firewalled off";
                }
            }
        }
        return "the container has no "
                + containerVisibleHost()
                + " entry, so it cannot reach the "
                + service;
    }
}
