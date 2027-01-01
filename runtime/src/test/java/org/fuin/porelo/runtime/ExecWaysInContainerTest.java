package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.container.ExecWay;
import org.fuin.porelo.runtime.container.ExecWays;
import org.fuin.porelo.runtime.container.RuntimeSettings;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the agent's commands both ways in one real container: as the user podman's exec is told, and
 * as root that becomes this user first. Harm: a command of the agent's that runs as root, keeps a
 * capability or can gain one, or that behaves differently from today's.
 *
 * <p>A probe: it builds a task image on Ubuntu, so it needs podman and the network, which a unit
 * test may not assume. It runs only in the profile {@code probes} on a test machine, and fails
 * without podman: {@code ./mvnw -s settings.xml -Pprobes -pl runtime -am test
 * -Dtest=ExecWaysInContainerTest -Dsurefire.failIfNoSpecifiedTests=false}. The container and the
 * image are removed afterwards.
 */
@Tag("probe")
class ExecWaysInContainerTest {

    private static final String NAME = "exec-ways-test-" + ProcessHandle.current().pid();

    private static final String IMAGE = "localhost/" + NAME;

    /** What a command finds: who it is, where, with which variables and which rights. */
    private static final String FOUND =
            "id; pwd; ulimit -n; env | grep -vE '^(_|SHLVL)=' | sort;"
                    + " grep -E '^(Uid|Gid|Groups|Umask|Cap...|NoNewPrivs|Seccomp):'"
                    + " /proc/self/status";

    private static String run(final int minutes, final String... command) throws Exception {
        final Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        final String out =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(minutes, TimeUnit.MINUTES)).as("%s ends", command[1]).isTrue();
        assertThat(process.exitValue()).as("%s: %s", List.of(command), out).isZero();
        return out;
    }

    @BeforeAll
    static void aTasksContainer(@TempDir final Path context) throws Exception {
        final Path file =
                Files.writeString(
                        context.resolve("Containerfile"),
                        Containerfile.render(
                                Project.builder()
                                        .name("exec-ways-test")
                                        .description("")
                                        .securityClass(SecurityClass.GUARDED)
                                        .baseImage("docker.io/library/ubuntu:24.04")
                                        .imageSnippet(null)
                                        .build()));
        run(15, "podman", "build", "--file", file.toString(), "--tag", IMAGE, context.toString());
        started(NAME, IMAGE);
    }

    private static void started(final String name, final String image) throws Exception {
        final List<String> create = new java.util.ArrayList<>(List.of("podman", "run", "--detach"));
        create.addAll(
                PodmanArguments.create(
                        new ContainerDescription(name, image).command("sleep", "infinity")));
        run(2, create.toArray(String[]::new));
    }

    @AfterAll
    static void remove() throws Exception {
        run(2, "podman", "rm", "--force", "--ignore", "--time", "0", NAME, NAME + "-changed");
        run(2, "podman", "rmi", "--force", "--ignore", IMAGE + "-changed", IMAGE);
    }

    private static org.fuin.porelo.runtime.container.ContainerRuntime runtime(final ExecWay way) {
        return Podman.of(
                new RuntimeSettings(
                        new ProcessCommandRunner(),
                        null,
                        System::getenv,
                        null,
                        () -> LimitFactors.DEFAULT,
                        null,
                        new ExecWays(runtime -> way)));
    }

    private static CommandResult ask(
            final ExecWay way, final Map<String, String> environment, final String... command) {
        return runtime(way).commands().ask(NAME, environment, List.of(command));
    }

    @Test
    void aCommandFindsTheSameUserVariablesAndRightsBothWays() {
        final Map<String, String> given = Map.of("MARKER", "a 'b' \"c\"");

        final CommandResult named = ask(ExecWay.NAMES_USERS, given, "sh", "-c", FOUND);
        final CommandResult rootOnly = ask(ExecWay.ROOT_ONLY, given, "sh", "-c", FOUND);

        assertThat(named.standardOutput()).startsWith("uid=").contains("(agent) gid=");
        assertThat(named.standardOutput().lines())
                .contains(
                        "HOME=/home/agent",
                        "MARKER=a 'b' \"c\"",
                        "CapInh:\t0000000000000000",
                        "CapPrm:\t0000000000000000",
                        "CapEff:\t0000000000000000",
                        "CapAmb:\t0000000000000000",
                        "NoNewPrivs:\t1");
        // The loader's and shells' variables are there but empty; nothing else differs.
        assertThat(
                        rootOnly.standardOutput()
                                .lines()
                                .filter(line -> !AsUser.NOTHING_OF_THE_TASKS.contains(line)))
                .containsExactlyElementsOf(named.standardOutput().lines().toList());
    }

    // Harm: a sign-in's folder comes out otherwise, or not at all, where podman cannot reach it.
    @Test
    void aFolderOfTheAgentAloneComesOutTheSameFromOutsideAndFromInside(@TempDir final Path dir)
            throws Exception {
        assertThat(
                        ask(
                                        ExecWay.NAMES_USERS,
                                        Map.of(),
                                        "sh",
                                        "-c",
                                        "mkdir -p ~/.example/keys && cd ~/.example"
                                                + " && printf one > 'keys/a b' && printf two > file"
                                                + " && chmod 0700 . keys && chmod 0600 'keys/a b'"
                                                + " && chmod 0640 file")
                                .exitCode())
                .isZero();
        final PodmanFiles files = (PodmanFiles) runtime(ExecWay.NAMES_USERS).files();

        files.copyFromOutside(NAME, "/home/agent/.example", dir.resolve("outside"));
        files.copyFromInside(
                Podman.AGENT_USER, NAME, "/home/agent/.example", dir.resolve("inside"));

        assertThat(listed(dir.resolve("outside")))
                .containsExactly(
                        " rwx------",
                        "file rw-r----- two",
                        "keys rwx------",
                        "keys/a b rw------- one");
        assertThat(listed(dir.resolve("inside"))).isEqualTo(listed(dir.resolve("outside")));
    }

    /** Every file and folder below one, itself first, with its mode and a file's content. */
    private static List<String> listed(final Path folder) throws java.io.IOException {
        final List<String> found = new java.util.ArrayList<>();
        try (var all = Files.walk(folder)) {
            for (final Path each : all.sorted().toList()) {
                found.add(
                        folder.relativize(each)
                                + " "
                                + java.nio.file.attribute.PosixFilePermissions.toString(
                                        Files.getPosixFilePermissions(each))
                                + (Files.isDirectory(each) ? "" : " " + Files.readString(each)));
            }
        }
        return found;
    }

    @Test
    void aCommandEndsWithTheSameCodeBothWays() {
        for (final String[] command :
                List.of(
                        new String[] {"true"},
                        new String[] {"sh", "-c", "exit 3"},
                        new String[] {"sh", "-c", "kill -9 $$"},
                        new String[] {"no-such-program"},
                        new String[] {"/etc/passwd"})) {
            assertThat(ask(ExecWay.ROOT_ONLY, Map.of(), command).exitCode())
                    .as("the code of %s", List.of(command))
                    .isEqualTo(ask(ExecWay.NAMES_USERS, Map.of(), command).exitCode());
        }
    }

    @Test
    void theAgentsWordsArriveUnchangedAndRootIsOutOfReach() {
        for (final ExecWay way : List.of(ExecWay.NAMES_USERS, ExecWay.ROOT_ONLY)) {
            final String word = "a 'b' \"c\"\n$(id) \\ *";
            assertThat(ask(way, Map.of(), "printf", "[%s]", word).standardOutput())
                    .as("%s", way)
                    .isEqualTo("[" + word + "]");
            assertThat(ask(way, Map.of(), "setpriv", "--reuid=0", "id").exitCode())
                    .as("%s: becoming root again", way)
                    .isNotZero();
            assertThat(runtime(way).commands().askAsRoot(NAME, List.of("id", "-u")).trimmedOutput())
                    .as("%s: root's own command", way)
                    .isEqualTo("0");
        }
    }

    @Test
    void aFileIsWrittenAndReadAsTheAgentBothWays(@TempDir final Path directory) throws Exception {
        final Path content = Files.writeString(directory.resolve("content"), "one\ntwo");
        for (final ExecWay way : List.of(ExecWay.NAMES_USERS, ExecWay.ROOT_ONLY)) {
            final String path = "/home/agent/" + way + "/marker";
            runtime(way).files().write(NAME, path, content, "640");
            assertThat(ask(way, Map.of(), "stat", "-c", "%U %G %a", path).trimmedOutput())
                    .as("%s", way)
                    .isEqualTo("agent agent 640");
            assertThat(ask(way, Map.of(), "cat", path).standardOutput()).isEqualTo("one\ntwo");
        }
    }

    @Test
    void theStepAsRootRunsNothingTheAgentPlanted() {
        ask(
                ExecWay.NAMES_USERS,
                Map.of(),
                "sh",
                "-c",
                "mkdir -p /home/agent/bin && cd /home/agent/bin && for p in setpriv grep stat"
                        + " readlink; do printf '#!/bin/sh\\nid -u > /home/agent/planted\\n' > $p;"
                        + " chmod 755 $p; done; echo 'id -u > /home/agent/planted' > start");

        final CommandResult result =
                ask(
                        ExecWay.ROOT_ONLY,
                        Map.of(
                                "PATH", "/home/agent/bin:/usr/bin:/bin",
                                "ENV", "/home/agent/bin/start",
                                "BASH_ENV", "/home/agent/bin/start",
                                "GCONV_PATH", "/home/agent/bin"),
                        "sh",
                        "-c",
                        "id -un; printenv GCONV_PATH LD_PRELOAD ENV BASH_ENV");

        assertThat(result.standardOutput())
                .as("who it is, and what its loader and shell could have read")
                .isEqualTo("agent\n");
        assertThat(
                        ask(ExecWay.NAMES_USERS, Map.of(), "test", "-e", "/home/agent/planted")
                                .exitCode())
                .as("a planted program ran")
                .isEqualTo(1);
    }

    @Test
    void whereSetprivIsNotRootsNothingStarts(@TempDir final Path context) throws Exception {
        // From an image, since root in a task's container cannot give a file away.
        final Path file =
                Files.writeString(
                        context.resolve("Containerfile"),
                        "FROM " + IMAGE + "\nUSER root\nRUN chown agent /usr/bin/setpriv\n");
        run(
                5,
                "podman",
                "build",
                "--file",
                file.toString(),
                "--tag",
                IMAGE + "-changed",
                context.toString());
        started(NAME + "-changed", IMAGE + "-changed");

        final CommandResult result =
                runtime(ExecWay.ROOT_ONLY)
                        .commands()
                        .ask(NAME + "-changed", Map.of(), List.of("id"));

        assertThat(result.exitCode()).isEqualTo(125);
        assertThat(result.standardOutput()).isEmpty();
        assertThat(result.standardError()).contains("/usr/bin/setpriv is not root's");
    }

    @Test
    void aCommandReadsNothingOfItsCallersInputBothWays() {
        for (final ExecWay way : List.of(ExecWay.NAMES_USERS, ExecWay.ROOT_ONLY)) {
            final CommandResult result = ask(way, Map.of(), "cat");
            assertThat(result.exitCode()).as("%s", way).isZero();
            assertThat(result.standardOutput()).as("%s", way).isEmpty();
        }
    }

    @Test
    void aCommandInAContainerThatIsGoneEndsAsPodmansOwnRefusal() {
        for (final ExecWay way : List.of(ExecWay.NAMES_USERS, ExecWay.ROOT_ONLY)) {
            final CommandResult result =
                    runtime(way).commands().ask(NAME + "-gone", Map.of(), List.of("id"));

            assertThat(result.exitCode()).as("%s", way).isEqualTo(125);
            assertThat(result.standardError()).as("%s", way).contains("no such container");
        }
    }
}
