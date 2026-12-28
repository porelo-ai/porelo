package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.OnlineStart;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.WorkOrigin;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.app.project.DefaultAddition;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.GitCalls;
import org.fuin.porelo.wire.Sidecar;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What a start of 'default' makes of its class: chosen by it alone, and told alike everywhere. */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class OnlineLaunchTest {

    private static final String CONTAINER = "porelo-default_t1";

    @TempDir Path dir;

    @org.junit.jupiter.api.extension.RegisterExtension
    final org.fuin.porelo.app.testsupport.TestSshAgent personsAgent =
            new org.fuin.porelo.app.testsupport.TestSshAgent();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final StringWriter said = new StringWriter();

    private PoreloContext context;

    private Path checkout;

    private Path forge;

    @BeforeEach
    void aCheckoutOfAForge() throws Exception {
        final Path socket = dir.resolve("a.sock");
        final String key = dir.resolve("person").toString();
        personsAgent.start(socket);
        ran("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key);
        ran("env", "SSH_AUTH_SOCK=" + socket, "ssh-add", "-q", key);
        context =
                StartRunPinTest.context(new RealGit(), dir)
                        .withRuntimes(settings -> runtime)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of)
                        .withEnvironment(
                                name -> "SSH_AUTH_SOCK".equals(name) ? socket.toString() : null);
        final Path root = Files.createDirectories(dir.resolve("work")).toRealPath();
        checkout = Files.createDirectories(root.resolve("shop"));
        forge = root.resolve("shop.git");
        git(root, "init", "-q", "--bare", "-b", "main", forge.toString());
        git(checkout, "init", "-q", "-b", "main");
        git(checkout, "config", "user.name", "Test");
        git(checkout, "config", "user.email", "test@example.org");
        git(checkout, "config", "commit.gpgsign", "false");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "first");
        git(checkout, "remote", "add", "origin", forge.toString());
        git(checkout, "push", "-q", "origin", "main");
        // As the command line and AddToDefault do before a start.
        new DefaultAddition(DefaultAddition.Parts.of(context)).addCheckout(checkout, null);
    }

    // Harm: the gate, the listing and the record of one task name different classes, or a new task
    // takes the class of an earlier one of its name.
    @Test
    void theChoiceReachesLabelSidecarAndRecordAndNoLaterTaskOfTheName() throws IOException {
        final StartResult started = start(true);

        assertThat(started).as("%s", said).isInstanceOf(StartResult.Started.class);
        madeAs(SecurityClass.ONLINE, forge);

        gone();
        assertThat(start(false)).as("%s", said).isInstanceOf(StartResult.Started.class);
        madeAs(SecurityClass.GUARDED, checkout);

        // What an earlier online task of the name left at the very gate the next one uses.
        gone();
        final Path mirror = GateSupport.mirror(context, DefaultProject.NAME, "shop");
        new WorkTarget(WorkTarget.Kind.FORGE, forge.toString(), "porelo/t1", SecurityClass.ONLINE)
                .writeForGate(mirror, "t1");
        assertThat(start(false)).as("%s", said).isInstanceOf(StartResult.Started.class);
        madeAs(SecurityClass.GUARDED, checkout);
        assertThat(WorkTarget.waiting(mirror, "t1").securityClass())
                .as("at the gate")
                .isEqualTo(SecurityClass.GUARDED);
    }

    /** The task removed, with everything of its own. */
    private void gone() throws IOException {
        runtime.state().tasks.clear();
        for (final Path own :
                List.of(
                        context.paths().tasks().containerState(CONTAINER),
                        context.paths().tasks().taskRecord(CONTAINER))) {
            if (Files.isDirectory(own)) {
                try (var files = Files.walk(own)) {
                    files.sorted(java.util.Comparator.reverseOrder())
                            .forEach(each -> each.toFile().delete());
                }
            }
        }
        new TaskReservations(context).retire(CONTAINER);
    }

    // Harm: a task silently starts without the commits the person has only in their checkout.
    @Test
    void aBranchAheadOfTheForgeRefusesTheOnlineStartAndNotTheGuardedOne() throws IOException {
        git(checkout, "commit", "-q", "--allow-empty", "-m", "only here");

        assertThat(start(true)).as("%s", said).isInstanceOf(StartResult.Refused.class);
        assertThat(said.toString()).contains("starting branch 'main'", "publish it");
        assertThat(runtime.state().tasks).isEmpty();

        assertThat(start(false)).as("%s", said).isInstanceOf(StartResult.Started.class);
    }

    // Harm: work of a person's feature branch lands beside it, or a start on the default branch
    // moves that one.
    @Test
    void withoutABranchNamedWorkGoesToTheCheckoutsBranchButNeverToTheDefaultOne()
            throws IOException {
        git(checkout, "remote", "set-head", "origin", "main");
        assertThat(start(true)).as("%s", said).isInstanceOf(StartResult.Started.class);
        assertThat(goesTo()).as("on the default branch").isEqualTo("porelo/t1");

        gone();
        git(checkout, "switch", "-q", "-c", "fix/greeting");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "on the branch");
        git(checkout, "push", "-q", "origin", "fix/greeting");
        assertThat(start(true)).as("%s", said).isInstanceOf(StartResult.Started.class);
        assertThat(goesTo()).isEqualTo("fix/greeting");
        assertThat(said.toString()).contains("branch         fix/greeting");

        gone();
        assertThat(start(false)).as("%s", said).isInstanceOf(StartResult.Started.class);
        assertThat(goesTo()).as("a guarded one").isEqualTo("porelo/t1");
    }

    @Test
    void aNamedBranchThatIsThereIsGoneOnFromTheDefaultOneIncluded() throws IOException {
        git(checkout, "push", "-q", "origin", "main:refs/heads/fix/theirs");

        assertThat(start(true, "fix/theirs"))
                .as("%s", said)
                .isInstanceOf(StartResult.Started.class);
        assertThat(goesTo()).isEqualTo("fix/theirs");
        assertThat(said.toString()).contains("starts from    fix/theirs");

        gone();
        assertThat(start(true, "main")).as("%s", said).isInstanceOf(StartResult.Started.class);
        assertThat(goesTo()).isEqualTo("main");
    }

    // Harm: a person has to switch branches and merge by hand before going on with approved work,
    // or
    // the next task is given other commits than the ones the checkout stands on.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aGuardedStartOnATasksBranchBuildsOnItsCommitAndGoesToABranchOfItsOwn(
            final boolean namedByTheCaller) throws IOException {
        git(checkout, "switch", "-q", "-c", "porelo/earlier");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "approved work");
        final String standsOn = head(checkout, "HEAD");

        assertThat(start(false, null, namedByTheCaller ? requested(null) : null))
                .as("%s", said)
                .isInstanceOf(StartResult.Started.class);

        final Path mirror = mirror();
        assertThat(head(mirror, "refs/porelo/base/t1")).isEqualTo(standsOn);
        assertThat(refs(mirror, "refs/heads/"))
                .as("what every task fetches")
                .containsExactly("refs/heads/main");
        assertThat(goesTo()).isEqualTo("porelo/t1");
        assertThat(said.toString())
                .contains("starts from    porelo/earlier (your checkout)")
                .doesNotContain("the mirror never holds");
        assertThat(TaskBase.recorded(context, CONTAINER).ref("t1"))
                .as("what a review compares with, read back from the record")
                .isEqualTo("refs/porelo/base/t1");
        assertThat(head(checkout, "porelo/earlier")).isEqualTo(standsOn);
        assertThat(refs(forge, "refs/heads/")).containsExactly("refs/heads/main");
    }

    // Harm: through the daemon, which names no branch, the task is built on main without the work.
    @Test
    void aStartInANamedProjectTakesTheTasksBranchItsCheckoutStandsOn() throws IOException {
        final Path file = named("guarded");
        assertThat(start(inNamed(file, "t1"), null))
                .as("%s", said)
                .isInstanceOf(StartResult.Started.class);
        git(checkout, "switch", "-q", "-c", "porelo/earlier");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "approved work");
        assertThat(start(inNamed(file, "t2"), null))
                .as("%s", said)
                .isInstanceOf(StartResult.Started.class);

        assertThat(said.toString()).contains("starts from    porelo/earlier (your checkout)");
        assertThat(head(GateSupport.mirror(context, "own", "shop"), "refs/porelo/base/t2"))
                .isEqualTo(head(checkout, "HEAD"));
    }

    // Harm: a run at a pull request is reviewed against a branch that has nothing to do with it.
    @Test
    void aRunAtAPullRequestTakesNothingOfTheTasksBranchCheckedOut() throws IOException {
        git(checkout, "switch", "-q", "-c", "porelo/earlier");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "approved work");
        final String url = "https://review.stub.invalid/uc/shop/pull/7";
        final TaskParts parts =
                new TaskParts(
                        TaskParts.Workspace.FOREIGN,
                        List.of(),
                        false,
                        java.util.Set.of(Right.PUSH),
                        false);

        start(
                asked(false, null, null),
                new StartParts(
                        TaskParts.Asked.nothing(),
                        parts,
                        RunPlace.atPullRequest(parts, "t1", url),
                        null,
                        new StartParts.Changes(
                                new WorkTarget.PullRequest(url, null, "topic"), null)));

        assertThat(said.toString())
                .contains("starts from    main (")
                .doesNotContain("porelo/earlier");
    }

    private Path named(final String securityClass) throws IOException {
        return Files.writeString(
                dir.resolve("project.yml"),
                """
                project:
                  name: "own"
                  security_class: "%s"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  shop:
                    upstream: "%s"
                """
                        .formatted(securityClass, checkout));
    }

    private LaunchRequest inNamed(final Path file, final String task) {
        return asked(false, null, null).toBuilder()
                .task(task)
                .projectFile(file)
                .repository("shop")
                .build();
    }

    private StartResult start(final LaunchRequest asked, final @Nullable StartParts parts)
            throws IOException {
        final LaunchOptions.Builder options = LaunchOptions.builder(asked);
        if (parts != null) {
            options.at(parts);
        }
        return new TaskLaunch(
                        context,
                        asked,
                        new StartSteps(step -> {}, new PrintWriter(said, true)),
                        options.build())
                .launch(notices(), running -> 0);
    }

    @Test
    void aBranchNamedOutrightIsTakenOverTheTasksBranchCheckedOut() throws IOException {
        git(checkout, "switch", "-q", "-c", "porelo/earlier");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "approved work");

        assertThat(start(false, null, requested("main")))
                .as("%s", said)
                .isInstanceOf(StartResult.Started.class);

        assertThat(said.toString()).contains("starts from    main (named with --from)");
        assertThat(refs(mirror(), "refs/porelo/base/")).isEmpty();
    }

    // Harm: a start goes on from other commits than the checkout's when these cannot be taken.
    @Test
    void aTasksBranchThatCannotBeTakenWholeRefusesTheStartBeforeAnythingIsMade()
            throws IOException {
        assertThat(start(false)).as("%s", said).isInstanceOf(StartResult.Started.class);
        gone();
        git(checkout, "switch", "-q", "-c", "porelo/earlier");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "lost");
        final String lost = head(checkout, "HEAD");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "on top of it");
        Files.delete(
                checkout.resolve(".git/objects")
                        .resolve(lost.substring(0, 2))
                        .resolve(lost.substring(2)));

        assertThat(start(false)).as("%s", said).isInstanceOf(StartResult.Refused.class);

        assertThat(said.toString()).contains("porelo/earlier", "could not be taken");
        assertThat(runtime.state().tasks).isEmpty();
        assertThat(refs(mirror(), "refs/porelo/base/")).isEmpty();
    }

    // Harm: what a start that failed kept stays, and is taken for a later task's base.
    @Test
    void aStartThatFailsLaterTakesTheCommitItKeptBack() throws IOException {
        git(checkout, "switch", "-q", "-c", "porelo/earlier");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "approved work");
        runtime.state().refusing.put("create", "no space left");

        assertThat(start(false)).as("%s", said).isNotInstanceOf(StartResult.Started.class);

        assertThat(said.toString()).contains("starts from    porelo/earlier");
        assertThat(refs(mirror(), "refs/porelo/base/")).isEmpty();
    }

    // Harm: commits only the checkout holds reach the forge with an online task's first push.
    @Test
    void anOnlineStartOnATasksBranchIsRefusedWithTheWaysOnByTheCheckToo() throws IOException {
        git(checkout, "switch", "-q", "-c", "porelo/earlier");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "approved work");

        assertThat(start(true)).as("%s", said).isInstanceOf(StartResult.Refused.class);

        assertThat(said.toString()).contains("git merge porelo/earlier", "--from");
        assertThat(runtime.state().tasks).isEmpty();
        final OnlineStart.Made made =
                OnlineChoice.settled(context, asked(true, null, null), null, notices());
        final StartCheck.Result checked =
                StartCheck.check(
                        made.context(),
                        StartCheckRequest.builder()
                                .projectFile(new DefaultProject(context).file())
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .repository(made.repository())
                                .taskName("t1")
                                .online(true)
                                .build());
        assertThat(checked.outcome()).isEqualTo(StartCheck.Outcome.BRANCH_REFUSED);
        assertThat(checked.detail()).contains("git merge porelo/earlier");
    }

    /** What the command line hands the launch, which a start through the daemon does not. */
    private TaskBase requested(final @Nullable String from) {
        final String repository = WorkOrigin.fromCheckout(context, checkout).repository();
        final Project project = context.projectReader().read(new DefaultProject(context).file());
        return TaskBase.requested(
                context, project, GateSupport.repository(project, repository), checkout, from);
    }

    private Path mirror() {
        return GateSupport.mirror(context, DefaultProject.NAME, "shop");
    }

    private static String head(final Path in, final String ref) {
        return git(in, "rev-parse", "--verify", ref + "^{commit}").strip();
    }

    private static List<String> refs(final Path in, final String under) {
        return git(in, "for-each-ref", "--format=%(refname)", under).lines().toList();
    }

    private String goesTo() {
        return WorkTarget.recorded(context, CONTAINER).branch();
    }

    private void madeAs(final SecurityClass expected, final Path target) throws IOException {
        final String word = expected.name().toLowerCase(java.util.Locale.ROOT);
        assertThat(runtime.state().tasks.get(CONTAINER).labels)
                .containsEntry(Sidecar.CLASS_LABEL, word);
        assertThat(
                        Sidecar.readFrom(
                                        context.paths()
                                                .tasks()
                                                .containerState(CONTAINER)
                                                .resolve("sidecar.json"))
                                .securityClass())
                .isEqualTo(word);
        final WorkTarget recorded = WorkTarget.recorded(context, CONTAINER);
        assertThat(recorded.securityClass()).isEqualTo(expected);
        assertThat(recorded.address()).isEqualTo(target.toString());
        assertThat(
                        new TaskInventory(context)
                                .tasks().stream().map(TaskInventory.Task::securityClass).toList())
                .as("as the listing says it")
                .containsExactly(word);
    }

    private StartResult start(final boolean online) throws IOException {
        return start(online, null);
    }

    private StartResult start(final boolean online, final @Nullable String branch)
            throws IOException {
        return start(online, branch, null);
    }

    private PrintedNotices notices() {
        final PrintWriter out = new PrintWriter(said, true);
        return new PrintedNotices(out, out);
    }

    private LaunchRequest asked(
            final boolean online, final @Nullable String branch, final @Nullable TaskBase base) {
        return LaunchRequest.builder()
                .task("t1")
                .projectFile(new DefaultProject(context).file())
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .tokenHours(8)
                .upstream(null)
                .noGate(false)
                .dryRun(false)
                .clearance("deny")
                .keep(true)
                .mode(TaskMode.SHELL)
                .repository(WorkOrigin.fromCheckout(context, checkout).repository())
                .online(online)
                .branch(branch)
                .base(base)
                .build();
    }

    private StartResult start(
            final boolean online, final @Nullable String branch, final @Nullable TaskBase base)
            throws IOException {
        final PrintWriter out = new PrintWriter(said, true);
        final PrintedNotices notices = notices();
        final LaunchRequest asked = asked(online, branch, base);
        final OnlineStart.Made made =
                online ? OnlineChoice.settled(context, asked, null, notices) : null;
        return new TaskLaunch(
                        made == null ? context : made.context(),
                        made == null
                                ? asked
                                : asked.toBuilder().repository(made.repository()).build(),
                        new StartSteps(step -> {}, out),
                        new HostPerson(context),
                        null)
                .launch(notices, running -> 0);
    }

    private static void ran(final String... command) {
        new ProcessCommandRunner().runOrFail(Command.of(command));
    }

    private static String git(final Path in, final String... arguments) {
        final List<String> line = new ArrayList<>(List.of("git", "-C", in.toString()));
        line.addAll(List.of(arguments));
        return new ProcessCommandRunner().runOrFail(Command.of(line)).standardOutput();
    }

    /** This machine's git; every other program is answered by a fake. */
    private static final class RealGit extends FakeCommandRunner {

        private final ProcessCommandRunner real = new ProcessCommandRunner();

        @Override
        public CommandResult run(final Command command) {
            return GitCalls.isGit(command) ? real.run(command) : super.run(command);
        }
    }
}
