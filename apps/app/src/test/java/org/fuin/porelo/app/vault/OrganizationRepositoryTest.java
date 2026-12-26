package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.TestOrganization;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.MergeRefused;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A person signs only into the repository their organization names: also for a project never
 * started here, and never on the word of an organization that cannot be read.
 */
class OrganizationRepositoryTest {

    private static final String ADDRESS = "https://forge.example.org/acme/demo.git";

    @TempDir private Path dir;

    private RegistryCheckout machine;

    private TestOrganization organization;

    private PoreloContext context;

    @BeforeEach
    void anOrganizationWithAProjectNobodyStarted() throws Exception {
        machine = new RegistryCheckout(dir);
        organization = new TestOrganization(machine);
        context =
                new PoreloContext(machine.runner, machine.paths, args -> 0, machine.environment());
        organization.filed("michael");
        for (final String project : java.util.List.of("demo", "unaddressed")) {
            organization
                    .writes()
                    .addProject(
                            organization.change("michael", "michael", "add-" + project),
                            project,
                            "michael");
        }
        organization
                .writes()
                .changeProjectRepository(
                        organization.change("michael", "michael", "address-demo"), "demo", ADDRESS);
    }

    @AfterEach
    void close() throws Exception {
        machine.close();
    }

    private OrganizationRepository repository(final PoreloContext of) throws Exception {
        final Path hostFiles = Files.createDirectories(dir.resolve("host-files"));
        return new OrganizationRepository(
                of,
                organization.opener(),
                new OrganizationProjects(of.paths().projects().organizationProjects(), hostFiles));
    }

    @Test
    void aListedProjectIsNamedThoughItWasNeverStartedHere() throws Exception {
        assertThat(repository(context).of("demo")).isEqualTo(ADDRESS);
        assertThat(repository(context).of("mine")).as("not the organization's").isNull();
        assertThat(repository(context).of("unaddressed")).as("no address filed yet").isNull();
    }

    @Test
    void onAHostOfTheProjectTheHostsOwnFileNamesItsRepository() throws Exception {
        final String placed = "https://forge.example.org/acme/placed.git";
        final OrganizationRepository repository = repository(context);
        Files.writeString(
                dir.resolve("host-files/demo.json"),
                "{\"project\":\"demo\",\"revision\":\"c0\",\"address\":\""
                        + placed
                        + "\",\"signing_keys\":[],\"repositories\":[]}");
        assertThat(repository.of("demo")).isEqualTo(placed);
    }

    @Test
    void anOrganizationOutOfReachIsRefusedForEveryProjectAlsoAfterItWasRead() throws Exception {
        assertThat(repository(context).of("demo")).isEqualTo(ADDRESS);
        organization.outOfReach();
        for (final String project : java.util.List.of("demo", "mine")) {
            assertThatThrownBy(() -> repository(context).of(project))
                    .isInstanceOf(MergeRefused.Unreadable.class)
                    .hasMessageContaining("cannot be read");
        }
    }

    @Test
    void aMachineWithoutAnOrganizationNamesNone() throws Exception {
        final Path home = Files.createDirectory(dir.resolve("another-home"));
        final PoreloContext alone =
                new PoreloContext(
                        machine.runner,
                        new PoreloPaths(XdgPaths.of(name -> null, home), home.resolve("bin")),
                        args -> 0,
                        name -> null);
        assertThat(repository(alone).of("demo")).isNull();
    }
}
