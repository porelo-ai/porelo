package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.ProjectRegistry;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.process.ReadTimings;
import org.fuin.porelo.core.process.StepLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/** Local project reads need a timing line too, without their file path or contents. */
@Isolated("Installs the process's journal")
class ProjectShowReadTimingsTest {
    @TempDir Path dir;

    @Test
    void aLocalProjectProducesOneSummaryBesideItsAnswer() throws Exception {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(
                        new ProcessCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        args -> 0,
                        name -> null);
        final Path file = dir.resolve("local-person-marker.yml");
        Files.writeString(
                file,
                """
                project:
                  name: mine
                  description: content-marker
                  security_class: online
                  upstream: "git@forge.example:example/mine.git"
                image:
                  from: "ubuntu:24.04"
                """);
        new ProjectRegistry(context.paths().projects().projectRegistry()).remember("mine", file);
        final var command = PoreloCli.commandLine(context);
        final StringWriter out = new StringWriter();
        command.setOut(new PrintWriter(out));
        command.setErr(new PrintWriter(new StringWriter()));
        final List<String> logged = new ArrayList<>();

        try (var journal = StepLog.install(StepLog.of("porelo", logged::add))) {
            assertThat(
                            ReadTimings.command(
                                    "project show",
                                    () -> command.execute("project", "show", "mine", "--json")))
                    .isZero();
        }

        assertThat(out.toString()).contains("\"project\":\"mine\"");
        assertThat(logged)
                .singleElement()
                .asString()
                .contains(
                        "command=\"project show\"",
                        "fetch_ns=0 check_ns=0",
                        "outcome=success exit=0")
                .doesNotContain("local-person-marker", "content-marker", dir.toString(), "git@");
        final var read =
                java.util.regex.Pattern.compile("\\bread_ns=(\\d+)").matcher(logged.getFirst());
        assertThat(read.find()).isTrue();
        assertThat(Long.parseLong(read.group(1))).isPositive();
    }
}
