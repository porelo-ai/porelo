package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.OwnPullRequests;
import org.fuin.porelo.app.gate.RunPlaceCheck;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.contracts.daemon.taskcontrol.CanStartRequest;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.CommentReading;
import org.fuin.porelo.gate.review.ForgeCredential;
import org.fuin.porelo.gate.review.ForgeInstance;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A start's parts and place: a task at its own work at its own gate push or pull request, or at
 * another task's pull request with the rights it names, is taken; anything else is refused before
 * anything is made, whether the task runs or not.
 */
class RunPlacesTest {

    private static final String HEAD = "0123456789abcdef0123456789abcdef01234567";

    private static final String PULL_REQUEST = "https://forge.example.org/uc/web-app/pull/7";

    private static final String ENTRY = "read-token";

    /** The entry the account that opened a pull request had, which no start asks for any more. */
    private static final String AUTHOR_ENTRY = "git.author.forge.example.org";

    /** The parts a start at another task's pull request records, naming reply alone. */
    private static final TaskParts READS_REPLY =
            new TaskParts.Asked(Set.of(Right.REPLY), null, null, false, false, false, false)
                    .atAnothersWork();

    private static final Map<String, Object> OWN = Map.of("ownPullRequest", true);

    private final StandInAdapter adapter = new StandInAdapter();

    private final StandInForges forges = new StandInForges();

    private final List<RunPlace> started = new java.util.ArrayList<>();

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private PoreloContext context;

    private Path projectFile;

    @BeforeEach
    void machine() throws IOException {
        context =
                new PoreloContext(
                                runner,
                                new PoreloPaths(
                                        new XdgPaths(
                                                dir.resolve("config"),
                                                dir.resolve("data"),
                                                dir.resolve("state"),
                                                dir.resolve("run"),
                                                dir),
                                        dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        // Where this machine keeps a project of its own, so a call naming "demo" finds it.
        projectFile = context.paths().projects().defaultProjectFile("demo");
        Files.createDirectories(projectFile.getParent());
        Files.writeString(
                projectFile,
                """
                project:
                  name: "demo"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  web:
                    upstream: "https://forge.example.org/uc/web-app.git"
                """);
    }

    @Test
    void aStartNamingNeitherLeavesTheLaunchItsOwnPushWithTheDefaultParts() {
        final StartParts taken = taken(Map.of());

        assertThat(taken.place()).as("the launch fills the place").isNull();
        assertThat(taken.parts()).as("own work, push and reply").isEqualTo(TaskParts.ownWork());
        assertThat(taken.asked().namesAny()).as("nothing named").isFalse();
    }

    @Test
    void aTaskAtItsOwnGatePushIsTaken() {
        final RunPlace own = new RunPlace(TaskParts.ownWork(), null, "fix");

        assertThat(taken(Map.of("place", push(null, "fix"))).place())
                .as("named without its repository, which is the task's own")
                .isEqualTo(own);
        assertThat(taken(Map.of("place", push("demo", "fix"))).place())
                .as("named by the project's own repository: its own work")
                .isEqualTo(own);
    }

    @Test
    void aStartNamingRoleOrReadsIsRefusedAsAnUnknownParameter() {
        for (final String gone : List.of("role", "reads")) {
            final ContractException refused =
                    refused(Map.of(gone, "role".equals(gone) ? "AUTHOR" : List.of("other")));

            assertThat(refused.error())
                    .as("%s is no member of Start", gone)
                    .isEqualTo("InvalidParameter");
            assertThat(refused.parameters()).as("named").isEqualTo(Map.of("parameter", gone));
            assertThat(
                            canStartRefused(Map.of("project", "demo", "task", "fix", gone, "x"))
                                    .parameters())
                    .as("%s refused by CanStart too", gone)
                    .isEqualTo(Map.of("parameter", gone));
        }
    }

    @Test
    void namedRightsReplaceTheDefaultSetAndAnEmptyListHoldsNone() {
        final StartParts some = taken(Map.of("rights", List.of("reply", "report")));
        final StartParts none = taken(Map.of("rights", List.of()));

        assertThat(some.parts().document().get("rights"))
                .as("the rights named alone")
                .isEqualTo(List.of("reply", "report"));
        assertThat(none.parts().document().get("rights"))
                .as("an empty list is no right, never the default set")
                .isEqualTo(List.of());
        assertThat(none.parts().holds(Right.PUSH)).as("no push").isFalse();
    }

    /** Lets the file sign for two services and release two tools of the first. */
    private void releasing() throws IOException {
        Files.writeString(
                projectFile,
                """
                signed: [svc-a, svc-b]
                tools:
                  svc-a:
                    tools: [a, b]
                """,
                java.nio.file.StandardOpenOption.APPEND);
    }

    private static Map<String, Object> grant(final String service, final String... tools) {
        return Map.of("service", service, "tools", List.of(tools));
    }

    @Test
    void aStartNamingNoGrantTakesAllTheFileReleasesAndOneNamingSomeTakesThose() throws IOException {
        releasing();

        assertThat(taken(Map.of()).parts().document().get("toolGrants"))
                .as("named none")
                .isEqualTo(List.of(grant("svc-a", "a", "b")));
        assertThat(taken(Map.of("noGate", true)).parts().document().get("toolGrants"))
                .as("named none, without a gate")
                .isEqualTo(List.of(grant("svc-a", "a", "b")));
        assertThat(
                        taken(Map.of("toolGrants", List.of(grant("svc-a", "b"))))
                                .parts()
                                .document()
                                .get("toolGrants"))
                .as("named one")
                .isEqualTo(List.of(grant("svc-a", "b")));
        assertThat(taken(Map.of("toolGrants", List.of())).parts().document().get("toolGrants"))
                .as("an empty list grants nothing")
                .isEqualTo(List.of());
    }

    @Test
    void aGrantTheFileDoesNotReleaseIsRefusedNamingIt() throws IOException {
        releasing();
        final Map<Map<String, Object>, Map<String, Object>> refusals =
                Map.of(
                        grant("other", "a"), Map.of("rule", "serverNotListed", "detail", "other"),
                        grant("svc-a", "a", "c"),
                                Map.of("rule", "toolNotReleased", "detail", "svc-a tools c"),
                        grant("svc-b", "a"),
                                Map.of("rule", "toolNotReleased", "detail", "svc-b tools a"));

        refusals.forEach(
                (named, parameters) -> {
                    final ContractException refused = refused(Map.of("toolGrants", List.of(named)));
                    assertThat(refused.error()).as("%s", named).isEqualTo("StartRuleBroken");
                    assertThat(refused.parameters()).isEqualTo(parameters);
                });
        assertThat(
                        refused(
                                        Map.of(
                                                "toolGrants",
                                                List.of(grant("svc-a", "a"), grant("svc-a", "b"))))
                                .parameters())
                .as("one service named twice")
                .containsEntry("parameter", "toolGrants");
    }

    @Test
    void aResourceUnderAReleasedPatternIsRecordedAsNamed() throws IOException {
        Files.writeString(
                projectFile,
                """
                signed: [svc-a]
                tools:
                  svc-a:
                    resources:
                      patterns: ["pages/.*"]
                """,
                java.nio.file.StandardOpenOption.APPEND);
        final Map<String, Object> page =
                Map.of("service", "svc-a", "resources", Map.of("names", List.of("pages/1")));

        assertThat(taken(Map.of("toolGrants", List.of(page))).parts().document().get("toolGrants"))
                .as("recorded as named")
                .isEqualTo(List.of(page));
        assertThat(notReleased("resources", Map.of("names", List.of("people/1"))))
                .isEqualTo("svc-a resources.names people/1");
    }

    // Harm: a start takes a service's prompts, or the task's model, which the person kept from it.
    @Test
    void aPromptTheFileDoesNotReleaseIsRefusedByItsKind() throws IOException {
        releasing();

        assertThat(notReleased("prompts", Map.of("names", List.of("a"))))
                .as("a prompt of a released tool's name")
                .isEqualTo("svc-a prompts.names a");
    }

    @Test
    void samplingTheFileDoesNotReleaseIsRefusedByItsKind() throws IOException {
        releasing();

        assertThat(notReleased("sampling", true)).isEqualTo("svc-a sampling true");
    }

    /** What a start granting one member of the service is refused for. */
    private Object notReleased(final String member, final Object granted) {
        final ContractException refused =
                refused(Map.of("toolGrants", List.of(Map.of("service", "svc-a", member, granted))));
        assertThat(refused.error()).isEqualTo("StartRuleBroken");
        assertThat(refused.parameters()).containsEntry("rule", "toolNotReleased");
        return refused.parameters().get("detail");
    }

    @Test
    void anOutsideServersToolsAreGrantedAsAServicesAreAndNeverByAccess() throws IOException {
        Files.writeString(
                projectFile,
                """
                mcp_servers: {my_search: brave, docs: vendor}
                tools:
                  my_search:
                    tools: [a, b]
                """,
                java.nio.file.StandardOpenOption.APPEND);

        assertThat(taken(Map.of()).parts().document().get("toolGrants"))
                .as("named none")
                .isEqualTo(List.of(grant("my_search", "a", "b")));
        assertThat(
                        taken(Map.of("toolGrants", List.of(grant("my_search", "b"))))
                                .parts()
                                .document()
                                .get("toolGrants"))
                .as("named one")
                .isEqualTo(List.of(grant("my_search", "b")));
        final Map<Map<String, Object>, Map<String, Object>> refusals =
                Map.of(
                        grant("other", "a"), Map.of("rule", "serverNotListed", "detail", "other"),
                        grant("docs", "a"),
                                Map.of("rule", "toolNotReleased", "detail", "docs tools a"),
                        Map.of("service", "my_search", "access", "read"),
                                Map.of(
                                        "rule",
                                        "toolNotReleased",
                                        "detail",
                                        "my_search access read"));
        refusals.forEach(
                (named, parameters) ->
                        assertThat(refused(Map.of("toolGrants", List.of(named))).parameters())
                                .as("%s", named)
                                .isEqualTo(parameters));
    }

    @Test
    void aGrantNamedOverAFileThatDoesNotReadIsNotSaidToBeUnlisted() throws IOException {
        releasing();
        Files.writeString(projectFile, "project: [unclosed\n");

        final ContractException refused =
                refused(Map.of("toolGrants", List.of(grant("svc-a", "a"))));

        assertThat(refused.error()).isEqualTo("InvalidParameter");
        assertThat(refused.parameters()).containsEntry("parameter", "toolGrants");
    }

    @Test
    void anotherTasksWorkIsGrantedNothingAndRefusesAGrantNamedThere() throws IOException {
        releasing();
        final Map<String, Object> named = new HashMap<>(pullRequest());
        named.put("toolGrants", List.of(grant("svc-a", "a")));

        assertThat(refusedAt(named).parameters())
                .isEqualTo(Map.of("rule", "foreignWorkLeadsOut", "detail", "toolGrants"));
        named.put("toolGrants", List.of());
        assertThat(takenAt(named).parts().grants()).as("an empty list is taken").isEmpty();
        assertThat(takenAt(pullRequest()).parts().grants()).as("named none").isEmpty();
        assertThat(
                        taken(
                                        Map.of(
                                                "readLanded",
                                                List.of("other"),
                                                "toolGrants",
                                                List.of(grant("svc-a", "a"))))
                                .parts()
                                .grants())
                .as("a task at its own work that reads landed work keeps its grant")
                .containsOnlyKeys("svc-a");
    }

    @Test
    void aRightNoStartNamesOrAMemberOfAnotherShapeIsAnInvalidParameter() {
        for (final Map<String, Object> parameters :
                List.<Map<String, Object>>of(
                        Map.of("rights", List.of("approve")),
                        Map.of("rights", "push"),
                        Map.of("projectServices", "yes"),
                        Map.of("readLanded", List.of("../other")))) {
            assertThat(String.valueOf(refused(parameters).parameters().get("parameter")))
                    .as("%s", parameters)
                    .startsWith(parameters.keySet().iterator().next());
        }
    }

    @Test
    void writeAsIsRefusedByItsNameWhereverItIsNamedAndWhateverItSays() {
        for (final Map<String, Object> parameters :
                List.<Map<String, Object>>of(
                        Map.of("writeAs", "author"),
                        Map.of("writeAs", "review"),
                        Map.of("writeAs", "owner"),
                        Map.of("writeAs", "author", "place", push(null, "fix")),
                        Map.of("writeAs", "review", "place", Map.of("pullRequest", PULL_REQUEST)),
                        Map.of("writeAs", "review", "place", OWN))) {
            final ContractException refused = refused(parameters);

            assertThat(refused.error()).as("%s", parameters).isEqualTo("InvalidParameter");
            assertThat(refused.parameters()).isEqualTo(Map.of("parameter", "writeAs"));
        }
        assertThat(started).as("nothing is started").isEmpty();
    }

    @Test
    void aJudgmentOverItsOwnWorkIsStartRuleBroken() {
        for (final Map<String, Object> parameters :
                List.<Map<String, Object>>of(
                        Map.of("rights", List.of("reply", "reject")),
                        Map.of("rights", List.of("reject"), "place", push(null, "fix")))) {
            final ContractException refused = refused(parameters);

            assertThat(refused.error()).as("%s", parameters).isEqualTo("StartRuleBroken");
            assertThat(refused.parameters())
                    .as("the rule and the part that breaks it")
                    .isEqualTo(Map.of("rule", "rejectOverOwnWork", "detail", "own"));
        }
    }

    @Test
    void pushWithoutAGateIsStartRuleBroken() {
        final ContractException refused =
                refused(Map.of("readOnly", true, "rights", List.of("push")));

        assertThat(refused.error())
                .as("push named for a task that only reads")
                .isEqualTo("StartRuleBroken");
        assertThat(refused.parameters())
                .isEqualTo(Map.of("rule", "pushWithoutOwnWork", "detail", "readOnly"));
    }

    @Test
    void aTaskAtItsOwnPushInAnotherRepositoryIsTakenNamedByIt() {
        assertThat(
                        StartCalls.taken(
                                        context,
                                        Map.of("place", push("web", "fix")),
                                        projectFile,
                                        "fix",
                                        "web")
                                .place())
                .as("the repository is kept: it is not the project's own")
                .isEqualTo(new RunPlace(TaskParts.ownWork(), "web", "fix"));
    }

    @Test
    void anotherTasksPushIsNotTheTasksPushWithTheHeadThatWaitsThereForATaskWithoutAGate()
            throws IOException {
        Files.createDirectories(dir.resolve("data/mirrors/demo.git"));
        runner.answering("--format=%H%n%s", HEAD + "\nother work\n");

        final ContractException refused =
                refused(Map.of("noGate", true, "place", push(null, "other")));

        assertThat(refused.error())
                .as("another task's push, for a task with no push of its own")
                .isEqualTo("NotTheTasksPush");
        assertThat(refused.parameters())
                .as("the head that waits there")
                .isEqualTo(Map.of("head", HEAD));
    }

    @Test
    void anotherTasksPushIsAnotherTasksWorkForATaskWithAGateNeverItsOwn() throws IOException {
        Files.createDirectories(dir.resolve("data/mirrors/demo.git"));
        runner.answering("--format=%H%n%s", HEAD + "\nother work\n");
        pushedBy("other");

        assertThat(refused(Map.of("place", push(null, "other"))).parameters())
                .as("no default rights there")
                .isEqualTo(Map.of("rule", "foreignWorkNamesNoRights", "detail", "rights"));
        final StartParts taken =
                taken(Map.of("rights", List.of("reply"), "place", push(null, "other")));
        assertThat(taken.parts().readsAnothersWork())
                .as("the place decides: another task's work")
                .isTrue();
        assertThat(taken.parts().document())
                .as("no services there")
                .containsEntry("projectServices", Boolean.FALSE);
        assertThat(java.util.Objects.requireNonNull(taken.place()).name())
                .as("the push it reads")
                .isEqualTo("other");
    }

    @Test
    void rejectIsTakenOnlyAtAnotherTasksWaitingPushAndNeverBesidePushOrOverOwnWork()
            throws IOException {
        Files.createDirectories(dir.resolve("data/mirrors/demo.git"));
        runner.answering("--format=%H%n%s", HEAD + "\nother work\n");
        pushedBy("other");

        final StartParts taken =
                taken(Map.of("rights", List.of("reject"), "place", push(null, "other")));
        assertThat(taken.parts().holds(org.fuin.porelo.gate.review.Right.REJECT))
                .as("reject at another task's waiting push is taken")
                .isTrue();
        assertThat(taken.parts().readsAnothersWork()).as("another task's work").isTrue();
        assertThat(
                        refused(
                                        Map.of(
                                                "rights",
                                                List.of("reject", "push"),
                                                "place",
                                                push(null, "other")))
                                .parameters())
                .as("reject beside push, at another task's push")
                .isEqualTo(Map.of("rule", "rejectWithPush", "detail", "push"));
        assertThat(
                        refused(Map.of("rights", List.of("reject"), "place", push(null, "fix")))
                                .parameters())
                .as("reject at its own push")
                .isEqualTo(Map.of("rule", "rejectOverOwnWork", "detail", "own"));
    }

    @Test
    void anotherTasksPushNoRecordedTaskIsKnownForIsRefusedBeforeAnythingIsMade()
            throws IOException {
        // The run's place binds the push to the task that pushed it, and refuses one without; the
        // start asks the same, before the task exists.
        Files.createDirectories(dir.resolve("data/mirrors/demo.git"));
        runner.answering("--format=%H%n%s", HEAD + "\nother work\n");

        assertThat(
                        refused(Map.of("rights", List.of("reply"), "place", push(null, "other")))
                                .parameters())
                .as("a push no task is recorded for")
                .containsEntry("reason", "NoSuchPush");
    }

    @Test
    void aPushOfAnotherRepositoryOrNoneWaitingHasAnEmptyHead() {
        for (final Map<String, Object> place :
                List.of(push("web", "fix"), push("nowhere", "fix"), push(null, "other"))) {
            final ContractException refused = refused(Map.of("noGate", true, "place", place));

            assertThat(refused.error()).as("%s", place).isEqualTo("NotTheTasksPush");
            assertThat(refused.parameters())
                    .as("nothing waits there: %s", place)
                    .isEqualTo(Map.of("head", ""));
        }
        assertThat(runner.invocations())
                .as(
                        "only the runtime is listed, no mirror of a repository the project lacks is"
                                + " looked into")
                .allMatch(command -> command.describe().startsWith("podman ps "));
    }

    @Test
    void anotherTasksPushOfNoRepositoryOfTheProjectOrWithNothingWaitingIsUnreadable() {
        assertThat(
                        refused(Map.of("rights", List.of("reply"), "place", push("nowhere", "fix")))
                                .parameters())
                .as("a repository the project does not name")
                .containsEntry("reason", "NotInProject");
        assertThat(
                        refused(Map.of("rights", List.of("reply"), "place", push(null, "other")))
                                .parameters())
                .as("a name nothing waits under")
                .containsEntry("reason", "NoSuchPush");
    }

    @Test
    void theOwnPullRequestOfATaskThatGoesOnInOneIsLookedUpByThatOnesBranch() {
        // Harm: such a start is refused, since no pull request is open from porelo/<task>.
        final RunPlace taken = ownAt(Map.of("place", OWN, "goesOnIn", PULL_REQUEST));

        assertThat(taken)
                .isEqualTo(RunPlace.atPullRequest(TaskParts.ownWork(), "fix", PULL_REQUEST));
        assertThat(adapter.asked)
                .singleElement()
                .satisfies(asked -> assertThat(asked).endsWith(" porelo/old"));
    }

    @Test
    void aTaskAtItsOwnPullRequestIsTakenAtTheOneOpenFromItsBranchAndReachesTheStart() {
        final RunPlace taken = ownAt(Map.of("place", OWN));

        assertThat(taken)
                .as("own work at the pull request open from its branch")
                .isEqualTo(RunPlace.atPullRequest(TaskParts.ownWork(), "fix", PULL_REQUEST));
        assertThat(started).as("the start is told of it").containsExactly(taken);
        assertThat(adapter.asked)
                .as("the forge's adapter, asked with its lent credential about the task's branch")
                .containsExactly(
                        "forge-a "
                                + ENTRY
                                + " https://forge.example.org/uc/web-app.git porelo/fix");
    }

    @Test
    void noPullRequestOpenFromItsBranchIsNoPullRequestNamingTheBranch() {
        adapter.open = Optional.empty();

        final ContractException refused = ownRefused(Map.of("place", OWN));

        assertThat(refused.error()).as("none open").isEqualTo("NoPullRequest");
        assertThat(refused.parameters())
                .as("the branch it was looked for from")
                .isEqualTo(Map.of("branch", "porelo/fix"));
        assertThat(started).as("nothing is started").isEmpty();
    }

    /** A project with an upstream of its own and two repositories with theirs. */
    private void upstreams() throws IOException {
        Files.writeString(
                projectFile,
                """
                project:
                  name: "demo"
                  security_class: "guarded"
                  upstream: "https://forge.example.org/uc/demo.git"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  web:
                    upstream: "https://forge.example.org/uc/web-app.git"
                  api:
                    upstream: "https://forge.example.org/uc/api-app.git"
                """);
    }

    /** Leaves the durable record of the task that pushed under {@code task}, gone since. */
    private void pushedBy(final String task) throws IOException {
        final String container =
                TaskRunner.of(context)
                        .containerName(ProjectReader.plain().read(projectFile), task, null);
        final Path runtime = context.paths().tasks().containerState(container);
        final Path durable = context.paths().tasks().taskRecord(container);
        org.fuin.porelo.wire.Sidecar.recordId(durable, "fedcba9876543210");
        new org.fuin.porelo.wire.Sidecar(
                        org.fuin.porelo.wire.Sidecar.VERSION,
                        "demo",
                        "guarded",
                        runtime.resolve("ruleset.nft").toString(),
                        "/usr/bin/porelo",
                        runtime.toString(),
                        task,
                        null,
                        null,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT,
                        org.fuin.porelo.wire.Sidecar.NETWORK)
                .writeTo(durable.resolve("sidecar.json"));
    }

    /** Leaves the record of the task {@code fix} and its runtime row at {@code repository}. */
    private void recordedAt(final String repository, final boolean listed) throws IOException {
        final String container =
                TaskRunner.of(context)
                        .containerName(ProjectReader.plain().read(projectFile), "fix", null);
        final Path runtime = context.paths().tasks().containerState(container);
        final Path durable = context.paths().tasks().taskRecord(container);
        org.fuin.porelo.wire.Sidecar.recordId(durable, "0123456789abcdef");
        new org.fuin.porelo.wire.Sidecar(
                        org.fuin.porelo.wire.Sidecar.VERSION,
                        "demo",
                        "guarded",
                        runtime.resolve("ruleset.nft").toString(),
                        "/usr/bin/porelo",
                        runtime.toString())
                .writeTo(durable.resolve("sidecar.json"));
        runner.answering(
                "ps",
                listed
                        ? container
                                + "\tExited (0) 4 minutes ago\t1788500000\t0\tdemo\tguarded\t"
                                + repository
                                + "\t\t0123456789abcdef\tfix\n"
                        : "");
    }

    /** Takes the own pull request of the task {@code fix}, naming {@code repository} or none. */
    private StartParts ownTaken(final @org.jspecify.annotations.Nullable String repository) {
        return StartCalls.taken(
                context,
                Map.of("place", OWN),
                projectFile,
                "fix",
                repository,
                forges,
                new OwnPullRequests(
                        adapter,
                        entry ->
                                new ForgeCredential(
                                        entry.credential() == null
                                                ? "read-token"
                                                : entry.credential(),
                                        "lent")),
                RunPlaces.pullRequests(context),
                (project, task, place, ref, instance) -> started.add(place));
    }

    @Test
    void anExistingTaskStartedWithNoRepositoryNamedIsCheckedAtTheRepositoryItRecorded()
            throws IOException {
        upstreams();
        recordedAt("web", true);
        adapter.open = Optional.empty();

        final ContractException refused =
                catchThrowableOfType(() -> ownTaken(null), ContractException.class);

        assertThat(refused).as("an unnamed repository is the recorded one").isNotNull();
        assertThat(refused.error()).as("none open").isEqualTo("NoPullRequest");
        assertThat(refused.parameters())
                .as("the branch it was looked for from")
                .isEqualTo(Map.of("branch", "porelo/fix"));
        assertThat(adapter.asked)
                .as("the recorded repository's upstream, not the project's")
                .containsExactly(
                        "forge-a "
                                + ENTRY
                                + " https://forge.example.org/uc/web-app.git porelo/fix");
        assertThat(started).as("nothing is started").isEmpty();
    }

    @Test
    void aRepositoryNamedOtherThanTheRecordedOneDoesNotChangeWhereTheTaskIsChecked()
            throws IOException {
        upstreams();
        recordedAt("web", true);

        ownTaken("api");

        assertThat(adapter.asked)
                .as("the recorded repository's upstream, whatever the call names")
                .containsExactly(
                        "forge-a "
                                + ENTRY
                                + " https://forge.example.org/uc/web-app.git porelo/fix");
    }

    @Test
    void aTaskTheRuntimeDoesNotListIsCheckedAtWhatTheCallNames() throws IOException {
        upstreams();
        recordedAt("web", false);

        ownTaken("api");

        assertThat(adapter.asked)
                .as("no row, no recorded repository: the call's own")
                .containsExactly(
                        "forge-a "
                                + ENTRY
                                + " https://forge.example.org/uc/api-app.git porelo/fix");
    }

    @Test
    void aRuntimeListingThatFailsRefusesTheStartAsPlaceUnreadable() throws IOException {
        upstreams();
        runner.failing("ps", 125, "podman is down");

        final ContractException refused =
                catchThrowableOfType(() -> ownTaken("web"), ContractException.class);

        assertThat(refused).as("unchecked is refused").isNotNull();
        assertThat(refused.error()).as("by the place's own refusal").isEqualTo("PlaceUnreadable");
        assertThat(refused.parameters())
                .as("with its reason and a short cause")
                .containsEntry("reason", "Unreachable")
                .containsKey("detail");
        assertThat(adapter.asked).as("the forge is not asked").isEmpty();
    }

    @Test
    void aStartAtAnotherTasksPullRequestNamingItsRightsDoesNotLookTheTaskUp() throws IOException {
        runner.failing("ps", 125, "podman is down");

        takenAt(pullRequest());

        assertThat(runner.invocations())
                .as(
                        "another task's pull request, with the rights named, uses nothing of the"
                                + " record")
                .noneMatch(command -> command.describe().contains(" ps "));
    }

    @Test
    void anotherTasksPullRequestNamingNoRightsIsRefusedBeforeTheForgeIsAsked() {
        final ContractException refused =
                refusedAt(Map.of("place", Map.of("pullRequest", PULL_REQUEST)));

        assertThat(refused.error())
                .as("another task's work has no default rights")
                .isEqualTo("StartRuleBroken");
        assertThat(refused.parameters())
                .isEqualTo(Map.of("rule", "foreignWorkNamesNoRights", "detail", "rights"));
        assertThat(forges.asked).as("no entry of the vault is asked for").isEmpty();
        assertThat(started).as("nothing is started").isEmpty();
    }

    @Test
    void servicesOrPushAskedAtAnotherTasksPullRequestLeadOut() {
        for (final Map<String, Object> parameters :
                List.<Map<String, Object>>of(
                        Map.of(
                                "rights",
                                List.of("reply"),
                                "projectServices",
                                true,
                                "place",
                                Map.of("pullRequest", PULL_REQUEST)),
                        Map.of(
                                "rights",
                                List.of("push"),
                                "place",
                                Map.of("pullRequest", PULL_REQUEST)))) {
            final ContractException refused = refusedAt(parameters);

            assertThat(refused.error()).as("%s", parameters).isEqualTo("StartRuleBroken");
            assertThat(refused.parameters()).containsEntry("rule", "foreignWorkLeadsOut");
        }
        assertThat(forges.asked).as("no entry of the vault is asked for").isEmpty();
        assertThat(started).as("nothing is started").isEmpty();
    }

    @Test
    void aPullRequestAtNoRepositoryOfTheProjectIsNotInProjectBeforeAnyTokenIsLent() {
        final ContractException refused =
                refusedAt(
                        Map.of(
                                "rights",
                                List.of("reply"),
                                "place",
                                Map.of(
                                        "pullRequest",
                                        "https://forge.example.org/elsewhere/other/pull/3")));

        assertThat(refused.error())
                .as("a pull request of no repository the project names")
                .isEqualTo("PlaceUnreadable");
        assertThat(refused.parameters()).containsEntry("reason", "NotInProject");
        assertThat(forges.asked).as("no entry of the vault is asked for").isEmpty();
        assertThat(started).as("nothing is started").isEmpty();
    }

    @Test
    void aTaskAtAPullRequestRecordsNoAccountAtAnotherTasksOrAtItsOwn() {
        assertThat(takenAt(pullRequest()).parts().document())
                .as("at another task's pull request")
                .doesNotContainKey("writeAs");
        assertThat(ownAt(Map.of("place", Map.of("pullRequest", PULL_REQUEST))).parts().document())
                .as("at its own pull request")
                .doesNotContainKey("writeAs");
    }

    @Test
    void aJudgmentAtItsOwnPullRequestIsStartRuleBrokenAndTheForgeIsNotAsked() {
        final ContractException refused =
                ownRefused(Map.of("rights", List.of("reply", "reject"), "place", OWN));

        assertThat(refused.error()).as("a judgment over its own work").isEqualTo("StartRuleBroken");
        assertThat(refused.parameters())
                .as("the rule and the part")
                .isEqualTo(Map.of("rule", "rejectOverOwnWork", "detail", "own"));
        assertThat(adapter.asked).as("the forge is not asked").isEmpty();
    }

    @Test
    void anOwnPullRequestAtAForgeUnknownOrWithoutItsTokenIsRefusedBeforeTheForgeIsAsked() {
        forges.holds = Optional.of(false);
        assertThat(ownRefused(Map.of("place", OWN)).parameters())
                .as("no token for the upstream's forge")
                .containsEntry("reason", "MissingForgeToken");

        forges.known.clear();
        final ContractException unknown = ownRefused(Map.of("place", OWN));
        assertThat(unknown.error())
                .as("an upstream at a forge this machine does not know")
                .isEqualTo("UnknownForge");
        assertThat(unknown.parameters())
                .as("its host")
                .isEqualTo(Map.of("host", "forge.example.org"));
        assertThat(adapter.asked).as("the forge is not asked").isEmpty();
    }

    @Test
    void aTaskAtAnotherTasksPullRequestOfAKnownForgeIsTakenAndReachesTheStart() {
        final RunPlace taken = takenAt(pullRequest());

        assertThat(taken)
                .as("the place recorded, with the rights named and nothing that leads out")
                .isEqualTo(RunPlace.atPullRequest(READS_REPLY, "fix", PULL_REQUEST));
        assertThat(taken.place())
                .as("the place as the contract gives it")
                .isEqualTo(Map.of("pullRequest", PULL_REQUEST));
        assertThat(started).as("what reached the run's start").containsExactly(taken);
        assertThat(forges.asked).as("the vault was asked for the entry only").contains(ENTRY);
    }

    @Test
    void aTaskAtAPullRequestNeedsNoAuthorEntryAndAsksForNone() {
        forges.lacking.add(AUTHOR_ENTRY);

        ownAt(Map.of("place", Map.of("pullRequest", PULL_REQUEST)));
        takenAt(pullRequest());

        assertThat(forges.asked)
                .as("the forge's entry, never an entry of the account that opened the pull request")
                .contains(ENTRY)
                .doesNotContain(AUTHOR_ENTRY);
        assertThat(started).as("both starts went on").hasSize(2);
    }

    @Test
    void thePullRequestOpenFromTheTasksBranchIsItsOwnWorkByItsAddress() {
        assertThat(ownAt(Map.of("place", Map.of("pullRequest", PULL_REQUEST))))
                .as("a start naming only the place, which is its own pull request")
                .isEqualTo(RunPlace.atPullRequest(TaskParts.ownWork(), "fix", PULL_REQUEST));
    }

    @Test
    void anotherPullRequestOpenFromTheTasksBranchMakesThisOneAnotherTasksWork() {
        adapter.open = Optional.of("https://forge.example.org/uc/web-app/pull/8");

        assertThat(ownAt(pullRequest()).parts().readsAnothersWork())
                .as("the forge names another pull request as the task's own")
                .isTrue();
    }

    @Test
    void anExistingTaskOfItsOwnWorkWithNoPullRequestOpenCannotBeToldAndIsRefused()
            throws IOException {
        upstreams();
        recordedAt("web", true);
        adapter.open = Optional.empty();

        final ContractException refused = ownRefused(pullRequest());

        assertThat(refused.error())
                .as("a failed lookup is never taken for another task's work")
                .isEqualTo("NoPullRequest");
        assertThat(started).as("nothing is started").isEmpty();
    }

    @Test
    void aPullRequestWhoseProjectFileDoesNotReadIsRefusedNeverTakenAsOwnWork() throws IOException {
        Files.writeString(projectFile, "project: [not a project\n");

        final ContractException refused =
                ownRefused(Map.of("place", Map.of("pullRequest", PULL_REQUEST)));

        assertThat(refused.error())
                .as("own work and its defaults are never taken from a file that does not read")
                .isEqualTo("PlaceUnreadable");
        assertThat(started).as("nothing is started").isEmpty();
    }

    @Test
    void aPullRequestWhereTheTasksBranchCannotBeSettledIsRefusedNeverTakenAsOwnWork() {
        final ContractException refused =
                ownRefused(
                        Map.of(
                                "place",
                                Map.of("pullRequest", PULL_REQUEST),
                                "branch",
                                "not..a..branch"));

        assertThat(refused.error())
                .as("own work and its defaults are never taken without the branch to tell it by")
                .isEqualTo("PlaceUnreadable");
        assertThat(adapter.asked).as("the forge is not asked about no branch").isEmpty();
        assertThat(started).as("nothing is started").isEmpty();
    }

    @Test
    void aPullRequestAtAHostThisMachineDoesNotKnowIsUnknownForge() {
        forges.known.clear();
        final ContractException refused = refusedAt(pullRequest());
        assertThat(refused.error()).as("an unknown forge host").isEqualTo("UnknownForge");
        assertThat(refused.parameters()).as("its host").containsEntry("host", "forge.example.org");
        assertThat(started).as("what reached the run's start").isEmpty();
    }

    @Test
    void aForgeWithoutAnInstalledAdapterIsPlaceUnreadable() {
        forges.installed = false;
        assertThat(refusedAt(pullRequest()).parameters())
                .as("an adapter that is not installed")
                .containsEntry("reason", "ForgeAdapterMissing");
        assertThat(started).as("what reached the run's start").isEmpty();
    }

    @Test
    void aForgeWhoseTokenTheVaultLacksOrCannotTellIsPlaceUnreadable() {
        forges.holds = Optional.of(false);
        assertThat(refusedAt(pullRequest()).parameters())
                .as("no token entry")
                .containsEntry("reason", "MissingForgeToken");
        assertThat(String.valueOf(refusedAt(pullRequest()).parameters().get("detail")))
                .as("names the instance, review function and holder that need a credential")
                .contains(
                        "review: read",
                        "forge-a@https://forge.example.org/uc/web-app/pull/7",
                        "person");
        forges.holds = Optional.empty();
        assertThat(refusedAt(pullRequest()).parameters())
                .as("a vault that cannot tell")
                .containsEntry("reason", "MissingForgeToken");
        assertThat(started).as("what reached the run's start").isEmpty();
    }

    @Test
    void aPullRequestAddressOfAnotherShapeIsAnInvalidParameter() {
        for (final String address :
                List.of(
                        "porelo/fix",
                        "http://forge.example.org/a/b/pull/1",
                        "https://user@forge.example.org/a/b/pull/1",
                        "https://forge.example.org/a/b/pull/1?x=1")) {
            assertThat(refusedAt(Map.of("place", Map.of("pullRequest", address))).error())
                    .as("%s", address)
                    .isEqualTo("InvalidParameter");
        }
        assertThat(started).as("what reached the run's start").isEmpty();
    }

    @Test
    void aPlaceWithNoneOrSeveralFieldsOrAnUnknownRoleIsAnInvalidParameter() {
        final Map<String, Object> both = new HashMap<>();
        both.put("gatePush", Map.of("name", "fix"));
        both.put("ownPullRequest", true);
        final Map<String, Object> nulls = new HashMap<>();
        nulls.put("gatePush", null);
        for (final Map<String, Object> parameters :
                List.<Map<String, Object>>of(
                        Map.of("place", Map.of()),
                        Map.of("place", nulls),
                        Map.of("place", both),
                        Map.of("place", "fix"),
                        Map.of("place", Map.of("gatePush", Map.of("repository", "demo"))),
                        Map.of("role", "OWNER"),
                        Map.of("rights", List.of("owner")))) {
            final ContractException refused = refused(parameters);

            assertThat(refused.error()).as("%s", parameters).isEqualTo("InvalidParameter");
        }
    }

    @Test
    void aRunningTaskAskedForAJudgmentOverItsWorkOrAtAnotherPushIsStillRefused() {
        // It may stop before the launch looks, and must not then start as asked.
        running("fix");
        final Map<String, Object> asked = new HashMap<>();
        asked.put("project", "demo");
        asked.put("task", "fix");
        asked.put("repository", "demo");

        asked.put("rights", List.of("reject"));
        assertThat(canStartRefused(asked).error())
                .as("a judgment over its own work, although it runs")
                .isEqualTo("StartRuleBroken");

        asked.remove("rights");
        asked.put("place", push(null, "other"));
        assertThat(canStartRefused(asked).parameters())
                .as("another task's push naming no rights, although it runs")
                .containsEntry("rule", "foreignWorkNamesNoRights");

        asked.put("place", push(null, "fix"));
        StartCalls.canStartAt(context, asked, projectFile);
    }

    @Test
    void canStartWithoutATaskNameTakesThePushStartWouldNameIt() {
        final Map<String, Object> asked = new HashMap<>();
        asked.put("project", "demo");
        asked.put("repository", "web");
        final String named = StartCalls.request(asked, context, Callers.PERSON).task();

        asked.put("place", push("web", named));
        StartCalls.canStartAt(context, asked, projectFile);

        asked.put("place", push("web", "shell"));
        assertThat(canStartRefused(asked).parameters())
                .as("any other name is another task's push, which names its rights")
                .containsEntry("rule", "foreignWorkNamesNoRights");
    }

    // Harm: the start made for trying waiting work is refused by its check, or the rule on foreign
    // work falls for every other start.
    @Test
    void canStartWithoutAnAgentAtAnotherTasksPushNamesNoRights() throws IOException {
        Files.createDirectories(dir.resolve("data/mirrors/demo.git"));
        runner.answering("--format=%H%n%s", HEAD + "\nother work\n");
        pushedBy("other");
        final Map<String, Object> asked = new HashMap<>();
        asked.put("project", "demo");
        asked.put("task", "fix");
        asked.put("repository", "demo");
        asked.put("place", push(null, "other"));

        assertThat(canStartRefused(asked).parameters())
                .as("with an agent")
                .containsEntry("rule", "foreignWorkNamesNoRights");

        asked.put("noAgent", true);
        StartCalls.canStartAt(context, asked, projectFile);
    }

    @Test
    void theTasksOwnPushIsTakenByItsRepositorysKeyOrFullName() {
        for (final String[] names : new String[][] {{"web", "web-app"}, {"web-app", "web"}}) {
            final Map<String, Object> asked = new HashMap<>();
            asked.put("project", "demo");
            asked.put("task", "fix");
            asked.put("repository", names[0]);
            asked.put("place", push(names[1], "fix"));

            StartCalls.canStartAt(context, asked, projectFile);
            assertThat(
                            StartCalls.taken(
                                            context,
                                            asked,
                                            projectFile,
                                            "fix",
                                            StartCalls.request(asked, context, Callers.PERSON)
                                                    .repository())
                                    .place())
                    .as("the task on %s, its push named by %s", names[0], names[1])
                    .isEqualTo(new RunPlace(TaskParts.ownWork(), "web", "fix"));
        }
    }

    @Test
    void aTaskWithoutAGateHasNoPushOfItsOwnAndRecordsItsPartsAlone() {
        final StartParts taken =
                taken(
                        Map.of(
                                "noGate",
                                true,
                                "rights",
                                List.of("report"),
                                "projectServices",
                                false));
        assertThat(taken.place()).as("no place").isNull();
        assertThat(taken.parts().document())
                .as("the parts named, the rest by the default of no workspace")
                .containsEntry("workspace", "none")
                .containsEntry("rights", List.of("report"))
                .containsEntry("projectServices", Boolean.FALSE);
        assertThat(refused(Map.of("noGate", true, "place", push(null, "fix"))).error())
                .as("any push it names is another's")
                .isEqualTo("NotTheTasksPush");
    }

    @Test
    void canStartAnswersTheSameRefusals() {
        final Map<String, Object> asked = new HashMap<>();
        asked.put("project", "demo");
        asked.put("task", "fix");
        asked.put("repository", "demo");

        asked.put("rights", List.of("reject"));
        assertThat(canStartRefused(asked).error())
                .as("a judgment over its own work, with no place named")
                .isEqualTo("StartRuleBroken");

        asked.remove("rights");
        asked.put("writeAs", "author");
        assertThat(canStartRefused(asked).parameters())
                .as("an account to write as, which no start has")
                .isEqualTo(Map.of("parameter", "writeAs"));

        asked.remove("writeAs");
        asked.put("place", push(null, "other"));
        assertThat(canStartRefused(asked).parameters())
                .as("another task's push naming no rights")
                .containsEntry("rule", "foreignWorkNamesNoRights");

        asked.put("place", OWN);
        assertThat(canStartRefused(asked).error())
                .as("the own pull request of a task whose repository names no upstream")
                .isEqualTo("NoPullRequest");

        asked.put("place", Map.of("pullRequest", PULL_REQUEST));
        asked.put("rights", List.of("reply"));
        assertThat(canStartRefused(asked).error())
                .as("a pull request at a forge this machine was never told of")
                .isEqualTo("UnknownForge");

        asked.remove("rights");
        asked.put("place", Map.of());
        assertThat(canStartRefused(asked).error())
                .as("an empty place")
                .isEqualTo("InvalidParameter");

        asked.put("place", push(null, "fix"));
        StartCalls.canStartAt(context, asked, projectFile);
    }

    /** Says to the runtime that the task of this name runs. */
    private void running(final String task) {
        final String container =
                TaskRunner.of(context)
                        .containerName(ProjectReader.plain().read(projectFile), task, null);
        runner.answering(
                "ps", container + "\tUp 4 minutes\t1788500000\t0\tdemo\tguarded\tdemo\t\t\n");
    }

    private ContractException canStartRefused(final Map<String, Object> parameters) {
        final ContractException refused =
                catchThrowableOfType(
                        () -> StartCalls.canStartAt(context, parameters, projectFile),
                        ContractException.class);
        assertThat(refused).as("refused: %s", parameters).isNotNull();
        return refused;
    }

    private StartParts taken(final Map<String, Object> parameters) {
        return StartCalls.taken(context, parameters, projectFile, "fix", "demo");
    }

    /** Another task's pull request, with the one right a start there names. */
    private static Map<String, Object> pullRequest() {
        return Map.of("rights", List.of("reply"), "place", Map.of("pullRequest", PULL_REQUEST));
    }

    /** Taken for the task of the repository without an upstream: no pull request is its own. */
    private RunPlace takenAt(final Map<String, Object> parameters) {
        final RunPlace taken =
                StartCalls.taken(
                                context,
                                parameters,
                                projectFile,
                                "fix",
                                "demo",
                                forges,
                                (project, task, place, ref, instance) -> started.add(place))
                        .place();
        assertThat(taken).as("taken: %s", parameters).isNotNull();
        return taken;
    }

    /** Taken for the task of the repository with an upstream, its own pull request found. */
    private RunPlace ownAt(final Map<String, Object> parameters) {
        final RunPlace taken =
                StartCalls.taken(
                                context,
                                parameters,
                                projectFile,
                                "fix",
                                "web",
                                forges,
                                new OwnPullRequests(
                                        adapter,
                                        entry ->
                                                new ForgeCredential(
                                                        entry.credential() == null
                                                                ? "read-token"
                                                                : entry.credential(),
                                                        "lent")),
                                (project, repository, address) ->
                                        new org.fuin.porelo.app.model.GoesOnIn(
                                                "porelo/old", "a".repeat(40)),
                                (project, task, place, ref, instance) -> started.add(place))
                        .place();
        assertThat(taken).as("taken: %s", parameters).isNotNull();
        return taken;
    }

    private ContractException ownRefused(final Map<String, Object> parameters) {
        final ContractException refused =
                catchThrowableOfType(() -> ownAt(parameters), ContractException.class);
        assertThat(refused).as("refused: %s", parameters).isNotNull();
        return refused;
    }

    /** A forge adapter that answers one open pull request, and records what it was asked. */
    private static final class StandInAdapter implements OwnPullRequests.Adapter {

        /** What it answers; unless a test says, pull request 7 of the repository it is asked. */
        @org.jspecify.annotations.Nullable Optional<String> open;

        final List<String> asked = new java.util.ArrayList<>();

        @Override
        public Optional<String> pullRequestOf(
                final String name,
                final String api,
                final ForgeCredential credential,
                final String upstream,
                final String branch) {
            asked.add(name + " " + credential.entry() + " " + upstream + " " + branch);
            return open != null
                    ? open
                    : Optional.of(upstream.replaceFirst("\\.git$", "") + "/pull/7");
        }
    }

    private ContractException refusedAt(final Map<String, Object> parameters) {
        final ContractException refused =
                catchThrowableOfType(() -> takenAt(parameters), ContractException.class);
        assertThat(refused).as("refused: %s", parameters).isNotNull();
        return refused;
    }

    /** The forges this machine knows, its adapters and whether the vault holds an entry. */
    private static final class StandInForges implements RunPlaceCheck.Forges {

        final Map<String, ForgeInstance> known =
                new HashMap<>(
                        Map.of(
                                "forge.example.org",
                                new ForgeInstance(
                                        "forge.example.org",
                                        "forge-a",
                                        CommentReading.EXTENDED,
                                        new org.fuin.porelo.core.project.ServiceInstance(
                                                "forge-a",
                                                "https://" + "forge.example.org" + "/",
                                                null))));

        boolean installed = true;

        Optional<Boolean> holds = Optional.of(true);

        /** Entries the vault does not hold while it otherwise answers {@link #holds}. */
        final java.util.Set<String> lacking = new java.util.HashSet<>();

        final List<String> asked = new java.util.ArrayList<>();

        @Override
        public Optional<ForgeInstance> of(
                final java.net.URI url, final org.fuin.porelo.core.project.ServiceInstance named)
                throws org.fuin.porelo.gate.review.PlaceUnreadable {
            return Optional.ofNullable(known.get(url.getHost()));
        }

        @Override
        public boolean installed(final String adapter) {
            return installed;
        }

        @Override
        public Optional<Boolean> holds(final org.fuin.porelo.gate.review.ReviewNeed need) {
            asked.add(need.credential() == null ? "read-token" : need.credential());
            return lacking.contains(need.credential() == null ? "read-token" : need.credential())
                    ? Optional.of(false)
                    : holds;
        }
    }

    private ContractException refused(final Map<String, Object> parameters) {
        final ContractException refused =
                catchThrowableOfType(() -> taken(parameters), ContractException.class);
        assertThat(refused).as("refused: %s", parameters).isNotNull();
        return refused;
    }

    private static Map<String, Object> push(
            final @org.jspecify.annotations.Nullable String repository, final String name) {
        final Map<String, Object> push = new HashMap<>();
        if (repository != null) {
            push.put("repository", repository);
        }
        push.put("name", name);
        return Map.of("gatePush", push);
    }

    // Harm: a check nobody waits for any more answers that a place cannot be read.
    @Test
    void aRefusalOfACheckCalledOffIsNone() {
        final Map<String, Object> asked = new HashMap<>();
        asked.put("project", "demo");
        asked.put("task", "fix");
        asked.put("repository", "demo");
        asked.put("rights", List.of("reject"));
        try {
            Thread.currentThread().interrupt();
            assertThatThrownBy(
                            () ->
                                    TaskStartMethods.canStart(
                                            context,
                                            new StartInputs(
                                                    StartInputs.Parts.of(OfferedFunctions.ALL)),
                                            ContractCalls.call(
                                                    Callers.PERSON, CanStartRequest::read, asked)))
                    .isInstanceOf(org.fuin.porelo.core.process.CalledOff.class);
        } finally {
            Thread.interrupted();
        }
    }
}
