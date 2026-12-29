package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.account.ForgeServices;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.ForgeDirectory;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A forge no installed adapter covers is asked of nothing, and says so. */
class ForgeServicesTest {

    private static final String TOKEN = "marker";

    @TempDir private Path dir;

    private PoreloContext machine() {
        return new PoreloContext(
                new ProcessCommandRunner(),
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                arguments -> 0);
    }

    private PoreloContext machineWithRuntime(final Path runtime) {
        return new PoreloContext(
                new ProcessCommandRunner(),
                new PoreloPaths(
                        XdgPaths.of(
                                name -> "XDG_RUNTIME_DIR".equals(name) ? runtime.toString() : null,
                                dir),
                        dir.resolve("bin")),
                arguments -> 0);
    }

    private Path install(final String name, final List<String> forms, final boolean directory)
            throws IOException {
        return InstalledForges.install(machine(), dir, name, forms, directory);
    }

    @Test
    void anAdapterAdvertisingAPathOfAnotherRepositoryIsNeverLentTheToken() throws IOException {
        final Path marker = install("pathy", List.of("https://forge.example.org/o/"), true);

        final ForgeDirectory directory =
                ForgeServices.directory(
                        machine(),
                        null,
                        ForgeAddress.of("https://forge.example.org/acme/org"),
                        TOKEN);

        assertThat(directory.tokenAccount().state())
                .as("an adapter covering only /o/ covers nothing of acme/org, so none is asked")
                .isEqualTo(ForgeDirectory.TokenState.NOT_REACHED);
        assertThat(marker)
                .as("the adapter was never started, so never lent the token")
                .doesNotExist();
        assertThatThrownBy(
                        () ->
                                ForgeServices.readKeys(
                                        machine(),
                                        new OrganizationForge(
                                                "git@forge.example.org:acme/org.git", null),
                                        TOKEN))
                .isInstanceOf(Refused.class);
        assertThat(marker).doesNotExist();
    }

    @Test
    void aMoreSpecificAdapterWithoutTheDirectoryIsARefusalNeverAFallbackToAWildcard()
            throws IOException {
        final Path specific =
                install("specific", List.of("https://forge.example.org/acme/"), false);
        final Path wild = install("wild", List.of("https://<host>/"), true);

        final ForgeDirectory directory =
                ForgeServices.directory(
                        machine(),
                        null,
                        ForgeAddress.of("https://forge.example.org/acme/org"),
                        TOKEN);

        assertThat(directory.tokenAccount().state())
                .isEqualTo(ForgeDirectory.TokenState.NOT_REACHED);
        assertThat(wild).as("the wildcard adapter is never lent the token").doesNotExist();
        assertThat(specific).doesNotExist();
        assertThatThrownBy(
                        () ->
                                ForgeServices.readKeys(
                                        machine(),
                                        new OrganizationForge(
                                                "git@forge.example.org:acme/org.git", null),
                                        TOKEN))
                .isInstanceOf(Refused.class);
        assertThat(wild).doesNotExist();
    }

    /**
     * Harm: commands of their own name one question in two ways, or not at all, and each of them
     * fetches and checks the organization again.
     */
    @Test
    void aCommandThatAskedNoAdapterYetNamesItsQuestionTheSameInEveryProcess() throws IOException {
        final Path started = install("covering", List.of("https://forge.example.org/"), true);

        assertThat(
                        ForgeServices.question(
                                        machine(),
                                        new OrganizationForge(
                                                "https://forge.example.org/acme/org.git",
                                                "covering"))
                                .orElseThrow()
                                .identity())
                .isEqualTo(
                        "[\"https://forge.example.org/acme/org.git\",\"covering\","
                                + "\"https://forge.example.org/\",[],[]]");
        assertThat(started).as("described, never asked anything").doesNotExist();
    }

    @Test
    void aRuntimeDirectoryThatCannotBeMadeIsNamedNeverReportedAsNoAdapterCovering()
            throws IOException {
        install("covering", List.of("https://forge.example.org/"), true);
        final Path blocker = Files.writeString(dir.resolve("blocker"), "file");
        final Path runtime = blocker.resolve("run");

        assertThatThrownBy(
                        () ->
                                ForgeServices.readKeys(
                                        machineWithRuntime(runtime),
                                        new OrganizationForge(
                                                "git@forge.example.org:acme/org.git", null),
                                        TOKEN))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY);
                            assertThat(refused.getMessage())
                                    .contains(runtime.resolve("porelo").toString())
                                    .doesNotContain("no installed forge adapter covers")
                                    .doesNotContain(TOKEN);
                        });
    }

    @Test
    void readKeysOfAForgeNoAdapterCoversAreRefusedAndSayWhich() {
        assertThatThrownBy(
                        () ->
                                ForgeServices.readKeys(
                                        machine(),
                                        new OrganizationForge(
                                                "git@forge.example.org:acme/org.git", null),
                                        TOKEN))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY);
                            assertThat(refused.getMessage())
                                    .contains("no installed forge adapter covers forge.example.org")
                                    .doesNotContain(TOKEN);
                        });
    }

    @Test
    void aDirectoryOfAForgeNoAdapterCoversSaysNothingAndNeverCallsAnything() {
        final ForgeDirectory directory =
                ForgeServices.directory(
                        machine(),
                        null,
                        ForgeAddress.of("git@forge.example.org:acme/org.git"),
                        TOKEN);

        assertThat(directory.tokenAccount().state())
                .isEqualTo(ForgeDirectory.TokenState.NOT_REACHED);
        assertThat(directory.profile("alice")).isEmpty();
        assertThat(directory.signingKeys("alice")).isEmpty();
    }

    @Test
    void aForgeNotReachedSafelyIsRefusedBeforeAnyTokenIsLentAndTheTokenIsNotNamed() {
        assertThatThrownBy(
                        () -> ForgeServices.requireSecure(URI.create("http://forge.example.org")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is not an https address of a forge")
                .hasMessageNotContaining(TOKEN);
        ForgeServices.requireSecure(URI.create("https://forge.example.org"));
        ForgeServices.requireSecure(URI.create("http://127.0.0.1:3000"));
        assertThatThrownBy(
                        () ->
                                ForgeServices.requireSecure(
                                        URI.create("https://user:pw@forge.example.org")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static final String CENTRAL = "git@forge.example.org:acme/organization.git";

    private static final ForgeAddress CENTRAL_FORGE = ForgeAddress.of(CENTRAL);

    // Harm: with a second forge adapter installed, nothing at the organization's forge is asked any
    // more, or the token goes to the adapter the settings do not name.
    @Test
    void theOrganizationsForgeIsAskedThroughTheAdapterItNamesAmongTwoForAnyHost()
            throws IOException {
        final Path first = install("forge-a", InstalledForges.ANY_HOST, true);
        final Path second = install("forge-b", InstalledForges.ANY_HOST, true);
        final OrganizationForge organization = new OrganizationForge(CENTRAL, "forge-b");

        ForgeServices.directory(machine(), organization, CENTRAL_FORGE, TOKEN).tokenAccount();

        assertThat(second).as("the named adapter was started").exists();
        assertThat(first).as("the other is never lent the token").doesNotExist();
    }

    // Harm: the settings change between the token's look-up and the forge's opening, and the token
    // of one adapter goes to another.
    @Test
    void theAdapterPassedInIsTakenWhateverTheSettingsNameByThen() throws IOException {
        final Path first = install("forge-a", InstalledForges.ANY_HOST, true);
        final Path second = install("forge-b", InstalledForges.ANY_HOST, true);
        settings("forge-a");

        ForgeServices.directory(
                        machine(), new OrganizationForge(CENTRAL, "forge-b"), CENTRAL_FORGE, TOKEN)
                .tokenAccount();

        assertThat(second).exists();
        assertThat(first).doesNotExist();
    }

    // Harm: the organization's choice decides at a forge it says nothing of.
    @Test
    void anotherForgeIsChosenByItsAddressAsBefore() throws IOException {
        final Path first = install("forge-a", InstalledForges.ANY_HOST, true);
        final Path second = install("forge-b", InstalledForges.ANY_HOST, true);

        final ForgeDirectory directory =
                ForgeServices.directory(
                        machine(),
                        new OrganizationForge(CENTRAL, "forge-b"),
                        ForgeAddress.of("https://other.example.org/acme/org"),
                        TOKEN);

        assertThat(directory.tokenAccount().state())
                .isEqualTo(ForgeDirectory.TokenState.NOT_REACHED);
        assertThat(first).doesNotExist();
        assertThat(second).doesNotExist();
    }

    // Harm: a named adapter that is gone is replaced by whatever else is installed.
    @Test
    void aNamedAdapterThatIsNotInstalledIsRefusedByItsName() throws IOException {
        final Path other = install("forge-a", InstalledForges.ANY_HOST, true);

        assertThatThrownBy(
                        () ->
                                ForgeServices.readKeys(
                                        machine(),
                                        new OrganizationForge(CENTRAL, "forge-b"),
                                        TOKEN))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY))
                .hasMessageContaining("forge-b")
                .hasMessageContaining(
                        "porelo setup --organization " + CENTRAL + " --forge-adapter NAME")
                .hasMessageNotContaining(TOKEN);
        assertThat(other).doesNotExist();
    }

    // Harm: the forge's repositories are listed with a credential the named adapter never gets, or
    // not at all, since two adapters cover the host.
    @Test
    void anInstanceAtTheOrganizationsForgeIsCoveredByTheNamedAdapterAlone() throws Exception {
        install("forge-a", InstalledForges.ANY_HOST, true);
        install("forge-b", InstalledForges.ANY_HOST, true);
        settings("forge-b");

        final ForgeServices.Installed installed = ForgeServices.directories(machine());

        assertThat(installed.covers("forge-b", "https://forge.example.org/")).isTrue();
        assertThat(installed.covers("forge-a", "https://forge.example.org/")).isFalse();
        assertThat(ForgeServices.covers(machine(), CENTRAL)).isTrue();
        assertThat(ForgeServices.covers(machine(), "https://other.example.org/acme/org")).isFalse();
    }

    private void settings(final String adapter) throws IOException {
        final Path file = OrganizationForge.file(machine());
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                "adapter: git\nsettings:\n  repository: "
                        + CENTRAL
                        + "\n  forge_adapter: "
                        + adapter
                        + "\n");
    }

    // Harm: settings that do not read stop the listing of every forge, and the person is not told
    // which file to mend.
    @Test
    void settingsThatDoNotReadAreNamedWhereTheForgesAreListed() throws IOException {
        final Path file = OrganizationForge.file(machine());
        Files.createDirectories(file.getParent());
        Files.writeString(file, "adapter: [marker");

        assertThatThrownBy(() -> ForgeServices.directories(machine()))
                .isInstanceOf(org.fuin.porelo.build.api.BuildReaderException.class)
                .hasMessageContaining("organization.yml does not read")
                .hasMessageNotContaining("marker");
    }
}
