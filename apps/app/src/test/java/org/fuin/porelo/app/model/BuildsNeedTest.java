package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.RootOwnedFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Builds are read with the credential their need picks, found by instance, service and holder. */
class BuildsNeedTest {

    private static final String ADDRESS = "https://forge.example/";

    @TempDir Path dir;

    private Map<String, String> environment = Map.of("PERSON_TOKEN", "marker");

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(xdg, dir.resolve("bin")),
                args -> 0,
                name -> environment.get(name));
    }

    /** The forge settings are root's on a host; a test's are its own. */
    private static final RootOwnedFile.Attributes ROOTS =
            path -> Map.of("uid", 0, "mode", Files.isDirectory(path) ? 0040755 : 0100644);

    private static Builds at(final String address, final String credential) {
        return new Builds("forgejo", address, "", Builds.FAILURE, credential);
    }

    private static Credential token(
            final String id,
            final Credential.Holder holder,
            final Credential.Scope exception,
            final String variable) {
        return new Credential(
                id,
                new Credential.Instance("forgejo", ADDRESS, null),
                exception,
                holder,
                null,
                "token",
                Map.of(),
                Map.of(),
                Credential.Source.ENVIRONMENT,
                variable,
                null,
                false);
    }

    private PoreloContext host(final String forgeConf, final boolean program) throws IOException {
        final PoreloContext context = context();
        if (program) {
            Files.createDirectories(context.paths().hostProgram().getParent());
            Files.writeString(context.paths().hostProgram(), "");
        }
        Files.createDirectories(context.paths().hostDirectory());
        Files.writeString(context.paths().hostDirectory().resolve("forge.conf"), forgeConf);
        return context;
    }

    @Test
    void theNeedNamesTheInstanceTheServiceTheFunctionAndThePerson() {
        final CredentialNeed need = BuildsNeed.of(at(ADDRESS, null), null, BuildsNeed.READ_LOG);

        assertThat(need.instance().adapter()).isEqualTo("forgejo");
        assertThat(need.instance().address()).isEqualTo(ADDRESS);
        assertThat(need.service()).isEqualTo("build");
        assertThat(need.function()).isEqualTo("read-log");
        assertThat(need.holder()).isEqualTo(NeedCredentials.PERSON);
    }

    @Test
    void thePersonsCredentialForTheInstanceReadsTheBuilds() throws Exception {
        final PoreloContext context = context();
        new CredentialDeclarations(context)
                .recordOnly(token("forge-person", NeedCredentials.PERSON, null, "PERSON_TOKEN"));
        final NeedCredentials needs = new NeedCredentials(context);

        final Credential found = BuildsNeed.credential(needs, at(ADDRESS, null), null);

        assertThat(found.id()).isEqualTo("forge-person");
        assertThat(BuildsNeed.token(needs, found)).isEqualTo("marker");
        assertThat(BuildsNeed.missing(context, at(ADDRESS, null), null, "restart", ROOTS)).isNull();
    }

    @Test
    void anOrganizationsExceptionForBuildsIsChosenOverThePersonsCredential() throws Exception {
        final PoreloContext context = context();
        environment = Map.of("PERSON_TOKEN", "marker", "ORG_TOKEN", "other-marker");
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        declarations.recordOnly(
                token("forge-person", NeedCredentials.PERSON, null, "PERSON_TOKEN"));
        declarations.recordOnly(
                token(
                        "forge-org-builds",
                        NeedCredentials.PERSON,
                        new Credential.Scope("build", List.of()),
                        "ORG_TOKEN"));
        final NeedCredentials needs = new NeedCredentials(context);

        final Credential found = BuildsNeed.credential(needs, at(ADDRESS, null), null);

        assertThat(found.id()).isEqualTo("forge-org-builds");
        assertThat(BuildsNeed.token(needs, found)).isEqualTo("other-marker");
    }

    @Test
    void anExceptionForAnotherServiceNeverReadsTheBuilds() throws Exception {
        final PoreloContext context = context();
        new CredentialDeclarations(context)
                .recordOnly(
                        token(
                                "forge-review",
                                NeedCredentials.PERSON,
                                new Credential.Scope("review", List.of()),
                                "PERSON_TOKEN"));

        assertThatThrownBy(
                        () ->
                                BuildsNeed.credential(
                                        new NeedCredentials(context), at(ADDRESS, null), null))
                .isInstanceOf(NoCredential.class)
                .hasMessageContaining("build: read-status")
                .hasMessageContaining("forgejo@https://forge.example/")
                .hasMessageContaining("person");
    }

    @Test
    void aTasksCredentialNeverReadsThePersonsBuilds() throws Exception {
        final PoreloContext context = context();
        new CredentialDeclarations(context)
                .recordOnly(
                        token(
                                "forge-task",
                                new Credential.Holder("TASK", "porelo-p-task"),
                                null,
                                "PERSON_TOKEN"));

        assertThatThrownBy(
                        () ->
                                BuildsNeed.credential(
                                        new NeedCredentials(context), at(ADDRESS, null), null))
                .isInstanceOf(NoCredential.class);
    }

    @Test
    void aCredentialHeldByATaskNeverAnswersThePersonsBuildsNeedAtTheSameAddress() throws Exception {
        final PoreloContext context = context();
        environment = Map.of("PERSON_TOKEN", "marker", "TASK_TOKEN", "task-marker");
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        declarations.recordOnly(
                token("forge-person", NeedCredentials.PERSON, null, "PERSON_TOKEN"));
        final Credential.Holder task = new Credential.Holder("TASK", "porelo-p-task");
        declarations.recordOnly(token("forge-task", task, null, "TASK_TOKEN"));
        final NeedCredentials needs = new NeedCredentials(context);
        final CredentialNeed person =
                BuildsNeed.of(at(ADDRESS, null), null, BuildsNeed.READ_STATUS);
        final CredentialNeed asTask =
                new CredentialNeed(
                        person.instance(), person.service(), person.function(), task, null, null);

        assertThat(needs.answerKinds(person, BuildsNeed.KINDS).id()).isEqualTo("forge-person");
        assertThat(BuildsNeed.credential(needs, at(ADDRESS, null), null).id())
                .as("the builds are read by the person, whatever a task holds at the address")
                .isEqualTo("forge-person");
        assertThat(needs.answerKinds(asTask, BuildsNeed.KINDS).id()).isEqualTo("forge-task");
    }

    @Test
    void aCredentialTheProjectNamesIsUsedWhenItFitsAndRefusedWhenItDoesNot() throws Exception {
        final PoreloContext context = context();
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        declarations.recordOnly(
                token("forge-person", NeedCredentials.PERSON, null, "PERSON_TOKEN"));
        declarations.recordOnly(
                token(
                        "forge-review",
                        NeedCredentials.PERSON,
                        new Credential.Scope("review", List.of()),
                        "PERSON_TOKEN"));
        final NeedCredentials needs = new NeedCredentials(context);

        assertThat(BuildsNeed.credential(needs, at(ADDRESS, "forge-person"), null).id())
                .isEqualTo("forge-person");
        assertThatThrownBy(() -> BuildsNeed.credential(needs, at(ADDRESS, "forge-review"), null))
                .as(
                        "a credential for reviews does not read builds, and declaring it again is no fix")
                .isNotInstanceOf(NoCredential.class)
                .isInstanceOf(CredentialRefusal.class)
                .hasMessage(
                        "credential 'forge-review' does not fit build: read-status at"
                                + " forgejo@https://forge.example/ for person");
        assertThatThrownBy(
                        () ->
                                BuildsNeed.missing(
                                        context,
                                        at(ADDRESS, "forge-review"),
                                        null,
                                        "restart",
                                        ROOTS))
                .as("never a MissingCredential proposing to declare the id again")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("does not fit build: read-status");
        assertThatThrownBy(
                        () -> BuildsNeed.credential(needs, at(ADDRESS, "nothing-by-that-id"), null))
                .isInstanceOf(NoCredential.class);
    }

    @Test
    void aMissingValueIsAskedAgainByTheNeedWhenTheProjectNamedNoCredential() throws Exception {
        final PoreloContext context = context();
        environment = Map.of();
        new CredentialDeclarations(context)
                .recordOnly(token("forge-old", NeedCredentials.PERSON, null, "PERSON_TOKEN"));
        final MissingCredential missing =
                BuildsNeed.missing(context, at(ADDRESS, null), null, "restart", ROOTS);
        assertThat(missing).isNotNull();
        assertThat(missing.credential()).isEqualTo("forge-old");

        // The person replaces it by another, which holds a value.
        Files.delete(context.paths().vault().credentialRegistry());
        environment = Map.of("OTHER_TOKEN", "marker");
        new CredentialDeclarations(context)
                .recordOnly(token("forge-new", NeedCredentials.PERSON, null, "OTHER_TOKEN"));

        assertThat(BuildsNeed.answered(context, missing, false))
                .as("the need is asked again, not the id that was found")
                .isTrue();
        assertThat(BuildsNeed.answered(context, missing, true))
                .as("a project that named the credential keeps waiting for that one")
                .isFalse();
    }

    @Test
    void verdictsAndLogsAreNotReadWithTwoCredentials() throws Exception {
        final PoreloContext context = context();
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        declarations.recordOnly(
                token("forge-person", NeedCredentials.PERSON, null, "PERSON_TOKEN"));
        declarations.recordOnly(
                token(
                        "forge-logs",
                        NeedCredentials.PERSON,
                        new Credential.Scope("build", List.of("read-log")),
                        "PERSON_TOKEN"));

        assertThatThrownBy(
                        () ->
                                BuildsNeed.credential(
                                        new NeedCredentials(context), at(ADDRESS, null), null))
                .isInstanceOf(CredentialRefusal.class)
                .hasMessageContaining("'forge-person' for their verdicts")
                .hasMessageContaining("'forge-logs' for their logs");
    }

    @Test
    void noCredentialIsMissingByInstanceServiceAndHolderWithTheCommandThatDeclaresIt() {
        final MissingCredential missing =
                BuildsNeed.missing(context(), at(ADDRESS, null), null, "restart", ROOTS);

        assertThat(missing).isNotNull();
        assertThat(missing.credential()).as("no credential answers").isNull();
        assertThat(missing.words())
                .contains("build: read-status")
                .contains("forgejo@https://forge.example/")
                .contains("person");
        assertThat(missing.storeCommand())
                .startsWith("porelo", "credentials", "declare", "--id", "forgejo-forge-example")
                .contains("--instance", "forgejo@https://forge.example/", "--holder", "PERSON");
        assertThat(missing.asMap().get("need"))
                .isEqualTo(
                        Map.of(
                                "instance",
                                Map.of("adapter", "forgejo", "address", ADDRESS),
                                "service",
                                "build",
                                "function",
                                "read-status",
                                "holder",
                                Map.of("kind", "PERSON")));
        assertThat(MissingCredential.read(missing.asMap())).isEqualTo(missing);
    }

    @Test
    void aCredentialWhoseValueIsNotThereIsMissingByItsId() throws Exception {
        final PoreloContext context = context();
        new CredentialDeclarations(context)
                .recordOnly(token("forge-person", NeedCredentials.PERSON, null, "UNSET_VARIABLE"));

        final MissingCredential missing =
                BuildsNeed.missing(context, at(ADDRESS, null), null, "ask-again", ROOTS);

        assertThat(missing).isNotNull();
        assertThat(missing.credential()).isEqualTo("forge-person");
        assertThat(missing.storeCommand()).contains("--id", "forge-person");
        assertThat(missing.afterStore()).isEqualTo("ask-again");
    }

    @Test
    void twoCredentialsOfOneNarrownessAreRefusedByName() throws Exception {
        final PoreloContext context = context();
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        declarations.recordOnly(token("forge-one", NeedCredentials.PERSON, null, "PERSON_TOKEN"));
        declarations.recordOnly(token("forge-two", NeedCredentials.PERSON, null, "PERSON_TOKEN"));

        assertThatThrownBy(
                        () ->
                                BuildsNeed.missing(
                                        context, at(ADDRESS, null), null, "restart", ROOTS))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("forge-one")
                .hasMessageContaining("forge-two");
    }

    @Test
    void onAHostItsOwnForgeIsMissingTheHostsOwnTokenAndNoOldName() throws IOException {
        final PoreloContext host =
                host("name=forge.example\naccount=f\nadapter=forgejo\ngit_port=3001\n", true);

        for (final String own :
                new String[] {
                    "http://127.0.0.1:3001/",
                    "HTTP://127.0.0.1:3001/",
                    "http://localhost:3001/",
                    "http://LOCALHOST:3001/",
                    "http://[::1]:3001/"
                }) {
            assertThat(BuildsNeed.onHostForge(host, at(own, null), ROOTS))
                    .as("the host's own forge, written as %s", own)
                    .isTrue();
        }
        final MissingCredential missing =
                BuildsNeed.missing(
                        host, at("http://127.0.0.1:3001/", null), null, "restart", ROOTS);
        assertThat(missing).isNotNull();
        assertThat(missing.storeCommand()).containsExactly("porelo", "host", "forge-token");
        assertThat(missing.words()).doesNotContain(".person");
        assertThat(missing.asMap().toString()).doesNotContain(".person");
    }

    @Test
    void anotherInstanceOnAHostAndAPublicForgeAreNoHostForge() throws IOException {
        final PoreloContext host =
                host("name=forge.example\naccount=f\nadapter=forgejo\ngit_port=3001\n", true);

        assertThat(BuildsNeed.onHostForge(host, at("http://127.0.0.1:3002/", null), ROOTS))
                .as("another instance on the same host")
                .isFalse();
        assertThat(BuildsNeed.onHostForge(host, at("https://forge.example/", null), ROOTS))
                .as("a public forge on a host")
                .isFalse();
        assertThat(
                        BuildsNeed.onHostForge(
                                host,
                                new Builds(
                                        "forge-a",
                                        "http://127.0.0.1:3001/",
                                        "",
                                        Builds.FAILURE,
                                        null),
                                ROOTS))
                .as("the host's forge is the host's forgejo, not another adapter at its address")
                .isFalse();
    }

    @Test
    void rootsForgeSettingsAloneNameTheHostsForgeWithoutTheHostProgram() throws IOException {
        assertThat(
                        BuildsNeed.onHostForge(
                                host(
                                        "name=forge.example\naccount=f\nadapter=forgejo\ngit_port=3001\n",
                                        false),
                                at("http://127.0.0.1:3001/", null),
                                ROOTS))
                .as("forge.conf decides, never whether the host program is there")
                .isTrue();
    }

    // Harm: a host whose settings name no adapter is told to store a credential of another kind.
    @Test
    void aHostForgeWithoutItsAdapterIsRefusedAndOneWithoutAnAccountIsNoHostForge()
            throws IOException {
        final Builds own = at("http://127.0.0.1:3001/", null);

        assertThatThrownBy(
                        () ->
                                BuildsNeed.onHostForge(
                                        host(
                                                "name=forge.example\naccount=f\ngit_port=3001\n",
                                                true),
                                        own,
                                        ROOTS))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("names no valid adapter");
        assertThat(BuildsNeed.onHostForge(host("host=workshop\naccount=\n", true), own, ROOTS))
                .isFalse();
    }

    @Test
    void theHostProgramWithoutForgeSettingsIsNoHostForge() throws IOException {
        final PoreloContext host = host("", true);
        Files.delete(host.paths().hostDirectory().resolve("forge.conf"));
        assertThat(BuildsNeed.onHostForge(host, at("http://127.0.0.1:3001/", null), ROOTS))
                .isFalse();
    }

    @Test
    void aHostWhoseForgeSettingsAreNotRootsOrDoNotReadRefusesByName() throws IOException {
        final PoreloContext host =
                host("name=forge.example\naccount=f\nadapter=forgejo\ngit_port=3001\n", true);
        assertThatThrownBy(
                        () ->
                                BuildsNeed.onHostForge(
                                        host,
                                        at("http://127.0.0.1:3001/", null),
                                        HostCentral.ATTRIBUTES))
                .as("a test's own file fails the root-ownership check")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("the host's forge settings at ")
                .hasMessageContaining("are not root's or do not read");
        final Path file = host.paths().hostDirectory().resolve("forge.conf");
        Files.delete(file);
        Files.createDirectory(file);
        assertThatThrownBy(
                        () ->
                                BuildsNeed.onHostForge(
                                        host, at("http://127.0.0.1:3001/", null), ROOTS))
                .as("a forge.conf that does not read")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("are not root's or do not read");
        assertThat(
                        BuildsNeed.onHostForge(
                                host, at("https://forge.example/", null), HostCentral.ATTRIBUTES))
                .as("a public forge needs no settings of the host")
                .isFalse();
    }

    /** The person's credential for one part of the instance alone. */
    private static Credential forPart(final String id, final String part, final String service) {
        return new Credential(
                id,
                new Credential.Instance("forgejo", ADDRESS, part),
                service == null ? null : new Credential.Scope(service, List.of()),
                NeedCredentials.PERSON,
                null,
                "token",
                Map.of(),
                Map.of(),
                Credential.Source.ENVIRONMENT,
                "PERSON_TOKEN",
                null,
                false);
    }

    @ParameterizedTest
    @CsvSource({
        "https://forge.example/team/app.git, team/app",
        "https://forge.example/team/app/, team/app",
        "https://forge.example:443/team/app, team/app",
        "git@forge.example:team/app.git, team/app",
        "ssh://git@forge.example:2222/team/app.git, team/app",
        // At another host, or in no part, the whole instance is asked.
        "https://elsewhere.example/team/app.git, ",
        "https://forge.example:8443/team/app.git, ",
        "http://forge.example/team/app.git, ",
        "https://forge.example/, ",
        "https://forge.example//team/app, ",
        "https://forge.example/team/../other/app, ",
        "https://forge.example/team/%2e%2e/other/app, ",
        "/srv/team/app.git, "
    })
    void theNeedNamesWhereInTheInstanceTheRepositoryLies(
            final String repository, final String path) {
        assertThat(BuildsNeed.of(at(ADDRESS, null), repository, BuildsNeed.READ_STATUS).instance())
                .isEqualTo(new Credential.Instance("forgejo", ADDRESS, path));
    }

    @Test
    void aCredentialForAPartReadsTheBuildsOfWhatLiesInItAlone() throws Exception {
        final PoreloContext context = context();
        new CredentialDeclarations(context).recordOnly(forPart("team-token", "team", null));
        final NeedCredentials needs = new NeedCredentials(context);

        for (final String named : new String[] {null, "team-token"}) {
            assertThat(
                            BuildsNeed.credential(
                                            needs,
                                            at(ADDRESS, named),
                                            "https://forge.example/team/app.git")
                                    .id())
                    .isEqualTo("team-token");
            for (final String outside :
                    new String[] {
                        "https://forge.example/teamwork/app.git",
                        "https://elsewhere.example/team/app.git",
                        null
                    }) {
                assertThatThrownBy(() -> BuildsNeed.credential(needs, at(ADDRESS, named), outside))
                        .as(named + " for " + outside)
                        .isInstanceOf(CredentialRefusal.class);
            }
        }
    }

    @Test
    void aPartsCredentialForAnotherServiceReadsNoBuilds() throws Exception {
        final PoreloContext context = context();
        new CredentialDeclarations(context).recordOnly(forPart("team-review", "team", "review"));

        assertThatThrownBy(
                        () ->
                                BuildsNeed.credential(
                                        new NeedCredentials(context),
                                        at(ADDRESS, null),
                                        "https://forge.example/team/app.git"))
                .isInstanceOf(NoCredential.class);
    }

    @Test
    void theRemedyDeclaresOneCredentialForTheInstanceAndNamesTheRepository() {
        final MissingCredential missing =
                BuildsNeed.missing(
                        context(),
                        at(ADDRESS, null),
                        "https://forge.example/team/app.git",
                        "restart",
                        ROOTS);

        assertThat(missing).isNotNull();
        assertThat(missing.words()).contains("https://forge.example/team/app");
        assertThat(String.join(" ", missing.storeCommand()))
                .contains("forgejo@https://forge.example/")
                .doesNotContain("team");
    }
}
