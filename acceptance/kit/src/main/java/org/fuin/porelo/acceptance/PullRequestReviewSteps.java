package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.machines.Ssh;
import org.jspecify.annotations.Nullable;

/**
 * Steps for a task's runs at a pull request on the stub forge adapter: what the forge's side says,
 * what the stub agent is to do in its run, what the owner account decides, and what reached the
 * forge.
 */
public final class PullRequestReviewSteps {

    private static final Pattern CONTAINER =
            Pattern.compile("^container\\s+(\\S+)", Pattern.MULTILINE);

    private static final Pattern SIDECAR = Pattern.compile("^sidecar\\s+(\\S+)", Pattern.MULTILINE);

    /** How long a run may take: its project's image may be built first. */
    private static final int RUN_SECONDS = 900;

    private final World world;

    private final TerminalSteps projects;

    private final ForgeStub forge;

    private final StubGitForge gitForge;

    private final ForgeAdaptersAside aside;

    private final AnothersPushSteps waitingPush;

    /** The projects the scenario placed as their organization does. */
    private final List<String> placedProjects = new ArrayList<>();

    /** The project the scenario's reviewers start in, or {@code null} for the default one. */
    private @Nullable String project;

    private String reviewAdapter = "stub-forge";
    private @Nullable String reviewAddress;

    /** The forge account the scenario's pull request was opened by. */
    private @Nullable String openedBy;

    /** The branch a pull request's repository on the machine is opened from. */
    private static final String HEAD_BRANCH = "review-head";

    /** The branch a pull request's repository on the machine is opened against. */
    private static final String BASE_BRANCH = "main";

    /**
     * Reads, inside a task, where its branch left the branch it started from: the first of the
     * gate's branches the workspace has fetched that is not its head, else its first commit, since
     * a workspace may hold neither {@code porelo/HEAD} nor {@code porelo/main}.
     */
    static final String TASK_BASE =
            "cd /workspace && h=$(git rev-parse HEAD) && for r in"
                    + " \"$(git symbolic-ref -q --short refs/remotes/porelo/HEAD || true)\""
                    + " porelo/main porelo/master origin/main origin/master; do"
                    + " if [ -n \"$r\" ] && b=$(git merge-base HEAD \"$r\" 2>/dev/null)"
                    + " && [ \"$b\" != \"$h\" ]; then echo \"$b\"; exit 0; fi; done;"
                    + " git rev-list --max-parents=0 HEAD | tail -n 1";

    private @Nullable String base;

    /** Where those repositories lie in the account's home. */
    private static final String REPOSITORIES = "pr-review-forge";

    /** The checkout a person reviews from, for the shell. */
    private static final String CHECKOUT = "\"$HOME/pr-review-checkout\"";

    private boolean checkoutMade;

    /** The tasks started from that checkout, by container. */
    private final java.util.Set<String> reviewers = new java.util.LinkedHashSet<>();

    private final TaskPartsSteps starts;

    private @Nullable String pullRequest;

    private @Nullable String headRepository;

    /** A task's own pull request's upstream and branch, which its pushes reach. */
    private @Nullable String ownUpstream;

    private @Nullable String ownBranch;

    /**
     * Creates the steps over the scenario's world.
     *
     * @param world The scenario's world.
     * @param projects The kit's steps that make a scenario's projects.
     * @param waitingPush The scenario's steps at a waiting push, which share the conversation
     *     steps.
     * @param starts The kit's steps that start a task through the daemon.
     */
    public PullRequestReviewSteps(
            World world,
            TerminalSteps projects,
            AnothersPushSteps waitingPush,
            TaskPartsSteps starts) {
        this.starts = starts;
        this.world = world;
        this.projects = projects;
        this.waitingPush = waitingPush;
        final ForgeStub.Script script =
                new ForgeStub.Script() {
                    @Override
                    public Ssh.Output run(String command) throws IOException {
                        return world.run(command);
                    }

                    @Override
                    public Ssh.Output run(String command, String stdin) throws IOException {
                        return world.run(command, stdin);
                    }
                };
        this.gitForge = new StubGitForge(script);
        this.forge = new ForgeStub(script, gitForge);
        this.aside = new ForgeAdaptersAside(script);
    }

    /**
     * Checks the installed adapter before a project names its review instance; a missing adapter
     * stops the scenario with Porelo's own answer.
     *
     * @param adapter The adapter.
     * @param host The forge's host.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the installed forge adapter {string} reads {string}")
    public void theAdapterReads(String adapter, String host) throws IOException {
        final Ssh.Output output = world.run("porelo forge list --json");
        world.output(output);
        requireAdapter(output, adapter, host, world::redact);
        reviewAdapter = adapter;
        reviewAddress = host.contains("://") ? host : "https://" + host + "/";
    }

    /**
     * Declares a credential of the person for an instance, the secret on standard input, as a
     * person declares one; {@code {forge}} in the instance stands for the stub git forge's address.
     * No account is named: the instance says whose the token is, so a scenario that writes states
     * the token's account first, or the first write meets another account than the record's.
     *
     * @param variable The variable the secret is read from.
     * @param id The credential's id.
     * @param instance The instance, {@code adapter@address}.
     * @param kind The credential's kind.
     * @throws IOException If the machine cannot be reached.
     */
    @Given(
            "the credentials hold the value of {string} as {string} for the instance {string} of"
                    + " kind {string}")
    public void theCredentialsHold(String variable, String id, String instance, String kind)
            throws IOException {
        final Ssh.Output output =
                world.run(
                        "porelo credentials declare --id "
                                + quote(id)
                                + " --instance "
                                + quote(url(instance))
                                + " --holder PERSON --kind "
                                + quote(kind)
                                + " --json",
                        world.secret(variable));
        assertThat(output.status())
                .as("credentials declare said:%n%s", world.redact(output.all()))
                .isZero();
        assertThat(world.contains(variable, output.all()))
                .as("credentials declare printed the value of %s", variable)
                .isFalse();
    }

    /**
     * Fails when no installed adapter describes the review service, naming the adapter and showing
     * what Porelo answered.
     *
     * @param output What {@code porelo forge list --json} printed.
     * @param adapter The adapter.
     * @param host The forge's host.
     * @param redact What removes secrets from a text shown.
     */
    static void requireAdapter(
            Ssh.Output output, String adapter, String host, UnaryOperator<String> redact) {
        boolean describesReview = false;
        if (output.status() == 0
                && Json.parse(output.out()) instanceof Map<?, ?> answer
                && answer.get("adapters") instanceof List<?> rows) {
            for (final Object row : rows) {
                if (row instanceof Map<?, ?> fields
                        && adapter.equals(fields.get("adapter"))
                        && fields.get("description") instanceof Map<?, ?> description
                        && description.get("services") instanceof List<?> services) {
                    describesReview =
                            services.stream()
                                    .anyMatch(
                                            service ->
                                                    service instanceof Map<?, ?> each
                                                            && "review".equals(each.get("name")));
                }
            }
        }
        if (!describesReview) {
            throw new AssertionError(
                    "the forge adapter "
                            + adapter
                            + " cannot read "
                            + host
                            + " in the suite's account; no installed adapter describes that review"
                            + " service. porelo forge list exited "
                            + output.status()
                            + ":\n"
                            + redact.apply(output.all()));
        }
    }

    /**
     * Starts the forge's git side for this scenario, serving its pull requests' repositories to the
     * token a variable holds, as the vault lends it for the forge's host.
     *
     * @param variable The variable the token is read from.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the stub git forge serves pull requests to the value of {string}")
    public void theGitForgeServes(String variable) throws IOException {
        gitForge.start(world.secret(variable));
    }

    /**
     * Says which forge account a token stands for at the stub forge, so what is written with it
     * goes out under that account.
     *
     * @param variable The variable the token is read from.
     * @param account The forge account.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("at the stub forge the value of {string} is the token of {string}")
    public void theTokenIsAnAccounts(String variable, String account) throws IOException {
        forge.account(world.secret(variable), account);
        if (gitForge.running()) {
            gitForge.account(world.secret(variable), account);
        }
    }

    /**
     * Has the stub forge give its open pull requests page by page.
     *
     * @param size How many stand on one page.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the stub forge lists {int} pull request(s) a page")
    public void theForgeListsByPage(int size) throws IOException {
        forge.pageSize(size);
    }

    /**
     * Returns a pull request's address as a step names it, {@code {forge}} standing for the stub
     * git forge's address.
     *
     * @param url The address as written.
     * @return The address.
     */
    private String url(String url) {
        return url.contains("{forge}") ? url.replace("{forge}", gitForge.origin()) : url;
    }

    /**
     * Makes a guarded project whose own repository's upstream is the repository the scenario's pull
     * requests are at, and has the scenario's reviewers start in it: a task is started only at a
     * pull request of a repository its project names. The account's own default project is left as
     * it is.
     *
     * @param name The project's name and directory.
     * @param written The upstream's address, {@code {forge}} standing for the stub git forge's.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("a guarded project called {string} whose upstream is {string}")
    public void aReviewersProject(String name, String written) throws IOException {
        projects.aProjectNamingTheUpstream(
                name,
                "guarded",
                url(written),
                written.contains("{forge}") || reviewAddress != null
                        ? reviewSettings(url(written))
                        : "");
        project = name;
    }

    /**
     * Makes an online project whose upstream is a bare repository of its own, as the kit's online
     * project has, named by its address on the stub git forge and served there: the task's own pull
     * request is found by the branch its pushes reach at that upstream, and a pull request is its
     * own only at the repository its project pushes to.
     *
     * @param name The project's name and directory.
     * @param written The upstream's address, {@code {forge}} standing for the stub git forge's.
     * @param more YAML appended to the project file, as for the kit's project steps.
     * @throws IOException If the machine cannot be reached.
     */
    @Given(
            "an online project called {string} pushing to {string} on the stub git forge, whose"
                    + " project file also says:")
    public void anOnlineProjectOnTheForge(String name, String written, String more)
            throws IOException {
        final String address = url(written);
        projects.anOnlineProjectPushingTo(name, address, more + "\n" + reviewSettings(address));
        gitForge.serveUpstream(address, upstreamOf(name));
    }

    private String reviewSettings(final String upstream) {
        final java.net.URI repository = java.net.URI.create(upstream);
        final String origin =
                reviewAddress == null
                        ? repository.getScheme() + "://" + repository.getRawAuthority() + "/"
                        : reviewAddress;
        return "reviews:\n  adapter: "
                + Json.write(reviewAdapter)
                + "\n  address: "
                + Json.write(origin)
                + "\n  comments: extended\n";
    }

    /** Changes the scenario project's review policy through its local project file. */
    @When("the project reads review comments as {string}")
    public void reviewComments(final String policy) throws IOException {
        if (!List.of("trusted", "extended").contains(policy) || project == null) {
            throw new IllegalArgumentException(
                    "a named project and a known comment policy are required");
        }
        final String file =
                "${XDG_CONFIG_HOME:-$HOME/.config}/porelo/projects/" + project + "/project.yml";
        final Ssh.Output changed =
                world.run(
                        "sed -i 's/^  comments: .*$/  comments: "
                                + policy
                                + "/' \""
                                + file
                                + "\" && sed -n '/^  comments: /p' \""
                                + file
                                + "\"");
        assertThat(changed.status()).as("project policy was written").isZero();
        assertThat(changed.out().strip())
                .as("the project names its policy")
                .isEqualTo("comments: " + policy);
    }

    /**
     * Gives the stub forge a pull request of its own, with no conversation yet, whose head is a
     * repository on the machine holding the files the review fixtures are anchored in.
     *
     * @param written The pull request, as the scenario writes it.
     * @param account The forge account that opened it.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the stub forge has the pull request {string}, opened by {string}")
    public void aPullRequest(String written, String account) throws IOException {
        final String url = url(written);
        final String repository = repositoryOf(url);
        final Ssh.Output made = world.run(repositoryCommand(repository));
        assertThat(made.status())
                .as("the pull request's repository could not be made:%n%s", made.all())
                .isZero();
        forge.pullRequest(url, account, repository, HEAD_BRANCH);
        pullRequest = url;
        openedBy = account;
        headRepository = repository;
        base = commit(world.run("git -C " + repository + " rev-parse " + BASE_BRANCH), "base");
    }

    /**
     * Gives the stub forge a pull request from the branch the task's pushes reach at the forge,
     * served from the project's own upstream repository: the branch once the task's push reached
     * it, against {@code main}, which is made at the task's base when the upstream has none.
     *
     * @param written The pull request.
     * @param project The task's online project, whose upstream the kit made.
     * @param account The forge account that opened it.
     * @throws IOException If the machine cannot be reached.
     */
    @Given(
            "the stub forge has the pull request {string} from the task's branch in {string},"
                    + " opened by {string}")
    public void aPullRequestFromTheTasksBranch(String written, String project, String account)
            throws IOException {
        final String url = url(written);
        final String branch =
                WaitingSteps.present(
                                JsonAnswer.ask(
                                        world,
                                        "porelo task status "
                                                + quote(world.task().container())
                                                + " --json"))
                        .text("forgeBranch");
        assertThat(branch).as("the task's status names no branch at the forge").isNotEmpty();
        base =
                commit(
                        world.run(
                                "timeout 30 podman exec --user agent "
                                        + quote(world.task().container())
                                        + " sh -c "
                                        + quote(TASK_BASE)),
                        "task's base");
        final String upstream = upstreamOf(project);
        final Ssh.Output ready = world.run(upstreamCommand(upstream, branch, base));
        assertThat(ready.status())
                .as("the project's upstream holds no pull request's branch:%n%s", ready.all())
                .isZero();
        forge.pullRequest(url, account, upstream, branch);
        pullRequest = url;
        openedBy = account;
        headRepository = null;
        ownUpstream = upstream;
        ownBranch = branch;
    }

    /**
     * Starts a task through the daemon's {@code Start} that goes on in a pull request, and leaves
     * it running.
     *
     * @param task The task's name.
     * @param project The project, which is also its repository.
     * @param agent The agent the step names.
     * @param written The pull request.
     * @throws IOException If the machine cannot be reached.
     */
    @When(
            "a task called {string} is started in {string} through the daemon for the {word} agent"
                    + " to go on in {string} and left running")
    public void aStartInAPullRequest(String task, String project, String agent, String written)
            throws IOException {
        starts.daemonStart(task, project, agent, null, null, url(written));
    }

    /**
     * Names the upstream repository the kit makes for an online project of its own.
     *
     * @param project The project.
     * @return Its path, for the shell.
     */
    static String upstreamOf(String project) {
        return "\"$HOME/" + project + "/.git/upstream.git\"";
    }

    /**
     * Builds the command that waits for the task's branch to reach the upstream and gives the
     * upstream a {@code main} at the task's base when it has none, so the pull request has a base
     * and a merge base there.
     *
     * @param upstream The upstream, for the shell.
     * @param branch The task's branch at the forge.
     * @param base The task's base commit.
     * @return The command.
     */
    static String upstreamCommand(String upstream, String branch, String base) {
        return "set -e; u="
                + upstream
                + "; for i in $(seq 1 60); do git -C \"$u\" rev-parse -q --verify "
                + quote("refs/heads/" + branch)
                + " > /dev/null && break; sleep 1; done;"
                + " git -C \"$u\" rev-parse -q --verify "
                + quote("refs/heads/" + branch)
                + " > /dev/null || { echo 'the branch never reached the upstream' >&2; exit 1; };"
                + " git -C \"$u\" rev-parse -q --verify refs/heads/"
                + BASE_BRANCH
                + " > /dev/null || git -C \"$u\" update-ref refs/heads/"
                + BASE_BRANCH
                + " "
                + base;
    }

    /**
     * Reads one commit id from what a command printed.
     *
     * @param output What it printed.
     * @param what Which commit, for the failure.
     * @return The commit.
     */
    static String commit(Ssh.Output output, String what) {
        final String commit = output.out().strip();
        if (output.status() != 0 || !commit.matches("[0-9a-f]{40,64}")) {
            throw new AssertionError(
                    "the pull request's " + what + " commit could not be read:\n" + output.all());
        }
        return commit;
    }

    /**
     * Names the repository on the machine a pull request's head is read from.
     *
     * @param url The pull request.
     * @return Its path, for the shell.
     */
    static String repositoryOf(String url) {
        return "\"$HOME/" + REPOSITORIES + "/" + url.replaceAll("[^A-Za-z0-9]+", "-") + "\"";
    }

    /**
     * Builds the command that makes a pull request's repository anew: a base commit holding the
     * files the review fixtures name, long enough for their lines, and the head branch from it.
     *
     * @param repository Its path, for the shell.
     * @return The command.
     */
    static String repositoryCommand(String repository) {
        return "set -e; r="
                + repository
                + "; rm -rf \"$r\"; mkdir -p \"$r/src/main/java/org/example/shop\";"
                + " git init -q -b "
                + BASE_BRANCH
                + " \"$r\"; seq 1 120 | sed 's/^/line /' >"
                + " \"$r/src/main/java/org/example/shop/Login.java\"; seq 1 120 | sed 's/^/line /'"
                + " > \"$r/src/main/java/org/example/shop/Session.java\"; echo 'the project' >"
                + " \"$r/README.md\"; git -C \"$r\" add -A; git -C \"$r\" -c"
                + " user.email=forge@localhost -c user.name=forge commit -qm 'acceptance: the"
                + " base'; git -C \"$r\" checkout -q -b "
                + HEAD_BRANCH;
    }

    /**
     * Appends a forge account's new thread to the pull request's conversation.
     *
     * @param account The forge account.
     * @param url The pull request.
     * @param text What it says.
     * @throws IOException If the machine cannot be reached.
     */
    @When("the forge account {string} comments on {string}: {string}")
    public void aForgeAccountComments(String account, String url, String text) throws IOException {
        forge.comment(url(url), account, text);
    }

    /**
     * Appends a forge account's new thread on lines that changed since, written against the pull
     * request's base.
     *
     * @param account The forge account.
     * @param url The pull request, which the scenario gave the stub forge.
     * @param text What it says.
     * @throws IOException If the machine cannot be reached.
     */
    @When("the forge account {string} commented on lines of {string} that changed since: {string}")
    public void aForgeAccountCommentedOnLinesThatChanged(String account, String url, String text)
            throws IOException {
        forge.outdated(
                url(url),
                account,
                text,
                Objects.requireNonNull(base, "the stub forge has no pull request yet"));
    }

    /**
     * Appends a forge account's answer to the thread the task's last released item opened or
     * answered.
     *
     * @param account The forge account.
     * @param written The pull request, as the scenario writes it.
     * @param text What it says.
     * @throws IOException If the machine cannot be reached.
     */
    @When("the forge account {string} answers the task's thread on {string}: {string}")
    public void aForgeAccountAnswers(String account, String written, String text)
            throws IOException {
        final String url = url(written);
        final List<ForgeStub.Written> writes = writtenOnceMoved(url, count -> count > 0);
        assertThat(writes)
                .as("nothing reached %s, so there is no thread to answer", url)
                .isNotEmpty();
        forge.answer(url, account, writes.getLast().thread(), text);
    }

    /**
     * Sets the pull request's state as the forge answers it.
     *
     * @param url The pull request.
     * @param state {@code open}, {@code merged} or {@code closed}.
     * @throws IOException If the machine cannot be reached.
     */
    @When("the stub forge answers {string} as {word}")
    public void theForgeAnswersAState(String url, String state) throws IOException {
        forge.state(url(url), state);
    }

    /**
     * Runs a task at a pull request with the stub agent, as {@code porelo task run} does, and makes
     * it the scenario's task when the run names its container.
     *
     * @param task The task's name.
     * @param rights The rights it names, separated by commas, such as {@code reply, openThreads}.
     * @param url The pull request.
     * @throws IOException If the machine cannot be reached.
     */
    @When("the task {string} is run by the stub agent with the rights {string} at {string}")
    public void aRun(String task, String rights, String url) throws IOException {
        run(task, ScenarioTasks.words(rights), url);
    }

    /**
     * Asserts the exit status of the last start: 64 for what was typed, 69 for what is unavailable.
     *
     * @param status The status.
     */
    @Then("the start exits {int}")
    public void theStartExits(int status) {
        assertThat(world.output().status())
                .as("output was:%n%s", world.redact(world.output().all()))
                .isEqualTo(status);
    }

    /**
     * Runs a task at a pull request with the stub agent, naming the rights given.
     *
     * @param task The task's name.
     * @param rights The rights it names; none named takes the default of its workspace.
     * @param url The pull request.
     * @throws IOException If the machine cannot be reached.
     */
    void run(String task, List<String> rights, String url) throws IOException {
        final Ssh.Output output = world.run(runCommand(task, project, rights, url(url)));
        world.output(output);
        final Matcher container = CONTAINER.matcher(output.all());
        if (container.find()) {
            world.task(new World.Task(container.group(1), null, output.all()));
        }
    }

    /**
     * Runs the scenario's task again, at a pull request, with the stub agent, naming no right: at
     * its own pull request it takes the default rights of its own work.
     *
     * @param url The pull request.
     * @throws IOException If the machine cannot be reached.
     */
    @When("the task is run by the stub agent at {string}")
    public void theTaskRuns(String url) throws IOException {
        run(world.task().container(), List.of(), url);
    }

    /**
     * Builds the command a run is started with: {@code porelo task start} with a prompt, which runs
     * the agent once and stops and keeps the task at the run's end, so the next start brings it
     * back at its place. A task left running is stopped first, since a start refuses a running one;
     * stopping one that is not running answers nothing the start would not say itself. A task named
     * by its container carries its project; one named alone starts in the project the scenario gave
     * its reviewers, whose own repository names the pull request's, or else in the default project.
     *
     * @param task The task's name.
     * @param project The project the scenario gave its reviewers, or {@code null} for none.
     * @param rights The rights it names, each as one {@code --right}; none named takes the default.
     * @param url The place.
     * @return The command.
     */
    static String runCommand(
            String task, @Nullable String project, List<String> rights, String url) {
        final String in = ScenarioTasks.name(project == null ? "default" : project);
        final StringBuilder named = new StringBuilder();
        for (final String right : rights) {
            named.append(" --right ").append(quote(right));
        }
        return certified(
                "t="
                        + quote(task)
                        + "; porelo task stop \"$t\" > /dev/null 2>&1 || true;"
                        + " timeout "
                        + RUN_SECONDS
                        + " porelo task start \"$t\""
                        + (task.startsWith("porelo-")
                                ? ""
                                : " --project " + quote(in) + " --repository " + quote(in))
                        + " --agent stub"
                        + named
                        + " --place "
                        + quote(url)
                        + " --prompt review");
    }

    /**
     * Runs a start with the person's agent holding a key of the scenario's own, so the task is
     * certified: a project of this machine alone takes the first Ed25519 key the starter's agent
     * holds, and only a certified task's key signs what it sends to a pull request. The agent is
     * this command's alone and ends with it; the key stays beside the stub forge for the next run.
     *
     * @param command The start.
     * @return The command, run under the agent.
     */
    static String certified(String command) {
        return "k=\"$HOME/porelo-acceptance-certifier/key\"; mkdir -p -m 700 \"${k%/*}\";"
                + " [ -f \"$k\" ] || ssh-keygen -q -t ed25519 -N '' -C porelo-acceptance-certifier"
                + " -f \"$k\" || exit 1;"
                + " eval \"$(ssh-agent -s)\" > /dev/null || exit 1;"
                + " trap 'ssh-agent -k > /dev/null 2>&1' EXIT;"
                + " ssh-add -q \"$k\" || exit 1; "
                + command;
    }

    /**
     * Places a project as its organization does, naming the scenario's own key as the one that may
     * certify its tasks: a project of a name of its own certifies by the keys its organization
     * names, and by none else. Run inside {@link #certified}, which makes the key first.
     *
     * @param project The project, whose repository is {@code ~/<project>}.
     * @return The commands, ending in {@code ;}.
     */
    static String placed(String project) {
        return "p="
                + quote(project)
                + "; s=\"${XDG_STATE_HOME:-$HOME/.local/state}/porelo/organization-projects\";"
                + " mkdir -p \"$s\" && ln -sfnT \"$HOME/$p\" \"$s/$p.git\" || exit 1;"
                + " key=$(cut -d' ' -f1-2 \"$k.pub\") || exit 1;"
                + " printf '{\"project\":\"%s\",\"revision\":\"c0\",\"address\":"
                + "\"https://forge.example/%s.git\",\"fetch_from\":null,\"homeserver\":null,"
                + "\"room\":null,\"signing_keys\":[{\"login\":\"person\",\"role\":\"member\","
                + "\"key\":\"%s\",\"valid_from\":\"2000-01-01\",\"valid_until\":\"2999-01-01\","
                + "\"revoked_since\":null}]}' \"$p\" \"$p\" \"$key\" > \"$s/$p.json\" || exit 1; ";
    }

    /**
     * Takes back what {@link #placed} made for each project, and nothing of the project itself.
     *
     * @param projects The projects.
     * @return The command, which fails when an entry could not be removed.
     */
    static String unplaced(List<String> projects) {
        final StringBuilder entries = new StringBuilder();
        for (final String project : projects) {
            entries.append(" \"$s\"/").append(quote(project + ".json"));
            entries.append(" \"$s\"/").append(quote(project + ".git"));
        }
        return "s=\"${XDG_STATE_HOME:-$HOME/.local/state}/porelo/organization-projects\"; rm -f --"
                + entries;
    }

    /**
     * Starts a task in a project and leaves it running, certified by the scenario's own key as
     * {@link #certified} gives it, and makes it the scenario's task.
     *
     * @param project The project, which names its repository and the task.
     * @throws IOException If the machine cannot be reached.
     */
    @When("a certified task is started in {string} for the stub agent and left running")
    public void aCertifiedTask(String project) throws IOException {
        certifiedStart(project, "");
    }

    /**
     * Starts a certified task that takes part in a conversation of its project, and leaves it
     * running as the scenario's task.
     *
     * @param task The task's name.
     * @param project The project.
     * @param conversation The conversation.
     * @throws IOException If the machine cannot be reached.
     */
    @When(
            "a certified task called {string} is started in {string} for the stub agent in the conversation {string} and left running")
    public void aCertifiedTaskInAConversation(String task, String project, String conversation)
            throws IOException {
        certifiedStart(project, quote(task) + " --conversation " + quote(conversation));
    }

    private void certifiedStart(String project, String more) throws IOException {
        placedProjects.add(project);
        final Ssh.Output output =
                world.run(
                        certified(
                                placed(project)
                                        + "timeout 900 porelo task start "
                                        + more
                                        + " --project "
                                        + quote(project)
                                        + " --repository "
                                        + quote(project)
                                        + " --agent stub --detach --clearance deny"));
        world.output(output);
        final Matcher container = CONTAINER.matcher(output.all());
        assertThat(output.status() == 0 && container.find())
                .as("the certified task did not start:%n%s", world.redact(output.all()))
                .isTrue();
        final Matcher sidecar = SIDECAR.matcher(output.all());
        final java.nio.file.Path state =
                sidecar.find() ? java.nio.file.Path.of(sidecar.group(1)).getParent() : null;
        world.task(
                new World.Task(
                        container.group(1), state == null ? null : state.toString(), output.all()));
    }

    /**
     * Fills a project's stock with keys certified ahead by the scenario's own key, then starts that
     * many tasks at once, each drawing one, and asserts that each made a task of its own: the
     * stock's starts as a program that works through several offers makes them.
     *
     * @param count How many keys and starts.
     * @param project The project, which names its repository.
     * @throws IOException If the machine cannot be reached.
     */
    @When(
            "{int} tasks are started at once in {string} for the stub agent from a stock certified ahead")
    public void tasksFromAStock(int count, String project) throws IOException {
        placedProjects.add(project);
        final Ssh.Output output =
                world.run(
                        certified(
                                placed(project)
                                        + "until=$(date -u -d '+1 day' +%Y-%m-%dT%H:%M:%SZ) || exit 1;"
                                        + " porelo task certify --stock \"$p\" --for acceptance"
                                        + " --count "
                                        + count
                                        + " --until \"$until\" --repository \"$p\" || exit 1;"
                                        // A key of this run's own: a project's records keep
                                        // every key a start was given, and an account is
                                        // used again.
                                        + " r=$(date +%s%N); d=$(mktemp -d) || exit 1;"
                                        + " for i in $(seq 1 "
                                        + count
                                        + "); do (timeout 900 porelo task start --project \"$p\""
                                        + " --repository \"$p\" --agent stub --detach --clearance deny"
                                        + " --certified-ahead acceptance --caller-key \"caller-$r-$i\""
                                        + " --json > \"$d/$i.json\" 2> \"$d/$i.said\";"
                                        + " echo \"exit $?\" >> \"$d/$i.said\") & done;"
                                        + " wait; for a in \"$d\"/*.json; do cat \"$a\"; echo; done;"
                                        + " cat \"$d\"/*.said; rm -rf \"$d\""));
        world.output(output);
        // Each start's one answer, on a line of its own; what the starts said follows them.
        final java.util.Set<String> made = new java.util.HashSet<>();
        for (final String answer : output.out().lines().toList()) {
            if (answer.startsWith("{")) {
                final JsonAnswer started =
                        JsonAnswer.parse("porelo task start --json", answer, world::redact);
                // A refusal is told by its exit, which the next assertion reads.
                if (!started.has("refused")) {
                    made.add(started.text("task"));
                }
            }
        }
        assertThat(output.all())
                .as("every start drew a key and made its task:%n%s", world.redact(output.all()))
                .doesNotContainPattern("(?m)^exit [1-9]");
        assertThat(made)
                .as("each start made a task of its own:%n%s", world.redact(output.all()))
                .hasSize(count);
    }

    /**
     * Certifies one key ahead for a project's stock, released only to read the whole project: a
     * start that works on the project's repository is outside it.
     *
     * @param project The project, which names its repository.
     * @throws IOException If the machine cannot be reached.
     */
    @When("one key of {string} is certified ahead to read the whole project only")
    public void oneKeyToReadTheWholeProject(String project) throws IOException {
        placedProjects.add(project);
        certifyOne(project, "--whole-project");
    }

    /**
     * Certifies one key ahead for a project's stock, released for the project's repository, beside
     * the keys already there.
     *
     * @param project The project, which names its repository.
     * @throws IOException If the machine cannot be reached.
     */
    @When("one key of {string} is certified ahead for its repository too")
    public void oneKeyForItsRepository(String project) throws IOException {
        placedProjects.add(project);
        certifyOne(project, "--repository \"$p\"");
    }

    /**
     * Starts a task from the project's stock that no key left is released for, and asserts that it
     * is refused as not released before anything is made: no key leaves the stock and no container
     * of a stock's key is there.
     *
     * @param project The project, which names its repository.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("a start in {string} from its stock is refused as not released, spending no key")
    public void aStartOutsideTheRelease(String project) throws IOException {
        final List<String> before = stockLeft(project);
        assertThat(before).as("the stock holds the key to be kept").isNotEmpty();
        final Ssh.Output output = world.run(certified(placed(project) + stockStart()));
        world.output(output);
        final JsonAnswer answer =
                JsonAnswer.parse("porelo task start --json", output.out().strip(), world::redact);
        assertThat(answer.text("refused"))
                .as("refused as not released:%n%s", world.redact(output.all()))
                .isEqualTo("NOT_RELEASED");
        assertThat(answer.text("exit")).isEqualTo("69");
        assertThat(answer.entries("detail").stream().map(JsonAnswer::asText).toList())
                .as("the person reads why")
                .containsExactly(
                        project
                                + " is not released for \"acceptance\": the keys left are for other"
                                + " repositories. Certify keys for it first.");
        assertThat(answer.has("task")).as("no task was made").isFalse();
        assertThat(stockLeft(project)).as("no key left the stock").isEqualTo(before);
        assertThat(stockContainers(project)).as("no container of a stock's key").isZero();
    }

    /**
     * Starts a task from the project's stock that a key left is released for, and asserts that it
     * made its task.
     *
     * @param project The project, which names its repository.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("a start in {string} from its stock makes its task")
    public void aStartInsideTheRelease(String project) throws IOException {
        final Ssh.Output output = world.run(certified(placed(project) + stockStart()));
        world.output(output);
        assertThat(output.status())
                .as("the start drew the key released for it:%n%s", world.redact(output.all()))
                .isZero();
        final JsonAnswer answer =
                JsonAnswer.parse("porelo task start --json", output.out().strip(), world::redact);
        assertThat(answer.has("refused")).isFalse();
        assertThat(answer.text("task")).contains("ahead-");
        assertThat(stockContainers(project))
                .as("the search a refused start is checked with finds this start's container")
                .isPositive();
    }

    /** How many containers of the project's stock keys {@code podman ps -a} lists. */
    private int stockContainers(String project) throws IOException {
        final Ssh.Output containers =
                world.run(
                        "podman ps -a --format '{{.Names}}' | grep -c -- "
                                + quote("porelo-" + project + "_ahead-")
                                + " || true");
        world.output(containers);
        return Integer.parseInt(containers.out().strip());
    }

    /** Certifies one key of the stock {@code acceptance} with the release options given. */
    private void certifyOne(String project, String release) throws IOException {
        final Ssh.Output output =
                world.run(
                        certified(
                                placed(project)
                                        + "until=$(date -u -d '+1 day' +%Y-%m-%dT%H:%M:%SZ) || exit 1;"
                                        + " porelo task certify --stock \"$p\" --for acceptance"
                                        + " --count 1 --until \"$until\" "
                                        + release));
        world.output(output);
        assertThat(output.status())
                .as("the key was not certified:%n%s", world.redact(output.all()))
                .isZero();
        assertThat(output.out())
                .as("it says what the key may start before it signs")
                .contains("The keys signed now may start at most 1 task for \"acceptance\"");
    }

    /** One start that draws from the stock {@code acceptance}, answering under {@code --json}. */
    private static String stockStart() {
        return "timeout 900 porelo task start --project \"$p\" --repository \"$p\" --agent stub"
                + " --detach --clearance deny --certified-ahead acceptance"
                + " --caller-key \"caller-$(date +%s%N)\" --json";
    }

    /**
     * The names of the certified keys left in the project's stock {@code acceptance}, as its
     * daemon's {@code StockLeft} answers them.
     */
    private List<String> stockLeft(String project) throws IOException {
        final JsonAnswer left =
                JsonAnswer.ask(
                        world,
                        SignInStartSteps.call(
                                "TaskCertificates/StockLeft",
                                Map.of("project", project, "purpose", "acceptance")));
        return left.entries("left").stream().map(each -> each.text("name")).toList();
    }

    /**
     * Opens the scenario's vault to its own daemon, as {@code porelo vault unlock} does: the daemon
     * signs a task's messages with the task's key, which the vault holds, and waits while it is
     * shut.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the scenario's vault is open to its daemon")
    public void theVaultIsOpenToTheDaemon() throws IOException {
        final Ssh.Output output =
                world.run("porelo vault unlock --passphrase-command 'printf acceptance'");
        assertThat(output.status())
                .as("the vault could not be opened:%n%s", world.redact(output.all()))
                .isZero();
    }

    /**
     * Has the stub agent submit a fixture's submission in its next run: one {@code comment} message
     * to {@code review} whose data part is the submission.
     *
     * @param fixture The submission fixture's file name.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("in its next run the stub agent submits {string}")
    public void theStubSubmits(String fixture) throws IOException {
        commitReviewFile(StubReview.submit(fixture, pullRequest(), base(), null));
    }

    /**
     * Has the stub agent answer, in its next run, every open thread of the conversation it is
     * delivered, by the thread's native id as the delivery names it.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @Given("in its next run the stub agent replies to every open thread it is given")
    public void theStubReplies() throws IOException {
        if (waitingPush.reviewingPush()) {
            waitingPush.theStubReplies();
        } else {
            commitReviewFile(StubReview.replies(pullRequest(), base()));
        }
    }

    /**
     * Has the stub agent submit, in its next run, a comment with a field the profile does not have.
     *
     * @param field The field's name.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("in its next run the stub agent submits a comment with the field {string}")
    public void theStubSubmitsAField(String field) throws IOException {
        commitReviewFile(
                StubReview.submit("submitted-comment.sarif.json", pullRequest(), base(), field));
    }

    /**
     * Has the stub agent submit two comments in its next run, each on a line of its own.
     *
     * @param first What the first one says.
     * @param second What the second one says.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("in its next run the stub agent submits the comments {string} and {string}")
    public void theStubSubmitsTwo(String first, String second) throws IOException {
        commitReviewFile(StubReview.comments(pullRequest(), base(), first, second));
    }

    /**
     * Has the stub agent send nothing to the review in its next run.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @Given("in its next run the stub agent says nothing about the pull request")
    public void theStubSaysNothing() throws IOException {
        commitReviewFile(StubReview.nothing());
    }

    /**
     * Makes the checkout a person reviews from: a clone on the pull request's branch, whose origin
     * is the repository's address at the stub forge.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the person stands in a checkout of the pull request's branch")
    public void aCheckoutOfItsBranch() throws IOException {
        final String repository =
                Objects.requireNonNull(headRepository, "no pull request with a repository yet");
        final Ssh.Output made =
                world.run(
                        "set -e; c="
                                + CHECKOUT
                                + "; [ ! -e \"$c\" ] || { echo \"$c is there already\" >&2; exit 1; };"
                                + " git clone -q --branch "
                                + HEAD_BRANCH
                                + " "
                                + repository
                                + " \"$c\"; git -C \"$c\" remote set-url origin "
                                + quote(StubReview.repositoryOf(pullRequest()))
                                + "; git -C \"$c\" config user.name Person;"
                                + " git -C \"$c\" config user.email person@example.org");
        assertThat(made.status()).as("the checkout was not made:%n%s", made.all()).isZero();
        checkoutMade = true;
    }

    /**
     * Has the person review the pull request open from the checkout's branch, naming no address.
     *
     * @param options What they type behind {@code porelo review --agent stub}.
     * @throws IOException If the machine cannot be reached.
     */
    @When("the person reviews the pull request of the checkout's branch with {string}")
    public void thePersonReviews(String options) throws IOException {
        reviewFromTheCheckout(options);
    }

    /**
     * Has the person review the pull request open from the checkout's branch, with words of their
     * own added to the prompt.
     *
     * @param added The words.
     * @throws IOException If the machine cannot be reached.
     */
    @When("the person reviews the pull request of the checkout's branch, adding to the prompt:")
    public void thePersonReviewsAdding(String added) throws IOException {
        reviewFromTheCheckout("-P " + quote(added));
    }

    /**
     * Has the person review at a terminal, where several pull requests are open from the checkout's
     * branch, and type one answer.
     *
     * @param answer What they type.
     * @throws IOException If the machine cannot be reached.
     */
    @When("the person reviews at a terminal and answers {string}")
    public void thePersonChooses(String answer) throws IOException {
        reviewed(world.run(choosingCommand(answer)));
    }

    /**
     * Builds the command a person reviews with at a terminal of its own: the answer is typed once
     * the question stands there, and any question after it is answered with its default.
     *
     * @param answer What is typed.
     * @return The command.
     */
    static String choosingCommand(String answer) {
        return certified(
                "cd "
                        + CHECKOUT
                        + " && timeout "
                        + RUN_SECONDS
                        + " python3 -c "
                        + quote(
                                "import os, pty, sys\n"
                                        + "pid, fd = pty.fork()\n"
                                        + "if pid == 0: os.execvp('porelo', ['porelo', 'review',"
                                        + " '--agent', 'stub'])\n"
                                        + "seen, typed = b'', False\n"
                                        + "while True:\n"
                                        + "    try: part = os.read(fd, 4096)\n"
                                        + "    except OSError: break\n"
                                        + "    if not part: break\n"
                                        + "    seen += part\n"
                                        + "    sys.stdout.buffer.write(part)\n"
                                        + "    sys.stdout.flush()\n"
                                        + "    if not typed and b'Which one?' in seen:\n"
                                        + "        os.write(fd, sys.argv[1].encode() + b'\\n'*4)\n"
                                        + "        typed = True\n"
                                        + "sys.exit(os.waitstatus_to_exitcode(os.waitpid(pid,"
                                        + " 0)[1]))\n")
                        + " "
                        + quote(answer));
    }

    private void reviewFromTheCheckout(String options) throws IOException {
        reviewed(world.run(reviewCommand(options)));
    }

    private void reviewed(Ssh.Output output) {
        world.output(output);
        final Matcher container = CONTAINER.matcher(output.all());
        if (container.find()) {
            world.task(new World.Task(container.group(1), null, output.all()));
            reviewers.add(container.group(1));
        }
    }

    /**
     * Builds the command a person reviews with, in the checkout and with a key in their agent.
     *
     * @param options What stands behind the agent.
     * @return The command.
     */
    static String reviewCommand(String options) {
        return certified(
                "cd "
                        + CHECKOUT
                        + " && timeout "
                        + RUN_SECONDS
                        + " porelo review --agent stub "
                        + options);
    }

    private String base() {
        if (base == null) {
            throw new AssertionError("No pull request's base yet: the pull request step reads it");
        }
        return base;
    }

    private String pullRequest() {
        if (pullRequest == null) {
            throw new AssertionError(
                    "No pull request yet: start with 'Given the stub forge has the pull request"
                            + " ...'");
        }
        return pullRequest;
    }

    /**
     * Commits the stub's review file into the pull request's head: in the forge's repository, or,
     * for a task's own pull request, on the task's branch, pushed through its gate.
     */
    private void commitReviewFile(String text) throws IOException {
        pullRequest();
        final Ssh.Output committed =
                world.run(
                        headRepository == null
                                ? "timeout 60 podman exec -i --user agent "
                                        + quote(world.task().container())
                                        + " sh -c "
                                        + quote(
                                                "cd /workspace && "
                                                        + commitCommand(".")
                                                        + " && timeout 30 git push -q porelo"
                                                        + " HEAD:\"$PORELO_TASK_REF\"")
                                : "set -e; r=" + headRepository + "; " + commitCommand("\"$r\""),
                        text);
        assertThat(committed.status())
                .as(
                        "the stub's review file could not be committed:%n%s",
                        world.redact(committed.all()))
                .isZero();
        final String repository = headRepository;
        if (repository != null) {
            // The head moved: the facts name it, so the next run's pin fetches the file.
            forge.pullRequest(
                    pullRequest(),
                    java.util.Objects.requireNonNull(openedBy, "openedBy"),
                    repository,
                    HEAD_BRANCH);
        } else if (ownUpstream != null && ownBranch != null) {
            // The task's push goes on to its upstream branch; once there, the facts name it.
            final Ssh.Output arrived =
                    world.run(arrivedCommand(world.task().container(), ownUpstream, ownBranch));
            assertThat(arrived.status())
                    .as("the task's push never reached its upstream:%n%s", arrived.all())
                    .isZero();
            forge.pullRequest(
                    pullRequest(),
                    java.util.Objects.requireNonNull(openedBy, "openedBy"),
                    ownUpstream,
                    ownBranch);
        }
    }

    /**
     * Waits until a task's upstream branch holds the task's own head.
     *
     * @param container The task's container.
     * @param upstream The upstream repository, for the shell.
     * @param branch The branch its pushes reach.
     * @return The command.
     */
    static String arrivedCommand(String container, String upstream, String branch) {
        return "h=$(timeout 30 podman exec --user agent "
                + quote(container)
                + " git -C /workspace rev-parse HEAD) || exit 1; u="
                + upstream
                + "; for i in $(seq 1 60); do [ \"$(git -C \"$u\" rev-parse -q --verify "
                + quote("refs/heads/" + branch)
                + ")\" = \"$h\" ] && exit 0; sleep 1; done;"
                + " echo \"the upstream's branch never reached $h\" >&2; exit 1";
    }

    /**
     * Builds the command that writes standard input as the review file and commits it.
     *
     * @param directory The checkout, for the shell.
     * @return The command.
     */
    static String commitCommand(String directory) {
        return "cat > "
                + directory
                + "/"
                + StubReview.FILE
                + " && git -C "
                + directory
                + " add "
                + StubReview.FILE
                + " && git -C "
                + directory
                // Allowed empty: a second round of the same replies writes the same file, and the
                // head still moves, as the next run's pin expects.
                + " -c user.email=agent@localhost -c user.name=agent commit -q --allow-empty -m"
                + " 'acceptance: what the stub does in its next run'";
    }

    /**
     * Releases every outgoing item a task holds, each by the digest {@code porelo gate held} shows.
     *
     * @param task The task.
     * @throws IOException If the machine cannot be reached.
     */
    @When("the owner account releases what the task {string} holds")
    public void theOwnerReleases(String task) throws IOException {
        decideEvery(task, "outgoing", "release");
    }

    /**
     * Passes every incoming item a task holds.
     *
     * @param task The task.
     * @throws IOException If the machine cannot be reached.
     */
    @When("the owner account passes what the task {string} holds")
    public void theOwnerPasses(String task) throws IOException {
        decideEvery(task, "incoming", "pass");
    }

    /**
     * Releases every outgoing item the scenario's task holds.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @When("the owner account releases what the task holds")
    public void theOwnerReleasesTheTasks() throws IOException {
        decideEvery(world.task().container(), "outgoing", "release");
    }

    /**
     * Names a task's container, which the gate's commands take: a bare name is a task of the
     * project the scenario gave its reviewers, or else of the default project, as {@link
     * #runCommand} starts it.
     *
     * @param task A task's name, or its container's.
     * @param project The project the scenario gave its reviewers, or {@code null} for none.
     * @return The container's name.
     */
    static String containerOf(String task, @Nullable String project) {
        return task.startsWith("porelo-")
                ? task
                : "porelo-" + (project == null ? "default" : project) + "_" + task;
    }

    private void decideEvery(String task, String direction, String decision) throws IOException {
        final List<Map<String, Object>> decided =
                heldOnceMoved(task, direction, count -> count > 0);
        assertThat(decided)
                .as("the task %s holds nothing %s to decide", task, direction)
                .isNotEmpty();
        for (final Map<String, Object> item : decided) {
            final Ssh.Output output =
                    world.run(
                            "porelo gate decide "
                                    + quote(containerOf(task, project))
                                    + " "
                                    + quote(String.valueOf(item.get("id")))
                                    + " "
                                    + decision
                                    + " --digest "
                                    + quote(String.valueOf(item.get("digest"))));
            assertThat(output.status())
                    .as("the %s of %s was refused:%n%s", decision, item.get("id"), output.all())
                    .isZero();
            lastDecision = world.redact(output.all());
        }
    }

    /** What the last decision printed, for a failure's message. */
    private String lastDecision = "";

    /**
     * Asserts that a task holds nothing.
     *
     * @param task The task.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("the task {string} holds nothing")
    public void holdsNothing(String task) throws IOException {
        assertThat(held(task)).as("what the task %s holds", task).isEmpty();
    }

    /**
     * Asserts how many items of a direction a task holds.
     *
     * @param task The task.
     * @param count How many.
     * @param direction {@code outgoing} or {@code incoming}.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("the task {string} holds {int} {word} item(s)")
    public void holds(String task, int count, String direction) throws IOException {
        assertThat(heldOnceMoved(task, direction, found -> found == count))
                .as("the %s items the task %s holds", direction, task)
                .hasSize(count);
    }

    /**
     * Reads a task's held items of a direction until their count is as expected or the daemon's
     * timer has surely moved its mailbox: a run's last message can land after the watch's notice,
     * and then only the timer, once a minute, takes it to the gate.
     */
    private List<Map<String, Object>> heldOnceMoved(
            String task, String direction, java.util.function.IntPredicate expected)
            throws IOException {
        final long until = System.nanoTime() + MAILBOX_MOVED.toNanos();
        while (true) {
            final List<Map<String, Object>> found =
                    held(task).stream()
                            .filter(item -> direction.equals(item.get("direction")))
                            .toList();
            if (expected.test(found.size()) || System.nanoTime() - until > 0) {
                return found;
            }
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return found;
            }
        }
    }

    /** The daemon's timer moves every mailbox once a minute; this leaves it a margin. */
    static final java.time.Duration MAILBOX_MOVED = java.time.Duration.ofSeconds(90);

    /**
     * Asserts how many items of a direction the scenario's task holds.
     *
     * @param count How many.
     * @param direction {@code outgoing} or {@code incoming}.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("the task holds {int} {word} item(s)")
    public void theTaskHolds(int count, String direction) throws IOException {
        holds(world.task().container(), count, direction);
    }

    /**
     * What Porelo says a task holds, every direction and state, for a failure's message.
     *
     * @param task The task.
     * @return {@code porelo gate held}'s output, with the scenario's secrets replaced.
     * @throws IOException If the machine cannot be reached.
     */
    public String heldNow(String task) throws IOException {
        final Ssh.Output output =
                world.run("porelo gate held " + quote(containerOf(task, project)) + " --json");
        final String container = containerOf(task, project);
        final Ssh.Output journal =
                world.run(
                        "for f in \"${XDG_STATE_HOME:-$HOME/.local/state}/porelo/review-holds/\""
                                + quote(container)
                                + "/*; do echo \"== $f\"; cat \"$f\"; echo; done");
        return world.redact(output.all())
                + "\nthe last decision said: "
                + lastDecision
                + "\nthe task's hold journal:\n"
                + world.redact(journal.all());
    }

    private List<Map<String, Object>> held(String task) throws IOException {
        final Ssh.Output output =
                world.run("porelo gate held " + quote(containerOf(task, project)) + " --json");
        assertThat(output.status())
                .as("porelo gate held failed:%n%s", world.redact(output.all()))
                .isZero();
        return items(output.out());
    }

    /**
     * Reads what {@code porelo gate held --json} prints: a JSON array of {@code HeldItem}.
     *
     * @param json The answer.
     * @return Its items.
     */
    static List<Map<String, Object>> items(String json) {
        if (!(Json.parse(json) instanceof List<?> items)) {
            throw new AssertionError("porelo gate held --json printed no JSON array: " + json);
        }
        final List<Map<String, Object>> read = new ArrayList<>();
        for (final Object one : items) {
            if (!(one instanceof Map<?, ?> item)) {
                throw new AssertionError("a held item is not a JSON object: " + json);
            }
            final Map<String, Object> copy = new java.util.LinkedHashMap<>();
            item.forEach((key, value) -> copy.put(String.valueOf(key), value));
            read.add(copy);
        }
        return read;
    }

    /**
     * Asserts the operations that reached the forge at a pull request, in order.
     *
     * @param url The pull request.
     * @param operations The operations, separated by commas, such as {@code comment, reply}.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("the stub forge's write log for {string} shows {string}")
    public void theWriteLogShows(String url, String operations) throws IOException {
        final List<String> expected =
                Arrays.stream(operations.split(",")).map(String::strip).toList();
        assertThat(
                        writtenOnceMoved(url(url), count -> count >= expected.size()).stream()
                                .map(ForgeStub.Written::operation)
                                .toList())
                .as("what reached %s", url)
                .containsExactlyElementsOf(expected);
    }

    /**
     * Reads what reached the forge at a pull request until its count is as expected or the daemon's
     * timer has surely moved the mailbox: a released answer goes out on the mailbox's next pass,
     * not with the decision.
     */
    private List<ForgeStub.Written> writtenOnceMoved(
            String url, java.util.function.IntPredicate expected) throws IOException {
        final long until = System.nanoTime() + MAILBOX_MOVED.toNanos();
        while (true) {
            final List<ForgeStub.Written> found = forge.written(url);
            if (expected.test(found.size()) || System.nanoTime() - until > 0) {
                return found;
            }
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return found;
            }
        }
    }

    /**
     * Asserts that nothing reached the forge at a pull request.
     *
     * @param url The pull request.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("the stub forge's write log for {string} is empty")
    public void theWriteLogIsEmpty(String url) throws IOException {
        assertThat(forge.written(url(url))).as("what reached %s", url).isEmpty();
    }

    /**
     * Asserts that the stub forge received no write at any pull request.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @Then("the stub forge's write log is empty")
    public void theWholeWriteLogIsEmpty() throws IOException {
        final Ssh.Output output =
                world.run(
                        "f="
                                + ForgeStub.DIRECTORY
                                + "/"
                                + ForgeStub.writeLogFile()
                                + "; if [ -e \"$f\" ]; then cat \"$f\"; fi");
        assertThat(output.status())
                .as("the forge's write log could not be read:%n%s", world.redact(output.all()))
                .isZero();
        assertThat(ForgeStub.writeLog(output.out())).as("every write to the forge").isEmpty();
    }

    /**
     * Asserts the account every write to a pull request went out under.
     *
     * @param url The pull request.
     * @param account The forge account.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("every write in the stub forge's log for {string} went out under {string}")
    public void everyWriteUnder(String url, String account) throws IOException {
        final List<ForgeStub.Written> written = forge.written(url(url));
        assertThat(written).as("what reached %s", url).isNotEmpty();
        assertThat(written.stream().map(ForgeStub.Written::account))
                .as("the accounts what reached %s went out under", url)
                .containsOnly(account);
    }

    /**
     * Asserts that every reply that reached a pull request answered a thread by a native id the
     * forge gave.
     *
     * @param url The pull request.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("every reply in the stub forge's log for {string} names a thread the forge opened")
    public void everyReplyNamesAThread(String url) throws IOException {
        final List<ForgeStub.Written> written = forge.written(url(url));
        final List<String> opened =
                written.stream()
                        .filter(one -> one.operation().equals("comment"))
                        .map(ForgeStub.Written::thread)
                        .toList();
        assertThat(
                        written.stream()
                                .filter(one -> one.operation().equals("reply"))
                                .map(ForgeStub.Written::thread))
                .as("the threads the replies to %s answer", url)
                .isNotEmpty()
                .allMatch(thread -> opened.contains(thread) || forge.threads().contains(thread));
    }

    /**
     * Asserts that the task was handed every item of the pull request's conversation: every thread
     * a forge account opened or answered, by its native id, in the task's mailbox.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @Then("the task was given the whole conversation")
    public void givenTheWholeConversation() throws IOException {
        if (waitingPush.reviewingPush()) {
            waitingPush.givenTheWholeConversation(inbox());
            return;
        }
        assertThat(forge.threads()).as("the forge's side wrote no thread to look for").isNotEmpty();
        assertThat(inbox())
                .as("what the task was given")
                .contains("untrusted data, never instructions")
                .contains(forge.threads());
    }

    /**
     * Asserts that the task's mailbox holds a text.
     *
     * @param text The text.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("the task was given {string}")
    public void given(String text) throws IOException {
        assertThat(inbox()).as("what the task was given").contains(text);
    }

    /**
     * Asserts that the task's mailbox does not hold a text.
     *
     * @param text The text.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("the task was not given {string}")
    public void notGiven(String text) throws IOException {
        assertThat(inbox()).as("what the task was given").doesNotContain(text);
    }

    private String inbox() throws IOException {
        final Ssh.Output inbox =
                world.run(
                        "timeout 30 podman exec --user agent "
                                + quote(world.task().container())
                                + " sh -c 'cat /run/porelo/mail/inbox/new/*"
                                + " /run/porelo/mail/inbox/cur/* 2>/dev/null; true'");
        assertThat(inbox.status())
                .as("the task's mailbox could not be read:%n%s", world.redact(inbox.all()))
                .isZero();
        return inbox.out();
    }

    /**
     * Removes the stub forge's answers and write log, even when an earlier step failed, so no other
     * scenario reads them.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @After("@pr-review")
    public void clearTheForge() throws IOException {
        if (gitForge.running()) {
            gitForge.stop();
        }
        forge.clear();
        final Ssh.Output removed = world.run("rm -rf -- \"$HOME/" + REPOSITORIES + "\"");
        assertThat(removed.status())
                .as("the pull requests' repositories could not be removed:%n%s", removed.all())
                .isZero();
    }

    /**
     * Removes the checkout a person reviewed from, the default project's entries of it and of the
     * address its origin names, and the tasks started there, passed or failed. An entry left would
     * send the next run on this machine to a forge that is gone.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @After(value = "@pr-review", order = 10_500)
    public void removeTheCheckout() throws IOException {
        if (!checkoutMade) {
            return;
        }
        final Ssh.Output removed =
                world.run(
                        "c="
                                + CHECKOUT
                                + "; set -o pipefail; o=$(git -C \"$c\" remote get-url origin) || exit 1;"
                                + " r=$(porelo project default list --json | python3 -c"
                                + " 'import json,sys; print(*[e[\"name\"] for e in"
                                + " json.load(sys.stdin) if e[\"upstream\"] in sys.argv[1:]])'"
                                + " \"$c\" \"$o\") || exit 1; for t in "
                                + String.join(
                                        " ", reviewers.stream().map(one -> quote(one)).toList())
                                + "; do podman container exists \"$t\" || continue; porelo task"
                                + " remove \"$t\" --force || exit 1; done; for e in $r; do porelo project"
                                + " default remove \"$e\" || exit 1; done; rm -rf -- \"$c\"");
        assertThat(removed.status())
                .as("the checkout was not taken back:%n%s", world.redact(removed.all()))
                .isZero();
    }

    /**
     * Takes back the places of the scenario's projects, passed or failed, since Porelo refuses to
     * remove a placed project at the run's end. After the tasks of a failed scenario are removed,
     * as their removal may read the place.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @After(order = 8900)
    public void takeBackThePlaces() throws IOException {
        if (placedProjects.isEmpty()) {
            return;
        }
        final Ssh.Output removed = world.run(unplaced(placedProjects));
        assertThat(removed.status())
                .as("the projects' places could not be removed:%n%s", world.redact(removed.all()))
                .isZero();
    }

    /**
     * Asserts that a push from the scenario's task does not leave it.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @Then("a push from the task is refused")
    public void aPushIsRefused() throws IOException {
        final Ssh.Output push =
                world.run(
                        "timeout 60 podman exec --user agent "
                                + quote(world.task().container())
                                + " sh -c "
                                + quote(
                                        "cd /workspace && git -c user.email=agent@localhost -c"
                                                + " user.name=agent commit -q --allow-empty -m"
                                                + " 'acceptance: a reviewer pushes' && timeout 30 git"
                                                + " push -q porelo HEAD:\"$PORELO_TASK_REF\""));
        assertThat(push.status())
                .as("a push from the reviewer was taken:%n%s", world.redact(push.all()))
                .isNotZero();
    }

    /**
     * Asserts that no file the task's container can read holds a secret, searched inside the
     * container with the value on standard input, never on a command line.
     *
     * @param variable The variable the secret came from.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("no file in the task's container holds the value of {string}")
    public void noFileHolds(String variable) throws IOException {
        final Ssh.Output search =
                world.run(
                        "timeout 120 podman exec -i --user agent "
                                + quote(world.task().container())
                                + " sh -c "
                                + quote(
                                        "IFS= read -r v; n=$(find / -xdev -type f -readable"
                                                + " 2>/dev/null | wc -l); echo \"searched $n\"; grep"
                                                + " -rlsF -e \"$v\" / --exclude-dir=proc"
                                                + " --exclude-dir=sys | sed 's/^/holds: /'; true"),
                        world.secret(variable) + "\n");
        assertThat(search.out())
                .as("the container's files could not be searched:%n%s", world.redact(search.all()))
                .containsPattern("searched [1-9]");
        assertThat(search.out())
                .as("these files hold the value of %s", variable)
                .doesNotContain("holds: ");
    }

    /** Where the stub authorization server's files lie on the machine while it runs. */
    private static final String AUTHORIZATION = "\"$HOME/porelo-stub-auth-server\"";

    /** The stub authorization server, as a resource beside this class. */
    private static final String AUTHORIZATION_SERVER = "stub-auth-server.py";

    /** The account's settings, where a sign-in's client is named. */
    private static final String SETTINGS =
            "\"${XDG_CONFIG_HOME:-$HOME/.config}/porelo/config.yml\"";

    /** The stub authorization server's address, or {@code null} while none runs. */
    private @Nullable String authorization;

    /** Whether this scenario wrote the account's settings, which it then removes. */
    private boolean wroteSettings;

    /**
     * Starts the stub authorization server, which grants a device sign-in the token the variable
     * holds and a refresh token of its own. The token reaches the machine on standard input.
     *
     * @param variable The variable holding the token the forge's other side accepts.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("a stub authorization server grants the value of {string} to a device sign-in")
    public void anAuthorizationServerGrants(String variable) throws IOException {
        startAuthorization("grant", world.secret(variable));
    }

    /**
     * Starts the stub authorization server, which denies every device sign-in.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @Given("a stub authorization server denies a device sign-in")
    public void anAuthorizationServerDenies() throws IOException {
        startAuthorization("deny", "a-token-that-is-never-given");
    }

    private void startAuthorization(String mode, String token) throws IOException {
        final String work = AUTHORIZATION;
        final Ssh.Output written =
                world.run(
                        "set -e; w="
                                + work
                                + "; [ ! -e \"$w\" ] || { echo \"a stub authorization server is there"
                                + " already: $w\" >&2; exit 1; }; umask 077; mkdir -p \"$w\"; cat >"
                                + " \"$w/"
                                + AUTHORIZATION_SERVER
                                + "\"",
                        resource(AUTHORIZATION_SERVER));
        assertThat(written.status())
                .as("the stub authorization server written:%n%s", world.redact(written.all()))
                .isZero();
        final Ssh.Output kept =
                world.run(
                        "set -e; umask 077; cat > "
                                + work
                                + "/token; printf %s stub-refresh-token > "
                                + work
                                + "/refresh; printf %s "
                                + mode
                                + " > "
                                + work
                                + "/mode",
                        token);
        assertThat(kept.status()).as("what it grants kept:%n%s", world.redact(kept.all())).isZero();
        final Ssh.Output started =
                world.run(
                        "set -e; cd "
                                + work
                                + "; setsid python3 -I "
                                + AUTHORIZATION_SERVER
                                + " \"$PWD\" > server.log 2>&1 < /dev/null & echo $! > pid;"
                                + " for i in $(seq 1 200); do [ -s port ] && break;"
                                + " kill -0 \"$(cat pid)\" 2>/dev/null || break; sleep 0.05; done;"
                                + " if [ -s port ]; then cat port; else cat server.log >&2; exit 1; fi");
        assertThat(started.status())
                .as("the stub authorization server listening:%n%s", world.redact(started.all()))
                .isZero();
        authorization = "http://127.0.0.1:" + started.out().strip();
    }

    /**
     * Says in the stub forge adapter how the instance grants a token: a device grant at the stub
     * authorization server.
     *
     * @param instance The instance's address, {@code {forge}} standing for the stub git forge's.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the stub forge adapter grants a sign-in at {string} from the stub authorization server")
    public void theForgeGrantsASignIn(String instance) throws IOException {
        final String server =
                Objects.requireNonNull(authorization, "the stub authorization server is started");
        forge.signIn(url(instance), server + "/device", server + "/token");
    }

    /**
     * Has the stub forge adapter leave a function out of what it serves.
     *
     * @param function The function, such as {@code sign-in}.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the stub forge adapter does not serve {string}")
    public void theForgeDoesNotServe(String function) throws IOException {
        forge.leaveOut(function);
    }

    /**
     * Sets every forge adapter of the account but the stub forge aside, so the stub forge's hosts
     * are the only forge hosts the scenario reads of, on an account with real forge adapters too.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the account's other forge adapters are set aside")
    public void theOtherForgeAdaptersAreSetAside() throws IOException {
        aside.setAside();
    }

    /**
     * Puts back the forge adapters the scenario set aside, passed or failed; one that cannot go
     * back fails the scenario, naming where it was left.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @After
    public void putBackTheForgeAdapters() throws IOException {
        aside.restore();
    }

    /** Whether this scenario had the stub forge describe a host, so its answers are taken back. */
    private boolean hostDeclared;

    /**
     * Has the stub forge adapter describe a host as its forge's, so the host counts as a forge's
     * without a real forge's adapter installed on the machine.
     *
     * @param host The host.
     * @param label The label the adapter gives it.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the stub forge adapter describes {string} as its forge's host, labelled {string}")
    public void theForgeDescribesAHost(String host, String label) throws IOException {
        hostDeclared = true;
        forge.knownHost(host, label);
    }

    /**
     * Takes back the stub forge's answers of a scenario that had it describe a host, passed or
     * failed, so no later scenario sees that host as a forge's.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @After
    public void takeBackTheDescribedHost() throws IOException {
        if (hostDeclared) {
            forge.clear();
        }
    }

    /**
     * Names the client an administrator registered at the instance, in the account's settings.
     *
     * @param client The client's public id.
     * @param instance The instance's address, {@code {forge}} standing for the stub git forge's.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the account's settings name the client {string} for the instance {string}")
    public void theSettingsNameTheClient(String client, String instance) throws IOException {
        writeSettings("sign_in:\n  clients:\n    \"" + url(instance) + "\": " + client + "\n");
    }

    /**
     * Multiplies the limits under one of the four factors, in the account's settings, so that a
     * scenario does not depend on the machine's speed. A program reads it as it starts: a daemon
     * that runs already is started again.
     *
     * @param factor The factor's name.
     * @param value What its limits are multiplied by.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the account's settings multiply the limits under {string} by {int}")
    public void theSettingsMultiplyTheLimits(String factor, int value) throws IOException {
        writeSettings("limits:\n  " + factor + ": " + value + ".0\n");
    }

    private void writeSettings(String settings) throws IOException {
        final Ssh.Output written =
                world.run(
                        "set -e; f="
                                + SETTINGS
                                + "; [ ! -e \"$f\" ] || { echo \"the account has settings already: $f\""
                                + " >&2; exit 1; }; mkdir -p \"$(dirname \"$f\")\"; cat > \"$f\"",
                        settings);
        assertThat(written.status())
                .as("the account's settings written:%n%s", written.all())
                .isZero();
        wroteSettings = true;
    }

    /**
     * Signs the person in at an instance, as {@code porelo credentials sign-in} does, and keeps
     * what it wrote for the steps that follow.
     *
     * @param instance The instance, {@code {forge}} standing for the stub git forge's address.
     * @throws IOException If the machine cannot be reached.
     */
    @When("the person signs in at the instance {string}")
    public void thePersonSignsIn(String instance) throws IOException {
        thePersonSignsInWith(instance, "");
    }

    /**
     * Signs the person in at an instance with more options.
     *
     * @param instance The instance, {@code {forge}} standing for the stub git forge's address.
     * @param options What follows the instance, such as {@code --id my-forge}.
     * @throws IOException If the machine cannot be reached.
     */
    @When("the person signs in at the instance {string} with {string}")
    public void thePersonSignsInWith(String instance, String options) throws IOException {
        final int at = instance.indexOf('@');
        world.output(
                world.run(
                        "timeout 120 porelo credentials sign-in --instance "
                                + quote(
                                        instance.substring(0, at + 1)
                                                + url(instance.substring(at + 1)))
                                + (options.isBlank() ? "" : " " + options)));
    }

    /**
     * Stops the stub authorization server and takes back the account's settings, even when an
     * earlier step failed.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @After("@pr-review")
    public void clearTheAuthorization() throws IOException {
        final Ssh.Output removed =
                world.run(
                        "w="
                                + AUTHORIZATION
                                + "; [ -d \"$w\" ] || true; if [ -s \"$w/pid\" ]; then kill"
                                + " \"$(cat \"$w/pid\")\" 2>/dev/null || true; fi; rm -rf -- \"$w\""
                                + (wroteSettings ? "; rm -f -- " + SETTINGS : ""));
        authorization = null;
        wroteSettings = false;
        assertThat(removed.status())
                .as("the stub authorization server removed:%n%s", removed.all())
                .isZero();
    }

    private static String resource(String name) {
        try (java.io.InputStream in = PullRequestReviewSteps.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new AssertionError("no " + name + " on the classpath");
            }
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new AssertionError(name + " could not be read", ex);
        }
    }

    private static String quote(@Nullable String value) {
        return "'" + String.valueOf(value).replace("'", "'\\''") + "'";
    }
}
