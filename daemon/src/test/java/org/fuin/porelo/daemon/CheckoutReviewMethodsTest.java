package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.BranchReviewsRig;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.WorkOrigin;
import org.fuin.porelo.app.task.CheckedTask;
import org.fuin.porelo.app.task.StartTold;
import org.fuin.porelo.app.testsupport.TestSshAgent;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.contracts.daemon.common.NoSuchPullRequest;
import org.fuin.porelo.contracts.daemon.common.PlaceUnreadable;
import org.fuin.porelo.contracts.daemon.common.Right;
import org.fuin.porelo.contracts.daemon.common.StartsHold;
import org.fuin.porelo.contracts.daemon.common.VaultLocked;
import org.fuin.porelo.contracts.daemon.taskcontrol.AgentNotNamed;
import org.fuin.porelo.contracts.daemon.taskcontrol.CheckoutPullRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.CheckoutPullRequestsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.CheckoutPullRequestsRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.ForgeCredentialRefused;
import org.fuin.porelo.contracts.daemon.taskcontrol.ForgeRateLimited;
import org.fuin.porelo.contracts.daemon.taskcontrol.NotACheckout;
import org.fuin.porelo.contracts.daemon.taskcontrol.PageCursorRefused;
import org.fuin.porelo.contracts.daemon.taskcontrol.PullRequestEnded;
import org.fuin.porelo.contracts.daemon.taskcontrol.ReviewKeepsClass;
import org.fuin.porelo.contracts.daemon.taskcontrol.ReviewWorking;
import org.fuin.porelo.contracts.daemon.taskcontrol.SeveralReviews;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartReviewAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartReviewRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartsHeld;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.review.PullRequestState;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

/** What a window hears of a checkout's reviews, and what it starts there. */
class CheckoutReviewMethodsTest {

    private static final String SEVEN = BranchReviewsRig.SHOP + "/pull/7";

    private final BranchReviewsRig rig = new BranchReviewsRig();

    private List<String> agents = List.of("agent-a");

    private final List<String> joined = new ArrayList<>();

    private @Nullable ProjectException joinRefused;

    private final List<StartRequest> started = new ArrayList<>();

    private final List<StartReviewAnswer> told = new ArrayList<>();

    private final List<StartTold> settledBeside = new ArrayList<>();

    private Runnable certifying = () -> {};

    private Consumer<Path> pushing = top -> {};

    private @Nullable Path joinsFor;

    @RegisterExtension final TestSshAgent sshAgents = new TestSshAgent();

    private TaskStartMethods.Starting starting =
            (request, settled, answers, caller) -> {
                started.add(request);
                settledBeside.add(settled);
                answers.more(StartAnswer.builder().line("made").build());
                answers.last(
                        StartAnswer.builder().container("porelo-default_x").exitCode(0L).build());
            };

    private final CheckoutReviewMethods calls = calls(rig);

    private CheckoutReviewMethods calls(final BranchReviewsRig machine) {
        return new CheckoutReviewMethods(
                new CheckoutReviewMethods.Parts(
                        machine.reviews(),
                        () -> agents,
                        () -> certifying.run(),
                        top -> pushing.accept(top),
                        (top, pullRequest, rights) -> {
                            if (joinRefused != null) {
                                throw joinRefused;
                            }
                            joined.add(top + " " + pullRequest);
                            if (joinsFor != null) {
                                return WorkOrigin.fromCheckout(machine(joinsFor), shop(joinsFor));
                            }
                            return new WorkOrigin.Choice("default", "shop", "added");
                        },
                        (request, settled, answers, caller) ->
                                starting.answer(request, settled, answers, caller)));
    }

    // Harm: a window offers to start a review that runs, or hides the task that has the findings.
    @Test
    void eachPullRequestIsToldWithTheTaskThatReviewsItAndWhetherItWorks() {
        rig.page("", "2", 9, 8, 7, 6);
        rig.review("older", BranchReviewsRig.SHOP + "/pull/8", false, 10);
        rig.review("newer", BranchReviewsRig.SHOP + "/pull/8", false, 20);
        rig.review("busy", "https://forge.example:443/uc/shop/pull/7", false, 10);
        rig.review("idle", SEVEN, false, 20);
        rig.review("quiet", BranchReviewsRig.SHOP + "/pull/6", false, 10);
        rig.working.add("porelo-default_busy");

        final CheckoutPullRequestsAnswer answer = find("/shop/src", "fix", null);

        assertThat(answer.cursor()).isEqualTo("2");
        assertThat(answer.pullRequests())
                .containsExactly(
                        row(9, null, false),
                        row(8, "newer", false),
                        row(7, "busy", true),
                        row(6, "quiet", false));
        assertThat(rig.asked).containsExactly("fix@null");
    }

    // Harm: "none is open" is shown while the forge has more pages.
    @Test
    void aPageWithoutOneOfTheBranchKeepsItsCursor() {
        rig.page("", "2");
        rig.page("2", null);

        assertThat(find("/shop", "fix", null))
                .isEqualTo(new CheckoutPullRequestsAnswer(List.of(), "2"));
        assertThat(find("/shop", "fix", "2"))
                .isEqualTo(new CheckoutPullRequestsAnswer(List.of(), null));
    }

    // Harm: a window shows the wrong way on, such as storing a token that is there.
    @Test
    void whatTheForgeOrTheMachineRefusesHasItsOwnName() {
        assertThatThrownBy(() -> find("shop", "fix", null)).isInstanceOf(InvalidParameter.class);
        assertThatThrownBy(() -> find("/shop", "", null)).isInstanceOf(InvalidParameter.class);
        assertThatThrownBy(() -> find("/elsewhere", "fix", null))
                .isInstanceOfSatisfying(
                        NotACheckout.class,
                        ex -> assertThat(ex.checkout()).isEqualTo("/elsewhere"));
        assertThatThrownBy(() -> find("/shop", "fix", "gone"))
                .isInstanceOf(PageCursorRefused.class);

        rig.refuses = new ForgeReviewRefused(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED);
        assertThatThrownBy(() -> find("/shop", "fix", null))
                .isInstanceOfSatisfying(
                        ForgeCredentialRefused.class,
                        ex -> assertThat(ex.host()).isEqualTo("forge.example"));
        rig.refuses = ForgeReviewRefused.rateLimited(90);
        assertThatThrownBy(() -> find("/shop", "fix", null))
                .isInstanceOfSatisfying(
                        ForgeRateLimited.class, ex -> assertThat(ex.retryAfter()).isEqualTo(90L));
        rig.refuses = ForgeReviewRefused.rateLimited(0);
        assertThatThrownBy(() -> find("/shop", "fix", null))
                .isInstanceOfSatisfying(
                        ForgeRateLimited.class, ex -> assertThat(ex.retryAfter()).isNull());
        rig.refuses = new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
        assertThatThrownBy(() -> find("/shop", "fix", null))
                .isInstanceOfSatisfying(
                        PlaceUnreadable.class,
                        ex -> assertThat(ex.reason()).isEqualTo("Unreachable"));
        rig.shut = true;
        assertThatThrownBy(() -> find("/shop", "fix", null)).isInstanceOf(VaultLocked.class);

        rig.central = "/srv/shop.git";
        assertThatThrownBy(() -> find("/shop", "fix", null))
                .as("a repository at no forge")
                .isInstanceOfSatisfying(
                        PlaceUnreadable.class,
                        ex -> assertThat(ex.reason()).isEqualTo("NotInProject"));
    }

    // Harm: comments go out, or code is pushed, that nobody released.
    @Test
    void aNewReviewIsAGuardedTaskOfDefaultAtThePullRequest() throws IOException {
        rig.names.add("review-7");

        start(Map.of("text", "Look at the login.", "certify", true));

        assertThat(joined).containsExactly("/shop " + SEVEN);
        final StartRequest request = started.getFirst();
        assertThat(request.project()).isEqualTo("default");
        assertThat(request.repository()).isEqualTo("shop");
        assertThat(request.task()).isEqualTo("review-7-2");
        assertThat(Objects.requireNonNull(request.place()).pullRequest()).isEqualTo(SEVEN);
        assertThat(request.rights())
                .containsExactlyInAnyOrder(Right.REPLY, Right.OPEN_THREADS, Right.PUSH);
        assertThat(request.online()).isNull();
        assertThat(request.agent()).as("the one installed").isNull();
        assertThat(request.prompt())
                .startsWith("Review the pull request")
                .endsWith("The person who started you adds:\n\nLook at the login.");
        assertThat(request.certify()).isTrue();
        assertThat(request.steps()).isTrue();
        assertThat(told)
                .extracting(StartReviewAnswer::task)
                .as("on every answer")
                .containsExactly("review-7-2", "review-7-2");
        assertThat(told.getFirst().start().line()).isEqualTo("made");
    }

    // Harm: the second review knows nothing of the first, whose undecided comments stay.
    @Test
    void aTaskThatReviewedItRunsAgainWithWhatItHas() throws IOException {
        rig.review("look", "https://forge.example:443/uc/shop/pull/7", false, 10);

        start(Map.of("agent", "agent-b"));

        final StartRequest request = started.getFirst();
        assertThat(request.task()).isEqualTo("look");
        assertThat(request.rights()).as("those it has").isNull();
        assertThat(Objects.requireNonNull(request.place()).pullRequest())
                .as("as it recorded it")
                .isEqualTo("https://forge.example:443/uc/shop/pull/7");
        assertThat(request.agent()).isEqualTo("agent-b");
        assertThat(joined).as("it is in default already").isEmpty();
    }

    // Harm: two clicks give two reviewers of one pull request.
    @Test
    void whileOneIsBeingStartedASecondStartFindsItWorking() throws IOException {
        rig.page("", null, 7);
        final List<@Nullable Throwable> second = new ArrayList<>();
        starting =
                (request, settled, answers, caller) -> {
                    started.add(request);
                    second.add(
                            catchThrowableOfType(
                                    ReviewWorking.class,
                                    () ->
                                            start(
                                                    "https://forge.example:443/uc/shop/pull/7",
                                                    Map.of())));
                    assertThat(find("/shop", "fix", null).pullRequests())
                            .containsExactly(row(7, "review-7", true));
                };

        start(Map.of());

        assertThat(second)
                .singleElement()
                .isInstanceOfSatisfying(
                        ReviewWorking.class, ex -> assertThat(ex.task()).isEqualTo("review-7"));
        assertThat(started).hasSize(1);
        assertThat(find("/shop", "fix", null).pullRequests())
                .as("over once the start is")
                .containsExactly(row(7, null, false));
    }

    // Harm: a start that is refused keeps every later one of that pull request out.
    @Test
    void whatRefusesAReviewIsNamedMakesNothingAndKeepsNoLaterStartOut() throws IOException {
        rig.state = PullRequestState.MERGED;
        assertThatThrownBy(() -> start(Map.of()))
                .isInstanceOfSatisfying(
                        PullRequestEnded.class, ex -> assertThat(ex.detail()).contains("merged"));
        rig.state = PullRequestState.OPEN;
        rig.refuses = new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST);
        assertThatThrownBy(() -> start(Map.of())).isInstanceOf(NoSuchPullRequest.class);
        rig.refuses = ForgeReviewRefused.rateLimited(5);
        assertThatThrownBy(() -> start(Map.of())).isInstanceOf(ForgeRateLimited.class);
        rig.refuses = null;
        rig.shut = true;
        assertThatThrownBy(() -> start(Map.of())).isInstanceOf(VaultLocked.class);
        rig.shut = false;
        agents = List.of("agent-a", "agent-b");
        assertThatThrownBy(() -> start(Map.of()))
                .isInstanceOfSatisfying(
                        AgentNotNamed.class,
                        ex -> assertThat(ex.agents()).containsExactly("agent-a", "agent-b"));
        assertThat(joined).isEmpty();
        assertThat(started).isEmpty();

        agents = List.of();
        start(Map.of());
        assertThat(started).as("without any agent the start itself refuses").hasSize(1);
    }

    // Harm: the person's token is sent to an address somebody else chose.
    @Test
    void aPullRequestOfAnotherRepositoryIsRefusedBeforeAForgeIsAsked() {
        for (final String other :
                List.of(
                        "https://evil.example/uc/shop/pull/7",
                        "https://forge.example:8443/uc/shop/pull/7",
                        "https://forge.example/uc/shop-two/pull/7")) {
            assertThatThrownBy(() -> start(other, Map.of()))
                    .as(other)
                    .isInstanceOfSatisfying(
                            PlaceUnreadable.class,
                            ex -> assertThat(ex.reason()).isEqualTo("NotInProject"));
        }
        assertThatThrownBy(() -> start("https://me:s3cr3t@forge.example/uc/shop/pull/7", Map.of()))
                .isInstanceOf(InvalidParameter.class)
                .hasMessageNotContaining("s3cr3t");
        assertThat(rig.asked).isEmpty();
    }

    // Harm: a second run starts beside one that works, or one of two reviews is guessed.
    @Test
    void aReviewThatWorksAndSeveralReviewsAreNamed() {
        rig.review("look", SEVEN, false, 10);
        rig.working.add("porelo-default_look");
        assertThatThrownBy(() -> start(Map.of()))
                .isInstanceOfSatisfying(
                        ReviewWorking.class, ex -> assertThat(ex.task()).isEqualTo("look"));

        rig.review("again", SEVEN, false, 20);
        assertThatThrownBy(() -> start(Map.of()))
                .isInstanceOfSatisfying(
                        SeveralReviews.class,
                        ex -> assertThat(ex.tasks()).containsExactly("look", "again"));
        assertThat(started).isEmpty();
    }

    // Harm: an online review pushes code nobody looked at, or its comments wait unseen.
    @Test
    void aNewOnlineReviewIsAnOnlineTaskThatChangesNoCode() throws IOException {
        start(Map.of("online", true));

        final StartRequest request = started.getFirst();
        assertThat(request.task()).isEqualTo("review-7");
        assertThat(request.online()).isTrue();
        assertThat(request.rights()).containsExactlyInAnyOrder(Right.REPLY, Right.OPEN_THREADS);
        assertThat(joined).containsExactly("/shop " + SEVEN);
        assertThat(settledBeside.getFirst().again()).as("no task to bring back").isNull();
    }

    // Harm: the start refuses the class beside the name of a task that is there, or brings back
    // another task than the one whose class was looked at.
    @Test
    void aReviewRunAgainInItsClassNamesTheTaskCheckedAndNeitherClassNorRights() throws IOException {
        for (final boolean online : List.of(true, false)) {
            final BranchReviewsRig own = new BranchReviewsRig();
            own.review("look", SEVEN, online, 10);
            started.clear();
            settledBeside.clear();

            start(calls(own), SEVEN, Map.of("online", online));

            final StartRequest request = started.getFirst();
            assertThat(request.task()).isEqualTo("look");
            assertThat(request.online()).isNull();
            assertThat(request.rights()).as("those it has").isNull();
            final Set<org.fuin.porelo.gate.review.Right> rights =
                    new HashSet<>(
                            Set.of(
                                    org.fuin.porelo.gate.review.Right.REPLY,
                                    org.fuin.porelo.gate.review.Right.OPEN_THREADS));
            if (!online) {
                rights.add(org.fuin.porelo.gate.review.Right.PUSH);
            }
            assertThat(settledBeside.getFirst().again())
                    .isEqualTo(
                            new CheckedTask(
                                    "id of porelo-default_look",
                                    online ? SecurityClass.ONLINE : SecurityClass.GUARDED,
                                    TaskParts.anothersWork(rights)));
        }
        assertThat(joined).isEmpty();
    }

    // Harm: comments the person wanted to release go out at once, or wait though they should not.
    @Test
    void aReviewOfAnotherClassThanTheTasksIsRefusedInBothDirections() throws IOException {
        rig.review("quick", SEVEN, true, 10);
        for (final Map<String, Object> guarded :
                List.<Map<String, Object>>of(Map.of(), Map.of("online", false))) {
            assertKeepsClass("quick", "online", guarded);
        }
        final BranchReviewsRig other = new BranchReviewsRig();
        other.review("look", SEVEN, false, 10);
        assertKeepsClass(calls(other), "look", "guarded", Map.of("online", true));

        assertThat(started).isEmpty();
        assertThat(joined).isEmpty();
        assertThat(told).as("an error, never an answer").isEmpty();
        start(Map.of("online", true));
        assertThat(started).as("the refusal keeps no later start out").hasSize(1);
    }

    // Harm: a task nobody can say the class of is taken for a guarded one, or gets a second
    // reviewer beside it.
    @Test
    void aTaskWhoseClassNothingSaysRunsInNeither() {
        for (final boolean made : List.of(true, false)) {
            final BranchReviewsRig own = new BranchReviewsRig();
            own.review("look", SEVEN, made, 10);
            own.classless("look");
            own.page("", null, 7);
            for (final boolean asked : List.of(true, false)) {
                assertKeepsClass(calls(own), "look", "", Map.of("online", asked));
            }
            assertThat(
                            calls(own)
                                    .find(new CheckoutPullRequestsRequest("/shop", "fix", null))
                                    .pullRequests())
                    .as("the window names the task the start refuses for")
                    .containsExactly(row(7, "look", false));
        }
        assertThat(started).isEmpty();
        assertThat(joined).isEmpty();
    }

    // Harm: the checkout is added, or a task made, for an online review nobody can certify.
    @Test
    void anOnlineReviewWithoutTheKeyEndsBeforeAnythingIsMade(@TempDir final Path dir)
            throws IOException {
        certifying = CheckoutReviewMethods.Parts.of(keyless(dir), starting).certifying();

        start(Map.of("online", true));
        rig.review("quick", SEVEN, true, 10);
        start(Map.of("online", true));

        assertThat(told).extracting(StartReviewAnswer::task).containsExactly("review-7", "quick");
        assertThat(told)
                .allSatisfy(
                        answer -> {
                            assertThat(answer.start().reason()).isEqualTo("certification_refused");
                            assertThat(answer.start().exitCode()).isEqualTo(65L);
                            assertThat(answer.start().container()).isEmpty();
                        });
        assertThat(joined).isEmpty();
        assertThat(started).isEmpty();

        final BranchReviewsRig guarded = new BranchReviewsRig();
        start(calls(guarded), SEVEN, Map.of());
        assertThat(started).as("a guarded one needs no key").hasSize(1);
    }

    // Harm: a start that is refused for the missing credential leaves the checkout in 'default'.
    @Test
    void anOnlineReviewWithoutThePushCredentialLeavesNothingBehind(@TempDir final Path dir)
            throws Exception {
        final PoreloContext machine = machine(dir);
        final Path shop = shop(dir);
        final Path key = dir.resolve("key");
        sshAgents.start(dir.resolve("agent"));
        run(machine, "git", "init", "-q", "-b", "main", shop.toString());
        run(
                machine,
                "git",
                "-C",
                shop.toString(),
                "-c",
                "user.name=t",
                "-c",
                "user.email=t@example.org",
                "-c",
                "commit.gpgsign=false",
                "commit",
                "-q",
                "--allow-empty",
                "-m",
                "one");
        run(machine, "git", "-C", shop.toString(), "remote", "add", "origin", rig.central);
        run(machine, "ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key.toString());
        run(machine, "ssh-add", "-q", key.toString());
        final CheckoutReviewMethods.Parts real = CheckoutReviewMethods.Parts.of(machine, starting);
        certifying = real.certifying();
        pushing = top -> real.pushing().accept(shop);
        joinsFor = dir;

        start(Map.of("online", true));

        assertThat(told).hasSize(1);
        assertThat(told.getFirst().start().reason()).isEqualTo("credential_refused");
        assertThat(told.getFirst().start().container()).isEmpty();
        assertThat(joined).isEmpty();
        assertThat(started).isEmpty();
        assertThat(new DefaultProject(machine).entries()).isEmpty();
        assertThat(dir.resolve("config")).doesNotExist();
        assertThat(dir.resolve("data")).doesNotExist();

        run(machine, "git", "-C", shop.toString(), "remote", "remove", "origin");
        start(Map.of("online", true));
        assertThat(told.getLast().start().reason()).isEqualTo("project_refused");
        assertThat(joined).as("nowhere to push to").isEmpty();

        start(Map.of());
        assertThat(started).as("a guarded one pushes nowhere").hasSize(1);
        assertThat(new DefaultProject(machine).entries()).hasSize(1);
    }

    private static Path shop(final Path dir) {
        return dir.resolve("shop");
    }

    /** A machine with real programs, whose SSH agent listens in the folder. */
    private static PoreloContext machine(final Path dir) {
        final Map<String, String> environment =
                Map.of(
                        "PATH",
                        System.getenv("PATH"),
                        "SSH_AUTH_SOCK",
                        dir.resolve("agent").toString());
        return new PoreloContext(
                        new ProcessCommandRunner(),
                        new PoreloPaths(
                                new XdgPaths(
                                        dir.resolve("config"),
                                        dir.resolve("data"),
                                        dir.resolve("state"),
                                        dir.resolve("run"),
                                        dir.resolve("home")),
                                dir.resolve("bin")),
                        arguments -> 0)
                .withEnvironment(environment::get);
    }

    private static void run(final PoreloContext machine, final String... command) {
        machine.runner()
                .runOrFail(
                        Command.of(command)
                                .withEnvironment(
                                        Map.of(
                                                "SSH_AUTH_SOCK",
                                                String.valueOf(
                                                        machine.environment()
                                                                .apply("SSH_AUTH_SOCK")))));
    }

    // Harm: the person waits for a review to end that can never be run again in the class wanted.
    @Test
    void anotherClassIsSaidBeforeThatTheReviewWorks() {
        rig.review("quick", SEVEN, true, 10);
        rig.working.add("porelo-default_quick");

        assertKeepsClass("quick", "online", Map.of());
        assertThatThrownBy(() -> start(Map.of("online", true))).isInstanceOf(ReviewWorking.class);
    }

    // Harm: two calls at once give two reviewers, one of each class.
    @Test
    void whileOneIsBeingMadeTheOtherClassFindsItWorkingUntilItsClassIsRecorded()
            throws IOException {
        starting =
                (request, settled, answers, caller) -> {
                    started.add(request);
                    assertThatThrownBy(() -> start(Map.of()))
                            .as("no class recorded yet")
                            .isInstanceOfSatisfying(
                                    ReviewWorking.class,
                                    ex -> assertThat(ex.task()).isEqualTo("review-7"));
                    rig.review("review-7", SEVEN, true, 10);
                    assertKeepsClass("review-7", "online", Map.of());
                    assertThatThrownBy(() -> start(Map.of("online", true)))
                            .isInstanceOf(ReviewWorking.class);
                };

        start(Map.of("online", true));

        assertThat(started).hasSize(1);
    }

    private void assertKeepsClass(
            final String task, final String securityClass, final Map<String, Object> asked) {
        assertKeepsClass(calls, task, securityClass, asked);
    }

    private void assertKeepsClass(
            final CheckoutReviewMethods methods,
            final String task,
            final String securityClass,
            final Map<String, Object> asked) {
        assertThatThrownBy(() -> start(methods, SEVEN, asked))
                .as("%s at %s, a task of class '%s'", asked, task, securityClass)
                .isInstanceOfSatisfying(
                        ReviewKeepsClass.class,
                        ex -> {
                            assertThat(ex.task()).isEqualTo(task);
                            assertThat(ex.securityClass()).isEqualTo(securityClass);
                            assertThat(ex.detail()).contains(task);
                        });
    }

    /** A machine of a person whose SSH agent is not there. */
    private static PoreloContext keyless(final Path dir) {
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                        arguments -> 0)
                .withEnvironment(name -> null);
    }

    // Harm: the window ends with an error it has no words for, though the start gave its reason.
    @Test
    void whatTheStartItselfRefusesIsALastAnswerWithItsReason() throws IOException {
        joinRefused = new ProjectException("/shop holds no commit yet");
        start(Map.of());
        assertThat(told).hasSize(1);
        assertThat(told.getFirst().start().reason()).isEqualTo("project_refused");
        assertThat(told.getFirst().start().exitCode()).isEqualTo(2L);
        assertThat(told.getFirst().start().output()).anyMatch(line -> line.contains("no commit"));

        joinRefused = null;
        told.clear();
        starting =
                (request, settled, answers, caller) -> {
                    throw new StartsHeld(List.of(new StartsHold("RESTART", "1", "", null, null)));
                };
        start(Map.of());
        assertThat(told).hasSize(1);
        assertThat(told.getFirst().task()).isEqualTo("review-7");
        assertThat(told.getFirst().start().reason()).isEqualTo("starts_held");
        assertThat(told.getFirst().start().exitCode()).isEqualTo(75L);

        starting =
                (request, settled, answers, caller) -> {
                    throw new VaultLocked();
                };
        assertThatThrownBy(() -> start(Map.of()))
                .as("one of its own errors keeps its name")
                .isInstanceOf(VaultLocked.class);
    }

    private static CheckoutPullRequest row(
            final long number, final @Nullable String task, final boolean working) {
        return new CheckoutPullRequest(
                number,
                BranchReviewsRig.SHOP + "/pull/" + number,
                "Change " + number,
                "main",
                task,
                working);
    }

    private CheckoutPullRequestsAnswer find(
            final String checkout, final String branch, final @Nullable String cursor) {
        return calls.find(new CheckoutPullRequestsRequest(checkout, branch, cursor));
    }

    private void start(final Map<String, Object> beside) throws IOException {
        start(SEVEN, beside);
    }

    private void start(final String url, final Map<String, Object> beside) throws IOException {
        start(calls, url, beside);
    }

    private void start(
            final CheckoutReviewMethods methods, final String url, final Map<String, Object> beside)
            throws IOException {
        final Map<String, Object> fields = new HashMap<>(beside);
        fields.put("checkout", "/shop");
        fields.put("url", url);
        methods.start(
                ContractCalls.call(new Caller.Owner("person"), StartReviewRequest::read, fields),
                new Answers<StartReviewAnswer>() {

                    @Override
                    public boolean streaming() {
                        return true;
                    }

                    @Override
                    public void more(final StartReviewAnswer answer) {
                        told.add(answer);
                    }

                    @Override
                    public void last(final StartReviewAnswer answer) {
                        told.add(answer);
                    }

                    @Override
                    public boolean open() {
                        return true;
                    }
                });
    }
}
