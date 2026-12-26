package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.account.CredentialReadiness;
import org.fuin.porelo.app.account.CredentialWords;
import org.fuin.porelo.app.account.ForgeIdentity;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Asking what a declaration would do, before anything is written.
 *
 * <p>The last step of a wizard: somebody is about to rely on this, and every refusal the real thing
 * gives has to come out here instead - or the check is worse than none, because it grants
 * confidence it has not earned.
 */
class CredentialDryRunTest {

    private PoreloContext context(final Path dir) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                new FakeCommandRunner(), new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
    }

    @Test
    void refusesWhatTheRealThingWouldAndWritesNothing(@TempDir final Path dir) {

        final PoreloContext context = context(dir);
        final CredentialDeclarations declarations = new CredentialDeclarations(context);

        final CredentialReadiness.Check would =
                declarations.wouldDeclare(
                        TestCredentials.of(
                                "k",
                                "ssh-key",
                                "https://forge.example/acme/",
                                null,
                                "git",
                                Credential.Source.FILE));

        assertThat(would.detail()).contains("HTTPS needs a token or basic");
        // Nothing written: the file is the record, and a check that recorded what it was asked
        // about would be the very thing it exists to avoid.
        assertThat(context.credentialRegistry().all()).isEmpty();
    }

    @Test
    void saysAValueIsMissingBeforeAnybodyReliesOnIt(@TempDir final Path dir) {

        // With a vault that exists and is open: the value simply is not in it. That is a different
        // answer from having no vault at all, which the test below measures - and telling them
        // apart is the point of both.
        final PoreloContext base = context(dir);
        final PoreloContext context =
                new PoreloContext(
                        base.runner(),
                        base.paths(),
                        base.exec(),
                        base.environment(),
                        false,
                        prompt -> "a-passphrase".toCharArray());
        context.vault().write(java.util.Map.of(), "a-passphrase".toCharArray());
        try {
            assertThat(
                            context.openerAsking(
                                    false, new java.io.PrintWriter(new java.io.StringWriter())))
                    .as("the fixture is open before asking whether an entry is missing")
                    .isPresent();
            final CredentialReadiness.Check would =
                    new CredentialDeclarations(context)
                            .wouldDeclare(
                                    TestCredentials.of(
                                            "forge-token",
                                            "token",
                                            "https://forge.example/acme/",
                                            null,
                                            "git",
                                            Credential.Source.VAULT));

            assertThat(would.outcome()).isEqualTo(CredentialReadiness.Outcome.MISSING_VALUE);
            // The command a person runs to store it: the secret alone on its standard input.
            assertThat(would.storeCommand())
                    .isEqualTo(
                            "porelo credentials declare --id forge-token --instance"
                                    + " git@https://forge.example/acme/ --holder PERSON --kind"
                                    + " token --service git --json");
        } finally {
            context.forgetTyped();
        }
    }

    @Test
    void takesTheValueFromTheMachinesOwnFileWhenToldWhereItIs(@TempDir final Path dir)
            throws IOException {

        // What makes "use the key that is already here" one command a client runs unchanged: the
        // name exists only once somebody has said what the key is for, which is here.
        final Path key = dir.resolve("id_ed25519");
        Files.writeString(key, "-----BEGIN OPENSSH PRIVATE KEY-----\n", StandardCharsets.UTF_8);

        final Credential declared =
                TestCredentials.of(
                        "forge-key",
                        "ssh-key",
                        "ssh://forge.example",
                        null,
                        "git",
                        Credential.Source.VAULT);

        assertThat(CredentialWords.storeCommandFor(CredentialWords.named(declared), key.toString()))
                .isEqualTo(
                        "porelo credentials declare --id forge-key --instance"
                                + " git@ssh://forge.example/ --holder PERSON --kind ssh-key"
                                + " --service git --from-file "
                                + key
                                + " --json");
        // And without it, the form whose secret is piped in on standard input.
        assertThat(CredentialWords.storeCommandFor(CredentialWords.named(declared)))
                .doesNotContain("--from-file")
                .endsWith("--kind ssh-key --service git --json");
    }

    @Test
    void readsAUsernameFromAVariableWhenItNamesOne() {

        // One field, one rule. A username is not a secret, but on a CI runner it arrives the same
        // way the token does, and a second field for it would be one more thing to keep in step.
        assertThat(ForgeIdentity.userIn("git@forge.example:acme/x.git")).isEqualTo("git");
        assertThat(ForgeIdentity.userIn("ssh://forge.example/acme/x.git")).isNull();
        assertThat(ForgeIdentity.userIn("https://someone@forge.example/x.git"))
                .isEqualTo("someone");
    }

    @Test
    void tellsNoVaultApartFromAValueThatWasNeverStored(@TempDir final Path dir) {

        // Two different things to do first. A wizard told MISSING_VALUE sends somebody to 'vault
        // put', which fails at its last step on a machine that has no vault at all. Found on an
        // account that had never made one.
        final CredentialReadiness.Check would =
                new CredentialDeclarations(context(dir))
                        .wouldDeclare(
                                TestCredentials.of(
                                        "forge-token",
                                        "token",
                                        "https://forge.example/",
                                        null,
                                        "git",
                                        Credential.Source.VAULT));

        assertThat(would.outcome()).isEqualTo(CredentialReadiness.Outcome.NO_VAULT);
        assertThat(would.detail()).contains("no vault");
        assertThat(would.storeCommand()).isEqualTo("porelo vault init");
    }
}
