package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.PrintingNotices;
import org.fuin.porelo.app.task.TaskLaunch;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Guards progress and dependency diagnostics across start's surfaces. */
class StartStepsTest {
    @TempDir Path dir;

    private PoreloContext context(org.fuin.porelo.core.process.CommandRunner runner) {
        return new PoreloContext(
                        runner,
                        new PoreloPaths(
                                XdgPaths.of(
                                        name ->
                                                switch (name) {
                                                    case "XDG_CONFIG_HOME" ->
                                                            dir.resolve("config").toString();
                                                    case "XDG_DATA_HOME" ->
                                                            dir.resolve("data").toString();
                                                    case "XDG_STATE_HOME" ->
                                                            dir.resolve("state").toString();
                                                    case "XDG_RUNTIME_DIR" ->
                                                            dir.resolve("run").toString();
                                                    default -> null;
                                                },
                                        dir),
                                dir.resolve("bin")),
                        arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    @Test
    void aConversationNamesItsWaitBeforeCallingTheTransportAndKeepsItsLastError() throws Exception {
        // A start that waits minutes and fails must say what it waited on and why it failed.
        final Path called = dir.resolve("called");
        final List<StartStep> events = new ArrayList<>();
        final StartSteps steps =
                new StartSteps(
                        event -> {
                            // What the transport says while it runs comes after it was called.
                            if (event.state() == StartStep.State.WAITING
                                    && !event.waitingOn().startsWith("room: ")) {
                                assertThat(called)
                                        .as("the wait must be reported before setup can block")
                                        .doesNotExist();
                            }
                            events.add(event);
                        });
        final int code = launchedInAConversation(new ProcessCommandRunner(), called, steps);
        assertThat(events)
                .as("a blocked conversation must expose its wait and the dependency's last error")
                .extracting(
                        event ->
                                List.of(
                                        event.step().name(),
                                        event.state().name(),
                                        event.waitingOn(),
                                        event.cause()))
                .containsSubsequence(
                        List.of("CONVERSATION", "WAITING", "the room homeserver", ""),
                        List.of("CONVERSATION", "FAILED", "", "homeserver refused"));
        assertThat(code)
                .as("a conversation refusal must stop before building or creating a task")
                .isEqualTo(69);
    }

    @Test
    void aConversationWhoseSetupIsCalledOffIsCanceledInTheStepLog() throws Exception {
        // Harm: a start a person called off is searched for a fault of the transport.
        final ProcessCommandRunner transport = new ProcessCommandRunner();
        final List<StartStep> events = new ArrayList<>();
        final List<String> lines = new ArrayList<>();
        try (org.fuin.porelo.core.process.StepLog.Installed _ =
                org.fuin.porelo.core.process.StepLog.install(
                        org.fuin.porelo.core.process.StepLog.of("porelo", lines::add))) {
            catchThrowable(
                    () ->
                            launchedInAConversation(
                                    command -> {
                                        if (command.arguments().contains("setup")) {
                                            throw CommandException.cancelled(
                                                    Command.of("echo", "marker"), "");
                                        }
                                        return transport.run(command);
                                    },
                                    dir.resolve("called"),
                                    new StartSteps(events::add)));
        }
        assertThat(lines).last().asString().contains(" start-conversation end result=canceled ");
        assertThat(events)
                .as("a client sees it end as before")
                .last()
                .extracting(StartStep::state)
                .isEqualTo(StartStep.State.FAILED);
    }

    /** The exit code of a start in a conversation, whose adapter runs with the runner given. */
    private int launchedInAConversation(
            final org.fuin.porelo.core.process.CommandRunner transport,
            final Path called,
            final StartSteps steps)
            throws Exception {
        final FakeCommandRunner machine =
                new TransportTestRunner().answering("podman version", "5.8.1");
        final var runner =
                TransportTestRunner.processes(
                        command ->
                                command.arguments().stream()
                                                .anyMatch(argument -> argument.endsWith("/adapter"))
                                        ? transport.run(command)
                                        : machine.run(command),
                        dir.resolve("transport-tools"));
        final PoreloContext context =
                context(runner).asking(shown -> "test passphrase".toCharArray());
        installHooks(context);
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), "test passphrase".toCharArray());
        context.openerAsking(false, new PrintWriter(new StringWriter()));
        final Path adapter =
                org.fuin.porelo.testing.Adapters.file(
                        context.paths().xdg().data().resolve("adapters"), "room");
        Files.createDirectories(adapter.getParent());
        Files.writeString(
                adapter,
                """
                #!/bin/sh
                if [ "$1" = --limits ]; then shift 2; fi
                case "$1" in
                  describe) echo '{"adapter":"'"$(basename "$(dirname "$0")")"'","services":[{"name":"transport","contract":"Transport","version":"1.0","functions":["send","poll","receipt","read","setup","enroll","retire","join","part","members","clear","settings","admit","dismiss"],"credentialKinds":["token"]}],"scheme":"room","conversations":true,"lifecycle":["setup","enroll"],"waitsOn":"the room homeserver"}';;
                  setup) touch '%s'; sleep 1; printf 'first line\n\033[31mhomeserver refused\033[0m\n' >&2; exit 75;;
                esac
                """
                        .formatted(called));
        adapter.toFile().setExecutable(true);
        final Path projectFile = dir.resolve("project.yml");
        Files.writeString(
                projectFile,
                """
                project: {name: p, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                mail:
                  transports: {room: {}}
                  peers: {reviewer: {address: 'room:', trust: vouched}}
                """);
        final LaunchRequest request =
                LaunchRequest.builder()
                        .task("work")
                        .projectFile(projectFile)
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(true)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .minutes(1)
                        .repository("p")
                        .conversation("plan-1")
                        .build();
        return new TaskLaunch(context, request, steps)
                .launch(
                        new PrintingNotices(
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(new StringWriter())),
                        running -> 0)
                .exitCode();
    }

    private void installHooks(PoreloContext context) throws Exception {
        Files.createDirectories(context.paths().binaryDirectory());
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = context.paths().binaryDirectory().resolve(name);
            Files.writeString(binary, "#!/bin/sh\n");
            binary.toFile().setExecutable(true);
        }
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
    }

    @Test
    void aFailedImageBuildKeepsItsLastErrorAndClearsThePublishedPhase() throws Exception {
        // A failed build must leave its cause, rather than a stale phase that looks stuck forever.
        final FakeCommandRunner machine =
                new TransportTestRunner()
                        .answering("podman version", "5.8.1")
                        .failing(
                                " build ",
                                125,
                                "fetching image\n\033[31mregistry unavailable\033[0m\n");
        final PoreloContext context = context(machine);
        installHooks(context);
        final Path projectFile = dir.resolve("project.yml");
        Files.writeString(
                projectFile,
                """
                project: {name: p, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                """);
        final Path phase =
                context.paths().tasks().containerState("porelo-p_work").resolve("start-step.json");
        final List<StartStep> events = new ArrayList<>();
        final StartSteps steps =
                new StartSteps(
                        event -> {
                            events.add(event);
                            if (event.state() == StartStep.State.WAITING) {
                                assertThat(phase)
                                        .as(
                                                "another window must be able to read the image wait before podman runs")
                                        .exists();
                                try {
                                    assertThat(
                                                    org.fuin.porelo.contracts.base.Json.parse(
                                                            Files.readString(phase)))
                                            .as(
                                                    "the atomic phase record must contain the complete transition")
                                            .isInstanceOfSatisfying(
                                                    Map.class,
                                                    recorded ->
                                                            assertThat(recorded)
                                                                    .as(
                                                                            "the phase must preserve every transition field")
                                                                    .containsAllEntriesOf(
                                                                            event.asMap()));
                                } catch (java.io.IOException ex) {
                                    throw new java.io.UncheckedIOException(ex);
                                }
                            }
                        });
        final LaunchRequest request =
                LaunchRequest.builder()
                        .task("work")
                        .projectFile(projectFile)
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(true)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .minutes(1)
                        .repository("p")
                        .build();
        final int code =
                new TaskLaunch(context, request, steps)
                        .launch(
                                new PrintingNotices(
                                        new PrintWriter(new StringWriter()),
                                        new PrintWriter(new StringWriter())),
                                running -> 0)
                        .exitCode();
        assertThat(events)
                .as("a failed image must report podman's final error, without its wrapper or ANSI")
                .extracting(
                        event ->
                                List.of(
                                        event.step().name(),
                                        event.state().name(),
                                        event.waitingOn(),
                                        event.cause()))
                .containsSubsequence(
                        List.of("IMAGE", "WAITING", "podman build", ""),
                        List.of("IMAGE", "FAILED", "", "registry unavailable"));
        assertThat(code).as("a failed image must stop the start").isEqualTo(70);
        assertThat(phase)
                .as("an ended start must not leave a phase that looks active")
                .doesNotExist();
    }

    @Test
    void aCauseCannotCarryTerminalControlsOrAnUnboundedDump() {
        // A dependency's controls and multiline dump must never reach the terminal as a cause.
        assertThat(StartStep.cleanCause("first\n\033[31mlast\033[0m\033[2K\t\u0000\u007f\n \n"))
                .as("only the last nonempty line without ANSI or controls may be shown")
                .isEqualTo("last");
        assertThat(StartStep.cleanCause("old\n" + "x".repeat(350)))
                .as("a dependency cannot flood a refusal beyond 300 characters")
                .hasSize(300);
    }

    @Test
    void aDeadlineKeepsTheErrorOutputThatExplainsTheHang() {
        // Killing a hung dependency must not throw away the only evidence of its cause.
        final Throwable failure =
                catchThrowable(
                        () ->
                                new ProcessCommandRunner(Duration.ofMillis(300))
                                        .run(
                                                Command.of(
                                                        "sh",
                                                        "-c",
                                                        "echo 'waiting for the server' >&2; exec sleep 30")));
        assertThat(failure)
                .as("the deadline must still end the run")
                .isInstanceOf(CommandException.class);
        assertThat(((CommandException) failure).standardError())
                .as("a deadline must retain the stderr that explains the hang")
                .contains("waiting for the server");
    }

    @Test
    void oneLaunchFeedsBothTheTerminalAndTheStructuredSteps() {
        // Independent progress paths could leave the daemon silent during a refusal.
        final List<StartStep> events = new ArrayList<>();
        final StringWriter rendered = new StringWriter();
        final PrintWriter out = new PrintWriter(rendered, true);
        final StartSteps steps =
                new StartSteps(
                        event -> {
                            events.add(event);
                            StartSteps.render(out, event);
                        });
        final LaunchRequest request =
                LaunchRequest.builder()
                        .task("work")
                        .projectFile(dir.resolve("absent.yml"))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(true)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .minutes(1)
                        .repository("p")
                        .build();
        new TaskLaunch(context(new TransportTestRunner()), request, steps)
                .launch(new PrintingNotices(out, new PrintWriter(new StringWriter())), running -> 0)
                .exitCode();
        assertThat(events)
                .as("one launch must report source entry and its refusal to both consumers")
                .extracting(StartStep::state)
                .containsExactly(StartStep.State.STARTED, StartStep.State.FAILED);
        assertThat(rendered.toString())
                .as("the CLI must render the very events available to the daemon")
                .contains(
                        "step      " + events.getFirst().text(),
                        "failed    " + events.getLast().text());
    }

    @Test
    void aStepAfterTheStatesCleanUpWarnsNothing() throws Exception {
        final java.io.StringWriter warnings = new java.io.StringWriter();
        final Path state = java.nio.file.Files.createDirectory(dir.resolve("gone"));
        final StartSteps steps =
                new StartSteps(step -> {}, new java.io.PrintWriter(warnings, true));
        steps.recordIn(state);
        steps.started(StartStep.Step.HELPERS);
        // As a refused start's clean-up does, which leaves the failed step to be written late.
        java.nio.file.Files.delete(state.resolve("start-step.json"));
        java.nio.file.Files.delete(state);

        steps.finish(65);

        assertThat(warnings.toString()).as("its state is gone with the start").isEmpty();
    }

    @Test
    void aStepThatCannotBeWrittenForAnotherReasonStillWarns() throws Exception {
        final java.io.StringWriter warnings = new java.io.StringWriter();
        final Path state = java.nio.file.Files.createDirectory(dir.resolve("kept"));
        java.nio.file.Files.setPosixFilePermissions(
                state, java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"));
        final StartSteps steps =
                new StartSteps(step -> {}, new java.io.PrintWriter(warnings, true));
        steps.recordIn(state);

        steps.started(StartStep.Step.HELPERS);

        assertThat(warnings.toString())
                .as("it is still there, so what it lost is said")
                .contains("cannot record the start's step");
    }

    @Test
    void aStateThatIsNoDirectoryIsNotTakenForOneThatIsGone() throws Exception {
        final java.io.StringWriter warnings = new java.io.StringWriter();
        final Path state = java.nio.file.Files.writeString(dir.resolve("a-file"), "");
        final StartSteps steps =
                new StartSteps(step -> {}, new java.io.PrintWriter(warnings, true));
        steps.recordIn(state);

        steps.started(StartStep.Step.HELPERS);

        assertThat(warnings.toString())
                .as("something is in its place, which nobody cleaned up")
                .contains("cannot record the start's step");
    }

    @Test
    void everyStepAfterTheContainerExistsNamesIt() {
        // A client that takes the task as started from the agent's step, and stops reading the
        // start there, found no container to follow.
        final List<StartStep> seen = new ArrayList<>();
        final StartSteps steps = new StartSteps(seen::add, new PrintWriter(new StringWriter()));

        steps.started(StartStep.Step.CONTAINER);
        steps.at("porelo-demo-fix");
        steps.started(StartStep.Step.HELPERS);
        steps.started(StartStep.Step.AGENT);

        assertThat(seen.getFirst().asMap()).as("before it exists").doesNotContainKey("container");
        assertThat(seen.getLast().asMap())
                .containsEntry("step", "AGENT")
                .containsEntry("state", "STARTED")
                .containsEntry("container", "porelo-demo-fix");
    }
}
