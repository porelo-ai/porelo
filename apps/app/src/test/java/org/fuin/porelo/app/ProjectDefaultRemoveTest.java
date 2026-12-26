package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.project.ProjectDefaultCommand;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** {@code porelo project default remove} keeps a repository a task of {@code default} works on. */
class ProjectDefaultRemoveTest {

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private PoreloContext context;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    @BeforeEach
    void machine() throws Exception {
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
        context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        new DefaultProject(context).add("https://forge.example/acme/shop.git", "shop", "");
    }

    private int remove(final String name) {
        final ProjectDefaultCommand command = new ProjectDefaultCommand();
        command.setContext(context);
        return new CommandLine(command)
                .setOut(new PrintWriter(out, true))
                .setErr(new PrintWriter(err, true))
                .execute("remove", name);
    }

    private java.util.List<String> names() {
        return new DefaultProject(context)
                .entries().stream().map(DefaultProject.Entry::name).toList();
    }

    @Test
    void aRepositoryATaskOfDefaultWorksOnIsKeptNamingTheTask() {
        runner.answering(
                "ps",
                "porelo-default-shop\tUp 4 minutes\t1700000000\t0\tdefault\tguarded\tshop\t\n");

        final int code = remove("shop");

        assertThat(code).as("refused as 'project remove' refuses a project in use").isEqualTo(70);
        assertThat(err.toString())
                .as("the refusal names the repository and the task working on it")
                .contains("'shop'")
                .contains("porelo-default-shop");
        assertThat(out.toString()).as("nothing is said removed").doesNotContain("removed");
        assertThat(names()).as("the repository stays in 'default'").containsExactly("shop");
    }

    @Test
    void onceNoTaskWorksOnItTheRepositoryIsRemovedAsBefore() {
        runner.answering("ps", "");

        assertThat(remove("shop")).as("removed").isZero();
        assertThat(out.toString()).as("said").contains("removed  shop from 'default'");
        assertThat(names()).as("gone from 'default'").isEmpty();
    }

    @Test
    void aNameDefaultDoesNotHaveIsWrongUseNamingWhatItHolds() {
        runner.answering("ps", "");

        // Harm: 70 says Porelo failed, and sends a person or a script to failures.log for a typo.
        assertThat(remove("notes")).as("wrong use, not a failure of Porelo").isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the name, what 'default' holds and how to list it")
                .contains("'default' has no repository called 'notes'")
                .contains("it holds shop")
                .contains("porelo project default list");
        assertThat(names()).as("nothing is removed").containsExactly("shop");
    }
}
