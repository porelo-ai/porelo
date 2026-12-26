package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.vault.CredentialDeclaring;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialAccountDiffers;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.credential.CredentialsCollide;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Declaring asks the instance whose the credential is before anything is written. */
class CredentialDeclaringTest {

    private Path file;

    private PoreloContext context(final Path dir) throws IOException {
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
        file = dir.resolve("token");
        Files.writeString(file, "marker");
        return new PoreloContext(
                new FakeCommandRunner(), new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
    }

    private Credential token(
            final String id, final String login, final String holder, final String identity) {
        return new Credential(
                id,
                Credential.Instance.at("git", "https://forge.example/"),
                null,
                new Credential.Holder(holder, identity),
                login == null ? null : new Credential.Account(null, login),
                "token",
                Map.of(),
                Map.of(),
                Credential.Source.FILE,
                file.toString(),
                null,
                false);
    }

    private CredentialDeclaring declaring(
            final PoreloContext context, final Credential.Account answer) {
        return new CredentialDeclaring(
                new CredentialDeclarations(context, (credential, value) -> answer));
    }

    private CredentialDeclaring.Result declare(
            final CredentialDeclaring declaring, final Credential credential, final boolean dry)
            throws IOException {
        return declaring.declare(new CredentialDeclaring.Request(credential, "", dry));
    }

    @Test
    void aTokenTheInstanceConfirmsIsStoredAsConfirmedWithItsAccount(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final var result =
                declare(
                        declaring(context, new Credential.Account("78", "author")),
                        token("author-token", "author", "PERSON", null),
                        false);
        assertThat(result.outcome()).as("nothing refused it").isEqualTo("READY");
        assertThat(result.recorded()).as("the record was written").isTrue();
        final Credential read = context.credentialRegistry().all().get(0);
        assertThat(read.confirmed()).as("the instance answered whose it is").isTrue();
        assertThat(read.account().id()).as("the instance's own account id is kept").isEqualTo("78");
    }

    @Test
    void anAccountThatDiffersIsRefusedAndNothingIsStored(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final var declarations =
                new CredentialDeclarations(
                        context, (credential, value) -> new Credential.Account("9", "someone"));
        assertThatThrownBy(
                        () ->
                                declarations.store(
                                        token("author-token", "author", "PERSON", null),
                                        null,
                                        false))
                .as("the token is someone else's")
                .isInstanceOf(CredentialAccountDiffers.class)
                .hasMessageContaining("author")
                .hasMessageContaining("someone");
        assertThat(Files.exists(dir.resolve("config/porelo/credentials.yml")))
                .as("a refused account leaves no record behind")
                .isFalse();
        final var viaDeclaring =
                declare(
                        declaring(context, new Credential.Account("9", "someone")),
                        token("author-token", "author", "PERSON", null),
                        false);
        assertThat(viaDeclaring.outcome()).as("said by name").isEqualTo("ACCOUNT_DIFFERS");
        assertThat(viaDeclaring.identity()).as("the account found").isEqualTo("someone");
        assertThat(viaDeclaring.recorded()).as("nothing recorded").isFalse();
    }

    @Test
    void anInstanceThatCannotSayIsStoredAsNotConfirmed(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final var result =
                declare(
                        declaring(context, null),
                        token("author-token", "author", "PERSON", null),
                        false);
        assertThat(result.recorded()).as("stored all the same").isTrue();
        assertThat(result.record().confirmed()).as("but not confirmed").isFalse();
        assertThat(result.record().account().login())
                .as("the named login stays")
                .isEqualTo("author");
    }

    @Test
    void aSecondCredentialForOneNeedIsRefusedNamingBothAndAnotherHolderIdentityIsStored(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final var declaring = declaring(context, null);
        declare(declaring, token("first", null, "PERSON", null), false);
        final var second = declare(declaring, token("second", null, "PERSON", null), false);
        assertThat(second.outcome()).as("collides").isEqualTo("COLLIDES");
        assertThat(second.collidesWith()).as("names the first").isEqualTo("first");
        assertThat(second.detail()).as("names both ids").contains("first").contains("second");
        assertThat(context.credentialRegistry().all()).as("nothing added").hasSize(1);
        assertThat(declare(declaring, token("task-one", null, "TASK", "task-1"), false).recorded())
                .as("a task's credential beside its person's")
                .isTrue();
        assertThat(declare(declaring, token("task-two", null, "TASK", "task-2"), false).recorded())
                .as("another holder identity")
                .isTrue();
        final var again = declare(declaring, token("first", null, "PERSON", null), false);
        assertThat(again.replaced()).as("the same id again replaces its record").isTrue();
        assertThatThrownBy(
                        () ->
                                new CredentialDeclarations(context)
                                        .store(token("third", null, "PERSON", null), null, false))
                .as("by name for a caller that takes exceptions")
                .isInstanceOf(CredentialsCollide.class);
    }

    @Test
    void aDryRunWritesNothing(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final var result =
                declare(
                        declaring(context, new Credential.Account("78", "author")),
                        token("author-token", null, "PERSON", null),
                        true);
        assertThat(result.recorded()).as("a preview records nothing").isFalse();
        assertThat(result.identity()).as("but says whose it is").isEqualTo("author");
        assertThat(CredentialRegistry.read(context.paths().vault().credentialRegistry()).all())
                .as("no record")
                .isEmpty();
    }

    /**
     * Harm guarded: a refusal names a declaration that the declare command itself refuses, so an
     * organization owner can never declare the admin token that host refresh and repository
     * creation ask for.
     */
    @Test
    void theDeclarationAnAdminRefusalNamesIsTakenAndFoundAgain(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final org.fuin.porelo.organization.ForgeAddress address =
                org.fuin.porelo.organization.ForgeAddress.of("https://forge.example/acme/o.git");
        final java.util.List<String> line =
                java.util.List.of(
                        org.fuin.porelo.app.account.OrganizationAccess.adminMissing(address)
                                .split("porelo credentials declare ")[1]
                                .split(" "));
        final String instance = line.get(line.indexOf("--instance") + 1);
        final String service = line.get(line.indexOf("--service") + 1);
        final String kind = line.get(line.indexOf("--kind") + 1);
        final Credential named =
                new Credential(
                        line.get(line.indexOf("--id") + 1).replace("<id>", "admin-token"),
                        Credential.Instance.at(
                                instance.substring(0, instance.indexOf('@')),
                                instance.substring(instance.indexOf('@') + 1)),
                        new Credential.Scope(
                                service.substring(0, service.indexOf(':')),
                                java.util.List.of(service.substring(service.indexOf(':') + 1))),
                        new Credential.Holder("PERSON", null),
                        null,
                        kind,
                        Map.of(),
                        Map.of(),
                        Credential.Source.FILE,
                        file.toString(),
                        null,
                        false);

        final var result = declare(declaring(context, null), named, false);

        assertThat(result.outcome()).as("the line the refusal names is taken").isEqualTo("READY");
        assertThat(org.fuin.porelo.app.account.OrganizationAccess.adminToken(context, address))
                .as("and the organization's admin lookup finds that record")
                .isEqualTo("marker");
        final var needs = new org.fuin.porelo.app.account.NeedCredentials(context);
        final String url = "https://forge.example/acme/o.git";
        assertThat(needs.git(url, "push")).as("an admin token is never a push's").isNull();
        assertThat(needs.git(url, "fetch")).as("nor a fetch's").isNull();
        assertThat(needs.git(url, null)).as("nor git's credential helper's").isNull();
    }

    @Test
    void aGitFunctionThatDoesNotExistIsStillRefused(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Credential unknown =
                new Credential(
                        "odd",
                        Credential.Instance.at("git", "https://forge.example/"),
                        new Credential.Scope("git", java.util.List.of("nonesuch")),
                        new Credential.Holder("PERSON", null),
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.FILE,
                        file.toString(),
                        null,
                        false);
        assertThat(declare(declaring(context, null), unknown, false).outcome())
                .as("git has no such function")
                .isEqualTo("FUNCTION_UNKNOWN");
    }

    @Test
    void aRecordNamingAnUnknownAdapterOrServiceIsRefusedByName(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Credential unknownAdapter =
                new Credential(
                        "nowhere",
                        Credential.Instance.at("nonesuch", "https://forge.example/"),
                        null,
                        new Credential.Holder("PERSON", null),
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.FILE,
                        file.toString(),
                        null,
                        false);
        assertThat(declare(declaring(context, null), unknownAdapter, false).outcome())
                .as("no such adapter on this machine")
                .isEqualTo("ADAPTER_UNKNOWN");
        final Credential unknownService =
                new Credential(
                        "nowhere",
                        Credential.Instance.at("git", "https://forge.example/"),
                        new Credential.Scope("review", java.util.List.of()),
                        new Credential.Holder("PERSON", null),
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.FILE,
                        file.toString(),
                        null,
                        false);
        assertThat(declare(declaring(context, null), unknownService, false).outcome())
                .as("the git adapter has no review service")
                .isEqualTo("SERVICE_UNKNOWN");
    }

    @Test
    void aMissingVaultSecretRecordsNothingAndSaysTheCommand(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Credential vault =
                new Credential(
                        "in-vault",
                        Credential.Instance.at("git", "https://forge.example/"),
                        null,
                        new Credential.Holder("PERSON", null),
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        false);
        final var result = declare(declaring(context, null), vault, false);
        assertThat(result.recorded()).as("a value still to be stored records nothing").isFalse();
        assertThat(result.outcome()).as("no vault yet").isIn("NO_VAULT", "MISSING_VALUE");
        assertThat(result.storeCommand())
                .as("the command that stores it, with no secret in it")
                .startsWith("porelo credentials declare --id in-vault");
    }

    @Test
    void refusalsCarryNoSecret() {
        final CredentialRefusal refusal = new CredentialsCollide("b", "a");
        assertThat(refusal.getMessage()).as("only ids").doesNotContain("marker");
    }
}
