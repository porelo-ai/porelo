package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.task.PullRequestPins;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.review.ForgeCredential;
import org.fuin.porelo.gate.review.ForgePages;
import org.fuin.porelo.gate.review.ForgeReview;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.PullRequestFacts;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.PullRequestState;
import org.fuin.porelo.gate.review.Push;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.gate.review.WriteOutcome;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A run of a reviewer at a pull request fetches the pull request's head with the lent read token in
 * git's environment alone and pins it, with git and the forge stood in.
 */
class PullRequestPinsTest {

    private static final PullRequestRef REF =
            PullRequestRef.of(URI.create("https://forge.example/shop/app/pull/7"));

    private static final String REPOSITORY = "https://forge.example/shop/app";

    private static final String HEAD = "4e1d2c3b4a5f6e7d8c9b0a1f2e3d4c5b6a7f8e9d";

    private static final String BASE = "9f8e7d6c5b4a39281706f5e4d3c2b1a098765432";

    private static final String MERGE_BASE = "1a2b3c4d5e6f708192a3b4c5d6e7f80912345678";

    private static final String TASK = "0123456789abcdef0123";

    private static final String TOKEN = "ghp-read-5d1e";

    /** What the stand-in lent for the read: its function and instance. */
    private static final String ENTRY = ReviewStandIns.id("read", "https://forge.example/");

    @TempDir Path mirror;

    @TempDir Path state;

    @TempDir Path pinned;

    @TempDir Path record;

    private final List<Command> ran = new ArrayList<>();

    private final List<String> lent = new ArrayList<>();

    private final Forge adapter = new Forge();

    private int fetchExit;

    private int headExit;

    private int ancestorExit;

    /** How the fetch fails to end by itself: timeout, cancel or start; null when it ends. */
    private @Nullable String fetchThrows;

    private String fetchSaid = "fatal: Authorization: Bearer " + TOKEN;

    private final CommandRunner git =
            command -> {
                ran.add(command);
                final List<String> arguments = command.arguments();
                if (arguments.contains("fetch")) {
                    if ("timeout".equals(fetchThrows)) {
                        throw CommandException.timedOut(command, Duration.ofSeconds(1), "");
                    }
                    if ("cancel".equals(fetchThrows)) {
                        throw CommandException.cancelled(command, "");
                    }
                    if ("start".equals(fetchThrows)) {
                        throw new CommandException(command, new IOException("no git"));
                    }
                    return new CommandResult(command, fetchExit, "", fetchSaid);
                }
                if (arguments.contains("rev-parse")) {
                    // As git peels a commit id: to itself.
                    return new CommandResult(
                            command,
                            headExit,
                            arguments.getLast().replace("^{commit}", "") + "\n",
                            "");
                }
                if (arguments.contains("merge-base")) {
                    return new CommandResult(command, ancestorExit, "", "");
                }
                return new CommandResult(command, 0, "", "");
            };

    private PullRequestPins pins;

    @BeforeEach
    void reviewer() throws IOException {
        new RunPlace(
                        org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                java.util.List.of(
                                        org.fuin.porelo.gate.review.Right.REPLY,
                                        org.fuin.porelo.gate.review.Right.OPEN_THREADS)),
                        null,
                        "shop-2")
                .writeTo(state);
        pins = pinsWith(ReviewStandIns.git(TOKEN));
    }

    private PullRequestPins pinsWith(final org.fuin.porelo.gate.GitCredentials fetchCredentials) {
        return new PullRequestPins(
                adapter,
                entry -> {
                    lent.add(ReviewStandIns.id(entry));
                    return new ForgeCredential(ReviewStandIns.id(entry), "review-only-value");
                },
                task ->
                        new PullRequestPins.TaskGate(
                                mirror,
                                state,
                                record,
                                pinned.resolve("review-shop.git"),
                                "review-shop",
                                "shop",
                                "app",
                                "shop-2"),
                git,
                url -> Map.of("GIT_SSL_CAINFO", "/trusted.pem"),
                Duration.ofMinutes(2),
                fetchCredentials);
    }

    @Test
    void aRunFetchesTheHeadWithTheTokenInGitsEnvironmentAloneAndPinsIt() throws Exception {
        final Push push =
                pins.pin(
                        REF, TASK, ReviewStandIns.need("read-token", REF.url().toString(), "read"));

        assertThat(push)
                .as("the run's push: the head reviewed against its merge base")
                .isEqualTo(new Push("shop", "app", "shop-2", HEAD, MERGE_BASE, TASK));
        assertThat(lent)
                .as("the review credential is lent for the API read alone")
                .containsExactly(ENTRY);
        assertThat(adapter.asked).as("the facts read for the pull request").containsExactly(REF);
        final Command fetch = fetch();
        assertThat(fetch.arguments())
                .as("the fetch: the head alone from the forge's repository, no ref written")
                .endsWith(
                        "fetch",
                        "--quiet",
                        "--no-tags",
                        "--no-recurse-submodules",
                        "--no-write-fetch-head",
                        "--no-auto-maintenance",
                        "--end-of-options",
                        REPOSITORY,
                        HEAD)
                .contains(
                        "protocol.https.allow=always",
                        "--git-dir",
                        mirror.toString(),
                        "http.followRedirects=false",
                        "gc.auto=0",
                        "maintenance.auto=false",
                        "fetch.fsckObjects=true",
                        "transfer.fsckObjects=true");
        assertThat(String.join(" ", fetch.arguments()))
                .as("the token in no argument, the helper named by its variable")
                .doesNotContain(TOKEN)
                .contains(
                        "credential.https://forge.example.helper=!",
                        "vault credential --env " + ReviewStandIns.FETCH_TOKEN);
        assertThat(fetch.environment().values())
                .as("a git fetch never receives the review token")
                .doesNotContain("review-only-value");
        assertThat(fetch.environment())
                .as("the token in git's chosen environment, under its one variable")
                .containsEntry(ReviewStandIns.FETCH_TOKEN, TOKEN)
                .containsEntry("GIT_CONFIG_GLOBAL", "/dev/null")
                .containsEntry("GIT_TERMINAL_PROMPT", "0")
                .containsEntry("GIT_SSL_CAINFO", "/trusted.pem");
        assertThat(fetch.inheritsEnvironment()).as("nothing inherited").isFalse();
        assertThat(fetch.timeout()).as("bounded").isEqualTo(Duration.ofMinutes(2));
        assertThat(ran.stream().filter(each -> each != fetch))
                .as("no other git command is given the token")
                .allSatisfy(
                        each ->
                                assertThat(each.environment().values())
                                        .as("%s", each.arguments())
                                        .doesNotContain(TOKEN));
        assertThat(ran.getLast().arguments())
                .as("the pin moves the task's pinned ref to the head")
                .containsExactly(
                        "git",
                        "-C",
                        mirror.toString(),
                        "update-ref",
                        GitGate.PINNED + "review-shop",
                        HEAD);
        assertThat(RunPlace.readFrom(state).pinned())
                .as("the run's state recorded")
                .isEqualTo(new RunPlace.Pin(HEAD, MERGE_BASE, REPOSITORY));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://elsewhere.example/shop/app",
                "https://u:secret-in-userinfo@forge.example/shop/app",
                "https://forge.example:8443/shop/app",
                "https://FORGE.example/shop/app",
                "https://forge.example%2f@other.example/x/y",
                "https://forge.example/shop/app?private_token=secret-in-query",
                "https://forge.example/shop/app#secret-in-fragment",
                "https://forge.example/shop/äpp",
                "https://forge.example/app",
                "https://forge.example/shop/../app",
                "https://forge.example/shop/app/"
            })
    void aRepositoryNotPlainlyOnThePullRequestsForgeIsRefusedBeforeAnyFetch(
            final String repository) {
        adapter.repository = repository;

        assertThatThrownBy(
                        () ->
                                pins.pin(
                                        REF,
                                        TASK,
                                        ReviewStandIns.need(
                                                "read-token", REF.url().toString(), "read")))
                .as("the owner's token is never sent to %s", repository)
                .isInstanceOfSatisfying(
                        PlaceUnreadable.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .as("reason")
                                    .isEqualTo(PlaceUnreadable.Reason.UNREACHABLE);
                            assertThat(refused.getMessage())
                                    .as("the detail says what was wrong, never the value")
                                    .doesNotContain(repository)
                                    .doesNotContain("secret");
                        });
        assertThat(ran).as("no git run").isEmpty();
        assertThat(lent).as("lent for the facts alone, never for a fetch").containsExactly(ENTRY);
    }

    @Test
    void aLoopbackForgesPullRequestIsFetchedOverPlainHttpThereAloneAndPinned() throws Exception {
        final PullRequestRef loopback =
                PullRequestRef.of(URI.create("http://127.0.0.1:3000/shop/app/pulls/7"));
        adapter.repository = "http://127.0.0.1:3000/shop/app";

        pins.pin(
                loopback,
                TASK,
                ReviewStandIns.need("read-token", loopback.url().toString(), "read"));

        assertThat(fetch().arguments())
                .as("the head fetched from the loopback forge over plain http, and nothing else")
                .contains("protocol.http.allow=always", "http.followRedirects=false")
                .doesNotContain("protocol.https.allow=always")
                .endsWith("--end-of-options", "http://127.0.0.1:3000/shop/app", HEAD);
        assertThat(RunPlace.readFrom(state).pinned())
                .as("the run's state recorded at the loopback forge")
                .isEqualTo(new RunPlace.Pin(HEAD, MERGE_BASE, "http://127.0.0.1:3000/shop/app"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://127.0.0.1:3001/shop/app",
                "https://127.0.0.1:3000/shop/app",
                "http://127.0.0.1:3000/app"
            })
    void aLoopbackPullRequestsRepositoryElsewhereIsRefusedBeforeAnyFetch(final String repository) {
        final PullRequestRef loopback =
                PullRequestRef.of(URI.create("http://127.0.0.1:3000/shop/app/pulls/7"));
        adapter.repository = repository;

        assertThatThrownBy(
                        () ->
                                pins.pin(
                                        loopback,
                                        TASK,
                                        ReviewStandIns.need(
                                                "read-token", loopback.url().toString(), "read")))
                .as(repository)
                .isInstanceOf(PlaceUnreadable.class);
        assertThat(ran).as("no git run").isEmpty();
    }

    @Test
    void aRepositoryOverPlainHttpNeverReachesAPinSinceTheFactsRefuseIt() {
        assertThatThrownBy(
                        () ->
                                new PullRequestFacts(
                                        REF,
                                        "http://forge.example/shop/app",
                                        HEAD,
                                        BASE,
                                        MERGE_BASE,
                                        PullRequestState.OPEN,
                                        false,
                                        null,
                                        null,
                                        null,
                                        null))
                .as("an adapter cannot answer facts on http")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aTaskThatIsNoReviewerIsRefusedBeforeAnyTokenIsLent() throws IOException {
        new RunPlace(TaskParts.ownWork(), null, "shop-2").writeTo(state);

        assertThatThrownBy(
                        () ->
                                pins.pin(
                                        REF,
                                        TASK,
                                        ReviewStandIns.need(
                                                "read-token", REF.url().toString(), "read")))
                .as("an author's task is never pinned")
                .isInstanceOfSatisfying(
                        PlaceUnreadable.class,
                        refused ->
                                assertThat(refused.reason())
                                        .as("reason")
                                        .isEqualTo(PlaceUnreadable.Reason.NOT_IN_PROJECT));
        assertThat(lent).as("no token lent").isEmpty();
        assertThat(adapter.asked).as("the forge not asked").isEmpty();
        assertThat(ran).as("no git run").isEmpty();
    }

    @Test
    void aTaskWithoutARecordedRunIsRefusedBeforeAnyTokenIsLent() throws IOException {
        RunPlace.clear(state);

        assertThatThrownBy(
                        () ->
                                pins.pin(
                                        REF,
                                        TASK,
                                        ReviewStandIns.need(
                                                "read-token", REF.url().toString(), "read")))
                .as("a task with no recorded role")
                .isInstanceOfSatisfying(
                        PlaceUnreadable.class,
                        refused ->
                                assertThat(refused.reason())
                                        .as("reason")
                                        .isEqualTo(PlaceUnreadable.Reason.NOT_IN_PROJECT));
        assertThat(lent).as("no token lent").isEmpty();
        assertThat(ran).as("no git run").isEmpty();
    }

    @Test
    void addedTrustMaySetOnlyTheCertificateBundle() {
        final PullRequestPins steered =
                new PullRequestPins(
                        adapter,
                        entry -> new ForgeCredential(ReviewStandIns.id(entry), TOKEN),
                        task ->
                                new PullRequestPins.TaskGate(
                                        mirror,
                                        state,
                                        record,
                                        pinned.resolve("review-shop.git"),
                                        "review-shop",
                                        "shop",
                                        "app",
                                        "shop-2"),
                        git,
                        url -> Map.of("GIT_CONFIG_GLOBAL", "/home/someone/.gitconfig"),
                        Duration.ofMinutes(2),
                        ReviewStandIns.git(TOKEN));

        assertThatThrownBy(
                        () ->
                                steered.pin(
                                        REF,
                                        TASK,
                                        ReviewStandIns.need(
                                                "read-token", REF.url().toString(), "read")))
                .as("trust that would steer git's configuration")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ran).as("no git run").isEmpty();
    }

    @Test
    void aFailedFetchIsUnreachableAndSaysNothingTheForgeSaid() {
        fetchExit = 128;

        assertThatThrownBy(
                        () ->
                                pins.pin(
                                        REF,
                                        TASK,
                                        ReviewStandIns.need(
                                                "read-token", REF.url().toString(), "read")))
                .as("the forge refused the fetch")
                .isInstanceOfSatisfying(
                        PlaceUnreadable.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .as("reason")
                                    .isEqualTo(PlaceUnreadable.Reason.UNREACHABLE);
                            assertThat(refused.getMessage())
                                    .as("detail")
                                    .doesNotContain(TOKEN)
                                    .doesNotContain("Authorization");
                        });
        assertThat(RunPlace.readFrom(state).pinned()).as("nothing pinned").isNull();
    }

    @ParameterizedTest
    @CsvSource({
        "timeout, did not end in time",
        "cancel, was called off",
        "start, could not be started"
    })
    void aFetchThatDidNotEndByItselfIsUnreachableAndSaysWhy(final String how, final String detail) {
        fetchThrows = how;

        assertThatThrownBy(
                        () ->
                                pins.pin(
                                        REF,
                                        TASK,
                                        ReviewStandIns.need(
                                                "read-token", REF.url().toString(), "read")))
                .as("the fetch did not end by itself: %s", how)
                .isInstanceOfSatisfying(
                        PlaceUnreadable.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .as("reason")
                                    .isEqualTo(PlaceUnreadable.Reason.UNREACHABLE);
                            assertThat(refused.getMessage()).as("detail").contains(detail);
                        });
        Thread.interrupted();
    }

    @Test
    void aHeadTheFetchDidNotBringIsRefusedByItsCommit() {
        headExit = 1;

        assertThatThrownBy(
                        () ->
                                pins.pin(
                                        REF,
                                        TASK,
                                        ReviewStandIns.need(
                                                "read-token", REF.url().toString(), "read")))
                .as("the forge's repository lacks the head its adapter named")
                .isInstanceOfSatisfying(
                        PlaceUnreadable.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .as("reason")
                                    .isEqualTo(PlaceUnreadable.Reason.HEAD_NOT_FETCHED);
                            assertThat(refused.getMessage()).as("detail").contains(HEAD);
                        });
        assertThat(RunPlace.readFrom(state).pinned()).as("nothing pinned").isNull();
    }

    @Test
    void aFetchTheForgeRefusesForWantOfTheHeadIsRefusedByItsCommit() {
        fetchExit = 128;
        fetchSaid = "fatal: remote error: upload-pack: not our ref " + HEAD;

        assertThatThrownBy(
                        () ->
                                pins.pin(
                                        REF,
                                        TASK,
                                        ReviewStandIns.need(
                                                "read-token", REF.url().toString(), "read")))
                .as("the forge holds no such commit")
                .isInstanceOfSatisfying(
                        PlaceUnreadable.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .as("reason")
                                    .isEqualTo(PlaceUnreadable.Reason.HEAD_NOT_FETCHED);
                            assertThat(refused.getMessage())
                                    .as("detail")
                                    .contains(HEAD)
                                    .doesNotContain("upload-pack");
                        });
    }

    @Test
    void aMergeBaseNotUnderTheHeadIsRefusedByItsCommit() {
        ancestorExit = 1;

        assertThatThrownBy(
                        () ->
                                pins.pin(
                                        REF,
                                        TASK,
                                        ReviewStandIns.need(
                                                "read-token", REF.url().toString(), "read")))
                .as("the merge base the adapter named is not under the head")
                .isInstanceOfSatisfying(
                        PlaceUnreadable.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .as("reason")
                                    .isEqualTo(PlaceUnreadable.Reason.HEAD_NOT_FETCHED);
                            assertThat(refused.getMessage()).as("detail").contains(MERGE_BASE);
                        });
    }

    @Test
    void whatTheForgeOrTheVaultRefusedPassesThroughWithNothingFetched() {
        adapter.refusal =
                new PlaceUnreadable(PlaceUnreadable.Reason.NO_SUCH_PULL_REQUEST, "no such");

        assertThatThrownBy(
                        () ->
                                pins.pin(
                                        REF,
                                        TASK,
                                        ReviewStandIns.need(
                                                "read-token", REF.url().toString(), "read")))
                .as("the adapter's refusal")
                .isInstanceOfSatisfying(
                        PlaceUnreadable.class,
                        refused ->
                                assertThat(refused.reason())
                                        .as("reason")
                                        .isEqualTo(PlaceUnreadable.Reason.NO_SUCH_PULL_REQUEST));
        assertThat(ran).as("no git run").isEmpty();
    }

    @Test
    void theMachinesGateFindsALiveTaskByItsRecordedIdentityWhenItsContainerCarriesNoTaskLabel()
            throws Exception {
        final String id = "c".repeat(64);
        final PoreloContext machine = machine(id);

        final PullRequestPins.TaskGate gate = PullRequestPins.gatesOn(machine).locate(id);

        assertThat(gate.taskName())
                .as("the task's own name, from its identity")
                .isEqualTo("review-shop");
        assertThat(gate.project()).as("its project").isEqualTo(DefaultProject.NAME);
        assertThat(gate.repository()).as("its repository").isEqualTo("app");
        assertThat(gate.push()).as("the push its run reviews").isEqualTo("shop-2");
    }

    @Test
    void aPinWhoseSavedRecordCannotBeWrittenIsRefusedAndLeavesNothingPinned() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                "root".equals(System.getProperty("user.name")),
                "root writes into a directory without write permission");
        final String id = "c".repeat(64);
        final PoreloContext machine = machine(id);
        final String container = ContainerName.contract(DefaultProject.NAME, "review-shop");
        new TaskState(machine).save(container);
        final Path record = machine.paths().tasks().taskRecord(container);
        Files.setPosixFilePermissions(
                record, java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"));
        try {
            assertThatThrownBy(
                            () ->
                                    new PullRequestPins(
                                                    adapter,
                                                    entry ->
                                                            new ForgeCredential(
                                                                    ReviewStandIns.id(entry),
                                                                    TOKEN),
                                                    PullRequestPins.gatesOn(machine),
                                                    git,
                                                    url -> Map.of("GIT_SSL_CAINFO", "/trusted.pem"),
                                                    Duration.ofMinutes(2),
                                                    ReviewStandIns.git(TOKEN))
                                            .pin(
                                                    REF,
                                                    id,
                                                    ReviewStandIns.need(
                                                            "read-token",
                                                            REF.url().toString(),
                                                            "read")))
                    .as("a pin whose saved record could not be written")
                    .isInstanceOfSatisfying(
                            PlaceUnreadable.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .as("reason")
                                            .isEqualTo(PlaceUnreadable.Reason.UNREACHABLE));
        } finally {
            Files.setPosixFilePermissions(
                    record, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        assertThat(machine.paths().tasks().pinnedRepository(container))
                .as("the served repository, rolled back")
                .doesNotExist();
        assertThat(RunPlace.readFrom(machine.paths().tasks().containerState(container)).pinned())
                .as("the pin the runtime record names")
                .isNull();
        assertThat(RunPlace.readFrom(record).pinned())
                .as("the pin the saved record names")
                .isNull();
        assertThat(ran.getLast().arguments())
                .as("the pinned ref taken back out of the mirror")
                .containsSubsequence("update-ref", "-d", GitGate.PINNED + "review-shop");
    }

    @Test
    void aPinIsSavedSoTheRecordBroughtBackAfterARebootNamesIt() throws Exception {
        final String id = "c".repeat(64);
        final PoreloContext machine = machine(id);
        final String container = ContainerName.contract(DefaultProject.NAME, "review-shop");
        // As its start saved it: a reviewer's run, pinned to nothing yet.
        new TaskState(machine).save(container);
        new PullRequestPins(
                        adapter,
                        entry -> new ForgeCredential(ReviewStandIns.id(entry), TOKEN),
                        PullRequestPins.gatesOn(machine),
                        git,
                        url -> Map.of("GIT_SSL_CAINFO", "/trusted.pem"),
                        Duration.ofMinutes(2),
                        ReviewStandIns.git(TOKEN))
                .pin(REF, id, ReviewStandIns.need("read-token", REF.url().toString(), "read"));
        final Path runtime = machine.paths().tasks().containerState(container);
        // A reboot empties the runtime directory.
        try (java.util.stream.Stream<Path> tree = Files.walk(runtime)) {
            for (final Path each : tree.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(each);
            }
        }

        final RunPlace saved = RunPlace.readFrom(machine.paths().tasks().taskRecord(container));
        assertThat(saved).as("the run's saved record").isNotNull();
        assertThat(saved.pinned())
                .as("the pin the saved record names")
                .isEqualTo(new RunPlace.Pin(HEAD, MERGE_BASE, REPOSITORY));
        assertThat(machine.paths().tasks().pinnedRepository(container))
                .as("the repository its gate serves")
                .isDirectory();
    }

    /** A machine with a live reviewer task of the given id, its gate mirror and its run place. */
    private PoreloContext machine(final String id) throws Exception {
        final Path home = state.resolve("machine");
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> home.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> home.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> home.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> home.resolve("run").toString();
                                    default -> null;
                                },
                        home);
        final String container = ContainerName.contract(DefaultProject.NAME, "review-shop");
        // As a start labels it: project, class and repository, but no task label.
        final FakeCommandRunner podman =
                new FakeCommandRunner()
                        .answering(
                                "ps",
                                container
                                        + "\tUp 4 minutes\t1788500000\t0\t"
                                        + DefaultProject.NAME
                                        + "\tguarded\tapp\t\t"
                                        + id
                                        + "\t\n");
        final PoreloContext machine =
                new PoreloContext(podman, new PoreloPaths(xdg, home.resolve("bin")), args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        new DefaultProject(machine).add(REPOSITORY, "app", "", "");
        Files.createDirectories(
                GateSupport.mirror(machine, DefaultProject.NAME, "app").resolve("objects"));
        TaskIdentityFixture.running(
                machine.paths(), container, DefaultProject.NAME, "review-shop", id);
        RunPlace.record(
                machine,
                container,
                new RunPlace(
                        org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                java.util.List.of(
                                        org.fuin.porelo.gate.review.Right.REPLY,
                                        org.fuin.porelo.gate.review.Right.OPEN_THREADS)),
                        "app",
                        "shop-2"),
                org.fuin.porelo.gate.review.TaskParts.anothersWork(
                        java.util.List.of(
                                org.fuin.porelo.gate.review.Right.REPLY,
                                org.fuin.porelo.gate.review.Right.OPEN_THREADS)));
        return machine;
    }

    private Command fetch() {
        return ran.stream()
                .filter(each -> each.arguments().contains("fetch"))
                .findFirst()
                .orElseThrow();
    }

    /** The forge's adapter: fixed facts, or a refusal. */
    private static final class Forge implements ForgeReview {

        private final List<PullRequestRef> asked = new ArrayList<>();

        private String repository = REPOSITORY;

        private @Nullable PlaceUnreadable refusal;

        @Override
        public PullRequestFacts facts(final PullRequestRef ref, final ForgeCredential credential)
                throws PlaceUnreadable {
            asked.add(ref);
            if (refusal != null) {
                throw refusal;
            }
            return new PullRequestFacts(
                    ref,
                    repository,
                    HEAD,
                    BASE,
                    MERGE_BASE,
                    PullRequestState.OPEN,
                    false,
                    null,
                    null,
                    null,
                    null);
        }

        @Override
        public ForgePages conversation(final PullRequestRef ref, final ForgeCredential credential) {
            throw new UnsupportedOperationException("a pin reads no conversation");
        }

        @Override
        public WriteOutcome post(
                final PullRequestRef ref,
                final byte[] document,
                final boolean opens,
                final ForgeCredential credential) {
            throw new UnsupportedOperationException("a pin posts nothing");
        }
    }

    @Test
    void aFetchCredentialThatCannotBeNamedRefusesThePinWithItsWordsAndFetchesNothing() {
        final String words = "no credential answers git: fetch at git@https://forge.example/";
        pins =
                pinsWith(
                        url -> {
                            throw new org.fuin.porelo.core.credential.CredentialRefusal(
                                    "NO_CREDENTIAL", words);
                        });

        final PlaceUnreadable refused =
                org.assertj.core.api.Assertions.catchThrowableOfType(
                        PlaceUnreadable.class,
                        () ->
                                pins.pin(
                                        REF,
                                        TASK,
                                        ReviewStandIns.need(null, REF.url().toString(), "read")));

        assertThat(refused).as("refused as unreadable, not as a crash").isNotNull();
        assertThat(refused.reason())
                .as("a credential is what is missing")
                .isEqualTo(PlaceUnreadable.Reason.MISSING_FORGE_TOKEN);
        assertThat(refused.getMessage()).as("its words").isEqualTo(words);
        assertThat(ran).as("no git run").isEmpty();
        assertThat(lent)
                .as("only the read was lent, the review token is no fetch credential")
                .containsExactly(ENTRY);
    }
}
