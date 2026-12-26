package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.VaultPrompt;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.CredentialSeams;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/** Holds the watch and the manual query to the same credential and target. */
class BuildTargetTest {
    private static final String UPSTREAM = "https://forge.example/acme/code.git";
    private static final String API = "https://forge.example/api";
    private PoreloContext context;
    private final String token = java.util.UUID.randomUUID().toString();

    @BeforeEach
    void prepare() throws Exception {
        final Path directory = Files.createTempDirectory(Path.of("target"), "bt-").toAbsolutePath();
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> directory.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> directory.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> directory.resolve("run").toString();
                                    default -> null;
                                },
                        directory);
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, directory.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .asking(prompt -> "test passphrase".toCharArray());
        store(token, "wrong-entry");
    }

    private static final String ADDRESS = "https://forge.example/";

    private static Credential record(final String id, final String address) {
        return new Credential(
                id,
                new Credential.Instance("test-forge", address, null),
                null,
                NeedCredentials.PERSON,
                null,
                "token",
                Map.of(),
                Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                false);
    }

    /** The person's credential for the instance, and another for an instance nothing asks. */
    private void store(final String selected, final String other) throws Exception {
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        final Credential chosen = record("selected", ADDRESS);
        final Credential elsewhere = record("other", "https://other.example/");
        CredentialSeams.recordOnly(declarations, chosen);
        CredentialSeams.recordOnly(declarations, elsewhere);
        context.vault()
                .write(
                        Map.of(
                                chosen.vaultName(),
                                CredentialSecrets.bind(chosen, selected),
                                elsewhere.vaultName(),
                                CredentialSecrets.bind(elsewhere, other)),
                        "test passphrase".toCharArray());
    }

    private static Builds builds(final String address) {
        return new Builds("test-forge", address, API, Builds.FAILURE, null);
    }

    /** The task's container, whose own forge token a host made at its start. */
    private static final String CONTAINER = "porelo-p_task";

    private Target watchTarget(String... more) throws Throwable {
        return asked("target", more);
    }

    private Target pullRequestTarget(String... more) throws Throwable {
        return asked("pullRequestTarget", more);
    }

    private Target asked(String which, String... more) throws Throwable {
        final TaskWatchBuildsCommand watch = new TaskWatchBuildsCommand();
        watch.setContext(context);
        final java.util.List<String> arguments =
                new java.util.ArrayList<>(
                        java.util.List.of(
                                CONTAINER,
                                "--branch=main",
                                "--upstream=" + UPSTREAM,
                                "--api=" + API,
                                "--forge=test-forge",
                                "--address=" + ADDRESS));
        arguments.addAll(java.util.List.of(more));
        new CommandLine(watch).parseArgs(arguments.toArray(String[]::new));
        final var method = TaskWatchBuildsCommand.class.getDeclaredMethod(which);
        method.setAccessible(true);
        try {
            return (Target) method.invoke(watch);
        } catch (InvocationTargetException ex) {
            throw ex.getCause();
        }
    }

    @Test
    void theWatchAndTheQueryReadExactlyTheCredentialTheNeedPicksForEachQuestion() throws Throwable {
        // Sharing target construction must not change the repository, API or credential a watch
        // uses.
        try {
            context.openIfShut(true, true, new PrintWriter(new StringWriter()));
            final Target watched = watchTarget();
            assertThat(watched)
                    .as("watch and query ask the same target")
                    .isEqualTo(BuildTarget.of(context, UPSTREAM, API, builds(ADDRESS)));
            assertThat(watched.upstream()).as("the upstream is preserved").isEqualTo(UPSTREAM);
            assertThat(watched.api()).as("the configured API is preserved").isEqualTo(API);
            assertThat(watched.token().equals(token))
                    .as("only the credential that answers the need was read")
                    .isTrue();
            store("replacement-entry", "wrong-entry");
            assertThat(watchTarget().token().equals("replacement-entry"))
                    .as("a later question reads the replacement")
                    .isTrue();
        } finally {
            new KernelKeyring(context.paths().vault().vaultKeyringKey()).forget();
        }
    }

    @Test
    void aShutVaultKeepsTheWatchWaitingForAnUnlock() {
        // Extracting the target must not turn an unavailable vault into an empty forge credential.
        context = context.asking(VaultPrompt.NOBODY);
        assertThatThrownBy(this::watchTarget)
                .as("the watch retries later")
                .isInstanceOf(BuildWatch.NotNow.class)
                .hasMessageContaining("vault is shut");
    }

    @Test
    void aCredentialWithoutItsValueKeepsTheWatchWaitingAndNamesTheNeedAndTheCredential() {
        // A watch must not fall back to another credential when the value of its own is gone.
        try {
            context.openIfShut(true, true, new PrintWriter(new StringWriter()));
            context.vault()
                    .write(
                            Map.of("credential/other", VaultEntry.of("wrong-entry")),
                            "test passphrase".toCharArray());
            assertThatThrownBy(this::watchTarget)
                    .as("the watch names what is needed, the credential and the command")
                    .isInstanceOf(BuildWatch.NotNow.class)
                    .hasMessageContaining("build: read-status")
                    .hasMessageContaining("test-forge@" + ADDRESS)
                    .hasMessageContaining("person")
                    .hasMessageContaining("credential 'selected'")
                    .hasMessageContaining("porelo credentials declare --id selected");
        } finally {
            new KernelKeyring(context.paths().vault().vaultKeyringKey()).forget();
        }
    }

    // Harm: a project that names its own machine's forge as localhost is told its reader is broken.
    @Test
    void anApiNoTokenIsLentToIsRefusedByNameBeforeTheVaultIsAsked() {
        final Builds builds =
                new Builds(
                        "test-forge",
                        "http://localhost:3000/",
                        "http://localhost:3000/api/v1/",
                        Builds.FAILURE,
                        null);

        assertThatThrownBy(() -> BuildTarget.of(context, UPSTREAM, builds.api(), builds))
                .isInstanceOf(org.fuin.porelo.core.project.ProjectException.class)
                .hasMessageContaining("'builds.api' is http://localhost:3000/api/v1/")
                .hasMessageContaining("http://127.0.0.1:<port>/");
    }

    @Test
    void noCredentialForTheInstanceKeepsTheWatchWaitingAndNamesTheNeed() {
        try {
            context.openIfShut(true, true, new PrintWriter(new StringWriter()));
            assertThatThrownBy(
                            () ->
                                    BuildTarget.of(
                                            context,
                                            UPSTREAM,
                                            "",
                                            new Builds(
                                                    "test-forge",
                                                    "https://unknown.example/",
                                                    "",
                                                    Builds.FAILURE,
                                                    null)))
                    .isInstanceOf(BuildWatch.NotNow.class)
                    .hasMessageContaining("test-forge@https://unknown.example/")
                    .hasMessageContaining("build: read-status")
                    .hasMessageContaining("porelo credentials declare")
                    .hasMessageNotContaining("porelo vault put");
        } finally {
            new KernelKeyring(context.paths().vault().vaultKeyringKey()).forget();
        }
    }

    @Test
    void aMissingCredentialAtTheHostsOwnForgeIsMadeWithTheHostsCommandAndNoOldName()
            throws Exception {
        // 'porelo vault put' stores no token the host's forge gives: the person's token at the
        // host's own forge is made with the host's command, and any other credential is declared.
        final Path program = context.paths().hostProgram();
        Files.createDirectories(program.getParent());
        Files.writeString(program, "");
        Files.createDirectories(context.paths().hostDirectory());
        Files.writeString(
                context.paths().hostDirectory().resolve("forge.conf"),
                "name=forge.example\naccount=f\nadapter=forgejo\ngit_port=3001\n");
        final Builds own =
                new Builds("forgejo", "http://127.0.0.1:3001/", "", Builds.FAILURE, null);
        try {
            context.openIfShut(true, true, new PrintWriter(new StringWriter()));
            assertThatThrownBy(
                            () ->
                                    BuildTarget.of(
                                            context,
                                            UPSTREAM,
                                            "",
                                            own,
                                            path ->
                                                    Map.of(
                                                            "uid",
                                                            0,
                                                            "mode",
                                                            Files.isDirectory(path)
                                                                    ? 0040755
                                                                    : 0100644)))
                    .as("the watch names the host's command for the person's token at its forge")
                    .isInstanceOf(BuildWatch.NotNow.class)
                    .hasMessageContaining("forgejo@http://127.0.0.1:3001/")
                    .hasMessageContaining("porelo host forge-token")
                    .hasMessageNotContaining("porelo credentials declare")
                    .hasMessageNotContaining(".person");
        } finally {
            new KernelKeyring(context.paths().vault().vaultKeyringKey()).forget();
        }
    }

    @Test
    void aHostsPullRequestIsOpenedWithTheTasksOwnTokenAndItsBuildsReadWithThePersonsCredential()
            throws Throwable {
        // On a host the builds credential is the person's own token: a pull request opened with it
        // names the person as its author, who then cannot approve it.
        TaskIdentityFixture.record(context.paths(), CONTAINER, "p", "task", "a".repeat(64));
        try {
            context.openIfShut(true, true, new PrintWriter(new StringWriter()));
            final Credential chosen = record("selected", ADDRESS);
            context.vault()
                    .write(
                            Map.of(
                                    chosen.vaultName(),
                                    CredentialSecrets.bind(chosen, token),
                                    TaskSecrets.PREFIX + CONTAINER + "/forge-token",
                                    VaultEntry.of("task-made")),
                            "test passphrase".toCharArray());
            assertThat(pullRequestTarget("--from-host").token().equals("task-made"))
                    .as("the task's own token opens its pull request")
                    .isTrue();
            assertThat(watchTarget("--from-host").token().equals(token))
                    .as("the builds are still read with the person's credential")
                    .isTrue();
        } finally {
            new KernelKeyring(context.paths().vault().vaultKeyringKey()).forget();
        }
    }

    @Test
    void aHostsPullRequestWithoutTheTasksTokenIsNotOpenedWithThePersons() throws Throwable {
        // A task token not kept - a vault shut at the start, an uncertified start the host gave
        // none - must never fall back to the person's token.
        TaskIdentityFixture.record(context.paths(), CONTAINER, "p", "task", "a".repeat(64));
        try {
            context.openIfShut(true, true, new PrintWriter(new StringWriter()));
            assertThatThrownBy(() -> pullRequestTarget("--from-host"))
                    .as("no pull request is opened as the person")
                    .isInstanceOf(BuildWatch.NotNow.class)
                    .hasMessageContaining("task's own forge token")
                    .hasMessageContaining("never with the person's");
        } finally {
            new KernelKeyring(context.paths().vault().vaultKeyringKey()).forget();
        }
    }

    @Test
    void openingUsesTheReviewCredentialInsteadOfTheBuildEntry() throws Throwable {
        final var picked =
                new org.fuin.porelo.core.credential.Credential(
                        "review-only",
                        new org.fuin.porelo.core.credential.Credential.Instance(
                                "test-forge", "https://forge.example/", null),
                        null,
                        NeedCredentials.PERSON,
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        org.fuin.porelo.core.credential.Credential.Source.VAULT,
                        null,
                        null,
                        false);
        CredentialSeams.recordOnly(new CredentialDeclarations(context), picked);
        final Path executable =
                org.fuin.porelo.testing.Adapters.file(
                        context.paths().xdg().data().resolve("adapters"), "test-forge");
        final var described =
                org.fuin.porelo.wire.adapter.AdapterDescription.of(
                        "test-forge",
                        java.util.List.of(),
                        org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                org.fuin.porelo.build.api.ForgeContracts.REVIEW,
                                java.util.List.of("token"),
                                "read",
                                "open"));
        Files.writeString(
                executable,
                "#!/bin/sh\ncat <<'DESCRIPTION'\n"
                        + org.fuin.porelo.contracts.base.Json.write(described.asMap())
                        + "\nDESCRIPTION\n");
        Files.setPosixFilePermissions(
                executable, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        try {
            context.vault()
                    .write(
                            Map.of(
                                    "selected",
                                    VaultEntry.of(token),
                                    picked.vaultName(),
                                    CredentialSecrets.bind(picked, "review-only-value")),
                            "test passphrase".toCharArray());
            context.openIfShut(true, true, new PrintWriter(new StringWriter()));
            final Target at =
                    BuildTarget.pullRequest(
                            context,
                            UPSTREAM,
                            new org.fuin.porelo.core.project.ServiceInstance(
                                    "test-forge", "https://forge.example/", picked.id()));
            assertThat(at.token().equals("review-only-value"))
                    .as("only the review credential is lent")
                    .isTrue();
            assertThat(at.upstream())
                    .as("the review path stays at its instance")
                    .isEqualTo("https://forge.example/acme/code");
            assertThat(at.api())
                    .as("the token goes to the instance's own API, never the forge's public one")
                    .isEqualTo("https://forge.example/")
                    .isNotEmpty()
                    .isNotEqualTo(API);
        } finally {
            new KernelKeyring(context.paths().vault().vaultKeyringKey()).forget();
        }
    }

    @Test
    void anUnresolvedReviewInstanceStopsOnlyOpeningInsteadOfTheBuildWatcher() {
        assertThatThrownBy(() -> BuildTarget.reviewInstance(context, UPSTREAM, "unrecorded-task"))
                .as("the build watcher handles this refusal and continues reporting builds")
                .isInstanceOf(BuildWatch.NotNow.class);
    }

    @Test
    void aMissingReviewCredentialNeverBorrowsTheBuildEntry() {
        assertThatThrownBy(
                        () ->
                                BuildTarget.pullRequest(
                                        context,
                                        UPSTREAM,
                                        new org.fuin.porelo.core.project.ServiceInstance(
                                                "test-forge",
                                                "https://forge.example/",
                                                "review-only")))
                .as("a builds entry cannot authorize a review")
                .isInstanceOf(BuildWatch.NotNow.class)
                .hasMessageContaining("review: open");
    }

    @Test
    void aHostsPullRequestWaitsForAShutVaultRatherThanOpeningAsThePerson() {
        context = context.asking(VaultPrompt.NOBODY);
        assertThatThrownBy(() -> pullRequestTarget("--from-host"))
                .as("asked again once the vault is unlocked")
                .isInstanceOf(BuildWatch.NotNow.class)
                .hasMessageContaining("vault is shut")
                .hasMessageContaining("task's own forge token");
    }

    @Test
    void theCheckoutsOwnBuildsAreReadWithACredentialForThePartItLiesIn() throws Throwable {
        // Asked at the whole instance, the credential that pushed the work never read its builds.
        final Credential part =
                new Credential(
                        "part",
                        new Credential.Instance("test-forge", ADDRESS, "acme"),
                        null,
                        NeedCredentials.PERSON,
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        false);
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        declarations.forget("selected");
        CredentialSeams.recordOnly(declarations, part);
        context.vault()
                .write(
                        Map.of(part.vaultName(), CredentialSecrets.bind(part, token)),
                        "test passphrase".toCharArray());
        try {
            context.openIfShut(true, true, new PrintWriter(new StringWriter()));

            assertThat(watchTarget().token()).isEqualTo(token);
        } finally {
            new KernelKeyring(context.paths().vault().vaultKeyringKey()).forget();
        }
    }
}
