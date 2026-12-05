package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.base.CredentialSecrets;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.base.ReviewStandIns;
import org.fuin.porelo.app.base.VaultPrompt;
import org.fuin.porelo.app.gate.MachineTaskRights;
import org.fuin.porelo.app.gate.RunPlaceCheck;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.gate.review.ForgeCredential;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.ReviewNeed;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A review credential is found by its need through the real registry and the real lending: a write
 * bound to an account takes only a credential declared with that account, and whether a credential
 * answers a need is said before the vault is blamed. Everything here lies in a vault and files
 * under this module's own target directory.
 */
class ReviewCredentialNeedsTest {

    private static final String ADDRESS = "https://forge.example/";

    private static final String PULL_REQUEST = "https://forge.example/acme/code/pull/7";

    private static final String PASSPHRASE = "test passphrase";

    private PoreloContext context;

    @BeforeEach
    void prepare() throws Exception {
        final Path directory =
                Files.createTempDirectory(Path.of("target"), "rcn-").toAbsolutePath();
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> directory.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> directory.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> directory.resolve("run").toString();
                                    case "XDG_CONFIG_HOME" ->
                                            directory.resolve("config").toString();
                                    default -> null;
                                },
                        directory);
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, directory.resolve("bin")),
                                args -> 0)
                        .asking(prompt -> PASSPHRASE.toCharArray());
        final Path executable =
                org.fuin.porelo.testing.Adapters.file(
                        context.paths().xdg().data().resolve("adapters"), "stub-forge");
        final var described =
                org.fuin.porelo.wire.adapter.AdapterDescription.of(
                        "stub-forge",
                        List.of(),
                        org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                org.fuin.porelo.build.api.ForgeContracts.REVIEW,
                                List.of("token"),
                                "read",
                                "comment"));
        Files.writeString(
                executable,
                "#!/bin/sh\ncat <<'DESCRIPTION'\n"
                        + org.fuin.porelo.wire.Json.write(described.asMap())
                        + "\nDESCRIPTION\n");
        Files.setPosixFilePermissions(
                executable, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        context.vault().write(Map.of("other", VaultEntry.of("marker")), PASSPHRASE.toCharArray());
    }

    @AfterEach
    void forgetPassphrase() {
        PoreloContext.forgetAsked();
    }

    private Credential declared(final String id, final String login) throws Exception {
        final Credential record =
                new Credential(
                        id,
                        new Credential.Instance("stub-forge", ADDRESS, null),
                        null,
                        NeedCredentials.PERSON,
                        login == null ? null : new Credential.Account(null, login),
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        false);
        new CredentialDeclarations(context).recordOnly(record);
        return record;
    }

    private void holding(final Credential... records) throws Exception {
        final java.util.Map<String, VaultEntry> entries = new java.util.LinkedHashMap<>();
        entries.put("other", VaultEntry.of("marker"));
        for (final Credential record : records) {
            entries.put(
                    record.vaultName(), CredentialSecrets.bind(record, "marker-" + record.id()));
        }
        context.vault().write(entries, PASSPHRASE.toCharArray());
    }

    private static ReviewNeed need(final String function, final String account) {
        final URI address = URI.create(PULL_REQUEST);
        return ReviewStandIns.need(null, PULL_REQUEST, function).asAccount(account);
    }

    @Test
    void aCredentialWithoutAnAccountAnswersAReadButAnAccountBoundCommentIsRefusedNamingAccount()
            throws Exception {
        final Credential plain = declared("plain", null);
        holding(plain);
        context.openIfShut(true, true, new PrintWriter(new StringWriter()));
        try {
            final ForgeCredential read = MachineTaskRights.lend(context, need("read", null));
            assertThat(read.entry()).as("the credential that answers the read").isEqualTo("plain");

            final PlaceUnreadable refused =
                    catchThrowableOfType(
                            PlaceUnreadable.class,
                            () -> MachineTaskRights.lend(context, need("comment", "octocat")));

            assertThat(refused).as("the account-bound comment is refused").isNotNull();
            assertThat(refused.reason())
                    .as("a credential is what is missing")
                    .isEqualTo(PlaceUnreadable.Reason.MISSING_FORGE_TOKEN);
            assertThat(refused.getMessage())
                    .as("names the need and says how to declare the credential")
                    .contains("review: comment", "octocat", "--account octocat")
                    .doesNotContain("marker");
        } finally {
            new KernelKeyring(context.paths().vault().vaultKeyringKey()).forget();
        }
    }

    @Test
    void aCredentialDeclaredWithTheAccountAnswersTheWriteAsThatAccountOnly() throws Exception {
        final Credential octo = declared("octo", "octocat");
        holding(octo);
        context.openIfShut(true, true, new PrintWriter(new StringWriter()));
        try {
            assertThat(MachineTaskRights.lend(context, need("comment", "octocat")).entry())
                    .as("the credential of the account")
                    .isEqualTo("octo");

            final PlaceUnreadable refused =
                    catchThrowableOfType(
                            PlaceUnreadable.class,
                            () -> MachineTaskRights.lend(context, need("comment", "someone")));

            assertThat(refused).as("another account is refused").isNotNull();
            assertThat(refused.getMessage()).contains("--account someone");
        } finally {
            new KernelKeyring(context.paths().vault().vaultKeyringKey()).forget();
        }
    }

    @Test
    void noCredentialIsSaidBeforeAShutVaultIsBlamed() {
        context = context.asking(VaultPrompt.NOBODY);

        final PlaceUnreadable refused =
                catchThrowableOfType(
                        PlaceUnreadable.class,
                        () -> RunPlaceCheck.Forges.of(context).holds(need("read", null)));

        assertThat(refused).as("refused, not left to the vault").isNotNull();
        assertThat(refused.getMessage())
                .as("says that no credential answers the need")
                .contains("no credential answers", "review: read")
                .doesNotContain("shut");
    }

    @Test
    void twoEquallyNarrowCredentialsAreNamedBeforeAShutVaultIsBlamed() throws Exception {
        declared("first", null);
        declared("second", null);
        context = context.asking(VaultPrompt.NOBODY);

        final PlaceUnreadable refused =
                catchThrowableOfType(
                        PlaceUnreadable.class,
                        () -> RunPlaceCheck.Forges.of(context).holds(need("read", null)));

        assertThat(refused).as("refused, not left to the vault").isNotNull();
        assertThat(refused.getMessage()).as("names both credentials").contains("first", "second");
    }

    @Test
    void aCredentialThatAnswersWithAShutVaultLeavesTheAnswerToTheVault() throws Exception {
        declared("plain", null);
        context = context.asking(VaultPrompt.NOBODY);

        final Optional<Boolean> held = RunPlaceCheck.Forges.of(context).holds(need("read", null));

        assertThat(held).as("the vault cannot tell while it is shut").isEmpty();
    }
}
