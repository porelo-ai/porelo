package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.MadeCheckouts;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Work in a checkout Porelo made never goes into it, whichever task pushed. */
class SourceApprovalTest {

    private static final String COMMIT = "c0ffee".repeat(6) + "c0ff";

    @TempDir Path dir;

    @Test
    void workOfTheStartThatMadeTheCheckoutGoesToItsSourcesAloneAndAnyOtherIntoIt()
            throws Exception {
        final PoreloContext plain =
                new PoreloContext(
                        new ProcessCommandRunner(),
                        new PoreloPaths(
                                new XdgPaths(
                                        dir.resolve("config"),
                                        dir.resolve("data"),
                                        dir.resolve("state"),
                                        dir.resolve("run"),
                                        dir.resolve("home")),
                                dir.resolve("bin")),
                        arguments -> 0);
        final MadeCheckouts checkouts = new MadeCheckouts(plain);
        final PoreloContext context =
                plain.withProjectReader(ProjectReader.placing(checkouts::placed));
        final Path made = Files.createDirectories(dir.resolve("both"));
        final Path own = Files.createDirectories(dir.resolve("own"));
        final DefaultProject projects = new DefaultProject(context);
        projects.add(made.toString(), "both", made.toString(), "");
        projects.add(own.toString(), "own", own.toString(), "");
        projects.file();
        checkouts.keep(new MadeCheckouts.Made(made.toString(), DefaultProject.NAME, "both"));

        final GitGate gate = gate(context, "both");
        assertThat(SourceApproval.made(context, DefaultProject.NAME, gate)).isTrue();
        assertThat(release(context, gate, "later"))
                .as("a later start in it is one in a checkout: nothing goes to a source")
                .isEmpty();
        new WorkTarget(WorkTarget.Kind.SOURCES, "", "").writeForGate(gate.mirror(), "probe");
        for (final String name : new String[] {"probe", "probe" + GitGate.RESCUED}) {
            assertThatThrownBy(() -> release(context, gate, name))
                    .as(name)
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("nowhere to go");
        }

        assertThat(SourceApproval.made(context, DefaultProject.NAME, gate(context, "own")))
                .isFalse();
        assertThat(release(context, gate(context, "own"), "probe")).isEmpty();
    }

    private static java.util.List<org.fuin.porelo.app.model.SourceReleases.Push> release(
            final PoreloContext context, final GitGate gate, final String name) {
        return SourceApproval.release(
                context,
                DefaultProject.NAME,
                gate,
                name,
                "porelo/" + name,
                COMMIT,
                new Caller.Owner("person"));
    }

    private static GitGate gate(final PoreloContext context, final String name) {
        final Project project = GateSupport.byName(context, DefaultProject.NAME);
        final Repository repository =
                project.allRepositories().stream()
                        .filter(each -> each.name().equals(name))
                        .findFirst()
                        .orElseThrow();
        return GateSupport.gate(context, project, repository, null, null);
    }
}
