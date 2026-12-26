package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.SshPolicyFixture;
import org.fuin.porelo.app.TestCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.OldForgeEntries;
import org.fuin.porelo.app.model.VaultGitCredentials;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link FollowCredential}: what git is given to reach a destination. */
class FollowCredentialTest {

    // A fetch must not accept another trust source or split the pin into relative file names.
    @Test
    void aFetchIsolatesSshTrustAndKeepsThePinPathWhole(@TempDir Path dir) throws Exception {
        final PoreloContext machine = context(dir.resolve("my  state"));
        final String effective =
                SshPolicyFixture.effectiveShell(
                        dir, HostKeys.sshCommand(machine.paths().xdg(), null));

        SshPolicyFixture.assertIsolated(effective);
        assertThat(effective.lines().filter(line -> line.startsWith("userknownhostsfile ")))
                .containsExactly(
                        "userknownhostsfile " + HostKeys.knownHostsFile(machine.paths().xdg()));
    }

    @Test
    void anAgentDeclarationNamesOnlyTheChosenPublicKey(@TempDir Path dir) throws Exception {
        // Prevent a configured identity from silently authenticating as another account.
        final String publicKey =
                "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA chosen";
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(
                                XdgPaths.of(
                                        name ->
                                                "XDG_RUNTIME_DIR".equals(name)
                                                        ? dir.resolve("run").toString()
                                                        : null,
                                        dir),
                                dir.resolve("bin")),
                        args -> 0);
        try (FollowCredential lent =
                FollowCredential.open(
                        context,
                        "git@forge.example:team/repo.git",
                        "test",
                        "git",
                        TestCredentials.of(
                                publicKey,
                                "ssh-key",
                                "ssh://forge.example/team/repo.git",
                                null,
                                "git",
                                Credential.Source.AGENT))) {
            final String command = lent.environment().get("GIT_SSH_COMMAND");
            assertThat(command)
                    .as("only the chosen identity may authenticate")
                    .contains("IdentitiesOnly=yes", "-F /dev/null", " -i ");
            final var arguments = new java.util.ArrayList<>(java.util.List.of("ssh", "-G"));
            arguments.addAll(lent.identityArguments());
            arguments.add("forge.example");
            final Process ssh = new ProcessBuilder(arguments).start();
            final String configured =
                    new String(
                            ssh.getInputStream().readAllBytes(),
                            java.nio.charset.StandardCharsets.UTF_8);
            assertThat(ssh.waitFor())
                    .as("OpenSSH can read the selected public identity without connecting")
                    .isZero();
            assertThat(configured.lines().filter(line -> line.startsWith("identityfile ")).toList())
                    .as("OpenSSH has exactly one identity to offer")
                    .hasSize(1);
            assertThat(configured)
                    .as("OpenSSH refuses other agent identities")
                    .contains("identitiesonly yes");
        }
    }

    @Test
    void anUndeclaredSshForwardCannotChooseAnAccountsKey(@TempDir Path dir) {
        // A forward must not publish work through an unrelated implicit identity.
        final FakeCommandRunner runner =
                new FakeCommandRunner()
                        .answering("for-each-ref", "refs/porelo/incoming/work\n")
                        .answering("rev-parse", "a".repeat(40));
        final org.fuin.porelo.gate.GitGate gate =
                new org.fuin.porelo.gate.GitGate(
                                runner,
                                dir.resolve("mirror"),
                                org.fuin.porelo.gate.GateMode.GATEKEEPING,
                                "git@forge.example:team/repo.git")
                        .using(new VaultGitCredentials(context(dir), "test"));
        assertThat(
                        org.assertj.core.api.Assertions.catchThrowable(
                                () -> gate.approve("work", "main", "a".repeat(40))))
                .as("an undeclared forwarding identity fails before git runs")
                .isInstanceOf(org.fuin.porelo.gate.GateException.class);
    }

    @Test
    void aGitLeaseMovesAnOldTokenAndReportsWhenItsHelperCannotOpenTheVault(@TempDir Path dir) {
        final char[] passphrase = "test-passphrase".toCharArray();
        final String value = "old-token-for-the-unit-test";
        // Not done at the opening below, and looked at again at once: the lease's opening moves.
        final java.util.concurrent.atomic.AtomicBoolean armed =
                new java.util.concurrent.atomic.AtomicBoolean();
        final PoreloContext context =
                new org.fuin.porelo.app.base.VaultSession(
                                (machine, opener) ->
                                        armed.get()
                                                && OldForgeEntries.hook().opened(machine, opener),
                                java.time.Duration.ZERO,
                                System::nanoTime)
                        .heldBy(context(dir))
                        .asking(prompt -> passphrase.clone());
        context.vault()
                .write(
                        java.util.Map.of(
                                "git.token.forge.example.org",
                                org.fuin.porelo.vault.VaultEntry.of(value)),
                        passphrase);
        context.requireOpener();
        armed.set(true);

        try (FollowCredential lent =
                FollowCredential.open(context, "https://forge.example.org/acme/p.git", "test")) {
            assertThat(lent.vaultShut())
                    .as("the moved credential exists, but git cannot use this process's passphrase")
                    .isTrue();
            assertThat(lent.lent()).isFalse();
            assertThat(context.credentialRegistry().all())
                    .singleElement()
                    .satisfies(
                            record ->
                                    assertThat(context.vault().read(passphrase))
                                            .containsOnlyKeys(record.vaultName()));
        }
    }

    private PoreloContext context(final Path dir) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                "XDG_STATE_HOME".equals(name)
                                        ? dir.resolve("state").toString()
                                        : null,
                        dir);
        return new PoreloContext(
                new FakeCommandRunner(), new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
    }

    @Test
    void twoLendsForOneLabelNeverShareASocket(@TempDir Path dir) {

        // Each lend removed whatever lay at git-<label>.sock before it served its key there, so a
        // follow by the daemon and one at the command line at the same moment took each other's
        // socket away, and one fetch failed.
        final PoreloContext context = context(dir);

        final Path first =
                FollowCredential.socketFor(
                        context, "a-project-with-a-long-name-and-its-repository");
        final Path second =
                FollowCredential.socketFor(
                        context, "a-project-with-a-long-name-and-its-repository");

        assertThat(first).isNotEqualTo(second);
        assertThat(first.getParent()).isEqualTo(second.getParent());
        assertThat(first.toString().length()).as("a unix socket's path").isLessThan(108);
    }

    @Test
    void anSshDestinationWithNothingLentStillGetsTheMachinesHostKeyPolicy(@TempDir Path dir) {

        // The developer's own agent key reaches the origin, so nothing is lent - and ssh, given no
        // policy, checked the host against the user's own known hosts and refused one this machine
        // had vouched for.
        try (FollowCredential lent =
                FollowCredential.open(
                        context(dir), "ssh://dev@forge.example/team/repo.git", "test")) {
            assertThat(lent.environment().get("GIT_SSH_COMMAND"))
                    .contains("StrictHostKeyChecking=yes")
                    .contains(
                            "UserKnownHostsFile=\""
                                    + dir.resolve("state/porelo/known_hosts")
                                    + "\"");
            // A policy is not a credential: what failed is still answered as nothing stored for it.
            assertThat(lent.lent()).isFalse();
        }
    }

    @Test
    void anSshDestinationIsReachedWithTheAgentThatIsThereNow(@TempDir Path dir) {
        // Harm: git keeps the agent this process was started with, and an agent started later signs
        // nothing in although the person was told that it is found.
        final PoreloContext context =
                context(dir)
                        .withEnvironment(
                                name -> "SSH_AUTH_SOCK".equals(name) ? "/run/later/agent" : null);
        try (FollowCredential none =
                        FollowCredential.open(
                                context, "ssh://dev@forge.example/team/repo.git", "test");
                FollowCredential agents =
                        FollowCredential.open(
                                context,
                                "git@forge.example:team/repo.git",
                                "test",
                                "git",
                                TestCredentials.of(
                                        "",
                                        "ssh-key",
                                        "ssh://forge.example/team/repo.git",
                                        null,
                                        "git",
                                        Credential.Source.AGENT));
                FollowCredential https =
                        FollowCredential.open(
                                context, "https://forge.example/team/repo.git", "test")) {
            assertThat(none.environment()).containsEntry("SSH_AUTH_SOCK", "/run/later/agent");
            assertThat(none.lent()).isFalse();
            assertThat(agents.environment()).containsEntry("SSH_AUTH_SOCK", "/run/later/agent");
            assertThat(https.environment()).doesNotContainKey("SSH_AUTH_SOCK");
        }
    }

    @Test
    void aDestinationThatIsNotSshIsGivenNoSshPolicy(@TempDir Path dir) {

        try (FollowCredential lent =
                FollowCredential.open(context(dir), "/srv/git/repo.git", "test")) {
            assertThat(lent.environment()).doesNotContainKey("GIT_SSH_COMMAND");
        }
    }

    private static boolean traced(
            final PoreloContext context,
            final String url,
            final String kind,
            final String login,
            final Credential.Source source,
            final String location) {
        final Credential declared = TestCredentials.of(location, kind, url, login, "git", source);
        try (FollowCredential lent = FollowCredential.open(context, url, "test", "git", declared)) {
            assertThat(lent.lent()).as("%s %s", source, kind).isTrue();
            return lent.traced();
        }
    }

    // Harm: a check keeps what a key brought that is gone from the agent, the file or the variable.
    @Test
    void onlyAnAccessWhoseChangeShowsHereIsTraced(@TempDir Path dir) throws Exception {
        final String https = "https://forge.example/team/repo.git";
        final Path file = Files.writeString(dir.resolve("token"), "marker");
        final PoreloContext context =
                context(dir).withEnvironment(name -> name.equals("TOKEN") ? "marker" : null);

        assertThat(traced(context, https, "token", "u", Credential.Source.FILE, file.toString()))
                .isFalse();
        assertThat(traced(context, https, "token", "u", Credential.Source.ENVIRONMENT, "TOKEN"))
                .isFalse();
        assertThat(
                        traced(
                                context,
                                "ssh://git@forge.example/team/repo.git",
                                "ssh-key",
                                null,
                                Credential.Source.AGENT,
                                ""))
                .isFalse();
        try (FollowCredential nothing =
                        FollowCredential.open(
                                context, "ssh://git@forge.example/team/repo.git", "test");
                FollowCredential open = FollowCredential.open(context, https, "test")) {
            assertThat(nothing.traced()).as("ssh, with the person's own keys").isFalse();
            assertThat(open.traced()).as("https, with nothing declared").isTrue();
        }
    }

    @Test
    void aKeyOfTheVaultIsTraced(@TempDir Path dir) {
        final char[] passphrase = "test-passphrase".toCharArray();
        final PoreloContext context = context(dir).asking(prompt -> passphrase.clone());
        final Credential declared =
                TestCredentials.of(
                        "forge",
                        "ssh-key",
                        "ssh://git@forge.example/team/repo.git",
                        null,
                        "git",
                        Credential.Source.VAULT);
        context.vault()
                .write(
                        java.util.Map.of(
                                declared.vaultName(),
                                org.fuin.porelo.app.account.CredentialSecrets.bind(
                                        declared,
                                        java.util.Base64.getEncoder()
                                                .encodeToString(new byte[32]))),
                        passphrase);
        context.requireOpener();

        try (FollowCredential lent =
                FollowCredential.open(
                        context, "ssh://git@forge.example/team/repo.git", "t", "git", declared)) {
            assertThat(lent.lent()).isTrue();
            assertThat(lent.traced()).isTrue();
        }
    }
}
