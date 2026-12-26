package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.TestCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.CredentialCheck;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.CredentialSeams;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialsCollide;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A use of git or of a review finds its credential by what it needs, before any secret is read. */
class NeedCredentialsTest {

    @TempDir Path dir;

    private PoreloContext context() {
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                arguments -> 0);
    }

    private static Credential token(String id, String match, String purpose) {
        return TestCredentials.of(id, "token", match, null, purpose, Credential.Source.ENVIRONMENT);
    }

    @Test
    void nothingDeclaredAnswersNoCredentialForGit() {
        assertThat(new NeedCredentials(context()).git("https://forge.example/team/r.git", "fetch"))
                .isNull();
    }

    @Test
    void anSshAddressNothingIsDeclaredForNamesTheCommandThatDeclaresOne() {
        final CredentialReadiness.Check check =
                CredentialCheck.git(context(), "ssh://me@127.0.0.1:2222/srv/repo.git");

        assertThat(check.outcome()).isEqualTo(CredentialReadiness.Outcome.NO_CREDENTIAL);
        assertThat(check.detail())
                .as("a person is told what to run, not only that something must be declared")
                .contains("porelo credentials declare");
    }

    @Test
    void twoCredentialsOfOneNarrownessAreRefusedByNameBeforeAnySecretIsRead() throws Exception {
        final PoreloContext context = context();
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        CredentialSeams.recordOnly(declarations, token("VAR_ONE", "https://forge.example/", "any"));
        CredentialSeams.recordOnly(declarations, token("VAR_TWO", "https://forge.example/", "any"));

        // No secret exists anywhere here: the refusal comes from the records alone.
        assertThatThrownBy(
                        () ->
                                new NeedCredentials(context)
                                        .git("https://forge.example/team/r.git", "fetch"))
                .isInstanceOf(CredentialsCollide.class)
                .hasMessageContaining("record-")
                .hasMessageContaining("git: fetch");
    }

    @Test
    void aCredentialForFetchNeverAnswersAPush() throws Exception {
        // An exception for the function: fetch alone.
        final Credential fetchOnly =
                new Credential(
                        "fetch-only",
                        Credential.Instance.at("git", "https://forge.example/"),
                        new Credential.Scope("git", List.of("fetch")),
                        NeedCredentials.PERSON,
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.ENVIRONMENT,
                        "VAR_FETCH",
                        null,
                        false);
        final PoreloContext only = context();
        CredentialSeams.recordOnly(new CredentialDeclarations(only), fetchOnly);

        final NeedCredentials needs = new NeedCredentials(only);
        assertThat(needs.git("https://forge.example/team/r.git", "fetch")).isNotNull();
        assertThat(needs.git("https://forge.example/team/r.git", "push")).isNull();
        assertThat(needs.git("https://forge.example/team/r.git", null))
                .as("a use that cannot say takes only a credential for the whole service")
                .isNull();
    }

    @Test
    void aTasksCredentialNeverAnswersAPerson() throws Exception {
        final PoreloContext context = context();
        final Credential task =
                new Credential(
                        "task-token",
                        Credential.Instance.at("git", "https://forge.example/"),
                        null,
                        new Credential.Holder("TASK", "one"),
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.ENVIRONMENT,
                        "VAR_TASK",
                        null,
                        false);
        CredentialSeams.recordOnly(new CredentialDeclarations(context), task);

        assertThat(new NeedCredentials(context).git("https://forge.example/team/r.git", "fetch"))
                .isNull();
    }

    @Test
    void anSshKeyAnswersAnSshAddressAndNeverAnHttpsOne() throws Exception {
        final PoreloContext context = context();
        CredentialSeams.recordOnly(
                new CredentialDeclarations(context),
                TestCredentials.of(
                        "VAR_KEY",
                        "ssh-key",
                        "ssh://forge.example/",
                        null,
                        "any",
                        Credential.Source.AGENT));

        final NeedCredentials needs = new NeedCredentials(context);
        assertThat(needs.git("git@forge.example:team/r.git", "push")).isNotNull();
        assertThat(needs.git("https://forge.example/team/r.git", "push")).isNull();
    }

    @Test
    void aProjectNamingACredentialThatDoesNotFitTheNeedIsRefused() throws Exception {
        final PoreloContext context = context();
        CredentialSeams.recordOnly(
                new CredentialDeclarations(context),
                token("VAR_OTHER", "https://other.example/", "any"));
        final NeedCredentials needs = new NeedCredentials(context);
        final CredentialNeed need = needs.gitNeed("https://forge.example/team/r.git", "fetch");

        assertThat(need).isNotNull();
        final String id = context.credentialRegistry().all().get(0).id();
        assertThatThrownBy(() -> needs.named(id, need)).isInstanceOf(NoCredential.class);
    }

    @Test
    void aHostOnlyTheForgeFileNamesIsNoInstance() throws Exception {
        final PoreloContext context = context();
        Files.createDirectories(context.paths().xdg().config());
        Files.writeString(
                context.paths().xdg().config().resolve("forges.yml"),
                "forges:\n  - host: forge.example\n    adapter: stub\n    comments: trusted\n");

        assertThatThrownBy(
                        () ->
                                new NeedCredentials(context, context::credentialRegistry, List::of)
                                        .review(
                                                URI.create("https://forge.example/team/r/pull/1"),
                                                "read",
                                                null))
                .isInstanceOf(CredentialRefusal.class)
                .hasMessageContaining("no project file or credential names an instance");
    }

    @Test
    void twoAdaptersAtOneAddressAreRefusedByName() {
        final List<Credential> two =
                List.of("alpha", "beta").stream()
                        .map(
                                adapter ->
                                        new Credential(
                                                adapter + "-token",
                                                new Credential.Instance(
                                                        adapter, "https://forge.example/", null),
                                                null,
                                                NeedCredentials.PERSON,
                                                null,
                                                "token",
                                                Map.of(),
                                                Map.of(),
                                                Credential.Source.ENVIRONMENT,
                                                "VAR",
                                                null,
                                                false))
                        .toList();

        assertThatThrownBy(
                        () ->
                                new NeedCredentials(
                                                context(),
                                                () ->
                                                        new org.fuin.porelo.core.credential
                                                                .CredentialRegistry(two))
                                        .review(
                                                URI.create("https://forge.example/team/r/pull/1"),
                                                "read",
                                                null))
                .isInstanceOf(CredentialRefusal.class)
                .hasMessageContaining("alpha and beta");
    }

    @Test
    void aGitUseAtAHostAForgeAdapterHostsFindsTheGitRecordOfThatHost() throws Exception {
        final PoreloContext context = context();
        final org.fuin.porelo.wire.adapter.AdapterDescription forge =
                org.fuin.porelo.wire.adapter.AdapterDescription.of(
                        "forge-a",
                        List.of("https://<host>/"),
                        org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                org.fuin.porelo.build.api.ForgeContracts.REVIEW,
                                List.of("token"),
                                "read",
                                "account"));
        final org.fuin.porelo.wire.adapter.AdapterDescription other =
                org.fuin.porelo.wire.adapter.AdapterDescription.of(
                        "forge-b",
                        List.of("https://<host>/", "ssh://git@<host>/"),
                        org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                org.fuin.porelo.build.api.ForgeContracts.REVIEW,
                                List.of("token"),
                                "read",
                                "account"));
        final List<ForgeAdapters.Described> rows =
                List.of(
                        new ForgeAdapters.Described(
                                "git", true, org.fuin.porelo.build.api.ForgeContracts.GIT, null),
                        new ForgeAdapters.Described("forge-a", false, forge, null),
                        new ForgeAdapters.Described("forge-b", false, other, null));
        for (final String host : List.of("192.0.2.10:3443", "forge.example")) {
            final String id = "git-" + host.replaceAll("[^a-z0-9]", "-");
            CredentialSeams.recordOnly(
                    new CredentialDeclarations(context),
                    TestCredentials.of(
                            "VAR_" + id.replace('-', '_'),
                            "token",
                            "https://" + host + "/",
                            null,
                            "any",
                            Credential.Source.ENVIRONMENT));
            final Credential found =
                    new NeedCredentials(context)
                            .describedBy(rows)
                            .git("https://" + host + "/team/x.git", "fetch");
            assertThat(found).as("the git record of " + host).isNotNull();
            assertThat(found.instance().adapter()).isEqualTo("git");
        }
    }

    // Harm: an adapter that serves only a directory, at any host, takes a git use from the forge
    // adapter that hosts it, or makes it ambiguous, now that every adapter is listed.
    @Test
    void anAdapterThatServesNoForgeServiceIsNoInstanceOfAGitUse() {
        final org.fuin.porelo.wire.adapter.AdapterDescription forge =
                org.fuin.porelo.wire.adapter.AdapterDescription.of(
                        "forge-a",
                        List.of("https://<host>/"),
                        org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                org.fuin.porelo.build.api.ForgeContracts.REVIEW,
                                List.of("token"),
                                "read",
                                "account"));
        final org.fuin.porelo.wire.adapter.AdapterDescription directory =
                org.fuin.porelo.wire.adapter.AdapterDescription.of(
                        "people",
                        List.of("https://<host>/"),
                        org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                org.fuin.porelo.build.api.ForgeContracts.DIRECTORY,
                                List.of("token"),
                                "keys"));
        final List<ForgeAdapters.Described> rows =
                List.of(
                        new ForgeAdapters.Described(
                                "git", true, org.fuin.porelo.build.api.ForgeContracts.GIT, null),
                        new ForgeAdapters.Described("forge-a", false, forge, null),
                        new ForgeAdapters.Described("people", false, directory, null));

        assertThat(
                        java.util.Objects.requireNonNull(
                                        new NeedCredentials(context())
                                                .describedBy(rows)
                                                .gitNeed(
                                                        "https://forge.example/team/x.git",
                                                        "fetch"))
                                .instance()
                                .adapter())
                .as("the forge adapter, never the directory one")
                .isEqualTo("forge-a");
    }

    private static ForgeAdapters.Described reviewing(final String name, final String form) {
        return new ForgeAdapters.Described(
                name,
                false,
                org.fuin.porelo.wire.adapter.AdapterDescription.of(
                        name,
                        List.of(form),
                        org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                org.fuin.porelo.build.api.ForgeContracts.REVIEW,
                                List.of("token"),
                                "read",
                                "account")),
                null);
    }

    private static final URI NOWHERE = URI.create("https://unknown.stub.invalid/shop/app/pull/7");

    // Harm: a pull request at a host nothing names is taken by whichever adapter serves any host,
    // or refused as ambiguous, instead of as an unknown forge before anything starts.
    @Test
    void aHostNothingNamesIsAnUnknownForgeWithTwoAdaptersForAnyHost() {
        final NeedCredentials needs =
                new NeedCredentials(context())
                        .describedBy(
                                List.of(
                                        reviewing("forge-a", "https://<host>/"),
                                        reviewing("forge-b", "https://<host>/")));

        assertThatThrownBy(() -> needs.reviewInstance(NOWHERE, null))
                .isInstanceOfSatisfying(
                        CredentialRefusal.class,
                        refusal -> assertThat(refusal.outcome()).isEqualTo("INSTANCE_UNKNOWN"))
                .hasMessageContaining(
                        "no installed adapter describes a review service at"
                                + " https://unknown.stub.invalid/")
                .hasMessageContaining("forge-a or forge-b could serve")
                .hasMessageContaining("--instance forge-a@https://unknown.stub.invalid/");
    }

    @Test
    void aHostNothingNamesIsAnUnknownForgeWithOneAdapterForAnyHost() {
        final NeedCredentials needs =
                new NeedCredentials(context())
                        .describedBy(List.of(reviewing("forge-a", "https://<host>/")));

        assertThatThrownBy(() -> needs.reviewInstance(NOWHERE, null))
                .isInstanceOfSatisfying(
                        CredentialRefusal.class,
                        refusal -> assertThat(refusal.outcome()).isEqualTo("INSTANCE_UNKNOWN"))
                .hasMessageContaining("no installed adapter describes a review service")
                .hasMessageContaining("forge-a could serve");
    }

    @Test
    void aHostADescribeNamesIsServedBesideAnAdapterForAnyHost() {
        final NeedCredentials needs =
                new NeedCredentials(context())
                        .describedBy(
                                List.of(
                                        reviewing("forge-a", "https://<host>/"),
                                        reviewing("forge-b", "https://forge.example/")));

        final var instance =
                needs.reviewInstance(URI.create("https://forge.example/shop/app/pull/7"), null);

        assertThat(instance.adapter()).isEqualTo("forge-b");
        assertThat(instance.address()).isEqualTo("https://forge.example/");
    }

    @Test
    void aHostACredentialNamesIsServedWithAdaptersForAnyHost() {
        final Credential recorded =
                new Credential(
                        "forge-a-token",
                        new Credential.Instance("forge-a", "https://unknown.stub.invalid/", null),
                        null,
                        NeedCredentials.PERSON,
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.ENVIRONMENT,
                        "VAR",
                        null,
                        false);
        final NeedCredentials needs =
                new NeedCredentials(
                                context(),
                                () ->
                                        new org.fuin.porelo.core.credential.CredentialRegistry(
                                                List.of(recorded)))
                        .describedBy(
                                List.of(
                                        reviewing("forge-a", "https://<host>/"),
                                        reviewing("forge-b", "https://<host>/")));

        assertThat(needs.reviewInstance(NOWHERE, null).adapter()).isEqualTo("forge-a");
    }

    // Harm: with two adapters installed that serve any host, a task whose upstream is an ssh
    // repository on a host nothing names is refused as ambiguous at its upstream check.
    @Test
    void anAddressNothingNamesIsPorelosOwnGitBesideTwoAdaptersForAnyHost() {
        final NeedCredentials needs =
                new NeedCredentials(context())
                        .describedBy(
                                List.of(
                                        reviewing("forge-a", "https://<host>/"),
                                        reviewing("forge-b", "ssh://git@<host>/")));

        final String address = "ssh://core@127.0.0.1/tmp/r.git";
        final CredentialNeed need = needs.gitNeed(address, "fetch");

        assertThat(java.util.Objects.requireNonNull(need).instance())
                .isEqualTo(Credential.Instance.at("git", address));
    }

    @Test
    void anAddressOneAdapterNamesIsThatAdaptersBesideTwoAdaptersForAnyHost() {
        final NeedCredentials needs =
                new NeedCredentials(context())
                        .describedBy(
                                List.of(
                                        reviewing("forge-a", "https://forge.example/"),
                                        reviewing("forge-b", "https://<host>/"),
                                        reviewing("third", "ssh://git@<host>/")));

        final CredentialNeed need = needs.gitNeed("ssh://git@forge.example/team/r.git", "fetch");

        assertThat(java.util.Objects.requireNonNull(need).instance().adapter())
                .isEqualTo("forge-a");
    }

    @Test
    void anAddressTwoAdaptersNameIsStillAmbiguous() {
        final NeedCredentials needs =
                new NeedCredentials(context())
                        .describedBy(
                                List.of(
                                        reviewing("forge-a", "https://forge.example/"),
                                        reviewing("forge-b", "https://forge.example/")));

        assertThatThrownBy(() -> needs.gitNeed("https://forge.example/team/r.git", "fetch"))
                .isInstanceOfSatisfying(
                        CredentialRefusal.class,
                        refusal -> assertThat(refusal.outcome()).isEqualTo("INSTANCE_AMBIGUOUS"))
                .hasMessageContaining("forge-a and forge-b");
    }

    @Test
    void anAddressOneAdapterForAnyHostCoversIsThatAdapters() {
        final NeedCredentials needs =
                new NeedCredentials(context())
                        .describedBy(List.of(reviewing("forge-a", "https://<host>/")));

        final CredentialNeed need = needs.gitNeed("https://forge.example/team/r.git", "fetch");

        assertThat(java.util.Objects.requireNonNull(need).instance().adapter())
                .isEqualTo("forge-a");
    }

    private NeedCredentials twoForAnyHost(final Credential... credentials) {
        return new NeedCredentials(
                        context(),
                        () ->
                                new org.fuin.porelo.core.credential.CredentialRegistry(
                                        List.of(credentials)))
                .describedBy(
                        List.of(
                                reviewing("forge-a", "https://<host>/"),
                                reviewing("forge-b", "https://<host>/")));
    }

    // Harm: a person signed in to their own forge, and git finds no token there as soon as a second
    // adapter is installed that could serve it too.
    @Test
    void theAdapterAStoredCredentialNamesAnswersGitBesideAnotherForAnyHost() {
        final Credential found =
                twoForAnyHost(held("forge-b")).git("https://forge.example/team/r.git", "push");

        assertThat(java.util.Objects.requireNonNull(found).id()).isEqualTo("forge-b-token");
        assertThat(twoForAnyHost(held("forge-b")).git("https://other.example/team/r.git", "push"))
                .as("it answers at its own address alone")
                .isNull();
    }

    @Test
    void credentialsOfTwoAdaptersAtOneAddressAreNeverChosenBetween() {
        assertThatThrownBy(
                        () ->
                                twoForAnyHost(held("forge-a"), held("forge-b"))
                                        .git("https://forge.example/team/r.git", "push"))
                .isInstanceOfSatisfying(
                        CredentialRefusal.class,
                        refusal -> assertThat(refusal.outcome()).isEqualTo("INSTANCE_AMBIGUOUS"))
                .hasMessageContaining("forge-a and forge-b");
    }

    private static final String CENTRAL = "https://forge.example/acme/organization.git";

    private static Credential held(final String adapter) {
        return new Credential(
                adapter + "-token",
                new Credential.Instance(adapter, "https://forge.example/", null),
                null,
                NeedCredentials.PERSON,
                null,
                "token",
                Map.of(),
                Map.of(),
                Credential.Source.ENVIRONMENT,
                "VAR",
                null,
                false);
    }

    /** Two adapters for any host, the settings naming the second for the organization's forge. */
    private NeedCredentials central(final Credential... credentials) throws Exception {
        final PoreloContext context = context();
        final Path file = OrganizationForge.file(context);
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                "adapter: git\nsettings:\n  repository: "
                        + CENTRAL
                        + "\n  forge_adapter: forge-b\n");
        return new NeedCredentials(
                        context,
                        () ->
                                new org.fuin.porelo.core.credential.CredentialRegistry(
                                        List.of(credentials)))
                .describedBy(
                        List.of(
                                reviewing("forge-a", "https://<host>/"),
                                reviewing("forge-b", "https://<host>/")));
    }

    // Harm: with a second adapter installed, git and reviews at the organization's forge find no
    // credential any more, or that of the adapter nobody named.
    @Test
    void atTheOrganizationsForgeTheNamedAdaptersCredentialAnswers() throws Exception {
        final NeedCredentials needs = central(held("forge-a"), held("forge-b"));

        final Credential git = needs.git("https://forge.example/team/r.git", "fetch");

        assertThat(java.util.Objects.requireNonNull(git).id()).isEqualTo("forge-b-token");
        assertThat(
                        needs.reviewInstance(
                                        URI.create("https://forge.example/team/r/pull/7"), null)
                                .adapter())
                .isEqualTo("forge-b");
    }

    @Test
    void atTheOrganizationsForgeAGitRecordStillAnswers() throws Exception {
        final NeedCredentials needs =
                central(
                        TestCredentials.of(
                                "VAR_GIT",
                                "token",
                                "https://forge.example/",
                                null,
                                "any",
                                Credential.Source.ENVIRONMENT));

        assertThat(
                        java.util.Objects.requireNonNull(
                                        needs.git("https://forge.example/team/r.git", "fetch"))
                                .instance()
                                .adapter())
                .isEqualTo("git");
    }

    // Harm: the organization's choice reaches a forge it says nothing of.
    @Test
    void atAnotherForgeTheOrganizationsAdapterDecidesNothing() throws Exception {
        final NeedCredentials needs = central();

        assertThat(
                        java.util.Objects.requireNonNull(
                                        needs.gitNeed(
                                                "https://unknown.stub.invalid/r.git", "fetch"))
                                .instance()
                                .adapter())
                .isEqualTo("git");
        assertThatThrownBy(() -> needs.reviewInstance(NOWHERE, null))
                .isInstanceOf(CredentialRefusal.class);
    }

    // Harm: a client that already names the adapter's instance is told the address is ambiguous.
    @Test
    void aNeedThatNamesItsInstanceIsAnsweredWithoutLookingAtTheAddress() throws Exception {
        final PoreloContext context = context();
        org.fuin.porelo.app.InstalledForges.two(context, dir);
        final Path file = OrganizationForge.file(context);
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                "adapter: git\nsettings:\n  repository: "
                        + CENTRAL
                        + "\n  forge_adapter: forge-b\n");
        CredentialSeams.recordOnly(new CredentialDeclarations(context), held("forge-b"));

        final var answer =
                new org.fuin.porelo.app.vault.CredentialNeeds(context)
                        .check(
                                new org.fuin.porelo.app.vault.CredentialNeeds.Need(
                                        new Credential.Instance(
                                                "forge-b", "https://forge.example/", null),
                                        null,
                                        "review",
                                        null,
                                        NeedCredentials.PERSON,
                                        null,
                                        null));

        assertThat(java.util.Objects.requireNonNull(answer.record()).id())
                .as("%s", answer)
                .isEqualTo("forge-b-token");
    }

    private static org.fuin.porelo.core.project.ServiceInstance inProject(
            final String adapter, final String credential) {
        return new org.fuin.porelo.core.project.ServiceInstance(
                adapter, "https://forge.example/", credential);
    }

    // Harm: a project file, which comes from the repository, sends the person's token at the
    // organization's forge to an adapter the organization did not name.
    @Test
    void atTheOrganizationsForgeAProjectFileDoesNotNameAnotherAdapter() throws Exception {
        final NeedCredentials needs =
                central(
                        TestCredentials.of(
                                "VAR_GIT",
                                "token",
                                "https://forge.example/",
                                null,
                                "any",
                                Credential.Source.ENVIRONMENT));
        final URI pullRequest = URI.create("https://forge.example/team/r/pull/7");

        assertThat(needs.reviewInstance(pullRequest, inProject("forge-a", null)).adapter())
                .isEqualTo("forge-b");
        assertThat(
                        needs.reviewRepositoryInstance(
                                        "git@forge.example:team/r.git", inProject("forge-a", null))
                                .adapter())
                .isEqualTo("forge-b");
        assertThat(needs.reviewInstance(pullRequest, inProject("forge-b", "mine")).credential())
                .as("a project file that agrees still names its credential")
                .isEqualTo("mine");
    }
}
