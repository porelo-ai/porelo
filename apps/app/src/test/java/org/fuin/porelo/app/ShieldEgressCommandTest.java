package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.egress.ShieldEgressCommand;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests for {@link ShieldEgressCommand}, which edits the highest-consequence line in the project
 * file.
 */
class ShieldEgressCommandTest {

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private PoreloContext context(Path dir) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                new FakeCommandRunner(), new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
    }

    private int execute(PoreloContext context, String... args) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        return cmd.execute(args);
    }

    @Test
    void asksWhichProjectRatherThanShowingOneCalledNull(@TempDir Path dir) {

        final int code = execute(context(dir), "shield", "egress");

        assertThat(code).as(err.toString()).isEqualTo(2);
        assertThat(err.toString())
                .contains("say which project, with --project")
                .doesNotContain("'null'");
    }

    @Test
    void aRepositorysAgentThatIsNotInstalledIsARefusalNotAFailure(@TempDir Path dir)
            throws IOException {

        // It escaped as an unhandled failure: exit 70 and a trace in the failures log, for what is
        // the caller's to fix, as task start says it.
        project(dir, "guarded", "repositories:\n  backend:\n    agent: \"worker\"\n");

        final int code = execute(context(dir), "shield", "egress", "-p", "uc", "-r", "backend");

        assertThat(code).as(err.toString()).isEqualTo(2);
        assertThat(err.toString()).contains("'worker'").contains("'backend'");
    }

    /** Two sets on this machine, so a change can be reported in hosts rather than in names. */
    private void installSets(Path dir) throws IOException {
        final Path sets = dir.resolve("data/porelo/egress");
        Files.createDirectories(sets);
        Files.writeString(
                sets.resolve("maven.yaml"),
                """
                name: maven
                label: Maven Central
                domains:
                  - repo.maven.apache.org
                  - central.sonatype.com
                """,
                StandardCharsets.UTF_8);
        Files.writeString(
                sets.resolve("git-hosting.yaml"),
                """
                name: git-hosting
                label: Git hosting
                domains:
                  - forge.example
                """,
                StandardCharsets.UTF_8);
    }

    /**
     * Writes a project file, records where it is, and answers its NAME.
     *
     * <p>Commands take a project name now. A fixture that only wrote a file into a temporary
     * directory would be a project this machine has never heard of, which is what the refusal is
     * for and not what these tests are about.
     */
    private String project(Path dir, String securityClass, String egress) throws IOException {
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                # A comment an operator wrote.
                project:
                  name: "uc"
                  security_class: "%s"
                image:
                  from: "ubuntu:24.04"
                %s"""
                        .formatted(securityClass, egress),
                StandardCharsets.UTF_8);
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(
                dir.resolve("data/porelo/projects").resolve("uc"),
                file.toAbsolutePath() + "\n",
                StandardCharsets.UTF_8);
        return "uc";
    }

    /** The file that fixture wrote, for the assertions that read it back. */
    private Path projectFileIn(Path dir) {
        return dir.resolve("project.yml");
    }

    @Test
    void showsEveryDestinationWithWhoDecidedIt(@TempDir Path dir) throws IOException {

        installSets(dir);
        final String file =
                project(
                        dir,
                        "guarded",
                        """
                egress:
                  sets: [maven]
                  domains: ["nexus.corp.example"]
                """);

        assertThat(execute(context(dir), "shield", "egress", "-p", file)).isZero();

        assertThat(out.toString())
                .contains("repo.maven.apache.org")
                .contains("set maven")
                .contains("nexus.corp.example")
                .contains("project")
                .contains("ports 80 and 443");
    }

    @Test
    void saysWhatAChangeOpensBeforeItIsSaved(@TempDir Path dir) throws IOException {

        // In hosts, not in set names: a set is a name for several hosts, and an operator adding one
        // is entitled to see what it opens.
        installSets(dir);
        final String file = project(dir, "guarded", "");

        assertThat(
                        execute(
                                context(dir),
                                "shield",
                                "egress",
                                "-p",
                                file,
                                "--add-set",
                                "maven",
                                "--dry-run"))
                .isZero();

        assertThat(out.toString())
                .contains("opens")
                .contains("repo.maven.apache.org")
                .contains("central.sonatype.com")
                .contains("nothing was written");
        assertThat(Files.readString(projectFileIn(dir))).doesNotContain("egress");
    }

    @Test
    void changesNoProjectFileAndShowsTheSectionAPersonWrites(@TempDir Path dir) throws IOException {

        // A project file is the person's: changed by Porelo, a change nobody reviewed reaches the
        // next task, and what they wrote around it is gone.
        installSets(dir);
        final String file = project(dir, "guarded", "");
        final String before = Files.readString(projectFileIn(dir));

        assertThat(
                        execute(
                                context(dir),
                                "shield",
                                "egress",
                                "-p",
                                file,
                                "--add-set",
                                "maven",
                                "--add-domain",
                                "nexus.corp.example"))
                .as("refused, since nothing was changed")
                .isEqualTo(2);

        assertThat(Files.readString(projectFileIn(dir)))
                .as("the file as the person left it")
                .isEqualTo(before);
        assertThat(out.toString()).contains("repo.maven.apache.org").contains("nexus.corp.example");
        assertThat(err.toString())
                .as("which file, and the section to write in it")
                .contains("Porelo does not change " + projectFileIn(dir))
                .contains("egress:\n  sets:\n    - maven\n  domains:\n    - nexus.corp.example\n");
    }

    @Test
    void saysWhatARemovalCloses(@TempDir Path dir) throws IOException {

        installSets(dir);
        final String file =
                project(
                        dir,
                        "guarded",
                        """
                egress:
                  sets: [maven, git-hosting]
                """);

        assertThat(
                        execute(
                                context(dir),
                                "shield",
                                "egress",
                                "-p",
                                file,
                                "--remove-set",
                                "git-hosting"))
                .isEqualTo(2);

        assertThat(out.toString()).contains("closes").contains("forge.example");
        assertThat(Files.readString(projectFileIn(dir))).contains("  sets: [maven, git-hosting]");
        assertThat(err.toString()).contains("egress:\n  sets:\n    - maven\n");
    }

    @Test
    void refusesASetThisMachineDoesNotHave(@TempDir Path dir) throws IOException {

        // Written, the file would name something no task on this machine could resolve, and every
        // run would fail on it instead of this one command.
        installSets(dir);
        final String file = project(dir, "guarded", "");

        assertThat(execute(context(dir), "shield", "egress", "-p", file, "--add-set", "nonesuch"))
                .isEqualTo(2);

        // The names are said, rather than a command to type that would say them.
        assertThat(err.toString())
                .contains("Unknown egress set 'nonesuch'")
                .contains("The sets are: ")
                .contains("maven")
                .contains("git-hosting");
        assertThat(Files.readString(projectFileIn(dir))).doesNotContain("egress");
    }

    @Test
    void refusesToDeclareEgressForAnOfflineProject(@TempDir Path dir) throws IOException {

        // The class forbids it, the reader would refuse the file afterwards, and a file written
        // here that the next command cannot read is the worst of the three outcomes.
        installSets(dir);
        final String file = project(dir, "offline", "");

        assertThat(execute(context(dir), "shield", "egress", "-p", file, "--add-set", "maven"))
                .isEqualTo(2);

        assertThat(err.toString()).contains("offline").contains("can declare no egress");
        assertThat(Files.readString(projectFileIn(dir))).doesNotContain("egress:");
    }

    @Test
    void sayingWhatIsAlreadyTrueChangesNothing(@TempDir Path dir) throws IOException {

        installSets(dir);
        final String file =
                project(
                        dir,
                        "guarded",
                        """
                egress:
                  sets: [maven]
                """);
        final String before = Files.readString(projectFileIn(dir));

        assertThat(execute(context(dir), "shield", "egress", "-p", file, "--add-set", "maven"))
                .isZero();

        assertThat(out.toString()).contains("no change");
        assertThat(Files.readString(projectFileIn(dir))).isEqualTo(before);
    }

    @Test
    void saysWhatReachingAForgeCosts(@TempDir Path dir) throws IOException {

        // The change that turns the gate from a wall into a convention. Said while it is shown,
        // not only at the top of the next run.
        installSets(dir);
        final String file = project(dir, "guarded", "");
        final PoreloContext context = context(dir);
        // The forge is the one an installed adapter names; Porelo names none.
        ForgeKeyPageFixture.install(
                context.paths().adapters().roots().getFirst(),
                "example-forge",
                "https://forge.example/",
                null);

        assertThat(
                        execute(
                                context,
                                "shield",
                                "egress",
                                "-p",
                                file,
                                "--add-set",
                                "git-hosting",
                                "--dry-run"))
                .isZero();

        assertThat(out.toString())
                .contains("cost")
                .contains("forge.example is reachable")
                .contains("holding no credential");
    }

    @Test
    void doesNotRepeatTheForgeCostWhenItWasAlreadyPaid(@TempDir Path dir) throws IOException {

        // It was true before the change and is true after it. Repeating it on an unrelated change
        // teaches an operator to skip the line.
        installSets(dir);
        final String file = project(dir, "guarded", "egress:\n  sets: [git-hosting]\n");

        assertThat(
                        execute(
                                context(dir),
                                "shield",
                                "egress",
                                "-p",
                                file,
                                "--add-set",
                                "maven",
                                "--dry-run"))
                .isZero();

        assertThat(out.toString()).doesNotContain("cost");
    }

    @Test
    void listsHostsInTheOrderTheirSourceWasConsulted(@TempDir Path dir) throws IOException {

        // A report whose order changes between runs cannot be diffed against yesterday's, and these
        // are grouped by the set that granted them so an operator can see what a set is.
        installSets(dir);
        final String file = project(dir, "guarded", "");

        assertThat(
                        execute(
                                context(dir),
                                "shield",
                                "egress",
                                "-p",
                                file,
                                "--add-set",
                                "maven",
                                "--dry-run"))
                .isZero();

        final String report = out.toString();
        assertThat(report.indexOf("repo.maven.apache.org"))
                .isLessThan(report.indexOf("central.sonatype.com"));
    }

    @Test
    void saysSoWhenTheProjectFileCannotBeRead(@TempDir Path dir) {

        assertThat(
                        execute(
                                context(dir),
                                "shield",
                                "egress",
                                "-p",
                                dir.resolve("absent.yml").toString()))
                .isEqualTo(2);
        assertThat(err.toString()).contains("porelo:");
    }
}
