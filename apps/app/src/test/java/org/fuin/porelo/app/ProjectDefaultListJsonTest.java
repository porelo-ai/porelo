package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.project.ProjectDefaultCommand;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * {@code porelo project default list --json} answers the repositories of 'default' as one array.
 */
class ProjectDefaultListJsonTest {

    private static final String SHOP = "https://forge.example/acme/shop.git";

    private static final String TOOLS = "https://forge.example/acme/tools.git";

    @TempDir Path dir;

    private PoreloContext context;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    @BeforeEach
    void machine() {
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
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private int run(final String... args) {
        final ProjectDefaultCommand command = new ProjectDefaultCommand();
        command.setContext(context);
        return new CommandLine(command)
                .setOut(new PrintWriter(out, true))
                .setErr(new PrintWriter(err, true))
                .execute(args);
    }

    private List<?> answer() {
        return (List<?>) Json.parse(out.toString());
    }

    private static Map<Object, Object> map(final Object entry) {
        return new java.util.LinkedHashMap<>((Map<?, ?>) entry);
    }

    private void held(final String json) throws Exception {
        // Where DefaultProject keeps its entries, written as an older or hand-edited record is.
        final Path file =
                context.paths()
                        .xdg()
                        .state()
                        .resolve(DefaultProject.NAME)
                        .resolve("repositories.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, json);
    }

    @Test
    void eachRepositoryIsAnEntryInHeldOrderWithItsUsabilityAndClaim() throws Exception {
        held(
                "[{\"name\":\"shop\",\"upstream\":\""
                        + SHOP
                        + "\"},{\"name\":\"Not A Name\",\"upstream\":\"https://forge.example/x.git\"},"
                        + "{\"name\":\"tools\",\"upstream\":\""
                        + TOOLS
                        + "\"}]");
        PlacedFixture.place(
                context,
                "acme",
                "project:\n  name: acme\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\n"
                        + "repositories:\n  tools:\n    upstream: \""
                        + TOOLS
                        + "\"\n");

        final int code = run("list", "--json");

        assertThat(code).isZero();
        final List<?> entries = answer();
        assertThat(entries).as("one entry per repository, in held order").hasSize(3);
        final Map<Object, Object> shop = map(entries.get(0));
        assertThat(shop)
                .as("name, upstream, usable and claimedBy of a usable, unclaimed repository")
                .containsEntry("name", "shop")
                .containsEntry("upstream", SHOP)
                .containsEntry("usable", true)
                .containsEntry("claimedBy", null)
                .containsOnlyKeys("name", "upstream", "usable", "claimedBy");
        final Map<Object, Object> unusable = map(entries.get(1));
        assertThat(unusable)
                .as("an entry no task can use is listed, not usable")
                .containsEntry("name", "Not A Name")
                .containsEntry("usable", false)
                .containsEntry("claimedBy", null);
        final Map<Object, Object> tools = map(entries.get(2));
        assertThat(tools).containsEntry("name", "tools").containsEntry("usable", true);
        assertThat(tools)
                .as("claimedBy is the whole text naming the place that already claims the upstream")
                .containsEntry("claimedBy", "'acme' names this repository as 'tools'");
        assertThat(err.toString()).isEmpty();

        out.getBuffer().setLength(0);
        assertThat(run("list")).isZero();
        assertThat(out.toString())
                .as("the printed form shows the same words in its parenthesis")
                .contains(
                        "  ("
                                + tools.get("claimedBy")
                                + "; its tasks start there - remove it here)");
    }

    @Test
    void anEmptyDefaultAnswersAnEmptyArrayAndTheHintOnStandardError() {
        final int code = run("list", "--json");

        assertThat(code).isZero();
        assertThat(out.toString().strip()).isEqualTo("[]");
        assertThat(err.toString()).contains("has no repository yet");
    }

    @Test
    void anEmptyDefaultStillPrintsItsHintOnStandardOutputWithoutJson() {
        final int code = run("list");

        assertThat(code).isZero();
        assertThat(out.toString())
                .isEqualTo(
                        "'default' has no repository yet: start a task in a checkout, or"
                                + " 'porelo project default add <address>'\n");
        assertThat(err.toString()).isEmpty();
    }

    @Test
    void thePrintedListStaysAsItIs() throws Exception {
        held("[{\"name\":\"shop\",\"upstream\":\"" + SHOP + "\"}]");

        final int code = run("list");

        assertThat(code).isZero();
        assertThat(out.toString()).isEqualTo(String.format("%-20s %s%n", "shop", SHOP));
    }

    @Test
    void jsonWithAddOrRemoveIsRefusedAsWrongUse() {
        assertThat(run("add", SHOP, "--json")).isEqualTo(64);
        assertThat(run("remove", "shop", "--json")).isEqualTo(64);
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString()).contains("--json");
        assertThat(new DefaultProject(context).entries()).as("nothing was added").isEmpty();
    }

    // Harm: the list prints the password of an entry an earlier start kept.
    @Test
    void anEntryWhoseAddressMayHoldAPasswordIsListedWithoutIt() throws Exception {
        held(
                "[{\"name\":\"shop\",\"upstream\":"
                        + "\"https://user:pa/marker-secret@forge.example/shop.git\"}]");

        assertThat(run("list", "--json")).isZero();
        assertThat(map(answer().getFirst()))
                .containsEntry("name", "shop")
                .containsEntry("upstream", null)
                .containsEntry("usable", false);
        assertThat(run("list")).isZero();

        assertThat(out.toString() + err)
                .contains("porelo project default remove")
                .doesNotContain("marker-secret");
    }

    @Test
    void anAdditionWhoseAddressMayHoldAPasswordIsWrongUseAndNotRepeated() {
        assertThat(run("add", "https://user:pa/marker-secret@forge.example/shop.git"))
                .isEqualTo(64);
        assertThat(out.toString() + err)
                .contains("git remote")
                .doesNotContain("marker-secret", "forge.example");
    }
}
