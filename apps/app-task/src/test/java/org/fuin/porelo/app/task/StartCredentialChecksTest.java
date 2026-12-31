package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests the decision of whether a start's credentials are ready, over a vault of its own. */
class StartCredentialChecksTest {

    private static final char[] PASSPHRASE = "test passphrase".toCharArray();

    @TempDir Path dir;

    private PoreloContext context;
    private Path projectFile;
    private final StringWriter text = new StringWriter();
    private final PrintWriter sink = new PrintWriter(text, true);

    @BeforeEach
    void setUp() throws IOException {
        context =
                new PoreloContext(
                                command -> new CommandResult(command, 0, "", ""),
                                new PoreloPaths(
                                        new XdgPaths(
                                                dir.resolve("c"),
                                                dir.resolve("d"),
                                                dir.resolve("s"),
                                                dir.resolve("r"),
                                                dir),
                                        dir.resolve("bin")),
                                args -> 0)
                        .asking(shown -> PASSPHRASE);
        projectFile = dir.resolve("project.yml");
        Files.writeString(
                projectFile,
                """
                project: {name: p, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                credentials: {forge: elsewhere}
                """);
        Files.writeString(
                Files.createDirectories(context.paths().xdg().data().resolve("destinations"))
                        .resolve("elsewhere.yaml"),
                """
                name: elsewhere
                label: Elsewhere
                upstream: https://elsewhere.example
                auth_header: Authorization
                """);
        Files.createDirectories(context.vault().path().getParent());
    }

    private void vaultHolding(final Map<String, VaultEntry> entries, final boolean open) {
        context.vault().write(entries, PASSPHRASE);
        if (open) {
            assertThat(context.openerAsking(false, sink)).as("the test vault is open").isPresent();
        }
    }

    private StartCredentialChecks checks() {
        final LaunchRequest request =
                LaunchRequest.builder()
                        .task("work")
                        .projectFile(projectFile)
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .mode(TaskMode.UNATTENDED)
                        .prompt("work")
                        .minutes(1)
                        .repository("p")
                        .build();
        return new StartCredentialChecks(
                context,
                org.fuin.porelo.app.account.RecordLending.of(context),
                () -> request,
                () -> {
                    throw new AssertionError("the agent's credential is not asked here");
                },
                () -> {
                    throw new AssertionError("the wiring is not asked here");
                },
                () -> Offer.NOBODY,
                Optional::empty,
                () -> false,
                project -> "porelo-p-work",
                agent -> List.of(),
                agent -> "");
    }

    private Project project() {
        return ProjectReader.plain().read(projectFile);
    }

    @Test
    void aMissingCredentialRefusesAnUnattendedStartAndNamesIt() {
        vaultHolding(Map.of("other", VaultEntry.of("fixture")), true);

        final StartCredentialChecks.Verdict verdict =
                checks().otherCredentialsRefusal(project(), TaskMode.UNATTENDED);

        assertThat(verdict.refused()).isNotNull();
        assertThat(verdict.refused().reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
        assertThat(verdict.refused().detail().getFirst())
                .startsWith("the project names credential 'forge', and ");
        assertThat(verdict.refused().detail().getLast()).startsWith("nothing was created; ");
        assertThat(verdict.credential()).as("a missing key is no locked vault").isNull();
    }

    @Test
    void aLockedVaultRefusesWithTheVaultReasonAndRecordsIt() {
        vaultHolding(Map.of("forge", VaultEntry.of("fixture")), false);

        final StartCredentialChecks.Verdict verdict =
                checks().otherCredentialsRefusal(project(), TaskMode.UNATTENDED);

        assertThat(verdict.refused()).isNotNull();
        assertThat(verdict.refused().reason()).isEqualTo(StartRefusal.VAULT_LOCKED);
        assertThat(verdict.credential())
                .isEqualTo(new TaskLaunch.CredentialRefusal("", true, null));
        assertThat(StartCredentialRefusals.reasonOf(verdict.credential()))
                .isEqualTo(StartRefusal.VAULT_LOCKED);
    }

    @Test
    void aStaleRecordedCredentialRefusesAStoppedTaskAsNeedingSignIn() throws IOException {
        vaultHolding(Map.of("unrelated", VaultEntry.of("fixture")), true);
        final TaskProfile profile =
                new TaskProfile(
                        TaskProfile.VERSION,
                        "agent-a",
                        TaskMode.AGENT,
                        null,
                        null,
                        "",
                        "deny",
                        null,
                        "provider-a",
                        null,
                        null,
                        0);
        final Path bare = dir.resolve("bare.yml");
        Files.writeString(
                bare,
                """
                project: {name: p, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                """);
        final Project plain = ProjectReader.plain().read(bare);

        final StartCredentialChecks.Verdict verdict =
                checks().recordedCredentialsRefusal(
                                profile, "porelo-p-work", plain, TaskMode.AGENT, sink);

        assertThat(verdict.refused()).isNotNull();
        assertThat(verdict.refused().reason()).isEqualTo(StartRefusal.SIGN_IN_NEEDED);
        assertThat(verdict.credential())
                .isEqualTo(new TaskLaunch.CredentialRefusal("agent-a", false, null));
        assertThat(verdict.refused().detail()).hasSize(2);
        assertThat(verdict.refused().detail().getLast()).startsWith("nothing was created; ");
    }

    /** Harm: a task that runs well is refused for what its project names since it was started. */
    @Test
    void aRunningTaskIsAskedForItsOwnModelCredentialAlone() throws IOException {
        vaultHolding(Map.of("unrelated", VaultEntry.of("fixture")), true);

        assertThat(checks().servingCredentialRefusal(served(null), "porelo-p-work", sink).refuses())
                .as("an agent that needs none, in a project that names a missing one")
                .isFalse();

        brokerOf("credential/provider-a-access-token");
        final StartResult.Refused refused =
                checks().servingCredentialRefusal(served("provider-a"), "porelo-p-work", sink)
                        .refused();

        assertThat(refused).isNotNull();
        assertThat(refused.reason()).isEqualTo(StartRefusal.SIGN_IN_NEEDED);
        assertThat(String.join(" ", refused.detail()))
                .contains("provider-a")
                .as("another kind is another record, which its broker never reads")
                .contains("'porelo vault put provider-a --type access-token'")
                .doesNotContain("forge", "task stop");
    }

    @Test
    void aLockedVaultRefusesARunningTaskAsLocked() throws IOException {
        vaultHolding(Map.of("unrelated", VaultEntry.of("fixture")), false);
        // As the daemon asks: nobody is there to type the passphrase.
        context = context.asking(org.fuin.porelo.app.account.VaultPrompt.NOBODY);
        brokerOf("credential/provider-a-oauth");

        final StartCredentialChecks.Verdict verdict =
                checks().servingCredentialRefusal(served("provider-a"), "porelo-p-work", sink);

        assertThat(verdict.refused()).isNotNull();
        assertThat(verdict.refused().reason()).isEqualTo(StartRefusal.VAULT_LOCKED);
        assertThat(verdict.credential())
                .isEqualTo(new TaskLaunch.CredentialRefusal("agent-a", true, null));
    }

    private void brokerOf(final String credential) throws IOException {
        new org.fuin.porelo.app.taskstate.TaskHelpers(
                        List.of(
                                new org.fuin.porelo.app.taskstate.TaskHelpers.Helper(
                                        "vault",
                                        List.of(
                                                "porelo",
                                                "vault",
                                                "serve",
                                                "--credential",
                                                credential),
                                        Map.of(),
                                        org.fuin.porelo.app.taskstate.TaskHelpers.BEFORE)))
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().containerState("porelo-p-work")));
    }

    private static TaskProfile served(final @org.jspecify.annotations.Nullable String provider) {
        return new TaskProfile(
                TaskProfile.VERSION,
                "agent-a",
                TaskMode.UNATTENDED,
                null,
                null,
                "",
                "deny",
                null,
                provider,
                null,
                null,
                0);
    }

    @Test
    void anUngrantedAuthorizationRefusesAnUnattendedStartUntilAPersonGrantsIt() {
        vaultHolding(Map.of("forge", new VaultEntry("fixture", "oauth-device")), true);
        final StartCredentialChecks checks = checks();

        assertThat(checks.ungrantedAuthorization("forge")).isTrue();
        assertThat(checks.authorizationStored("forge")).isFalse();
        assertThat(checks.authorizationMissing("forge")).isTrue();
        final StartCredentialChecks.Verdict verdict =
                checks.otherCredentialsRefusal(project(), TaskMode.UNATTENDED);

        assertThat(verdict.refused()).isNotNull();
        assertThat(verdict.refused().reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
        assertThat(verdict.refused().detail().getFirst())
                .isEqualTo(
                        "credential 'forge': nobody has granted it yet; a person authorizes it"
                                + " once with 'porelo vault authorize forge'");
        assertThat(checks.otherCredentialsPresent(project())).isFalse();
    }

    @Test
    void aGrantedAuthorizationLetsTheStartThrough() {
        vaultHolding(
                Map.of(
                        "forge",
                        new VaultEntry("fixture", "oauth-device"),
                        TaskSecrets.GRANT_PREFIX + "forge",
                        VaultEntry.of("fixture")),
                true);
        final StartCredentialChecks checks = checks();

        assertThat(checks.authorizationMissing("forge")).isFalse();
        assertThat(checks.otherCredentialsRefusal(project(), TaskMode.UNATTENDED).refuses())
                .isFalse();
        assertThat(checks.otherCredentialsPresent(project())).isTrue();
    }

    @Test
    void aShellTaskIsNeverRefusedForWantOfACredential() {
        vaultHolding(Map.of(), true);

        assertThat(checks().otherCredentialsRefusal(project(), TaskMode.SHELL).refuses()).isFalse();
    }

    @Test
    void theExitCodeIsTheRefusalsOwnOrTheDefault() {
        assertThat(StartCredentialRefusals.codeOf(null)).isEqualTo(69);
        assertThat(StartCredentialRefusals.codeOf(StartRefusal.WRONG_USE))
                .isEqualTo(StartRefusal.WRONG_USE.exitCode());
    }
}
