package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.FixtureAgent;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.HostKinds;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.GoesOnIn;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/** Pins the complete refusals a person reads when a start ends before making its task. */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class StartRefusalPinTest {

    private static final String MINIMAL =
            """
            project:
              name: acme
              security_class: guarded
            image:
              from: ubuntu:24.04
            """;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private java.util.function.Consumer<org.fuin.porelo.core.process.Command> beforeCommand =
            command -> {};

    @Test
    void invalidShortName(@TempDir Path dir) throws Exception {
        assertEarlyRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).shortName("Upper"),
                64,
                """
                porelo: --short: use lowercase letters, digits and hyphens, starting with a letter; no underscore
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE");
    }

    @Test
    void allRepositoriesWithOneRepository(@TempDir Path dir) throws Exception {
        assertEarlyRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).allRepositories(true),
                64,
                """
                porelo: --all-repositories reads every repository of the project, read only and with no gate, so it takes no --repository
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE");
    }

    @Test
    void readOnlyWithBranch(@TempDir Path dir) throws Exception {
        assertEarlyRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).readOnly(true).branch("porelo/t1"),
                64,
                """
                porelo: --read-only works on one repository read only and with no gate, so it takes no --branch
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE");
    }

    @Test
    void resultWithDirectory(@TempDir Path dir) throws Exception {
        assertEarlyRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).result("notes/result.json"),
                64,
                "porelo: --result: a result file is named without a directory\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE");
    }

    @Test
    void givenWithDirectory(@TempDir Path dir) throws Exception {
        assertEarlyRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).given(Map.of("notes/input.txt", "echo marker")),
                64,
                "porelo: --given: a given file is named without a directory\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE");
    }

    @Test
    void endWithAgentInShell(@TempDir Path dir) throws Exception {
        assertEarlyRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).endWithAgent(true),
                64,
                """
                porelo: --end-with-agent ends the session when the agent ends, and needs an agent session (--attach agent, mode AGENT); a shell or a prompt run has none; start it without --end-with-agent
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE");
    }

    @Test
    void missingInit(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        runner.failing("porelo-init-check", 1, "");

        assertEarlyRefusal(
                context,
                request(projectFile(dir, MINIMAL)).dryRun(false),
                69,
                """
                porelo: catatonit is missing or is not executable; install the catatonit package required by podman --init
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused NOT_SET_UP");
    }

    @Test
    void defaultWithUpstream(@TempDir Path dir) throws Exception {
        assertEarlyRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL.replace("name: acme", "name: default")))
                        .upstream("https://git.example/acme.git"),
                2,
                """
                porelo: a task in 'default' sends its approved work to where its history comes from and nowhere else; that is what a project repository is for: write its project.yml and follow it
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused PROJECT_REFUSED");
    }

    @Test
    void missingProjectFile(@TempDir Path dir) throws Exception {
        final Path file = dir.resolve("missing.yml");

        assertEarlyRefusal(
                context(dir),
                request(file),
                2,
                "porelo: No project file at "
                        + file
                        + ". Run 'porelo task run' in a terminal and it will offer to write"
                        + " one.\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused PROJECT_REFUSED");
    }

    @Test
    void numericTaskName(@TempDir Path dir) throws Exception {
        assertEarlyRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).task("123"),
                64,
                """
                porelo: '123' is not a task name: it needs a letter, because a name of only digits is what marks a login container
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE");
    }

    @Test
    void missingRepositoryChoice(@TempDir Path dir) throws Exception {
        assertEarlyRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).repository(null).dryRun(false),
                64,
                """
                porelo: say which repository this task is for.
                       'acme' works in: acme
                       porelo task start --repository acme
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE");
    }

    @Test
    void localImageRefusal(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path override = dir.resolve("config/porelo/projects/acme/acme/.porelo.yml");
        Files.createDirectories(override.getParent());
        Files.writeString(override, "egress: {}\n");

        assertRefusal(
                context,
                request(projectFile(dir, MINIMAL)),
                64,
                "porelo: "
                        + override
                        + " (local override):1: 'egress' cannot be set here; only image and view may"
                        + " be set here\n"
                        + "porelo: nothing was created\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused SETTINGS_REFUSED, nothing created");
    }

    @Test
    void mirrorRefusalWithoutFetch(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path mirror = dir.resolve("data/porelo/mirrors/acme.git");
        Files.createDirectories(mirror);
        Files.writeString(mirror.resolve("marker"), "echo marker");

        assertRefusal(
                context,
                request(projectFile(dir, MINIMAL)),
                64,
                "porelo: the mirror of acme has its place at "
                        + mirror
                        + " taken by a directory that holds no git repository; move it aside, and"
                        + " the next start makes the mirror anew\n"
                        + "porelo: repository image read from the mirror as of its last fetch\n"
                        + "porelo: nothing was created\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused SETTINGS_REFUSED, nothing created");
    }

    @Test
    void undeclaredParameter(@TempDir Path dir) throws Exception {
        assertRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL))
                        .parameters(Map.of("kind", new Parameters.Given("feature", "--set"))),
                64,
                """
                porelo: no parameter 'kind' is declared; the project declares none
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE, nothing created");
    }

    @Test
    void negativeSubagents(@TempDir Path dir) throws Exception {
        assertRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).subagents(-1),
                64,
                """
                porelo: --subagents takes 0 or more, not -1
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE");
    }

    @Test
    void branchOutsidePattern(@TempDir Path dir) throws Exception {
        assertRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).branch("main"),
                64,
                """
                porelo: the task's branch 'main' is not one the project's branch.pattern ^porelo/.+$ accepts; name one it accepts with --branch
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE, nothing created");
    }

    private static final String PULL = "https://forge.example/uc/acme/pull/7";

    private TaskLaunch goingOn(
            final PoreloContext context, final Path file, final GoesOnIn.Reader reader) {
        final LaunchRequest asked = request(file).goesOnIn(PULL).build();
        return new TaskLaunch(
                context,
                asked,
                new StartSteps(step -> {}, new PrintWriter(err)),
                LaunchOptions.builder(asked).readingPullRequests(reader).build());
    }

    @Test
    void pullRequestThatEnded(@TempDir Path dir) throws Exception {
        assertRefusal(
                goingOn(
                        context(dir),
                        projectFile(dir, MINIMAL),
                        (project, repository, address) -> {
                            throw new GoesOnIn.Refused(address + " is merged", true);
                        }),
                65,
                """
                porelo: https://forge.example/uc/acme/pull/7 is merged
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused PULL_REQUEST_ENDED, nothing created");
    }

    @Test
    void pullRequestNoTaskCanGoOnIn(@TempDir Path dir) throws Exception {
        assertRefusal(
                goingOn(
                        context(dir),
                        projectFile(dir, MINIMAL),
                        (project, repository, address) -> {
                            throw new GoesOnIn.Refused("from a fork", false);
                        }),
                64,
                "porelo: from a fork\nporelo: nothing was created\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE, nothing created");
    }

    @Test
    void pullRequestsBranchOutsidePattern(@TempDir Path dir) throws Exception {
        assertRefusal(
                goingOn(
                        context(dir),
                        projectFile(dir, MINIMAL),
                        (project, repository, address) -> new GoesOnIn("fix", "a".repeat(40))),
                64,
                """
                porelo: the pull request's branch 'fix' is not one the project's branch.pattern ^porelo/.+$ accepts
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE, nothing created");
    }

    @Test
    void pullRequestsBranchOfAStoppedTask(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        runner.answering(
                "ps",
                "porelo-acme_old\tExited (0) 4 minutes ago\t1700000000\t1700000100\tacme\tguarded\tacme\t\n");
        TaskRunCommandTest.holdingBranch(context, "porelo-acme_old", "porelo/old");
        final TaskLaunch launch =
                goingOn(
                        context,
                        projectFile(dir, MINIMAL),
                        (project, repository, address) ->
                                new GoesOnIn("porelo/old", "a".repeat(40)));
        final String said =
                "the pull request's branch 'porelo/old' is still porelo-acme_old's, and a stopped"
                        + " task keeps its branch; 'porelo task remove porelo-acme_old' frees it";
        assertRefusal(launch, 64, "porelo: " + said + "\nporelo: nothing was created\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused BRANCH_TAKEN, nothing created");
        assertThat(launch.branchTaken())
                .as("what a caller of the daemon gets")
                .isEqualTo(new TaskLaunch.BranchTaken("t1", "porelo/old", said));
    }

    @Test
    void pullRequestThatMoved(@TempDir Path dir) throws Exception {
        assertRefusal(
                goingOn(
                        context(dir),
                        projectFile(dir, MINIMAL),
                        (project, repository, address) -> {
                            throw GoesOnIn.Refused.moved("its branch moved");
                        }),
                65,
                "porelo: its branch moved\nporelo: nothing was created\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused PULL_REQUEST_MOVED, nothing created");
    }

    @Test
    void hostServicesWithoutGate(@TempDir Path dir) throws Exception {
        assertRefusal(
                context(dir),
                request(
                                projectFile(
                                        dir,
                                        MINIMAL
                                                + "egress:\n"
                                                + "  host_services: [forge.internal.example]\n"))
                        .noGate(true),
                64,
                """
                porelo: --no-gate: the project's host services (forge.internal.example) are reached at the gate's address, and this task would have no gate; start it with its gate
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE, nothing created");
    }

    @Test
    void unknownEgressSet(@TempDir Path dir) throws Exception {
        assertRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL + "egress:\n  sets: [missing]\n")),
                2,
                "porelo: Unknown egress set 'missing'\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused PROJECT_REFUSED");
    }

    @Test
    void unknownAgentInDryRun(@TempDir Path dir) throws Exception {
        assertRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).agentName(FixtureAgent.name()),
                2,
                "porelo: No agent named 'stub' is installed. Found: none\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused AGENT_REFUSED");
    }

    @Test
    void effortWithoutAgentInDryRun(@TempDir Path dir) throws Exception {
        assertRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).effort("high"),
                64,
                """
                porelo: no agent runs in this task, so the effort high would change nothing; start it without --effort
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE");
    }

    @Test
    void modelWithoutAgentInDryRun(@TempDir Path dir) throws Exception {
        assertRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).model("model-a"),
                2,
                """
                porelo: no agent runs in this task, so the model model-a would change nothing; start it without --model
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused AGENT_REFUSED");
    }

    @Test
    void oldPodman(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        runner.answering("podman version", "4.9.3");

        assertRefusal(
                context,
                request(projectFile(dir, MINIMAL)).dryRun(false),
                69,
                """
                porelo: podman 4.9.3 is too old; Porelo needs podman 5 or newer, because older ones cannot map this host's loopback into a container, and a task could not reach its git gate there
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused MACHINE_UNSUPPORTED");
    }

    @Test
    void runtimeWithoutAProcessLimit(@TempDir Path dir) throws Exception {
        final org.fuin.porelo.runtime.recording.RecordingRuntime recording =
                new org.fuin.porelo.runtime.recording.RecordingRuntime();
        recording
                .state()
                .guarantees
                .remove(org.fuin.porelo.runtime.container.Guarantee.PROCESS_LIMIT);

        assertRefusal(
                context(dir).withRuntimes(settings -> recording),
                request(projectFile(dir, MINIMAL)).dryRun(false),
                69,
                """
                porelo: this machine's container runtime does not give every task what Porelo counts on: a process limit
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused MACHINE_UNSUPPORTED");
        assertThat(recording.state().asked)
                .as("asked what it keeps, and made nothing")
                .contains("guarantees")
                .noneMatch(line -> line.startsWith("create ") || line.startsWith("build "));
        assertThat(recording.state().tasks).isEmpty();
    }

    @Test
    void gatedStartOnARuntimeWithoutAHost(@TempDir Path dir) throws Exception {
        final org.fuin.porelo.runtime.recording.BareRuntime bare =
                new org.fuin.porelo.runtime.recording.BareRuntime();
        final PoreloContext context = context(dir).withRuntimes(settings -> bare);

        assertRefusal(
                context,
                request(projectFile(dir, MINIMAL)).dryRun(false),
                69,
                """
                porelo: a task with its gate needs the container runtime's host role, which this machine's runtime does not have: it has no host of its own on this machine
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused MACHINE_UNSUPPORTED, nothing created");
        assertThat(bare.state().asked)
                .as("made nothing")
                .noneMatch(line -> line.startsWith("create ") || line.startsWith("start "));
        assertThat(bare.state().tasks).isEmpty();
        assertThat(context.paths().tasks().containerState("porelo-acme_t1"))
                .as("no state of the task, so no mailbox, broker or enrollment")
                .doesNotExist();
        assertThat(context.paths().messaging().mailbox("porelo-acme_t1"))
                .as("no mailbox")
                .doesNotExist();
        assertThat(context.paths().xdg().data().resolve("mirrors"))
                .as("no workspace behind a gate")
                .doesNotExist();
        assertThat(context.paths().projects().projectRegistry())
                .as("the project is not remembered")
                .doesNotExist();
        assertThat(org.fuin.porelo.app.model.MadeCheckouts.folder(context))
                .as("no checkout")
                .doesNotExist();
        final TaskReservations reservations = new TaskReservations(context);
        assertThat(reservations.owner("porelo-acme_t1")).as("no reservation").isNull();
        assertThat(reservations.tasks("acme")).as("no reservation").isEmpty();
    }

    @Test
    void startOnARuntimeWithoutTheProcessRole(@TempDir Path dir) throws Exception {
        final org.fuin.porelo.runtime.recording.LackingRuntime lacking =
                org.fuin.porelo.runtime.recording.LackingRuntime.withoutProcesses();
        final PoreloContext context = context(dir).withRuntimes(settings -> lacking);
        // A machine that passes its own checks: only the missing role refuses the start.
        installHooks(context);

        assertRefusal(
                context,
                request(projectFile(dir, MINIMAL)).dryRun(false),
                69,
                """
                porelo: a task's start needs the container runtime's process role, which this machine's runtime does not have: its tasks do not run as processes of this machine
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused MACHINE_UNSUPPORTED, nothing created");
        assertThat(lacking.state().asked)
                .as("made nothing")
                .noneMatch(line -> line.startsWith("create ") || line.startsWith("start "));
        assertThat(lacking.state().tasks).isEmpty();
        assertThat(context.paths().tasks().containerState("porelo-acme_t1"))
                .as("no state of the task, so no mailbox, broker or enrollment")
                .doesNotExist();
        assertThat(context.paths().messaging().mailbox("porelo-acme_t1"))
                .as("no mailbox")
                .doesNotExist();
        assertThat(context.paths().xdg().data().resolve("mirrors"))
                .as("no workspace behind a gate")
                .doesNotExist();
        assertThat(context.paths().projects().projectRegistry())
                .as("the project is not remembered")
                .doesNotExist();
        assertThat(org.fuin.porelo.app.model.MadeCheckouts.folder(context))
                .as("no checkout")
                .doesNotExist();
        final TaskReservations reservations = new TaskReservations(context);
        assertThat(reservations.owner("porelo-acme_t1")).as("no reservation").isNull();
        assertThat(reservations.tasks("acme")).as("no reservation").isEmpty();
    }

    @Test
    void oldOpenSsh(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        runner.answering("ssh -V", "", "OpenSSH_8.8p1\n");

        assertRefusal(
                context,
                request(projectFile(dir, MINIMAL)).dryRun(false),
                69,
                """
                porelo: OpenSSH 8.8p1 is too old; Porelo needs OpenSSH 8.9 or newer, because it signs and verifies with 'ssh-keygen -Y' and an older one lacks an operation it calls
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused MACHINE_UNSUPPORTED");
    }

    @Test
    void missingHookBinaries(@TempDir Path dir) throws Exception {
        assertRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).dryRun(false),
                69,
                """
                porelo: the hook descriptors name binaries that are not installed, run 'porelo setup' again
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused MACHINE_UNSUPPORTED");
    }

    @Test
    void missingToolAdapter(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);

        assertRefusal(
                context,
                request(
                                projectFile(
                                        dir,
                                        MINIMAL
                                                + """
                                                egress:
                                                  domains: [repo.example]
                                                tool_repositories:
                                                  - ecosystem: maven
                                                    name: corp
                                                    url: https://repo.example/maven/
                                                """))
                        .dryRun(false),
                69,
                """
                porelo: the project's tool repositories need the ecosystem adapter 'maven', which is not installed here; install it, or take its entries out of 'tool_repositories'
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused TOOL_SETTINGS_REFUSED, nothing created");
    }

    @Test
    void unreadableInstallationKind(@TempDir Path dir) throws Exception {
        // The host program and directory are there, as on a host or a local installation; the
        // record that tells them apart names neither.
        final PoreloContext context = context(dir);
        final Path host = Files.writeString(dir.resolve("host-helper"), "");
        HostKinds.record(context.paths().hostDirectory(), "server");
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        request(projectFile(dir, MINIMAL)).build(),
                        new StartSteps(step -> {}, new PrintWriter(err)),
                        HostKinds.reading(context, host),
                        null);

        assertRefusal(
                launch,
                65,
                "porelo: whether this machine is a host cannot be said: "
                        + context.paths().hostDirectory().resolve("host.yml")
                        + ": installation server is neither local nor host\n"
                        + "porelo: nothing was created\n");
        assertThat(out.toString()).isEqualTo("");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused HOST_REFUSED, nothing created");
    }

    @Test
    void unreadableHostProject(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path hostFiles = Files.createDirectories(dir.resolve("host-projects"));
        final Path file = Files.writeString(hostFiles.resolve("acme.json"), "{}");
        final Path host = Files.writeString(dir.resolve("host-helper"), "");
        HostKinds.record(context.paths().hostDirectory(), "host");
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        request(projectFile(dir, MINIMAL)).build(),
                        new StartSteps(step -> {}, new PrintWriter(err)),
                        HostKinds.reading(context, host),
                        null,
                        new OrganizationProjects(dir.resolve("placed"), hostFiles));

        assertRefusal(
                launch,
                69,
                "porelo: this host's record of acme does not read: " + file + " does not read\n");
        assertThat(out.toString()).isEqualTo("");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused CENTRAL_BEHIND");
    }

    @Test
    void invalidOwnSettingsDuringCredentialCheck(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path file = defaultWithSettings(context, dir, "project: {name: other}\n");

        assertRefusal(
                context,
                request(file).repository("acme").dryRun(false),
                64,
                "porelo: porelo.yml of acme, line 1: 'project.name' is the project's to say, not a"
                        + " repository's\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused SETTINGS_REFUSED");
    }

    @Test
    void invalidOwnSettingsDuringImageCheck(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path file = defaultWithSettings(context, dir, "project: {name: other}\n");

        assertRefusal(
                context,
                request(file).repository("acme"),
                64,
                "porelo: porelo.yml of acme, line 1: 'project.name' is the project's to say, not a"
                        + " repository's\n"
                        + "porelo: nothing was created\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused SETTINGS_REFUSED, nothing created");
    }

    @Test
    void ownSettingsNotAllowed(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path file = defaultWithSettings(context, dir, "egress:\n  domains: [repo.example]\n");

        assertRefusal(
                context,
                request(file).repository("acme").dryRun(false),
                64,
                """
                porelo: the porelo.yml of acme asks for 1 setting this machine has not allowed: + egress.domains[repo.example] = repo.example. Run 'porelo task start' at a terminal to be asked, or allow them in the window
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused SETTINGS_REFUSED, nothing created");
    }

    @Test
    void repositoryImageNotAllowed(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        Files.createDirectories(dir.resolve("data/porelo/mirrors/acme.git/objects"));
        runner.answering("symbolic-ref --quiet HEAD", "refs/heads/main\n");
        final String commit = "1f2e3d4c5b6a79880716253443526170f9e8d7c6";
        runner.answering("rev-parse --verify --quiet refs/heads/main^{commit}", commit + "\n");
        runner.answering("ls-tree " + commit + " -- porelo.yml", "100644 blob abcd\tporelo.yml\n");
        runner.answering("show " + commit + ":porelo.yml", "image:\n  run: RUN echo marker\n");

        assertRefusal(
                context,
                request(projectFile(dir, MINIMAL)).dryRun(false),
                64,
                """
                porelo: the porelo.yml at refs/heads/main of acme asks for what this machine has not allowed for acme: + image.run[1] = RUN echo marker. Run 'porelo task start' at a terminal to be asked, or allow them in the window
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused SETTINGS_REFUSED, nothing created");
    }

    @Test
    void occupiedContainerName(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path state =
                Files.createDirectories(context.paths().tasks().taskRecord("porelo-acme_t1"));
        Files.writeString(state.resolve("marker"), "echo marker");

        assertEarlyRefusal(
                context,
                request(projectFile(dir, MINIMAL)).dryRun(false),
                64,
                "porelo: container porelo-acme_t1 is held by "
                        + state
                        + ", which no task of this account owns; remove it or choose another task"
                        + " name\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused NAME_TAKEN");
    }

    @Test
    void retiredMailboxCannotBeDeleted(@TempDir Path dir) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                "root".equals(System.getProperty("user.name")),
                "root deletes from a directory without write permission");
        final PoreloContext context = context(dir);
        final TaskReservations reservations = new TaskReservations(context);
        final String container = "porelo-acme_t1";
        try (var original = reservations.reserve("acme", "t1", container, "first")) {}
        reservations.retire(container);
        final org.fuin.porelo.app.mailbox.Mailbox mailbox =
                new org.fuin.porelo.app.mailbox.Mailbox(
                        context.paths().messaging().mailbox(container));
        mailbox.create();
        Files.writeString(mailbox.accepted().resolve("marker"), "echo marker");
        Files.setPosixFilePermissions(
                mailbox.accepted(),
                java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"));
        try {
            assertEarlyRefusal(
                    context,
                    request(projectFile(dir, MINIMAL)).dryRun(false),
                    70,
                    """
                    porelo: could not delete the retired task's leftover mailbox; run 'porelo prune' and start again
                    """);
        } finally {
            Files.setPosixFilePermissions(
                    mailbox.accepted(),
                    java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("failed LEFTOVER_NOT_DELETED");
    }

    @Test
    void aShellStartWhoseVaultStaysShutIsRefusedAsNeedingTheVault(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        shutVault(context);

        // Harm: the answer is yes and the start is refused.
        assertThat(
                        StartCheck.check(
                                        context,
                                        StartCheckRequest.builder()
                                                .projectFile(projectFile(dir, MINIMAL))
                                                .agentName(null)
                                                .providerName(null)
                                                .credentialType(null)
                                                .needsRepository(false)
                                                .noAgent(true)
                                                .build())
                                .outcome())
                .as("the check of the same start")
                .isEqualTo(StartCheck.Outcome.VAULT_LOCKED);
        assertEarlyRefusal(
                context,
                request(projectFile(dir, MINIMAL)).dryRun(false),
                77,
                """
                porelo: the vault is locked; run 'porelo vault unlock' and start again
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused VAULT_NEEDED, nothing created");
    }

    @Test
    void anAgentStartWhoseVaultStaysShutIsRefusedAsLocked(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        shutVault(context);

        assertEarlyRefusal(
                context,
                request(projectFile(dir, MINIMAL)).dryRun(false).mode(TaskMode.AGENT),
                69,
                """
                porelo: the vault is locked; run 'porelo vault unlock' and start again
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused VAULT_LOCKED, nothing created");
    }

    @Test
    void anAgentFolderThatCannotBeListedRefusesTheDryRunAsAnAgentRefused(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        Files.createDirectories(context.paths().xdg().data());
        final Path folder = Files.writeString(context.paths().xdg().data().resolve("adapters"), "");

        assertRefusal(
                context,
                request(projectFile(dir, MINIMAL)),
                2,
                "porelo: Cannot list " + folder + "\n");
        assertThat(folder).isRegularFile();
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused AGENT_REFUSED");
    }

    @Test
    void unreadableToolCredentialRecords(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        final Path records = context.paths().vault().credentialRegistry();
        beforeCommand =
                command -> {
                    if (command.describe().equals("ssh -V")) {
                        try {
                            Files.createDirectories(records.getParent());
                            Files.writeString(records, "credentials: marker\n");
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                    }
                };

        assertRefusal(
                context,
                request(
                                projectFile(
                                        dir,
                                        MINIMAL
                                                + """
                                                egress:
                                                  domains: [repo.example]
                                                tool_repositories:
                                                  - ecosystem: maven
                                                    name: corp
                                                    url: https://repo.example/maven/
                                                """))
                        .dryRun(false),
                69,
                "porelo: the credentials this machine records cannot be read, so the project's tool"
                        + " repositories cannot be matched to one: 'credentials:' in "
                        + records
                        + " should be a list\n"
                        + "porelo: nothing was created\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused TOOL_SETTINGS_REFUSED, nothing created");
    }

    @Test
    void credentialPreflightRefusal(@TempDir Path dir) throws Exception {
        assertEarlyRefusal(
                context(dir),
                request(projectFile(dir, MINIMAL)).dryRun(false).effort("high"),
                64,
                """
                porelo: no agent runs in this task, so the effort high would change nothing; start it without --effort
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE");
    }

    @Test
    void subagentsTheAgentCannotEnforce(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installStub(context);

        assertRefusal(
                context,
                request(projectFile(dir, MINIMAL)).agentName(FixtureAgent.name()).subagents(1),
                64,
                """
                porelo: stub can only switch its subagents off, so it can enforce 0 and not --subagents 1; start it with --subagents 0, or with an agent whose definition declares 'subagents: count'
                porelo: nothing was created
                """);
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused WRONG_USE");
    }

    @Test
    void unknownProviderInDryRun(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installStub(context);

        assertRefusal(
                context,
                request(projectFile(dir, MINIMAL))
                        .agentName(FixtureAgent.name())
                        .providerName("missing"),
                2,
                "porelo: No provider 'missing' is declared. Found: preview\n");
        assertThat(described())
                .as("how the start ended, as a value")
                .isEqualTo("refused AGENT_REFUSED");
    }

    @Test
    void successfulDryRunStopsBeforeMachineChecks(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);

        final int code =
                launch(context, request(projectFile(dir, MINIMAL)).build())
                        .launch(
                                new PrintedNotices(
                                        new PrintWriter(out, true), new PrintWriter(err, true)),
                                running -> {
                                    throw new AssertionError("a dry run must never start");
                                })
                        .exitCode();

        assertThat(code).isZero();
        assertThat(err.toString()).isEqualTo("");
        assertThat(out.toString())
                .isEqualTo(
                        """
                        task           t1
                        project        acme
                        repository     acme (the project's own)
                        security class guarded
                        base image     ubuntu:24.04  (from the project's image (acme))
                        task image     porelo/acme
                        subagents      none
                        branch         porelo/t1
                        reachable      nothing - no agent, provider or project declared a host
                        """);
        assertThat(runner.invocations()).isEmpty();
    }

    @Test
    void runtimeFailureIsRethrown(@TempDir Path dir) throws Exception {
        final PoreloContext original = context(dir);
        final IllegalStateException failure = new IllegalStateException("marker");
        final PoreloContext context =
                new PoreloContext(
                                command -> {
                                    if (command.describe().startsWith("podman version")) {
                                        throw failure;
                                    }
                                    return runner.run(command);
                                },
                                original.paths(),
                                original.exec())
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final TaskLaunch launch =
                launch(context, request(projectFile(dir, MINIMAL)).dryRun(false).build());

        assertThatThrownBy(
                        () ->
                                launch.launch(
                                                new PrintedNotices(
                                                        new PrintWriter(out), new PrintWriter(err)),
                                                running -> 0)
                                        .exitCode())
                .isSameAs(failure);
        assertThat(err.toString()).isEqualTo("");
        assertThat(out.toString()).doesNotContain("reachable", "hooks", "container");
    }

    @Test
    void theStartStepsKeepTheRefusalAsTheCauseOfTheFailedStage(@TempDir Path dir) throws Exception {
        final List<org.fuin.porelo.app.model.StartStep> published = new ArrayList<>();
        final TaskLaunch launch =
                new TaskLaunch(
                        context(dir),
                        request(projectFile(dir, MINIMAL)).shortName("Upper").build(),
                        new StartSteps(published::add, new PrintWriter(new StringWriter())),
                        new HostPerson(context(dir)),
                        null);

        launch.launch(
                new PrintedNotices(new PrintWriter(out), new PrintWriter(err)),
                running -> {
                    throw new AssertionError("a refused launch must never start");
                });

        assertThat(published)
                .last()
                .satisfies(
                        step -> {
                            assertThat(step.state())
                                    .isEqualTo(org.fuin.porelo.app.model.StartStep.State.FAILED);
                            assertThat(step.cause()).contains("--short: use lowercase letters");
                        });
    }

    private void assertEarlyRefusal(
            final PoreloContext context,
            final LaunchRequest.Builder request,
            final int code,
            final String expected) {
        assertRefusal(context, request, code, expected);
        assertThat(out.toString()).isEqualTo("");
    }

    private void assertRefusal(
            final PoreloContext context,
            final LaunchRequest.Builder request,
            final int code,
            final String expected) {
        assertRefusal(launch(context, request.build()), code, expected);
    }

    private void assertRefusal(final TaskLaunch launch, final int code, final String expected) {
        final List<String> outputAtRefusal = new ArrayList<>();
        final PrintWriter refusals =
                new PrintWriter(
                        new Writer() {
                            @Override
                            public void write(
                                    final char[] text, final int offset, final int length) {
                                if (length > 0 && outputAtRefusal.isEmpty()) {
                                    outputAtRefusal.add(out.toString());
                                }
                                err.write(text, offset, length);
                            }

                            @Override
                            public void flush() {}

                            @Override
                            public void close() {}
                        },
                        true);

        ended =
                launch.launch(
                        new PrintedNotices(new PrintWriter(out, true), refusals),
                        running -> {
                            throw new AssertionError("a refused launch must never start");
                        });
        final int actual = ended.exitCode();

        assertThat(actual).as("the refusal's exit code: %s", err).isEqualTo(code);
        assertThat(err.toString()).isEqualTo(expected);
        assertThat(outputAtRefusal).as("the refusal was printed").hasSize(1);
        assertThat(out.toString())
                .as("no further progress is printed once the refusal begins")
                .isEqualTo(outputAtRefusal.getFirst());
    }

    /** How the last launch ended, as a value. */
    private StartResult ended = new StartResult.Ended(-1);

    /** The last launch's end as its kind, reason and flags, for a pin to state. */
    private String described() {
        return switch (ended) {
            case StartResult.Refused refused ->
                    "refused "
                            + refused.reason()
                            + (refused.nothingCreated() ? ", nothing created" : "");
            case StartResult.Failed failed -> "failed " + failed.reason();
            case StartResult.Previewed previewed -> "previewed";
            case StartResult.Started started -> "started " + started.exitCode();
            case StartResult.BroughtBack back -> "brought back " + back.exitCode();
            case StartResult.Ended said -> "ended " + said.exitCode();
        };
    }

    private TaskLaunch launch(final PoreloContext context, final LaunchRequest request) {
        return new TaskLaunch(
                context,
                request,
                new StartSteps(step -> {}, new PrintWriter(err)),
                new HostPerson(context),
                null);
    }

    private static LaunchRequest.Builder request(final Path file) {
        return LaunchRequest.builder()
                .task("t1")
                .projectFile(file)
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .tokenHours(8)
                .upstream(null)
                .noGate(false)
                .dryRun(true)
                .clearance("deny")
                .keep(false)
                .minutes(60)
                .repository("acme");
    }

    private static Path projectFile(final Path dir, final String content) throws IOException {
        return Files.writeString(dir.resolve("project.yml"), content);
    }

    private PoreloContext context(final Path dir) {
        runner.answering("podman version", "5.8.1");
        final XdgPaths paths =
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
        final XdgPaths xdg =
                new XdgPaths(
                        paths.config(),
                        paths.data(),
                        paths.state(),
                        org.fuin.porelo.app.testsupport.SocketPaths.shortest(paths.runtime()),
                        paths.home());
        return new PoreloContext(
                        command -> {
                            beforeCommand.accept(command);
                            return runner.run(command);
                        },
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> {
                            throw new AssertionError("a refused launch must never attach");
                        })
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private static Path defaultWithSettings(
            final PoreloContext context, final Path dir, final String settings)
            throws IOException, DefaultProject.Refused {
        final Path checkout = Files.createDirectories(dir.resolve("checkout"));
        Files.writeString(checkout.resolve("porelo.yml"), settings);
        final DefaultProject project = new DefaultProject(context);
        project.add(checkout.toString(), "acme", checkout.toString(), "");
        return project.file();
    }

    /** A vault that is there and that nothing opens: written with a passphrase nobody gives. */
    private static void shutVault(final PoreloContext context) throws IOException {
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), "test passphrase".toCharArray());
    }

    private static void installHooks(final PoreloContext context) throws IOException {
        final Path bin = Files.createDirectories(context.paths().binaryDirectory());
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = Files.writeString(bin.resolve(name), "#!/bin/sh\n");
            Files.setPosixFilePermissions(
                    binary, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
    }

    private static void installStub(final PoreloContext context) throws IOException {
        final Path agents =
                Files.createDirectories(context.paths().xdg().data().resolve("adapters"));
        final Path definition =
                Files.writeString(
                        agents.resolve("stub.yaml"),
                        """
                        name: stub
                        binary: stub
                        git_identity: {name: Stub, email: stub@example.com}
                        headless: {prompt_flag: '-p'}
                        subagents: off
                        provider:
                          dialect: preview
                          default: preview
                          endpoint: url
                          base_url_env: PREVIEW_BASE_URL
                        """);
        final Path executable = org.fuin.porelo.testing.Adapters.file(agents, FixtureAgent.name());
        Files.writeString(
                executable,
                "#!/bin/sh\nexec "
                        + shellArgument(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString())
                        + " -Xmx256m -cp "
                        + shellArgument(System.getProperty("java.class.path"))
                        + " "
                        + shellArgument(TaskRunCommandTest.PreviewAgent.class.getName())
                        + " "
                        + shellArgument(definition.toString())
                        + " \"$@\"\n");
        Files.setPosixFilePermissions(
                executable, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final Path providers =
                Files.createDirectories(context.paths().xdg().data().resolve("providers"));
        Files.writeString(
                providers.resolve("preview.yaml"),
                """
                name: preview
                upstream: https://provider.example.com
                dialects: {preview: ''}
                auth_header: {_default: Authorization}
                auth_prefix: {_default: 'Bearer '}
                """);
    }

    private static String shellArgument(final String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }
}
