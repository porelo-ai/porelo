package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.testing.DaemonClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Work of a checkout entered through the daemon, with real git: where it goes is said, and an
 * approval brings it back into the checkout.
 */
class CheckoutWorkMethodsTest {

    private static final Map<String, String> ALONE =
            Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1");

    @TempDir Path dir;

    @org.junit.jupiter.api.extension.RegisterExtension
    final org.fuin.porelo.app.testsupport.TestSshAgent agents =
            new org.fuin.porelo.app.testsupport.TestSshAgent();

    private Path key;

    private PoreloContext context;

    private Path origin;

    private Path library;

    private Path checkout;

    private String work;

    /** A checkout of a bare repository that holds another one as a subtree, and a task's push. */
    @BeforeEach
    void aCheckoutInDefaultWithWorkWaiting() throws Exception {
        context =
                new PoreloContext(
                                command ->
                                        new ProcessCommandRunner()
                                                .run(command.withEnvironment(ALONE)),
                                new PoreloPaths(
                                        new XdgPaths(
                                                dir.resolve("config"),
                                                dir.resolve("data"),
                                                dir.resolve("state"),
                                                dir.resolve("run"),
                                                dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnvironment(
                                name ->
                                        "SSH_AUTH_SOCK".equals(name)
                                                ? dir.resolve("a.sock").toString()
                                                : null);
        agents.start(dir.resolve("a.sock"));
        key = dir.resolve("person");
        run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key.toString());
        run("ssh-add", "-q", key.toString());
        origin = bare("app.git");
        library = bare("lib.git");
        checkout = dir.resolve("app");
        git(dir, "clone", "-q", origin.toString(), checkout.toString());
        checkout = checkout.toRealPath();
        identity(checkout);
        git(
                checkout,
                "subtree",
                "add",
                "-q",
                "--squash",
                "--prefix=lib",
                library.toString(),
                "main");
        serving(
                client -> {
                    client.call(
                            "KeepSubtreeSource",
                            Map.of(
                                    "checkout",
                                    checkout.toString(),
                                    "directory",
                                    "lib",
                                    "address",
                                    library.toString()));
                    client.call("AddToDefault", Map.of("checkout", checkout.toString()));
                });
        final Project project = GateSupport.byName(context, DefaultProject.NAME);
        final GitGate gate =
                GateSupport.gate(context, project, project.repository("app"), null, null);
        gate.initialize();
        final Path task = dir.resolve("work");
        git(dir, "clone", "-q", checkout.toString(), task.toString());
        identity(task);
        Files.writeString(task.resolve("lib/ADDED"), "in the subtree\n");
        Files.writeString(task.resolve("ADDED"), "beside it\n");
        git(task, "add", ".");
        git(task, "commit", "-q", "-m", "the agent's change");
        git(task, "push", "-q", gate.mirror().toString(), "HEAD:" + GitGate.INCOMING + "writer");
        work = git(task, "rev-parse", "HEAD");
    }

    private interface Calls {
        void with(DaemonClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (DaemonSocket server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(server.socket())) {
                calls.with(client);
            }
        }
    }

    private Map<String, Object> approval() {
        return Map.of("project", "default", "repository", "app", "name", "writer", "commit", work);
    }

    // Harm: guarded work of a checkout leaves for its origin, or for the repository of a subtree.
    @Test
    void anApprovalBringsTheWorkBackIntoTheCheckoutAndPushesNothingElsewhere() throws Exception {
        serving(
                client -> {
                    final List<?> pending =
                            (List<?>)
                                    client.call(
                                                    "Pending",
                                                    Map.of(
                                                            "project",
                                                            "default",
                                                            "repository",
                                                            "app"))
                                            .get("pending");
                    assertThat(((Map<?, ?>) pending.getFirst()).get("target"))
                            .as("where the waiting work goes")
                            .isEqualTo(
                                    Map.of(
                                            "kind",
                                            "CHECKOUT",
                                            "address",
                                            checkout.toString(),
                                            "branch",
                                            "porelo/writer"));

                    client.call("Approve", approval());
                });

        assertThat(git(checkout, "rev-parse", "porelo/writer")).isEqualTo(work);
        assertThat(git(checkout, "show", "porelo/writer:lib/ADDED")).isEqualTo("in the subtree");
        for (final Path elsewhere : List.of(origin, library)) {
            assertThat(git(elsewhere, "for-each-ref", "--format=%(refname)"))
                    .as("%s gets no push", elsewhere.getFileName())
                    .isEqualTo("refs/heads/main");
        }
    }

    // Harm: git moves the branch under the person's files, which then show as changed.
    @Test
    void aBranchCheckedOutThereIsRefusedByNameAndNothingIsWritten() throws Exception {
        git(checkout, "switch", "-q", "-c", "porelo/writer");
        final String before = git(checkout, "rev-parse", "HEAD");
        serving(
                client -> {
                    final ContractException refused =
                            catchThrowableOfType(
                                    ContractException.class,
                                    () -> client.call("Approve", approval()));
                    assertThat(refused).isNotNull();
                    assertThat(refused.error()).isEqualTo("BranchCheckedOut");
                    assertThat(refused.parameters())
                            .containsEntry("branch", "porelo/writer")
                            .containsEntry("checkout", checkout.toString());
                });

        assertThat(git(checkout, "rev-parse", "porelo/writer")).isEqualTo(before);
        assertThat(git(checkout, "status", "--porcelain")).isEmpty();
    }

    // Harm: the person is told their checkout is another repository, and looks for a fault there.
    @Test
    void aCommitTheGateDoesNotHoldIsAnsweredAsMovedWithTheOneThatWaits() throws Exception {
        final Project project = GateSupport.byName(context, DefaultProject.NAME);
        final Path mirror = GateSupport.mirror(context, project, project.repository("app"));
        new WorkTarget(WorkTarget.Kind.CHECKOUT, checkout.toString(), "porelo/writer")
                .writeForGate(mirror, "writer");
        new TaskBase("main", "CHECKOUT").writeForGate(mirror, "writer");
        final Map<String, Object> unknown = new java.util.HashMap<>(approval());
        unknown.put("commit", "0".repeat(40));

        serving(
                client -> {
                    final ContractException refused =
                            catchThrowableOfType(
                                    ContractException.class, () -> client.call("Approve", unknown));
                    assertThat(refused).isNotNull();
                    assertThat(refused.error())
                            .as("said: %s", refused.parameters())
                            .isEqualTo("MovedSinceReview");
                    assertThat(refused.parameters()).containsEntry("now", work);
                });

        assertThat(git(checkout, "for-each-ref", "--format=%(refname)", "refs/heads"))
                .isEqualTo("refs/heads/main");
    }

    // Harm: the person put another repository where the checkout was, and gets a stranger's branch.
    @Test
    void anotherRepositoryAtTheCheckoutsPlaceGetsNothingAndTheOwnOneStillDoes() throws Exception {
        final Project project = GateSupport.byName(context, DefaultProject.NAME);
        final Path mirror = GateSupport.mirror(context, project, project.repository("app"));
        new WorkTarget(WorkTarget.Kind.CHECKOUT, checkout.toString(), "porelo/writer")
                .writeForGate(mirror, "writer");
        new TaskBase("main", "CHECKOUT").writeForGate(mirror, "writer");
        final Path away = dir.resolve("away");
        Files.move(checkout, away);
        git(dir, "init", "-q", "-b", "main", checkout.toString());
        identity(checkout);
        git(checkout, "commit", "-q", "--allow-empty", "-m", "another project");

        serving(
                client ->
                        assertThat(
                                        catchThrowableOfType(
                                                ContractException.class,
                                                () -> client.call("Approve", approval())))
                                .isNotNull()
                                .extracting(refused -> String.valueOf(refused.parameters()))
                                .asString()
                                .contains("not the one this work was started from"));
        assertThat(git(checkout, "for-each-ref", "--format=%(refname)"))
                .isEqualTo("refs/heads/main");

        Files.move(checkout, dir.resolve("other"));
        Files.move(away, checkout);
        git(checkout, "commit", "-q", "--amend", "--allow-empty", "-m", "rewritten meanwhile");
        serving(client -> client.call("Approve", approval()));
        assertThat(git(checkout, "rev-parse", "porelo/writer")).isEqualTo(work);
    }

    @Test
    void theCheckBeforeAStartSaysWhereItsWorkGoesAlsoWhileSomethingIsMissing() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> answer =
                            client.call(
                                    "CanStart",
                                    Map.of(
                                            "project",
                                            "default",
                                            "repository",
                                            "app",
                                            "task",
                                            "next"));

                    assertThat(answer)
                            .as("no agent is installed here")
                            .containsEntry("ready", false);
                    assertThat(answer.get("target"))
                            .isEqualTo(
                                    Map.of(
                                            "kind",
                                            "CHECKOUT",
                                            "address",
                                            checkout.toString(),
                                            "branch",
                                            "porelo/next"));
                });
    }

    // Harm: a person is told another address than the one the work goes to, or an online start
    // that cannot be is made guarded.
    @Test
    void anOnlineStartIsAnsweredWithItsAddressAndRefusedWithItsReasonMakingNothing()
            throws Exception {
        final List<String> before = entries();
        serving(
                client -> {
                    final Map<String, Object> online =
                            client.call("CanStart", online("task", "next"));
                    assertThat(online.get("target"))
                            .isEqualTo(
                                    Map.of(
                                            "kind",
                                            "FORGE",
                                            "address",
                                            origin.toString(),
                                            "branch",
                                            "porelo/next"));
                    assertThat(online).doesNotContainEntry("outcome", "ONLINE_REFUSED");

                    for (final String option : List.of("noGate", "readOnly", "allRepositories")) {
                        final Map<String, Object> asked = online(option, true);
                        if ("allRepositories".equals(option)) {
                            asked.remove("repository");
                        }
                        refusedAlike(client, asked, "takes no --");
                    }
                    final Map<String, Object> elsewhere = online("project", "acme");
                    assertThat(client.call("Start", elsewhere))
                            .as("before the project is taken")
                            .containsEntry("reason", "online_refused");
                    git(checkout, "remote", "remove", "origin");
                    refusedAlike(client, online("task", "next"), "has no origin");
                    Files.writeString(
                            checkout.resolve(".porelo.yml"),
                            "project:\n  security_class: online\n");
                    refusedAlike(client, online("task", "next"), "--online");
                    final Map<String, Object> guarded = online("task", "next");
                    guarded.remove("online");
                    assertThat(client.call("CanStart", guarded))
                            .as("a class in a file is no guarded start's either")
                            .containsEntry("outcome", "ONLINE_REFUSED");
                });
        assertThat(entries()).as("nothing made").isEqualTo(before);
    }

    // Harm: the window offers a start whose comments nobody sends, or whose first push fails.
    @Test
    void anOnlineStartWithoutAKeyOrACredentialIsAnsweredWithTheLineThatHelps() throws Exception {
        final List<String> before = entries();
        run("ssh-add", "-q", "-D");
        run("ssh-keygen", "-q", "-t", "rsa", "-N", "", "-f", dir.resolve("old").toString());
        run("ssh-add", "-q", dir.resolve("old").toString());
        serving(
                client -> {
                    final Map<String, Object> check =
                            client.call("CanStart", online("task", "next"));
                    assertThat(check).containsEntry("outcome", "SIGNING_KEY_MISSING");
                    assertThat((List<?>) check.get("addKeyCommand"))
                            .hasSize(2)
                            .first()
                            .isEqualTo("ssh-add");
                    assertThat(String.valueOf(check.get("detail"))).contains("another kind");
                    assertThat(client.call("Start", online("task", "next")))
                            .containsEntry("reason", "certification_refused")
                            .containsEntry("exitCode", 65L);
                    final Map<String, Object> guarded = online("task", "next");
                    guarded.remove("online");
                    assertThat(client.call("CanStart", guarded))
                            .as("a guarded start needs no key")
                            .doesNotContainEntry("outcome", "SIGNING_KEY_MISSING");

                    run("ssh-add", "-q", key.toString());
                    git(checkout, "remote", "set-url", "origin", "https://forge.example/you/app");
                    final Map<String, Object> pushes =
                            client.call("CanStart", online("task", "next"));
                    assertThat(pushes).containsEntry("outcome", "FORGE_CREDENTIAL_MISSING");
                    assertThat((Map<?, ?>) pushes.get("missingForgeCredential"))
                            .extracting("need", "address")
                            .containsExactly("PUSH", "https://forge.example/");
                    assertThat(client.call("Start", online("task", "next")))
                            .containsEntry("reason", "credential_refused")
                            .containsEntry("exitCode", 69L);
                });
        assertThat(entries()).as("nothing made").isEqualTo(before);
    }

    private void run(final String... command) throws Exception {
        final ProcessBuilder made = new ProcessBuilder(command).inheritIO();
        made.environment().put("SSH_AUTH_SOCK", dir.resolve("a.sock").toString());
        assertThat(made.start().waitFor()).as("%s", List.of(command)).isZero();
    }

    // Harm: the start says no address, or takes the guarded entry of the checkout.
    @Test
    void anOnlineStartSaysItsAddressAndGoesOnOnAnEntryOfItsOwn() throws Exception {
        serving(
                client ->
                        assertThat(
                                        String.valueOf(
                                                client.call("Start", online("task", "next"))
                                                        .get("output")))
                                .contains("every push goes on to " + origin));

        assertThat(new DefaultProject(context).entries())
                .filteredOn(entry -> entry.upstream().equals(origin.toString()))
                .singleElement()
                .extracting(DefaultProject.Entry::checkout)
                .isEqualTo(checkout.toString());
    }

    // Harm: the window shows the person's branch, and the work lands on another one.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anOnlineStartLandsOnTheBranchTheCheckWasAnsweredWith(final boolean entered)
            throws Exception {
        git(checkout, "remote", "set-head", "origin", "main");
        git(checkout, "switch", "-q", "-c", "feature-x");
        git(checkout, "push", "-q", "origin", "feature-x");
        serving(
                client -> {
                    if (entered) {
                        client.call("Start", online("task", "before"));
                    }
                    for (final String from : List.of("", "feature-x", "main")) {
                        final Map<String, Object> asked = online("task", "next");
                        asked.put("dryRun", true);
                        if (!from.isEmpty()) {
                            asked.put("from", from);
                        }
                        final Map<String, Object> check = new java.util.LinkedHashMap<>(asked);
                        check.remove("dryRun");
                        final String lands = "main".equals(from) ? "porelo/next" : "feature-x";
                        assertThat((Map<?, ?>) client.call("CanStart", check).get("target"))
                                .as("the check, from '%s'", from)
                                .extracting("branch")
                                .isEqualTo(lands);
                        assertThat(String.valueOf(client.call("Start", asked).get("output")))
                                .as("the start, from '%s'", from)
                                .contains("branch         " + lands);
                    }
                });
    }

    private static Map<String, Object> online(final String member, final Object value) {
        final Map<String, Object> asked = new java.util.LinkedHashMap<>();
        asked.put("project", "default");
        asked.put("repository", "app");
        asked.put("online", true);
        asked.put(member, value);
        return asked;
    }

    private static void refusedAlike(
            final DaemonClient client, final Map<String, Object> asked, final String words)
            throws Exception {
        final Map<String, Object> check = client.call("CanStart", asked);
        assertThat(check).as("%s", asked).containsEntry("outcome", "ONLINE_REFUSED");
        assertThat(String.valueOf(check.get("detail"))).contains(words);
        final Map<String, Object> start = client.call("Start", asked);
        assertThat(start)
                .as("%s", asked)
                .containsEntry("reason", "online_refused")
                .containsEntry("container", "");
        assertThat(String.valueOf(start.get("output"))).contains(words);
    }

    private List<String> entries() {
        return new DefaultProject(context)
                .entries().stream().map(DefaultProject.Entry::name).toList();
    }

    private Path bare(final String name) throws IOException {
        final Path seed = dir.resolve("seed-" + name);
        git(dir, "init", "-q", "-b", "main", seed.toString());
        identity(seed);
        Files.writeString(seed.resolve("FILE"), name + "\n");
        git(seed, "add", "FILE");
        git(seed, "commit", "-q", "-m", "first");
        final Path made = dir.resolve(name);
        git(dir, "clone", "-q", "--bare", seed.toString(), made.toString());
        return made;
    }

    private static void identity(final Path repository) {
        git(repository, "config", "user.name", "T");
        git(repository, "config", "user.email", "t@example.org");
    }

    private static String git(final Path in, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git", "-C", in.toString()));
        all.addAll(List.of(arguments));
        return new ProcessCommandRunner()
                .runOrFail(Command.of(all).withEnvironment(ALONE))
                .standardOutput()
                .strip();
    }
}
