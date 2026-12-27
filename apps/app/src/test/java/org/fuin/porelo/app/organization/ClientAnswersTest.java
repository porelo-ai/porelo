package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.InstalledForges;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.TestOrganization;
import org.fuin.porelo.client.PoreloClient;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.gittree.GitTreeStore;
import org.fuin.porelo.testing.OpeningRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code porelo} and {@code porelo-client}, each started as a program of its own on the same
 * account's folders, answer the same call the same. The organization is the kept one, so no forge
 * is asked, and the refresh a display starts afterwards is a program that does nothing.
 */
class ClientAnswersTest {

    @TempDir Path dir;

    private RegistryCheckout machine;

    private BothPrograms programs;

    @BeforeEach
    void organization() throws Exception {
        machine = new RegistryCheckout(dir);
        programs = new BothPrograms(dir);
        final TestOrganization organization = new TestOrganization(machine);
        organization.filed("michael");
        organization
                .writes()
                .addProject(organization.change("michael", "michael", "demo"), "demo", "michael");
        final XdgPaths xdg = machine.paths.xdg();
        final Path card = xdg.config().resolve("identity/card");
        Files.createDirectories(card.getParent());
        Files.writeString(card, organization.card("michael"));
        InstalledForges.install(machine.context(), dir, "forge-a", InstalledForges.ANY_HOST, true);
        GitTreeStore.at(
                        new OpeningRunner(
                                machine.runner,
                                command ->
                                        machine.runner.run(
                                                new org.fuin.porelo.core.process.Command(
                                                        command.arguments().stream()
                                                                .map(
                                                                        argument ->
                                                                                TestOrganization
                                                                                                .ADDRESS
                                                                                                .equals(
                                                                                                        argument)
                                                                                        ? organization
                                                                                                .repo
                                                                                                .toString()
                                                                                        : argument)
                                                                .toList(),
                                                        command.workingDirectory(),
                                                        command.environment(),
                                                        command.input(),
                                                        command.inheritsEnvironment(),
                                                        command.binaryInput()))),
                        TestOrganization.ADDRESS,
                        "acme",
                        "forge.example.org",
                        FetchAccess.NONE,
                        xdg.state().resolve("organization"))
                .read(machine.forge);
    }

    @AfterEach
    void close() throws IOException {
        programs.close();
        machine.close();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "org --json",
                "org card michael --json",
                "identity show --json",
                "project list --json",
                "settings --json"
            })
    void aCallThatAnswersIsAnsweredTheSame(final String call) throws Exception {
        final BothPrograms.Answer porelo = programs.ask(PoreloCli.class, call.split(" "));
        final BothPrograms.Answer client = programs.ask(PoreloClient.class, call.split(" "));

        assertThat(porelo.exit()).as("porelo %s: %s", call, porelo.err()).isZero();
        assertThat(client.exit()).as("porelo-client %s: %s", call, client.err()).isZero();
        assertThat(client.fields()).isEqualTo(porelo.fields());
        assertThat(client.err()).isEqualTo(porelo.err());
    }

    @Test
    void aProjectIsAnsweredTheSameButForWhatItsTransportsAreLent() throws Exception {
        final BothPrograms.Answer porelo =
                programs.ask(PoreloCli.class, "project", "show", "demo", "--json");
        final BothPrograms.Answer client =
                programs.ask(PoreloClient.class, "project", "show", "demo", "--json");

        assertThat(porelo.exit()).as(porelo.err()).isZero();
        assertThat(client.exit()).as(client.err()).isZero();
        final Map<String, @Nullable Object> expected = porelo.fields();
        assertThat(expected.remove("lent")).isEqualTo(Map.of());
        assertThat(client.fields()).isEqualTo(expected);
        assertThat(client.err()).isEqualTo(porelo.err());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "org card nobody --json",
                "project show nothing --json",
                "org person proposals --json",
                "task certify fix --host michael@wharf6",
                "task certify fix --host wharf6 --project demo",
                "task certify porelo-fix --host michael@wharf6 --project demo",
                "task certify fix --host michael@wharf6 --project demo",
                "org nonsense"
            })
    void aRefusalIsTheSame(final String call) throws Exception {
        final BothPrograms.Answer porelo = programs.ask(PoreloCli.class, call.split(" "));

        assertThat(porelo.exit()).isNotZero();
        assertThat(programs.ask(PoreloClient.class, call.split(" "))).isEqualTo(porelo);
    }
}
