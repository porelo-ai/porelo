package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.app.model.OfferedCredentials;
import org.fuin.porelo.app.model.PackagesNeed;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.credential.CredentialsCollide;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.core.project.ToolRepository;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A package repository's credential is a record at its manager's address and the path below it,
 * found by what reading needs and never by a name.
 */
class PackagesNeedTest {

    private static final String MANAGER = "https://nexus.corp.example/";

    private static final ToolRepository RELEASES =
            new ToolRepository(
                    "maven", "releases", "https://nexus.corp.example/repository/maven-releases/");

    private static final ToolRepository SNAPSHOTS =
            new ToolRepository(
                    "maven", "snapshots", "https://nexus.corp.example/repository/maven-snapshots/");

    @AfterEach
    void forgetThePassphrase() {
        PoreloContext.forgetAsked();
    }

    private static PoreloContext context(final Path dir) {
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

    private static Credential basic(
            final String id, final String address, final String login, final String location) {
        return record(
                id,
                address,
                "basic",
                new Credential.Account(null, login),
                Map.of(),
                location == null ? Credential.Source.VAULT : Credential.Source.FILE,
                location);
    }

    private static Credential record(
            final String id,
            final String address,
            final String kind,
            final Credential.Account account,
            final Map<String, String> parameters,
            final Credential.Source source,
            final String location) {
        return new Credential(
                id,
                Credential.Instance.at("packages", address),
                null,
                NeedCredentials.PERSON,
                account,
                kind,
                parameters,
                Map.of(),
                source,
                location,
                null,
                false);
    }

    private static NeedCredentials needs(final PoreloContext context, final Credential... held) {
        return new NeedCredentials(context, () -> new CredentialRegistry(List.of(held)), List::of);
    }

    @Test
    void oneCredentialWithoutAPathAnswersTwoRepositoriesBelowItsAddress(@TempDir final Path dir) {
        final NeedCredentials needs = needs(context(dir), basic("corp", MANAGER, "builder", null));

        final List<PackagesNeed.Resolved> resolved =
                PackagesNeed.resolve(needs, List.of(RELEASES, SNAPSHOTS));

        assertThat(resolved)
                .as("both repositories lie under the manager's address")
                .extracting(each -> each.credential().id())
                .containsExactly("corp", "corp");
        assertThat(resolved).allSatisfy(each -> assertThat(each.brokered()).isTrue());
        assertThat(resolved).allSatisfy(each -> assertThat(each.problem()).isNull());
    }

    @Test
    void aLongerPathWins(@TempDir final Path dir) {
        final NeedCredentials needs =
                needs(
                        context(dir),
                        basic("corp", MANAGER, "builder", null),
                        basic(
                                "releases-only",
                                MANAGER + "repository/maven-releases",
                                "releaser",
                                null));

        final List<PackagesNeed.Resolved> resolved =
                PackagesNeed.resolve(needs, List.of(RELEASES, SNAPSHOTS));

        assertThat(resolved.get(0).credential().id())
                .as("the one recorded for the longer path reads its repository")
                .isEqualTo("releases-only");
        assertThat(resolved.get(1).credential().id())
                .as("the one without a path reads the rest")
                .isEqualTo("corp");
    }

    @Test
    void aCredentialForAPathDoesNotAnswerASiblingThatOnlySharesItsLetters(@TempDir final Path dir) {
        final NeedCredentials needs =
                needs(
                        context(dir),
                        basic("releases-only", MANAGER + "repository/maven-releases", "r", null));

        assertThatThrownBy(
                        () ->
                                PackagesNeed.named(
                                        needs,
                                        "releases-only",
                                        MANAGER + "repository/maven-releases-evil/"))
                .as("never sent beyond the prefix it was recorded for")
                .isInstanceOf(NoCredential.class);
        assertThatThrownBy(
                        () ->
                                PackagesNeed.named(
                                        needs, "releases-only", "https://elsewhere.example/x/"))
                .as("nor to another address")
                .isInstanceOf(NoCredential.class);
        assertThat(
                        PackagesNeed.named(
                                        needs,
                                        "releases-only",
                                        MANAGER + "repository/maven-releases/x/")
                                .id())
                .as("below its path it answers")
                .isEqualTo("releases-only");
    }

    @Test
    void aRepositoryNoCredentialAnswersIsReachedThroughTheEgress(@TempDir final Path dir) {
        final NeedCredentials needs = needs(context(dir), basic("corp", MANAGER, "builder", null));

        final PackagesNeed.Resolved resolved =
                PackagesNeed.resolve(
                                needs,
                                List.of(
                                        new ToolRepository(
                                                "maven", "public", "https://repo.example.org/m/")))
                        .getFirst();

        assertThat(resolved.brokered()).isFalse();
        assertThat(resolved.credential()).isNull();
        assertThat(resolved.problem()).isNull();
    }

    @Test
    void aNamedCredentialSettlesTheChoice(@TempDir final Path dir) {
        final NeedCredentials needs =
                needs(
                        context(dir),
                        basic("corp", MANAGER, "builder", null),
                        basic("releases-only", MANAGER + "repository/maven-releases", "r", null));

        final PackagesNeed.Resolved resolved =
                PackagesNeed.resolve(
                                needs,
                                List.of(
                                        new ToolRepository(
                                                "maven", "releases", RELEASES.url(), "corp")))
                        .getFirst();

        assertThat(resolved.credential().id())
                .as("the longer path would win, the project file named the other")
                .isEqualTo("corp");
    }

    @Test
    void aNamedCredentialThatIsNotDeclaredOrDoesNotFitIsSaidAndStaysBrokered(
            @TempDir final Path dir) {
        final NeedCredentials needs =
                needs(
                        context(dir),
                        basic("corp", MANAGER, "builder", null),
                        basic("elsewhere", "https://other.example/", "builder", null));

        final List<PackagesNeed.Resolved> resolved =
                PackagesNeed.resolve(
                        needs,
                        List.of(
                                new ToolRepository("maven", "a", RELEASES.url(), "ghost"),
                                new ToolRepository("maven", "b", RELEASES.url(), "elsewhere")));

        assertThat(resolved.get(0).problem())
                .contains("no credential 'ghost' is declared", MANAGER);
        assertThat(resolved.get(1).problem()).contains("credential 'elsewhere' does not fit");
        assertThat(resolved)
                .as("fail closed: neither falls back to the egress with no credential")
                .allSatisfy(each -> assertThat(each.brokered()).isTrue())
                .allSatisfy(each -> assertThat(each.credential()).isNull());
    }

    @Test
    void twoCredentialsForOneNeedAreRefusedByNameWhenAnswering(@TempDir final Path dir) {
        final NeedCredentials needs =
                needs(
                        context(dir),
                        basic("first", MANAGER, "one", null),
                        basic("second", MANAGER, "two", null));

        final PackagesNeed.Resolved resolved =
                PackagesNeed.resolve(needs, List.of(RELEASES)).getFirst();

        assertThat(resolved.problem()).contains("'first'", "'second'", "equally");
        assertThat(resolved.brokered()).isTrue();
        assertThat(resolved.credential()).isNull();
    }

    @Test
    void aSecondCredentialForTheSameAddressAndPathIsRefusedWhenStored(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        final Path secret = dir.resolve("secret");
        Files.writeString(secret, "a-long-password-0123");
        final CredentialDeclarations declarations =
                new CredentialDeclarations(context, (credential, value) -> null);

        declarations.store(
                basic("first", MANAGER + "repository/", "builder", secret.toString()), null, false);

        assertThatThrownBy(
                        () ->
                                declarations.store(
                                        basic(
                                                "second",
                                                MANAGER + "repository",
                                                "another",
                                                secret.toString()),
                                        null,
                                        false))
                .as("another login at the same address and path answers the same need")
                .isInstanceOf(CredentialsCollide.class)
                .hasMessageContaining("first");
        final Credential bearer =
                record(
                        "third",
                        MANAGER + "repository/",
                        "bearer",
                        null,
                        Map.of(),
                        Credential.Source.FILE,
                        secret.toString());
        assertThatThrownBy(() -> declarations.store(bearer, null, false))
                .as("whatever its kind")
                .isInstanceOf(CredentialsCollide.class);
        assertThat(context.credentialRegistry().all())
                .extracting(Credential::id)
                .as("nothing was added")
                .containsExactly("first");
        assertThat(
                        declarations
                                .store(
                                        basic(
                                                "narrower",
                                                MANAGER + "repository/maven-releases",
                                                "builder",
                                                secret.toString()),
                                        null,
                                        false)
                                .recorded())
                .as("a longer path is another need's answer, not a second one for this")
                .isTrue();
    }

    private static final String PORT = "https://nexus.corp.example:8443/";

    @Test
    void aCredentialRecordedWithoutAPortNeverAnswersARepositoryOnAnotherPort(
            @TempDir final Path dir) {
        final NeedCredentials needs =
                needs(
                        context(dir),
                        basic("plain", MANAGER, "builder", null),
                        basic("eighty-four", "https://other.example:8443/", "builder", null));
        final ToolRepository onPort =
                new ToolRepository("maven", "ported", PORT + "repository/maven/");
        final ToolRepository onOther =
                new ToolRepository("maven", "other", "https://other.example:8443/m/");

        assertThat(PackagesNeed.resolve(needs, List.of(onPort)).getFirst().brokered())
                .as("a record for the host on its default port is no record for :8443")
                .isFalse();
        assertThat(PackagesNeed.resolve(needs, List.of(onOther)).getFirst().credential().id())
                .as("the same port answers")
                .isEqualTo("eighty-four");
        assertThatThrownBy(() -> PackagesNeed.named(needs, "plain", PORT + "repository/maven/"))
                .as("the broker is never given it for another port either")
                .isInstanceOf(NoCredential.class);
        assertThat(
                        PackagesNeed.named(
                                        needs,
                                        "plain",
                                        "https://nexus.corp.example:443/repository/")
                                .id())
                .as("a default port is as good as none")
                .isEqualTo("plain");
        final List<PackagesNeed.Resolved> namedOnOtherPort =
                PackagesNeed.resolve(
                        needs,
                        List.of(
                                new ToolRepository(
                                        "maven", "named", PORT + "repository/maven/", "plain")));
        assertThat(namedOnOtherPort.getFirst().problem()).contains("does not fit");
    }

    @Test
    void aCredentialNoRepositoryCanBeReadWithIsASaidProblemOfItsOwnRepositoryAlone(
            @TempDir final Path dir) {
        final NeedCredentials needs =
                needs(
                        context(dir),
                        basic("colon", MANAGER, "a:b", null),
                        record(
                                "framing",
                                "https://other.example/",
                                "header",
                                null,
                                Map.of("header", "Host"),
                                Credential.Source.VAULT,
                                null),
                        basic("fine", "https://third.example/", "builder", null));

        final List<PackagesNeed.Resolved> resolved =
                PackagesNeed.resolve(
                        needs,
                        List.of(
                                new ToolRepository("maven", "a", MANAGER + "m/"),
                                new ToolRepository("maven", "b", "https://other.example/m/"),
                                new ToolRepository("maven", "c", "https://third.example/m/")));

        assertThat(resolved.get(0).problem()).contains("'colon'").contains("without a ':'");
        assertThat(resolved.get(1).problem()).contains("'framing'").contains("framing uses");
        assertThat(resolved.get(2).problem()).isNull();
        assertThat(resolved.get(2).credential().id()).isEqualTo("fine");
        assertThat(resolved.get(0).brokered()).as("left out, never read directly").isTrue();
    }

    @Test
    void aPackageCredentialNoRepositoryCanBeReadWithIsRefusedWhenStored(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        final CredentialDeclarations declarations =
                new CredentialDeclarations(context, (credential, value) -> null);

        assertThatThrownBy(
                        () -> declarations.store(basic("colon", MANAGER, "a:b", null), null, false))
                .isInstanceOf(CredentialRefusal.class)
                .hasMessageContaining("without a ':'");
        for (final String header :
                new String[] {
                    "Host", "Content-Length", "Transfer-Encoding", "Connection", "bad name"
                }) {
            final Credential record =
                    record(
                            "h",
                            MANAGER,
                            "header",
                            null,
                            Map.of("header", header),
                            Credential.Source.VAULT,
                            null);
            assertThatThrownBy(() -> declarations.store(record, null, false))
                    .as("the header %s", header)
                    .isInstanceOf(CredentialRefusal.class);
        }
        assertThatThrownBy(
                        () ->
                                declarations.store(
                                        basic("short", MANAGER, "builder", null),
                                        "short-0123",
                                        false))
                .isInstanceOf(CredentialRefusal.class)
                .hasMessageContaining("shorter than 12 characters")
                .hasMessageNotContaining("short-0123");
        assertThat(context.credentialRegistry().all()).as("nothing was stored").isEmpty();
    }

    @Test
    void theSameOriginIsRefusedAsASecondCredentialWhateverHowItsPortIsWritten(
            @TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir);
        final Path secret = dir.resolve("secret");
        Files.writeString(secret, "a-long-password-0123");
        final CredentialDeclarations declarations =
                new CredentialDeclarations(context, (credential, value) -> null);
        declarations.store(
                basic("first", "https://h.example/", "one", secret.toString()), null, false);

        assertThatThrownBy(
                        () ->
                                declarations.store(
                                        basic(
                                                "second",
                                                "https://h.example:443/",
                                                "two",
                                                secret.toString()),
                                        null,
                                        false))
                .as("a default port is as good as none: one origin")
                .isInstanceOf(CredentialsCollide.class);
        assertThat(
                        declarations
                                .store(
                                        basic(
                                                "other-port",
                                                "https://h.example:8443/",
                                                "two",
                                                secret.toString()),
                                        null,
                                        false)
                                .recorded())
                .as("another port is another origin")
                .isTrue();
    }

    @Test
    void aBasicLoginInsideTheSecretIsRefused() {
        final Credential basic = basic("corp", MANAGER, "builder", null);

        assertThatThrownBy(() -> CredentialSecrets.bind(basic, "builder:a-long-password"))
                .isInstanceOf(CredentialRefusal.class)
                .hasMessageContaining("login belongs in account");
        assertThat(CredentialSecrets.bind(basic, "a-long-password").value())
                .as("the password alone is the secret")
                .isEqualTo("a-long-password");
    }

    @Test
    void aHeaderRecordWithoutItsHeaderNameIsRefused() {
        assertThatThrownBy(
                        () ->
                                record(
                                        "jfrog",
                                        MANAGER,
                                        "header",
                                        null,
                                        Map.of(),
                                        Credential.Source.VAULT,
                                        null))
                .isInstanceOf(CredentialRefusal.class);
        assertThat(
                        record(
                                        "jfrog",
                                        MANAGER,
                                        "header",
                                        null,
                                        Map.of("header", "X-JFrog-Art-Api"),
                                        Credential.Source.VAULT,
                                        null)
                                .parameters())
                .containsEntry("header", "X-JFrog-Art-Api");
    }

    @Test
    void theBrokerReadsTheSecretByTheCredentialsId(@TempDir final Path dir) {
        final PoreloContext context = context(dir);
        final Credential corp = basic("corp", MANAGER, "builder", null);
        context.vault()
                .write(
                        Map.of(
                                corp.vaultName(),
                                CredentialSecrets.bind(corp, "a-long-password"),
                                "corp",
                                new org.fuin.porelo.vault.VaultEntry("a-plain-entry", "basic")),
                        "test-passphrase".toCharArray());
        final NeedCredentials needs = needs(context, corp);

        final Credential found = PackagesNeed.named(needs, "corp", RELEASES.url());
        final String secret =
                needs.value(found, VaultFile.Opener.passphrase("test-passphrase".toCharArray()));

        assertThat(secret)
                .as("the record's own secret, never the plain entry named like it")
                .isEqualTo("a-long-password");
        assertThat(found.login()).isEqualTo("builder");
    }

    @Test
    void theSuggestedIdIsLoweredCleanedCutAndNumbered() {
        assertThat(OfferedCredentials.idOf("Corp Nexus", Set.of())).isEqualTo("corp-nexus");
        assertThat(OfferedCredentials.idOf("corp_nexus.v2", Set.of())).isEqualTo("corp-nexus-v2");
        assertThat(OfferedCredentials.idOf("1st", Set.of())).isEqualTo("id-1st");
        assertThat(OfferedCredentials.idOf("corp-nexus", Set.of("corp-nexus")))
                .as("a repeat is numbered")
                .isEqualTo("corp-nexus-2");
        assertThat(OfferedCredentials.idOf("corp-nexus", Set.of("corp-nexus", "corp-nexus-2")))
                .isEqualTo("corp-nexus-3");
        final String longest = "a".repeat(80);
        assertThat(OfferedCredentials.idOf(longest, Set.of())).hasSize(63);
        assertThat(OfferedCredentials.idOf(longest, Set.of("a".repeat(63))))
                .as("numbered within the limit")
                .hasSize(63)
                .endsWith("-2");
    }

    private static org.fuin.porelo.ecosystem.api.Offer offer(
            final String id,
            final String address,
            final org.fuin.porelo.ecosystem.api.Offer.Kind kind,
            final String login,
            final String header) {
        return new org.fuin.porelo.ecosystem.api.Offer(
                id,
                address,
                org.fuin.porelo.ecosystem.api.Offer.Named.YOURS,
                kind,
                login,
                header,
                ".m2/settings.xml",
                7,
                org.fuin.porelo.ecosystem.api.Offer.Origin.YOURS,
                false);
    }

    @Test
    void anOfferBecomesARecordAtItsAddressAndPathOfThePerson() {
        final var proposed =
                OfferedCredentials.propose(
                        "stub-ecosystem",
                        offer(
                                "Corp Nexus",
                                "https://nexus.corp.example/repository/maven-releases/",
                                org.fuin.porelo.ecosystem.api.Offer.Kind.BASIC,
                                "builder",
                                ""),
                        Set.of(),
                        false);

        assertThat(proposed.id()).isEqualTo("corp-nexus");
        assertThat(proposed.record().instance())
                .isEqualTo(
                        new Credential.Instance("packages", MANAGER, "repository/maven-releases"));
        assertThat(proposed.record().login()).isEqualTo("builder");
        assertThat(proposed.record().holder())
                .as("Porelo takes the person; no offer says whose it is")
                .isEqualTo(NeedCredentials.PERSON);
        assertThat(proposed.asMap().toString())
                .contains("where=.m2/settings.xml:7 in your settings")
                .doesNotContain("password");
        final var header =
                OfferedCredentials.propose(
                        "stub-ecosystem",
                        offer(
                                "jfrog",
                                "https://jfrog.corp.example/artifactory/",
                                org.fuin.porelo.ecosystem.api.Offer.Kind.HEADER,
                                "",
                                "X-JFrog-Art-Api"),
                        Set.of(),
                        false);
        assertThat(header.record().parameters()).containsEntry("header", "X-JFrog-Art-Api");
        assertThat(header.record().account()).isNull();
    }

    @Test
    void aRepeatedServerIdGetsTheHostAndANumberAndNeverCollides() {
        final var kind = org.fuin.porelo.ecosystem.api.Offer.Kind.BASIC;
        final Set<String> taken = new java.util.HashSet<>(Set.of("corp"));
        final var first =
                OfferedCredentials.propose(
                        "a", offer("corp", "https://one.example/m/", kind, "b", ""), taken, false);
        taken.add(first.id());
        final var second =
                OfferedCredentials.propose(
                        "a", offer("corp", "https://two.example/m/", kind, "b", ""), taken, true);
        taken.add(second.id());
        final var third =
                OfferedCredentials.propose(
                        "a", offer("corp", "https://two.example/g/", kind, "b", ""), taken, true);

        assertThat(first.id()).as("the id is taken, so it is numbered").isEqualTo("corp-2");
        assertThat(second.id()).isEqualTo("corp-two-example");
        assertThat(third.id())
                .as("the same host again is numbered")
                .isEqualTo("corp-two-example-2");
    }

    @Test
    void aCredentialNotOfferedIsSaidWithItsReasonAndPlaceAndNoSecret() {
        final var left =
                new OfferedCredentials.Left(
                        "stub-ecosystem",
                        new org.fuin.porelo.ecosystem.api.NotOffered(
                                "Old\u0007Server",
                                "it names no login",
                                "/etc/maven/settings.xml",
                                3,
                                org.fuin.porelo.ecosystem.api.Offer.Origin.MACHINE));

        assertThat(left.words())
                .isEqualTo(
                        "not offered: 'Old Server' from the settings of stub-ecosystem, held in"
                                + " /etc/maven/settings.xml:3 in the machine's settings:"
                                + " 'it names no login'");
        assertThat(left.asMap()).containsEntry("reason", "'it names no login'");
    }
}
