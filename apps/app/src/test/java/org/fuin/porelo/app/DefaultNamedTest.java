package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.DefaultNamed;
import org.fuin.porelo.app.model.RepositoryAllowance;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.RepositorySettings.Asked;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which repositories of {@code default} a project of the organization names. */
class DefaultNamedTest {

    private static final String ORIGIN = "https://forge.example/acme/shop.git";

    private static final List<Asked> ASKED =
            List.of(new Asked("egress.domains[build.example.org]", "build.example.org", "", false));

    @TempDir Path root;

    private PoreloContext context;

    private Path checkout;

    @BeforeEach
    void machine() throws Exception {
        context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(XdgPaths.of(key -> null, root), root.resolve("bin")),
                        args -> 0,
                        key -> null);
        checkout = Files.createDirectories(root.resolve("work/shop")).toRealPath();
        PlacedFixture.place(
                context,
                "acme",
                "project:\n  name: acme\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\n"
                        + "repositories:\n  storefront:\n    upstream: \""
                        + ORIGIN
                        + "\"\n");
    }

    // Harm: a repository the organization's project took keeps its tasks in 'default', unoffered.
    @Test
    void aCheckoutWhoseOriginTheOrganizationNamesIsOffered() throws Exception {
        new DefaultProject(context).add(checkout.toString(), "shop", checkout.toString(), ORIGIN);

        assertThat(DefaultNamed.all(context))
                .containsExactly(
                        new DefaultNamed.Named("shop", checkout.toString(), "acme", "storefront"));
        assertThat(DefaultNamed.of(context, "shop"))
                .extracting(DefaultNamed.Named::removal)
                .isEqualTo("porelo project default remove shop");
    }

    // Harm: a repository nobody else names would be offered for removal, and its work lose its
    // home.
    @Test
    void aRepositoryNoProjectNamesIsNotOffered() throws Exception {
        new DefaultProject(context)
                .add(
                        checkout.toString(),
                        "shop",
                        checkout.toString(),
                        "https://forge.example/someone/else.git");
        new DefaultProject(context).add("https://forge.example/acme/other.git", null, "");

        assertThat(DefaultNamed.all(context)).isEmpty();
        assertThat(DefaultNamed.of(context, "shop")).isNull();
        assertThat(new DefaultProject(context).entries()).hasSize(2);
    }

    // Harm: a repository added later under the name of a removed one starts with the removed one's
    // yes, and its files add settings nobody was asked about.
    @Test
    void aRemovedRepositoryIsAskedAboutAsNewWhenAddedAgain() throws Exception {
        new DefaultProject(context).add(checkout.toString(), "shop", checkout.toString(), ORIGIN);
        final RepositoryAllowance allowance = new RepositoryAllowance(context);
        allowance.allow("shop", ASKED);
        assertThat(allowance.notAllowed("shop", ASKED)).isEmpty();

        assertThat(DefaultNamed.remove(context, List.of(), "shop"))
                .isInstanceOf(DefaultNamed.Removal.Removed.class);
        new DefaultProject(context).add(checkout.toString(), "shop", checkout.toString(), ORIGIN);

        assertThat(allowance.notAllowed("shop", ASKED)).isEqualTo(ASKED);
        assertThat(Files.exists(context.paths().xdg().state().resolve("default/allowed/shop.json")))
                .isFalse();
    }

    // Harm: a refused removal that forgot the yes would ask again for a repository still in use.
    @Test
    void aRefusedRemovalKeepsWhatWasAllowed() throws Exception {
        new DefaultProject(context).add(checkout.toString(), "shop", checkout.toString(), ORIGIN);
        final RepositoryAllowance allowance = new RepositoryAllowance(context);
        allowance.allow("shop", ASKED);
        final TaskInventory.Task working =
                TaskInventory.Task.builder()
                        .name("porelo-default_work")
                        .project("default")
                        .securityClass(null)
                        .state("Up")
                        .running(true)
                        .helpers(0)
                        .agent("example")
                        .mode("AGENT")
                        .prompt(null)
                        .branch(null)
                        .since("now")
                        .activity(TaskInventory.Activity.WORKING)
                        .waitingFor(null)
                        .clearance(null)
                        .label(null)
                        .waiting(0)
                        .startAction("RUNNING")
                        .startDetail("")
                        .repository("shop")
                        .build();

        assertThat(DefaultNamed.remove(context, List.of(working), "shop"))
                .isInstanceOf(DefaultNamed.Removal.InUse.class);
        assertThat(DefaultNamed.remove(context, List.of(), "nothere"))
                .isInstanceOf(DefaultNamed.Removal.NotThere.class);

        assertThat(allowance.notAllowed("shop", ASKED)).isEmpty();
    }
}
