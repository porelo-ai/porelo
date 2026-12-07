package org.fuin.porelo.core.credential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A record keeps its identity and destination independently of the secret. */
class CredentialRecordTest {
    @TempDir Path directory;

    @Test
    void anExtensibleKindAndAHolderSurviveTheReadableFile() throws Exception {
        final Path file = directory.resolve("credentials.yml");
        Files.writeString(
                file,
                """
                credentials:
                  - id: project-key
                    instance: {adapter: git, address: 'https://forge.example/', path: acme/}
                    holder: {kind: TASK, identity: task-one}
                    kind: api-key
                    parameters: {header: X-Key}
                    carried: [tenant]
                    source: VAULT
                    confirmed: false
                """);
        final var records = CredentialRegistry.read(file);
        assertThat(records.answer(needAt("https://forge.example/acme/repo.git"), Set.of("api-key")))
                .as("the named record covers its own instance and part")
                .extracting(Credential::id)
                .isEqualTo("project-key");
        assertThatThrownBy(
                        () ->
                                records.answer(
                                        needAt("https://forge.example/acme-else/repo.git"),
                                        Set.of("api-key")))
                .as("a credential never goes to a neighboring path")
                .isInstanceOf(NoCredential.class);
    }

    private static CredentialNeed needAt(String url) {
        return new CredentialNeed(
                Credential.Instance.at("git", url),
                "git",
                null,
                new Credential.Holder("TASK", "task-one"),
                null,
                null);
    }

    private static Credential token(String id) {
        return new Credential(
                id,
                new Credential.Instance("forge", "https://forge.example/", null),
                null,
                new Credential.Holder("PERSON", null),
                new Credential.Account("1", "robin"),
                "token",
                Map.of(),
                Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                true);
    }

    @Test
    void theBindingCoversWhereASecretGoesAndHowItIsPresentedAndNothingElse() {
        final Credential base = token("robin-forge");
        assertThat(
                        new Credential(
                                        base.id(),
                                        base.instance(),
                                        base.exception(),
                                        base.holder(),
                                        base.account(),
                                        base.kind(),
                                        base.parameters(),
                                        base.carried(),
                                        base.source(),
                                        base.location(),
                                        "2031-01-01T00:00:00Z",
                                        false)
                                .checksum())
                .as("a renewal that rewrites the secret and its end keeps the binding")
                .isEqualTo(base.checksum());
        assertThat(
                        new Credential(
                                        base.id(),
                                        new Credential.Instance(
                                                "forge", "https://evil.example/", null),
                                        base.exception(),
                                        base.holder(),
                                        base.account(),
                                        base.kind(),
                                        base.parameters(),
                                        base.carried(),
                                        base.source(),
                                        base.location(),
                                        null,
                                        true)
                                .checksum())
                .as("another instance")
                .isNotEqualTo(base.checksum());
        assertThat(
                        new Credential(
                                        base.id(),
                                        base.instance(),
                                        base.exception(),
                                        new Credential.Holder("TASK", "task-one"),
                                        base.account(),
                                        base.kind(),
                                        base.parameters(),
                                        base.carried(),
                                        base.source(),
                                        base.location(),
                                        null,
                                        true)
                                .checksum())
                .as("another holder")
                .isNotEqualTo(base.checksum());
        final Credential header =
                new Credential(
                        base.id(),
                        base.instance(),
                        base.exception(),
                        base.holder(),
                        base.account(),
                        "header",
                        Map.of("header", "X-Key"),
                        base.carried(),
                        base.source(),
                        base.location(),
                        null,
                        true);
        assertThat(
                        new Credential(
                                        header.id(),
                                        header.instance(),
                                        header.exception(),
                                        header.holder(),
                                        header.account(),
                                        header.kind(),
                                        Map.of("header", "X-Other"),
                                        header.carried(),
                                        header.source(),
                                        header.location(),
                                        null,
                                        true)
                                .checksum())
                .as("another parameter")
                .isNotEqualTo(header.checksum());
        assertThat(base.checksum()).as("a SHA-256 in hex").matches("[0-9a-f]{64}");
    }

    @Test
    void anIdThatIsNotAGivenNameIsRefusedByItsOutcome() {
        assertThatThrownBy(() -> token("Robin Forge"))
                .as("ids are lower-case names the person gives")
                .isInstanceOfSatisfying(
                        CredentialRefusal.class,
                        refusal -> assertThat(refusal.outcome()).isEqualTo("ID_INVALID"));
    }

    @Test
    void aBasicRecordNeedsTheLoginInItsAccount() {
        assertThatThrownBy(
                        () ->
                                new Credential(
                                        "basic-one",
                                        new Credential.Instance(
                                                "git", "https://forge.example/", null),
                                        null,
                                        new Credential.Holder("PERSON", null),
                                        null,
                                        "basic",
                                        Map.of(),
                                        Map.of(),
                                        Credential.Source.VAULT,
                                        null,
                                        null,
                                        false))
                .as("the password alone is the secret, so the login has to be named")
                .isInstanceOf(CredentialRefusal.class);
    }

    @Test
    void anAddressNeedsSchemeHostAndAClosingSlashAndAPathHasNoLeadingSlash() {
        assertThatThrownBy(
                        () -> new Credential.Instance("git", "https://forge.example/acme/", null))
                .as("a path belongs in path")
                .isInstanceOf(CredentialException.class);
        assertThatThrownBy(() -> new Credential.Instance("git", "https://forge.example/", "/acme/"))
                .as("a path never starts with a slash")
                .isInstanceOf(CredentialException.class);
        assertThat(Credential.Instance.at("git", "git@forge.example:acme/x.git"))
                .as("an scp address is the instance and the path below it")
                .isEqualTo(new Credential.Instance("git", "ssh://forge.example/", "acme/x.git"));
    }

    @Test
    void anAddressIsHttpsOrHttpOnLoopbackAndOnlyPorelosOwnGitAlsoReachesAHostOverSsh() {
        assertThatThrownBy(() -> Credential.Instance.at("forge", "http://forge.example/"))
                .as("http beyond this machine sends a secret in the clear")
                .isInstanceOf(CredentialException.class);
        assertThatThrownBy(() -> Credential.Instance.at("forge", "ftp://forge.example/"))
                .as("no other scheme")
                .isInstanceOf(CredentialException.class);
        assertThatThrownBy(() -> Credential.Instance.at("forge", "ssh://forge.example/"))
                .as("an adapter's instance is its web address")
                .isInstanceOf(CredentialException.class);
        assertThat(Credential.Instance.at("forge", "http://127.0.0.1:8080/").address())
                .as("loopback is a place a test forge lives")
                .isEqualTo("http://127.0.0.1:8080/");
        assertThat(Credential.Instance.at("forge", "HTTPS://Forge.Example/").address())
                .as("scheme and host are lower case")
                .isEqualTo("https://forge.example/");
        assertThat(Credential.Instance.at("git", "ssh://forge.example/").address())
                .as("Porelo's own git is reached over ssh as well")
                .isEqualTo("ssh://forge.example/");
    }

    @Test
    void theBindingAlsoCoversTheIdTheAccountIdAndTheSourceOfAVaultRecord() {
        final Credential base = token("robin-forge");
        assertThat(
                        new Credential(
                                        "other-id",
                                        base.instance(),
                                        base.exception(),
                                        base.holder(),
                                        base.account(),
                                        base.kind(),
                                        base.parameters(),
                                        base.carried(),
                                        base.source(),
                                        base.location(),
                                        null,
                                        true)
                                .checksum())
                .as("a secret does not follow another id")
                .isNotEqualTo(base.checksum());
        assertThat(base.withAccount(new Credential.Account("2", "robin"), true).checksum())
                .as("a secret does not follow another account of the same login")
                .isNotEqualTo(base.checksum());
        assertThat(base.withAccount(base.account(), false).checksum())
                .as("whether the instance confirmed it is outside the binding")
                .isEqualTo(base.checksum());
        final Credential file =
                new Credential(
                        "robin-file",
                        base.instance(),
                        null,
                        base.holder(),
                        base.account(),
                        base.kind(),
                        base.parameters(),
                        base.carried(),
                        Credential.Source.FILE,
                        "/one",
                        null,
                        true);
        assertThat(
                        new Credential(
                                        file.id(),
                                        file.instance(),
                                        null,
                                        file.holder(),
                                        file.account(),
                                        file.kind(),
                                        file.parameters(),
                                        file.carried(),
                                        Credential.Source.FILE,
                                        "/two",
                                        null,
                                        true)
                                .checksum())
                .as("outside the vault the location is not bound")
                .isEqualTo(file.checksum());
    }

    @Test
    void theFileKeepsTheNamesOfCarriedValuesAndTheBindingSurvivesReadingThemBack() {
        final Credential base = token("robin-forge");
        final Credential carrying =
                new Credential(
                        base.id(),
                        base.instance(),
                        null,
                        base.holder(),
                        base.account(),
                        base.kind(),
                        base.parameters(),
                        Map.of("tenant", "marker-value"),
                        base.source(),
                        null,
                        null,
                        true);
        assertThat(carrying.asMap().get("carried"))
                .as("names only, never a value")
                .isEqualTo(java.util.List.of("tenant"));
        assertThat(carrying.asMap().toString()).doesNotContain("marker-value");
        assertThat(CredentialRegistry.fromMap(carrying.asMap()).checksum())
                .as("what is read back is bound as what was stored")
                .isEqualTo(carrying.checksum());
    }

    @Test
    void anAccountLoginIsComparedWithoutCase() {
        final Credential first = token("first");
        assertThat(
                        first.collides(
                                new Credential(
                                        "second",
                                        first.instance(),
                                        first.exception(),
                                        first.holder(),
                                        new Credential.Account("1", "ROBIN"),
                                        first.kind(),
                                        first.parameters(),
                                        first.carried(),
                                        first.source(),
                                        null,
                                        null,
                                        true)))
                .as("Robin and robin are one account")
                .isTrue();
    }

    @Test
    void twoRecordsCollideWhenTheyAnswerTheSameNeedEquallyNarrowly() {
        final Credential first = token("first");
        assertThat(first.collides(token("second")))
                .as("same instance, holder, account, kind")
                .isTrue();
        assertThat(
                        first.collides(
                                new Credential(
                                        "second",
                                        first.instance(),
                                        first.exception(),
                                        new Credential.Holder("TASK", "task-one"),
                                        first.account(),
                                        first.kind(),
                                        first.parameters(),
                                        first.carried(),
                                        first.source(),
                                        null,
                                        null,
                                        true)))
                .as("a task's credential beside its person's")
                .isFalse();
        assertThat(
                        first.collides(
                                new Credential(
                                        "second",
                                        first.instance(),
                                        first.exception(),
                                        first.holder(),
                                        first.account(),
                                        "api-key",
                                        first.parameters(),
                                        first.carried(),
                                        first.source(),
                                        null,
                                        null,
                                        true)))
                .as("an API key beside a token of one provider")
                .isFalse();
    }

    @Test
    void aTokenARenewalGrantedNamesItsClientAndWhereItIsRenewedTogetherOrNeither() {
        final Credential.Instance instance =
                new Credential.Instance("git", "https://forge.example/", null);
        final Credential.Holder holder = new Credential.Holder("PERSON", null);
        final Credential renewable =
                new Credential(
                        "signed-in",
                        instance,
                        null,
                        holder,
                        null,
                        "token",
                        Map.of(
                                Credential.CLIENT_ID, "public-client",
                                Credential.TOKEN_URL, "https://forge.example/login/token"),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        false);

        assertThat(renewable.parameters())
                .as("where and as which client it is renewed")
                .containsOnlyKeys(Credential.CLIENT_ID, Credential.TOKEN_URL);
        assertThat(renewable.checksum())
                .as("the renewal client is bound with the secret")
                .isNotEqualTo(
                        new Credential(
                                        "signed-in",
                                        instance,
                                        null,
                                        holder,
                                        null,
                                        "token",
                                        Map.of(),
                                        Map.of(),
                                        Credential.Source.VAULT,
                                        null,
                                        null,
                                        false)
                                .checksum());
        assertThatThrownBy(
                        () ->
                                new Credential(
                                        "half",
                                        instance,
                                        null,
                                        holder,
                                        null,
                                        "token",
                                        Map.of(Credential.CLIENT_ID, "public-client"),
                                        Map.of(),
                                        Credential.Source.VAULT,
                                        null,
                                        null,
                                        false))
                .as("a client without the address it is renewed at renews nothing")
                .isInstanceOf(CredentialRefusal.class);
    }

    @Test
    void parametersAreTheKindsOwnKeysAndNoOthers() {
        final Credential.Instance instance =
                new Credential.Instance("git", "https://forge.example/", null);
        final Credential.Holder holder = new Credential.Holder("PERSON", null);
        assertThatThrownBy(
                        () ->
                                new Credential(
                                        "tok",
                                        instance,
                                        null,
                                        holder,
                                        null,
                                        "token",
                                        Map.of("user", "x"),
                                        Map.of(),
                                        Credential.Source.VAULT,
                                        null,
                                        null,
                                        false))
                .as("a token has no parameters")
                .isInstanceOf(CredentialRefusal.class);
        assertThatThrownBy(
                        () ->
                                new Credential(
                                        "hdr",
                                        instance,
                                        null,
                                        holder,
                                        null,
                                        "header",
                                        Map.of(),
                                        Map.of(),
                                        Credential.Source.VAULT,
                                        null,
                                        null,
                                        false))
                .as("a header credential names its header")
                .isInstanceOf(CredentialRefusal.class);
        assertThat(
                        new Credential(
                                        "bas",
                                        instance,
                                        null,
                                        holder,
                                        new Credential.Account(null, "robin"),
                                        "basic",
                                        Map.of("user", "robin"),
                                        Map.of(),
                                        Credential.Source.VAULT,
                                        null,
                                        null,
                                        false)
                                .parameters())
                .as("a basic credential's user")
                .containsEntry("user", "robin");
    }
}
