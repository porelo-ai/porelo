package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.PlantedLog;
import org.fuin.porelo.app.ProviderRecords;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.AgentWake;
import org.fuin.porelo.app.messaging.TaskGuideText;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.app.model.ModelChoice;
import org.fuin.porelo.app.model.RepositoryAllowance;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.app.testsupport.NoAccount;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.TaskParts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Scenarios sharing the same command fixture. */
@org.junit.jupiter.api.extension.ExtendWith({OwnPorelo.class, NoPodman.class})
class TaskRunCommandSessionTest extends TaskRunCommandSupport {

    @Test
    void anAuthorAtItsOwnGatePushBroughtBackAtAPullRequestBeginsItsRunThereInTheDaemon(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        // The stand-in runtime confirms it has no container for it, so its bring-back goes on
        // to its resume.
        runner.failing("{{.Id}}", 125, "Error: no such container");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        RunPlace.ownPush("uc", null, "shell").writeTo(state);

        final int code = broughtBackAt(context, dir, "author");

        assertThat(RunPlace.readFrom(state))
                .as("its place is now the pull request, as an author")
                .isEqualTo(RunPlace.atPullRequest(TaskParts.ownWork(), "shell", BROUGHT_BACK_AT));
        assertThat(code).as("no daemon to begin its run in: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .as("its run is asked of the daemon, never dropped")
                .contains("porelod does not answer");
        assertThat(runner.lines())
                .as("nothing is resumed without its run")
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aNewReviewerAtAPullRequestWithoutADaemonIsRefusedAndKeptStopped(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = countingContext(dir);
        checkedPlace =
                RunPlace.atPullRequest(
                        org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                java.util.List.of(
                                        org.fuin.porelo.gate.review.Right.REPLY,
                                        org.fuin.porelo.gate.review.Right.OPEN_THREADS)),
                        "shell",
                        BROUGHT_BACK_AT);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--right",
                        "reply",
                        "--right",
                        "openThreads",
                        "--place",
                        BROUGHT_BACK_AT,
                        "--detach",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("its run cannot begin: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .as("says the daemon is where it begins")
                .contains("porelod does not answer");
        assertThat(runner.lines())
                .as("the container it made is stopped: %s", runner.lines())
                .anyMatch(line -> line.contains("podman stop"));
        assertThat(out.toString())
                .as("kept to be brought back once its daemon answers")
                .contains("kept      porelo-uc_shell");
    }

    @Test
    void aTaskBroughtBackWithOtherPartsThanItsRecordedOnesIsRefused(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        RunPlace.ownPush("uc", null, "shell").writeTo(state);

        final int code = broughtBackAt(context, dir, "reviewer");

        assertThat(code).as("refused: %s", err).isEqualTo(69);
        assertThat(err.toString()).as("in the start's words").contains("RightsChanged:");
        assertThat(RunPlace.readFrom(state))
                .as("its place stays as it was")
                .isEqualTo(RunPlace.ownPush("uc", null, "shell"));
        assertThat(runner.lines())
                .as("nothing is resumed")
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aReviewerRecordedAtAPullRequestStartedAgainWithoutAPlaceBeginsItsRunThere(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        // The stand-in runtime confirms it has no container for it, so its bring-back goes on
        // to its resume.
        runner.failing("{{.Id}}", 125, "Error: no such container");
        final Path state = Files.createDirectories(context.paths().tasks().containerState(RESUMED));
        final RunPlace recorded =
                RunPlace.atPullRequest(
                        org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                java.util.List.of(
                                        org.fuin.porelo.gate.review.Right.REPLY,
                                        org.fuin.porelo.gate.review.Right.OPEN_THREADS)),
                        "shell",
                        BROUGHT_BACK_AT);
        recorded.writeTo(state);
        final List<String> begun = new ArrayList<>();

        resumedWithoutAPlace(
                context,
                dir,
                (container, place) -> {
                    begun.add(container);
                    assertThat(place)
                            .as("its run begins at its recorded place")
                            .isEqualTo(recorded);
                });

        assertThat(begun)
                .as("a further run begins at its pull request: %s", err)
                .containsExactly(RESUMED);
    }

    @Test
    void aReviewerRecordedAtAPullRequestWhoseRunCannotBeginIsRefusedAndNotResumed(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        // The stand-in runtime confirms it has no container for it, so its bring-back goes on
        // to its resume.
        runner.failing("{{.Id}}", 125, "Error: no such container");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        RunPlace.atPullRequest(
                        org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                java.util.List.of(
                                        org.fuin.porelo.gate.review.Right.REPLY,
                                        org.fuin.porelo.gate.review.Right.OPEN_THREADS)),
                        "shell",
                        BROUGHT_BACK_AT)
                .writeTo(state);
        runner.answering(
                "ps",
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--detach");

        assertThat(code).as("no daemon to begin its run in: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .as("its run is asked of the daemon, never skipped")
                .contains("porelod does not answer");
        assertThat(runner.lines())
                .as("nothing is resumed without its run")
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aTaskRecordedAtItsOwnGatePushStartedAgainWithoutAPlaceBeginsNoRun(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        // The stand-in runtime confirms it has no container for it, so its bring-back goes on
        // to its resume.
        runner.failing("{{.Id}}", 125, "Error: no such container");
        final Path state = Files.createDirectories(context.paths().tasks().containerState(RESUMED));
        RunPlace.ownPush("uc", null, "shell").writeTo(state);
        final List<String> begun = new ArrayList<>();

        final @org.jspecify.annotations.Nullable LaunchExisting resumed =
                resumedWithoutAPlace(context, dir, (container, place) -> begun.add(container));

        assertThat(begun).as("no run begins at a gate push: %s", err).isEmpty();
        assertThat(resumed)
                .as("it is brought back, as before: %s", err)
                .isNotNull()
                .extracting(LaunchExisting::container)
                .isEqualTo(RESUMED);
        assertThat(err.toString())
                .as("it goes on to its resume, which the stand-in runtime has no container for")
                .contains("no container " + RESUMED + " to resume");
    }

    /** Harm: a file that releases more by then widens a task that is only brought back. */
    @Test
    void aTaskBroughtBackKeepsItsRecordedGrantOfAnOutsideServerWhateverTheFileReleasesNow(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        // The stand-in runtime confirms it has no container for it, so its bring-back goes on
        // to its resume.
        runner.failing("{{.Id}}", 125, "Error: no such container");
        final Path state = Files.createDirectories(context.paths().tasks().containerState(RESUMED));
        final Map<String, org.fuin.porelo.core.project.ToolRelease> recorded =
                Map.of(
                        "my_search",
                        org.fuin.porelo.core.project.ToolRelease.of(
                                Map.of("tools", List.of("read_a"))));
        RunPlace.record(
                context,
                RESUMED,
                new RunPlace(TaskParts.ownWork().granted(recorded), null, "shell"),
                TaskParts.ownWork());

        final @org.jspecify.annotations.Nullable LaunchExisting resumed =
                resumedWithoutAPlace(
                        context,
                        dir,
                        MINIMAL
                                + """
                                mcp_servers: {my_search: vendor-search}
                                tools: {my_search: {tools: [read_a, read_b]}}
                                """,
                        (container, place) -> {});

        assertThat(resumed).as("it is brought back: %s", err).isNotNull();
        assertThat(java.util.Objects.requireNonNull(RunPlace.partsIn(state)).grants())
                .as("what its gateway reads")
                .isEqualTo(recorded);
    }

    @Test
    void anAuthorAtOnePullRequestBroughtBackAtAnotherIsRefused(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        final RunPlace first =
                RunPlace.atPullRequest(
                        TaskParts.ownWork(), "shell", "https://forge.example/uc/uc/pull/3");
        first.writeTo(state);

        final int code = broughtBackAt(context, dir, "author");

        assertThat(code).as("refused: %s", err).isEqualTo(69);
        assertThat(RunPlace.readFrom(state)).as("its place stays as it was").isEqualTo(first);
    }

    @Test
    void aChatTaskSeesItsRoomAndPeersWhenItsAgentStarts(@TempDir Path dir) throws IOException {
        // Harm: a task that thinks it has no chat never sends to the other tasks in it.
        final PoreloContext context =
                countingContext(dir).asking(shown -> "test-passphrase".toCharArray());
        final String project = roomProject(context, dir);
        final String sibling = "porelo-uc_api";
        final String id = "a".repeat(64);
        TaskIdentityFixture.running(context.paths(), sibling, "uc", "api", id);
        recordInConversation(context.paths().tasks().containerState(sibling), "preview");
        existing(sibling + "\tUp 2 minutes\t\t\tuc\tguarded\tuc\t\t" + id + "\tapi\n");
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox("porelo-uc_shell"));
        final List<String> cards = new ArrayList<>();
        entering =
                () -> {
                    try {
                        cards.add(Files.readString(mailbox.card()));
                    } catch (IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                };

        final int code =
                startAt(
                        context,
                        true,
                        "--attach",
                        "agent",
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--conversation",
                        "plan-1",
                        "-p",
                        project);

        assertThat(code).as("the chat task starts its agent: %s", err).isZero();
        assertThat(execCalls)
                .as("the session starts the agent")
                .singleElement()
                .satisfies(
                        arguments ->
                                assertThat(String.join(" ", arguments))
                                        .as("the attached session runs the agent")
                                        .contains("/usr/local/bin/preview"));
        assertThat(cards)
                .as("the card the agent can read as its session starts")
                .singleElement()
                .satisfies(
                        card ->
                                assertThat(card)
                                        .as("the task knows whom to talk to immediately")
                                        .contains(
                                                "\"room\":[\"Agent Shell\"]", "\"name\":\"api\""));
    }

    @Test
    void aNewTaskIsEnrolledInTheRoomUnderItsOwnNameWhateverAgentRunsIt(@TempDir Path dir)
            throws IOException {
        // Enrolled by its agent's name, a task named fix is "Agent Preview", and "Agent Fix:"
        // reaches nobody.
        final PoreloContext context =
                countingContext(dir).asking(shown -> "test-passphrase".toCharArray());
        final String project = roomProject(context, dir);

        execute(
                context,
                "task",
                "start",
                "fix",
                "-p",
                project,
                "--agent",
                "preview",
                "--no-gate",
                "--conversation",
                "plan-1");

        enrolledAs("Agent Fix");
    }

    @Test
    void aStoppedTaskStartedAgainIsEnrolledInTheRoomUnderItsOwnName(@TempDir Path dir)
            throws IOException {
        // Enrolled by its recorded agent's name on the way back, the task would no longer answer
        // to its own name in the room.
        final PoreloContext context =
                context(dir, true).asking(shown -> "test-passphrase".toCharArray());
        // The stand-in runtime confirms it has no container for it, so its bring-back goes on
        // to its resume.
        runner.failing("{{.Id}}", 125, "Error: no such container");
        final String project = roomProject(context, dir);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordInConversation(context.paths().tasks().containerState("porelo-uc-shell"), "preview");

        execute(context, "task", "start", "shell", "-p", project, "--detach");

        enrolledAs("Agent Shell");
    }

    @Test
    void aStoppedTaskThatReadsAnotherTasksWorkStartsAgainInNoConversation(@TempDir Path dir)
            throws IOException {
        // Enrolled on its way back, a task reading another task's work could hand what it read
        // to everyone in the project's room.
        final PoreloContext context =
                context(dir, true).asking(shown -> "test-passphrase".toCharArray());
        final String project = roomProject(context, dir);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordInConversation(context.paths().tasks().containerState("porelo-uc-shell"), "preview");
        RunPlace.recordParts(
                context.paths().tasks().containerState("porelo-uc-shell"),
                org.fuin.porelo.gate.review.TaskParts.anothersWork(
                        List.of(org.fuin.porelo.gate.review.Right.REPLY)));

        execute(context, "task", "start", "shell", "-p", project, "--detach");

        assertThat(runner.lines())
                .as("neither set up nor enrolled: %s", err)
                .noneMatch(line -> line.contains(" setup ") || line.contains(" enroll "));
    }

    @ParameterizedTest(name = "recorded: {0}")
    @ValueSource(strings = {"reader", "read-only"})
    void aStoppedTaskStartedAgainNamingNoPartIsBroughtBackAsItWasRecordedNeverAsANewStart(
            final String kind, @TempDir Path dir) throws IOException {
        // A start that names no part carries the defaults - own work, project services on. Brought
        // back through a new start's steps, a reader or a read-only task would be given the
        // project's egress, credentials and package repositories its record never had.
        final PoreloContext context = context(dir, true);
        final String project = projectFile(dir, WITH_TOOL_REPOSITORY);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordSubagents(context, "preview", 0);
        runner.answering("{{.Id}}", "e".repeat(64));
        final TaskParts recorded =
                "reader".equals(kind)
                        ? TaskParts.anothersWork(List.of(org.fuin.porelo.gate.review.Right.REPLY))
                        : TaskParts.withoutGate(false, true);
        final Path state = context.paths().tasks().containerState("porelo-uc-shell");
        RunPlace.recordParts(state, recorded);
        final int before = runner.lines().size();

        execute(context, "task", "start", "shell", "-p", project, "--detach");

        assertThat(err.toString()).as("its parts are its record's").doesNotContain("RightsChanged");
        assertThat(runner.lines().subList(before, runner.lines().size()))
                .as("resumed from its record, with nothing a new start makes: %s", err)
                .anyMatch(line -> line.contains("podman start"))
                .noneMatch(
                        line ->
                                line.contains("podman create")
                                        || line.contains("podman build")
                                        || line.contains("repo.example.org"));
        assertThat(RunPlace.partsIn(state)).as("its parts as recorded").isEqualTo(recorded);
    }

    @Test
    void aTaskBroughtBackAfterARebootIsEnrolledUnderItsOwnName(@TempDir Path dir)
            throws IOException {
        // A reboot empties the runtime directory before the resume puts the record back: the task
        // must still come back into its room under its own name, not its agent's.
        final PoreloContext context =
                context(dir, true).asking(shown -> "test-passphrase".toCharArray());
        final String project = roomProject(context, dir);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordInConversation(context.paths().tasks().taskRecord("porelo-uc-shell"), "preview");
        org.fuin.porelo.wire.Sidecar.recordId(
                context.paths().tasks().taskRecord("porelo-uc-shell"), "0123456789abcdef");
        runner.answering("{{.Id}}", "0123456789abcdef");

        execute(context, "task", "start", "shell", "-p", project, "--detach");

        enrolledAs("Agent Shell");
    }

    @Test
    void aTaskBroughtBackAfterARebootReadsItsNumberFromItsDurableRecord(@TempDir Path dir)
            throws IOException {

        // A reboot clears the runtime directory, and its records are put back only by the resume
        // the check comes before: read from there alone, the task's own number was refused and
        // none taken, while its agent was still told the kept one.
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        // Not unattended: a detached start of an unattended task runs its agent, which this test
        // is not about.
        recordSubagents(
                context.paths().tasks().taskRecord("porelo-uc-shell"),
                "preview",
                2,
                org.fuin.porelo.wire.TaskMode.AGENT);
        // The container a reboot leaves, under the id its durable record keeps.
        org.fuin.porelo.wire.Sidecar.recordId(
                context.paths().tasks().taskRecord("porelo-uc-shell"), "0123456789abcdef");
        runner.answering("{{.Id}}", "0123456789abcdef");

        final int none =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--subagents",
                        "0",
                        "--detach");

        assertThat(none).as(err.toString()).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the number its durable record keeps")
                .contains("was started with --subagents 2");

        err.getBuffer().setLength(0);
        final int own =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--subagents",
                        "2",
                        "--detach");

        assertThat(own).as("brought back with its own number: %s", err).isZero();
        assertThat(err.toString())
                .as("its own number is taken")
                .doesNotContain("was started with --subagents");
        assertThat(runner.lines())
                .as("and it is brought back: %s", runner.lines())
                .anyMatch(line -> line.contains("podman start"));
    }

    @Test
    void aTaskBroughtBackAfterARebootWithAnotherModelIsRefusedAndNotBroughtBack(@TempDir Path dir)
            throws IOException {

        // Its runtime record is gone until the resume: read from there alone, the task came back on
        // its old model while the start was asked for another and said nothing.
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordSubagents(context.paths().tasks().taskRecord("porelo-uc-shell"), "preview", 0);
        org.fuin.porelo.wire.Sidecar.recordId(
                context.paths().tasks().taskRecord("porelo-uc-shell"), "0123456789abcdef");
        runner.answering("{{.Id}}", "0123456789abcdef");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--model",
                        "model-a",
                        "--detach");

        assertThat(code).as("refused: %s", err).isEqualTo(64);
        assertThat(runner.lines())
                .as("and not brought back: %s", runner.lines())
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void anArtifactItsAdapterGivesToRootIsFetchedAsRootInTheImageBuiltForIt(@TempDir Path dir)
            throws IOException {

        // Every hop: the adapter's definition, its Describe over the agent protocol, the
        // definition the start reads back, the layers it builds and the Containerfile podman gets.
        // Measured on 2026-11-13: the agent's root artifact was fetched after 'USER agent', and its
        // install into /usr/local/share was refused.
        final PoreloContext context = previewContext(dir);
        previewAgent(
                context,
                "preview",
                """
                install:
                  version: "1.0.0"
                  artifacts:
                    - url: https://example.com/preview.tar.gz
                      sha256: "%s"
                      target: /usr/local/share/preview/preview.tar.gz
                      mode: "0644"
                      owner: root
                    - url: https://example.com/preview-helper
                      sha256: "%s"
                      target: /home/agent/.local/bin/preview-helper
                  as_root:
                    - "RUN tar -xzf /usr/local/share/preview/preview.tar.gz -C /usr/local/bin"
                """
                        .formatted("a".repeat(64), "b".repeat(64)));

        final int code =
                execute(
                        context,
                        "task",
                        "prepare",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview");

        assertThat(code).as("prepared: %s", err).isZero();
        final Path containerfile;
        try (var tree = Files.walk(dir)) {
            containerfile =
                    tree.filter(path -> path.getFileName().toString().equals("Containerfile"))
                            .findFirst()
                            .orElseThrow();
        }
        final List<String> lines = Files.readAllLines(containerfile);
        final int user = lines.indexOf("USER agent");
        final int root = indexContaining(lines, "https://example.com/preview.tar.gz");
        final int unpack = indexContaining(lines, "tar -xzf /usr/local/share/preview");
        final int helper = indexContaining(lines, "https://example.com/preview-helper");
        assertThat(root)
                .as("the root artifact is fetched as root, before the root step that unpacks it")
                .isGreaterThan(-1)
                .isLessThan(unpack)
                .isLessThan(user);
        assertThat(helper).as("the agent's own, after the switch, as before").isGreaterThan(user);
    }

    @Test
    void aStoppedTaskContinuedWithAPromptHandsItsAgentTheNumberItWasStartedWith(@TempDir Path dir)
            throws IOException {

        // The run request is where an unattended agent hears its number; continued with none, it
        // would be told zero, or with the transient default, whatever its start said.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: count\n");
        recordSubagents(context, "preview", 2);
        // What runs the agent in its container says what it was asked to run, into the task's log.
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final int code;
        try {
            code =
                    new TaskLaunch(
                                    context,
                                    LaunchRequest.builder()
                                            .task("shell")
                                            .projectFile(dir.resolve("project.yml"))
                                            .agentName(null)
                                            .providerName(null)
                                            .credentialType(null)
                                            .tokenHours(8)
                                            .upstream(null)
                                            .noGate(true)
                                            .dryRun(false)
                                            .clearance("deny")
                                            .keep(true)
                                            .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                                            .prompt("go on")
                                            .minutes(1)
                                            .repository("uc")
                                            .build())
                            .runAgentInExisting(
                                    "porelo-uc-shell",
                                    null,
                                    new PrintedNotices(new PrintWriter(out), new PrintWriter(err)))
                            .exitCode();
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }

        assertThat(code).as("the run went ahead: %s", err).isZero();
        assertThat(
                        Files.readString(
                                context.paths()
                                        .tasks()
                                        .containerState("porelo-uc-shell")
                                        .resolve("task.log")))
                .as("the agent is asked for its run with the task's own number")
                .contains("go on subagents=2");
    }

    @Test
    void aDetachedStartOfAStoppedUnattendedTaskWithoutAPromptRunsItsAgentOnItsInbox(
            @TempDir Path dir) throws IOException {

        final String log =
                startedWithoutAPromptThatEchoes(dir, org.fuin.porelo.wire.TaskMode.UNATTENDED);

        assertThat(log)
                .as("the agent is asked for the one fixed line, never the task's first prompt")
                .contains(AgentWake.LINE)
                .doesNotContain("do the work");
    }

    @Test
    void aDetachedStartOfAStoppedTaskThatIsNotUnattendedWithoutAPromptRunsNoAgent(@TempDir Path dir)
            throws IOException {

        assertThat(startedWithoutAPromptThatEchoes(dir, org.fuin.porelo.wire.TaskMode.AGENT))
                .as("nothing was run")
                .isEmpty();
    }

    @Test
    void anAgentWhoseBinaryItsOwnUserCouldWriteIsNotStarted(@TempDir Path dir) throws IOException {

        // A binary under the agent's home is the agent's to replace: the next start ran what the
        // agent wrote in an earlier task.
        final PinnedRun ran =
                runPinned(
                        dir,
                        check ->
                                runner.failing(
                                        check,
                                        3,
                                        "changeable\t/home/agent/.local/bin/preview\n",
                                        ""));

        assertThat(ran.code()).as("refused: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .as("names the agent and the path, and says who must change")
                .contains(
                        "porelo: the agent preview is not started: /home/agent/.local/bin/preview"
                                + " can be written by the agent's user")
                .contains("its adapter must install its binary as root");
        assertThat(ran.log()).as("nothing was run in the container").isEmpty();
    }

    @Test
    void anAgentWhoseBinaryRootOwnsStartsByItsAbsolutePath(@TempDir Path dir) throws IOException {

        // Looked up by its bare name, the start ran whatever the agent left first on PATH.
        final PinnedRun ran =
                runPinned(dir, check -> runner.answering(check, "run\t/usr/local/bin/preview\n"));

        assertThat(ran.code()).as("the run went ahead: %s", err).isZero();
        assertThat(runner.only(org.fuin.porelo.runtime.PinnedBinary.CHECKED_BY).describe())
                .as("checked as the container's root")
                .startsWith("podman exec --user root ");
        assertThat(ran.log())
                .as("the agent is started by the path its image recorded")
                .contains(" /usr/local/bin/preview go on ")
                .doesNotContain(" preview go on ");
    }

    @Test
    void aStartThatAttachesItsAgentRunsItByThePathItsImageRecorded(@TempDir Path dir)
            throws IOException {

        // An attended start by the bare name ran whatever the agent left first on PATH.
        final PoreloContext context = countingContext(dir);

        final int code =
                startAt(
                        context,
                        true,
                        "--attach",
                        "agent",
                        "--agent",
                        "preview",
                        "--no-gate",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("started: %s", err).isZero();
        assertThat(execCalls).as("the session it went into: %s", err).hasSize(1);
        assertThat(String.join(" ", execCalls.getFirst()))
                .as("its agent started by the recorded absolute path")
                .contains("/usr/local/bin/preview");
    }

    @Test
    void aStartThatWouldAttachAnAgentItsUserCouldChangeEntersNothing(@TempDir Path dir)
            throws IOException {

        // Refused only in words, the session still started what the agent wrote last time.
        final PoreloContext context = countingContext(dir);
        refuseThePreviewBinary();

        final int code =
                startAt(
                        context,
                        true,
                        "--attach",
                        "agent",
                        "--agent",
                        "preview",
                        "--no-gate",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("refused: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .as("names the agent and the path")
                .contains(
                        "the agent preview is not started: /home/agent/.local/bin/preview can be"
                                + " written by the agent's user");
        assertThat(execCalls).as("no session is entered").isEmpty();
    }

    @Test
    void goingIntoATaskWhoseSessionIsGoneTakesTheMemoryCountsFirst(@TempDir Path dir)
            throws IOException {
        // Harm: why the agent ended is never named, or an earlier end is said of this one.
        final PoreloContext context = agentTaskWithoutSession(dir);
        final Path earlier =
                Files.writeString(
                        context.paths()
                                .tasks()
                                .containerState("porelo-uc-shell")
                                .resolve("ended-by-memory.json"),
                        "{}");
        final List<Boolean> kept = new ArrayList<>();
        entering = () -> kept.add(Files.exists(earlier));

        assertThat(startAt(context, true, "-p", projectFile(dir, MINIMAL)))
                .as("went in: %s", err)
                .isZero();

        assertThat(String.join(" ", execCalls.getFirst()))
                .as("it starts the agent")
                .contains("/usr/local/bin/preview");
        assertThat(kept).as("the earlier end, as the session is entered").containsExactly(false);
    }

    @Test
    void aFirstStartThatAttachesItsAgentTakesTheMemoryCountsFirst(@TempDir Path dir)
            throws IOException {
        // Harm: why the agent ended is never named.
        final PoreloContext context = countingContext(dir);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        new org.fuin.porelo.app.MemoryCounts(context, ProcessHandle.current().pid());
        final List<Boolean> taken = new ArrayList<>();
        entering =
                () ->
                        taken.add(
                                Files.exists(
                                        context.paths()
                                                .tasks()
                                                .containerState(containerName())
                                                .resolve("memory-began.json")));

        assertThat(
                        startAt(
                                context,
                                true,
                                "--attach",
                                "agent",
                                "--agent",
                                "preview",
                                "--no-gate",
                                "-p",
                                projectFile(dir, MINIMAL)))
                .as("started: %s", err)
                .isZero();

        assertThat(taken).as("the counts, as the session is entered").containsExactly(true);
    }

    @Test
    void goingIntoATaskWhoseSessionIsGoneStartsItsAgentByThePathItsImageRecorded(@TempDir Path dir)
            throws IOException {

        // The agent of an attended task is started again when its session is gone: by name, it
        // was what the agent had left on PATH.
        final PoreloContext context = agentTaskWithoutSession(dir);

        final int code = startAt(context, true, "-p", projectFile(dir, MINIMAL));

        assertThat(code).as("went in: %s", err).isZero();
        assertThat(execCalls).as("the session it went into").hasSize(1);
        assertThat(String.join(" ", execCalls.getFirst()))
                .as("its agent started by the recorded absolute path")
                .contains("/usr/local/bin/preview");
    }

    @Test
    void goingIntoATaskWhoseAgentItsUserCouldChangeEntersNothing(@TempDir Path dir)
            throws IOException {

        // Refused only in words, the session still started what the agent wrote last time.
        final PoreloContext context = agentTaskWithoutSession(dir);
        refuseThePreviewBinary();

        final int code = startAt(context, true, "-p", projectFile(dir, MINIMAL));

        assertThat(code).as("refused: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .as("names the agent and the path")
                .contains("the agent preview is not started: /home/agent/.local/bin/preview");
        assertThat(execCalls).as("no session is entered").isEmpty();
    }

    @Test
    void aRunInAnExistingTaskNamesItsContainerOnTheAgentStep(@TempDir Path dir) throws IOException {

        // A client that takes the task as started at the agent's step and stops reading the start
        // must still be able to follow the task; without the container it waited for a reply that
        // comes only when the run ends.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: count\n");
        recordSubagents(context, "preview", 2);
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final List<StartStep> steps = new java.util.ArrayList<>();
        try {
            new TaskLaunch(
                            context,
                            LaunchRequest.builder()
                                    .task("shell")
                                    .projectFile(dir.resolve("project.yml"))
                                    .agentName(null)
                                    .providerName(null)
                                    .credentialType(null)
                                    .tokenHours(8)
                                    .upstream(null)
                                    .noGate(true)
                                    .dryRun(false)
                                    .clearance("deny")
                                    .keep(true)
                                    .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                                    .prompt("go on")
                                    .minutes(1)
                                    .repository("uc")
                                    .build(),
                            new StartSteps(steps::add, new PrintWriter(err)))
                    .runAgentInExisting(
                            "porelo-uc-shell",
                            null,
                            new PrintedNotices(new PrintWriter(out), new PrintWriter(err)))
                    .exitCode();
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }

        assertThat(steps)
                .as("the agent's step names the task's container: %s", err)
                .filteredOn(step -> step.step() == StartStep.Step.AGENT)
                .isNotEmpty()
                .allSatisfy(
                        step ->
                                assertThat(step.asMap())
                                        .containsEntry("container", "porelo-uc-shell"));
    }

    @Test
    void aWaiterGoneBeforeItsCleanUpLeavesItMarkedAndOneThatDidItDoesNot(@TempDir Path dir)
            throws IOException {
        // Closed without a word of it, nothing stopped a task that read its project any more.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: count\n");
        recordSubagents(context, "preview", 2);
        Files.createDirectories(
                new TaskRepositories(context.paths(), "porelo-uc-shell").directory(false));
        final Path given =
                context.paths().tasks().containerState("porelo-uc-shell").resolve(RunLimit.GIVEN);
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        try {
            assertThatThrownBy(
                            () ->
                                    unattended(context, dir)
                                            .runAgentInExisting(
                                                    "porelo-uc-shell",
                                                    (agent, task) -> {
                                                        throw new AssertionError("it died");
                                                    },
                                                    new PrintedNotices(
                                                            new PrintWriter(out),
                                                            new PrintWriter(err)))
                                            .exitCode())
                    .hasMessage("it died");
            assertThat(Files.readString(given)).contains("\"closed\":true", "\"cleanUp\":0");
            assertThat(
                            RunLimit.cleanUp(given.getParent())
                                    .run()
                                    .waited(given.getParent(), waiter -> true))
                    .as("the next pass does it, this process waits on it no more")
                    .isFalse();

            unattended(context, dir)
                    .runAgentInExisting(
                            "porelo-uc-shell",
                            null,
                            new PrintedNotices(new PrintWriter(out), new PrintWriter(err)))
                    .exitCode();
            assertThat(Files.readString(given))
                    .as("%s", err)
                    .contains("\"closed\":true")
                    .doesNotContain("cleanUp");
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }
    }

    @Test
    void aProjectsModelReachesItsAgentAndTheTaskSaysItCameFromTheProject(@TempDir Path dir)
            throws IOException {

        // A start that names no model runs on the file's for its provider, never on the agent's
        // own.
        final PoreloContext context = modelContext(dir, true);

        final int code = echoingStart(context, dir, WITH_MODEL);

        assertThat(code).as("started and run: %s", err).isZero();
        assertThat(taskLog(context))
                .as("the agent's command carries the project's model by its flag")
                .contains("--model model-a");
        assertThat(recorded(context).model())
                .as("the task records the model it runs on")
                .isEqualTo("model-a");
        assertThat(recorded(context).modelFrom())
                .as("the task says the project's file chose it")
                .isEqualTo("project");
        assertThat(recorded(context).modelLabel())
                .as("the label the file gave it is kept for the row")
                .isEqualTo("Model A");
    }

    @Test
    void aStartsModelWinsOverTheProjectsAndTheTaskSaysItCameFromTheStart(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = modelContext(dir, true);

        final int code = echoingStart(context, dir, WITH_MODEL, "--model", "model-b");

        assertThat(code).as("started and run: %s", err).isZero();
        assertThat(taskLog(context))
                .as("the person's choice is the one the agent is given")
                .contains("--model model-b")
                .doesNotContain("model-a");
        assertThat(recorded(context).modelFrom())
                .as("the task says the start chose it")
                .isEqualTo("start");
        assertThat(recorded(context).modelLabel())
                .as("the project's label is not the start's model's")
                .isNull();
    }

    @Test
    void aTaskIsDescribedBeforeItsContainerRuns(@TempDir Path dir) throws IOException {

        // A listing asked while the start was still placing files read a running task with no
        // record and said it ran on the agent's own default model, though the start had chosen one.
        final PoreloContext context = modelContext(dir, true);
        final List<org.fuin.porelo.wire.TaskProfile> atStart = new ArrayList<>();
        ((StoppingCommandRunner) runner)
                .beforeStart(
                        command ->
                                atStart.add(
                                        org.fuin.porelo.wire.TaskProfile.readFrom(
                                                shellState(context))));

        final int code = echoingStart(context, dir, WITH_MODEL, "--model", "model-b");

        assertThat(code).as("started and run: %s", err).isZero();
        assertThat(atStart).as("the container was started").isNotEmpty();
        assertThat(atStart.getFirst())
                .as("what the task is stands recorded when its container starts")
                .isNotNull();
        assertThat(atStart.getFirst().model())
                .as("a listing then reads the model the start chose")
                .isEqualTo("model-b");
        assertThat(atStart.getFirst().modelFrom()).isEqualTo("start");
    }

    @Test
    void aStartedTasksRecordSaysItsModelAndHowItsRunEnded(@TempDir Path dir) throws IOException {

        // The record is the start's, not a test's own: started, run and ended by the command.
        final PoreloContext context = modelContext(dir, true);

        final int code = echoingStart(context, dir, WITH_MODEL, "--model", "model-b");

        assertThat(code).as("started and run: %s", err).isZero();
        final List<java.util.Map<String, Object>> records =
                new TaskRunRecords(context).since("uc", java.time.Instant.EPOCH);
        assertThat(records).as("one record of the task").hasSize(1);
        assertThat(records.getFirst())
                .containsEntry("model", "model-b")
                .containsEntry("modelFrom", "start")
                .containsEntry("end", TaskRunRecords.DONE);
        assertThat(records.getFirst().get("startedAt")).isNotNull();
        assertThat(records.getFirst().get("endedAt")).isNotNull();
    }

    @Test
    void anAttendedStartHandsItsAgentTheProjectsModel(@TempDir Path dir) throws IOException {

        // Attended, the agent is started by the session: without the model it ran on its default.
        final PoreloContext context = modelContext(dir, true);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_MODEL),
                        "--agent",
                        "preview",
                        "--attach",
                        "agent",
                        "--no-gate");

        assertThat(code).as("started: %s", err).isZero();
        assertThat(execCalls).as("the session it went into").hasSize(1);
        assertThat(String.join(" ", execCalls.get(0)))
                .as("the session starts the agent on the project's model")
                .contains("'--model' 'model-a'");
    }

    @Test
    void aStartWithAnEffortRunsItsAgentWithTheArgumentsItsDefinitionDeclares(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = effortContext(dir);

        final int code = echoingStart(context, dir, MINIMAL, "--effort", "high");

        assertThat(code).as("started and run: %s", err).isZero();
        assertThat(taskLog(context))
                .as("the agent's command carries the effort as its definition spells it")
                .contains("-c model_reasoning_effort=high");
        assertThat(recorded(context).effort()).as("the task records its effort").isEqualTo("high");
        assertThat(new TaskRunRecords(context).since("uc", java.time.Instant.EPOCH))
                .as("the task's record says it")
                .singleElement()
                .satisfies(record -> assertThat(record).containsEntry("effort", "high"));
    }

    @Test
    void aStartWithoutAnEffortHandsItsAgentNone(@TempDir Path dir) throws IOException {
        final PoreloContext context = effortContext(dir);

        final int code = echoingStart(context, dir, MINIMAL);

        assertThat(code).as("started and run: %s", err).isZero();
        assertThat(taskLog(context))
                .as("no effort is passed, and the agent runs on its own")
                .doesNotContain("model_reasoning_effort")
                // Among the agent's own words: the shell it is started through has a -c.
                .doesNotContainPattern("/preview.* -c ");
        assertThat(recorded(context).effort()).as("none recorded").isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anEffortTheAgentDoesNotListIsRefusedBeforeAnythingIsMade(boolean dryRun, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = effortContext(dir);

        final int code =
                dryRun
                        ? echoingStart(context, dir, MINIMAL, "--effort", "max", "--dry-run")
                        : echoingStart(context, dir, MINIMAL, "--effort", "max");

        assertThat(code).as("refused: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the values the agent takes")
                .contains("takes no effort 'max'")
                .contains("low, medium, high");
        assertThat(runner.lines())
                .as("a refused effort leaves no image or container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @Test
    void anEffortForAnAgentThatTakesNoneIsRefusedBeforeAnythingIsMade(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = modelContext(dir, true);

        final int code = echoingStart(context, dir, MINIMAL, "--effort", "high");

        assertThat(code).as("refused: %s", err).isEqualTo(64);
        assertThat(err.toString()).contains("takes no effort");
    }

    @Test
    void anAttendedStartHandsItsAgentItsEffort(@TempDir Path dir) throws IOException {
        final PoreloContext context = effortContext(dir);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--effort",
                        "medium",
                        "--attach",
                        "agent",
                        "--no-gate");

        assertThat(code).as("started: %s", err).isZero();
        assertThat(execCalls).as("the session it went into").hasSize(1);
        assertThat(String.join(" ", execCalls.get(0)))
                .as("the session starts the agent with its effort")
                .contains("'-c' 'model_reasoning_effort=medium'");
    }

    @Test
    void canStartRefusesAnEffortTheAgentDoesNotListAsStartRefusesIt(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = effortContext(dir);
        projectFile(dir, MINIMAL);

        final StartCheck.Result refused = canStart(context, dir, "max");

        assertThat(refused.outcome())
                .as("CanStart says it cannot start: %s", refused.detail())
                .isEqualTo(StartCheck.Outcome.EFFORT_REFUSED);
        assertThat(refused.detail()).contains("takes no effort 'max'");
        assertThat(canStart(context, dir, "low").outcome())
                .as("an effort the agent lists stands in the way of nothing")
                .isEqualTo(StartCheck.Outcome.READY);
    }

    @Test
    void aStoppedTaskWhoseAgentNoLongerTakesItsEffortIsNotBroughtBack(@TempDir Path dir)
            throws IOException {
        final PoreloContext context =
                taskWhoseEffortItsAgentNoLongerTakes(
                        dir,
                        "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        final int code =
                execute(context, "task", "start", "shell", "-p", projectFile(dir, MINIMAL));

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString())
                .as("names the recorded effort, what the agent takes now and the way on")
                .contains("was started with effort 'high'")
                .contains("it takes low now")
                .contains("start a new task");
        assertThat(runner.lines())
                .as("nothing is brought back")
                .noneMatch(line -> line.contains("podman start"));
        assertThat(execCalls).as("nothing runs in it").isEmpty();
    }

    @Test
    void aTaskWhoseAgentNoLongerTakesItsEffortIsNotGoneIntoWithItsAgent(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = taskWhoseEffortItsAgentNoLongerTakes(dir, RUNNING_SHELL);

        final int started = startAt(context, true, "-p", projectFile(dir, MINIMAL));
        final String said = err.toString();
        final int attached = execute(context, "task", "attach", "porelo-uc-shell");

        assertThat(started).as("start at a terminal: %s", said).isEqualTo(64);
        assertThat(attached).as("attach: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .contains("was started with effort 'high'")
                .contains("it takes low now");
        assertThat(execCalls).as("no session is entered").isEmpty();
    }

    @Test
    void aLaterRunOfATaskWhoseAgentNoLongerTakesItsEffortRunsNothing(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = taskWhoseEffortItsAgentNoLongerTakes(dir, RUNNING_SHELL);
        final StringWriter said = new StringWriter();

        final int code =
                new TaskLaunch(
                                context,
                                LaunchRequest.builder()
                                        .task("shell")
                                        .projectFile(Path.of(projectFile(dir, MINIMAL)))
                                        .agentName(null)
                                        .providerName(null)
                                        .credentialType(null)
                                        .tokenHours(8)
                                        .upstream(null)
                                        .noGate(true)
                                        .dryRun(false)
                                        .clearance("deny")
                                        .keep(true)
                                        .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                                        .prompt("do the work")
                                        .build())
                        .runAgentInExisting(
                                "porelo-uc-shell",
                                null,
                                new PrintedNotices(new PrintWriter(said), new PrintWriter(said)))
                        .exitCode();

        assertThat(code).as("%s", said).isEqualTo(TaskLaunch.EFFORT_GONE);
        assertThat(said.toString()).contains("was started with effort 'high'");
        assertThat(runner.lines())
                .as("the agent is not run")
                .noneMatch(line -> line.contains("podman exec") && line.contains("preview"));
    }

    @Test
    void aStoppedTaskBroughtBackKeepsItsEffortAndRefusesAnother(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = effortContext(dir);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "preview",
                        org.fuin.porelo.wire.TaskMode.UNATTENDED,
                        "do the work",
                        null,
                        "2026-10-31T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        org.fuin.porelo.wire.TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        "high")
                .writeTo(state);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--effort",
                        "low");

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the effort it keeps")
                .contains("was started with effort 'high'");
        assertThat(runner.lines())
                .as("nothing is resumed for an effort it would not take")
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aProjectsModelForAnAgentWithoutAModelFlagIsRefusedBeforeAnythingIsMade(@TempDir Path dir)
            throws IOException {

        // Dropped on the way in, the agent would answer on its own default while the file said
        // otherwise.
        final PoreloContext context = modelContext(dir, false);

        final int code = echoingStart(context, dir, WITH_MODEL);

        assertThat(code).as("refused: %s", err).isEqualTo(2);
        assertThat(runner.lines())
                .as("a refused model leaves no image or container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-x", "two words", "line\nbreak", ""})
    void aModelThatIsNotOneWordIsRefusedBeforeAnythingIsMade(String model, @TempDir Path dir)
            throws IOException {

        // It goes on the agent's command line, where it would be read as an option or as two.
        final PoreloContext context = modelContext(dir, true);

        final int code = echoingStart(context, dir, MINIMAL, "--model=" + model);

        assertThat(code).as("refused: %s", err).isEqualTo(2);
        assertThat(runner.lines())
                .as("a refused model leaves no image or container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @Test
    void aProviderTheFileNamesThatThisMachineDoesNotKnowIsRefusedBeforeAnythingIsMade(
            @TempDir Path dir) throws IOException {

        // A typo in the provider's name would otherwise run every task on the agent's own default.
        final PoreloContext context = modelContext(dir, true);

        final int code =
                echoingStart(
                        context,
                        dir,
                        MINIMAL + "providers:\n  previews:\n    model: \"model-a\"\n");

        assertThat(code).as("refused: %s", err).isEqualTo(2);
        assertThat(runner.lines())
                .as("a refused file leaves no image or container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"model-a", "model-b"})
    void aStartThroughAnEndpointRunsOnlyOnAModelItsListAllowsWhicheverFileNamedIt(
            String named, @TempDir Path dir) throws IOException {

        // The list holds for the model the start ends up with, not only for one the caller named.
        final PoreloContext context = modelContext(dir, true);

        final int code =
                startedThroughAnEndpoint(
                        context,
                        dir,
                        MINIMAL
                                + "providers:\n  preview:\n    model: \""
                                + named
                                + "\"\nmcp:\n  methods: [\"Start\"]\n  agents:\n"
                                + "    preview: [\"model-a\"]\n");

        if ("model-a".equals(named)) {
            // Here past the model, a start in this process stops at the endpoint only porelod
            // gives.
            assertThat(code)
                    .as("a model the list allows is not refused for its model: %s", err)
                    .isNotEqualTo(2);
        } else {
            assertThat(code).as("a model the list does not allow is refused: %s", err).isEqualTo(2);
            assertThat(runner.lines())
                    .as("a refused model leaves no container")
                    .noneMatch(line -> line.contains("podman create"));
        }
    }

    @Test
    void aProviderUnknownToTheAgentIsATypedStartRefusalAndLeavesNothingBehind(
            @TempDir final Path dir) throws IOException {
        // An interface must not offer a start that the agent will reject after a container is made.
        final PoreloContext context = modelContext(dir, true);
        final Path definition = context.paths().xdg().data().resolve("adapters/preview.yaml");
        Files.writeString(
                definition,
                Files.readString(definition)
                        .replace("dialect: preview", "dialect: native\n  knows: [preview]"));
        Files.writeString(
                context.paths().xdg().data().resolve("providers/elsewhere.yaml"),
                """
                name: elsewhere
                upstream: https://provider.example.org
                dialects: { preview: "" }
                """);
        final String project = projectFile(dir, MINIMAL);

        final StartCheck.Result checked =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile(dir.resolve("project.yml"))
                                .agentName("preview")
                                .providerName("elsewhere")
                                .credentialType(null)
                                .build());

        assertThat(checked.outcome())
                .as("CanStart preserves the provider's specific refusal")
                .isEqualTo(StartCheck.Outcome.UNKNOWN_TO_AGENT);
        assertThat(checked.ready()).as("the client must not offer this start").isFalse();
        assertThat(checked.agent()).as("the refusal names what was chosen").isEqualTo("preview");
        assertThat(checked.provider()).isEqualTo("elsewhere");
        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                "-p",
                                project,
                                "--agent",
                                "preview",
                                "--provider",
                                "elsewhere",
                                "--dry-run"))
                .as("a dry run refuses the same choice: %s", err)
                .isEqualTo(2);
        assertThat(echoingStart(context, dir, MINIMAL, "--provider", "elsewhere"))
                .as("the actual start refuses before creating anything: %s", err)
                .isEqualTo(2);
        assertThat(runner.lines())
                .as("neither start builds an image or creates a container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @Test
    void canStartRefusesAProjectsModelForAnAgentWithoutAModelFlagAsStartRefusesIt(@TempDir Path dir)
            throws IOException {

        // An interface told READY would offer a start that Start then refuses.
        final PoreloContext context = modelContext(dir, false);
        final String project = projectFile(dir, WITH_MODEL);

        final StartCheck.Result checked = canStart(context, dir);
        final int started =
                execute(context, "task", "start", "-p", project, "--agent", "preview", "--dry-run");

        assertThat(checked.outcome())
                .as("CanStart says it cannot start: %s", checked.detail())
                .isEqualTo(StartCheck.Outcome.MODEL_REFUSED);
        assertThat(started).as("and a dry run refuses it as Start does: %s", err).isEqualTo(2);
    }

    @Test
    void canStartRefusesAProviderTheFileNamesThatThisMachineDoesNotKnow(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = modelContext(dir, true);
        projectFile(dir, MINIMAL + "providers:\n  previews:\n    model: \"model-a\"\n");

        assertThat(canStart(context, dir).outcome())
                .as("the start refuses the file, so CanStart may not answer READY")
                .isEqualTo(StartCheck.Outcome.UNKNOWN_PROVIDER);
    }

    @Test
    void canStartAnswersReadyForAProjectsModelTheAgentTakes(@TempDir Path dir) throws IOException {
        final PoreloContext context = modelContext(dir, true);
        projectFile(dir, WITH_MODEL);

        assertThat(canStart(context, dir).outcome())
                .as("a model the agent takes stands in the way of nothing")
                .isEqualTo(StartCheck.Outcome.READY);
    }

    @Test
    void theModelsShownBeforeAStartAreTheOnesTheStartSettles(@TempDir Path dir) throws IOException {

        // New work shows the model before the start: one the start would not use misleads.
        final PoreloContext context = modelContext(dir, true);
        projectFile(dir, WITH_MODEL);

        assertThat(ModelChoice.defaults(context, dir.resolve("project.yml"), null))
                .as("each provider this machine knows, with the project's model for it")
                .containsExactly(
                        new ModelChoice.ProviderModel("preview", "model-a", "Model A", "project"));

        projectFile(dir, MINIMAL);
        assertThat(ModelChoice.defaults(context, dir.resolve("project.yml"), "uc"))
                .as("a provider nothing names a model for runs on the agent's own")
                .containsExactly(new ModelChoice.ProviderModel("preview", "", "", "agent"));

        projectFile(dir, MINIMAL + "providers:\n  previews:\n    model: \"model-a\"\n");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> ModelChoice.defaults(context, dir.resolve("project.yml"), null))
                .as("a file the start refuses is refused here too")
                .isInstanceOf(org.fuin.porelo.core.project.ProjectException.class);
    }

    @Test
    void aStoppedTaskContinuedWithAPromptRunsOnItsRecordedModelNotTheFilesNow(@TempDir Path dir)
            throws IOException {

        // A task's model was settled when it was made; a file changed since must not move it.
        final PoreloContext context = modelContext(dir, true);
        projectFile(dir, MINIMAL + "providers:\n  preview:\n    model: \"model-b\"\n");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "preview",
                        org.fuin.porelo.wire.TaskMode.UNATTENDED,
                        "do the work",
                        null,
                        "2026-10-31T00:00:00Z",
                        "deny",
                        null,
                        "preview",
                        "model-a",
                        null,
                        0,
                        null,
                        "project",
                        null)
                .writeTo(state);
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final int code;
        try {
            code =
                    new TaskLaunch(
                                    context,
                                    LaunchRequest.builder()
                                            .task("shell")
                                            .projectFile(dir.resolve("project.yml"))
                                            .agentName(null)
                                            .providerName(null)
                                            .credentialType(null)
                                            .tokenHours(8)
                                            .upstream(null)
                                            .noGate(true)
                                            .dryRun(false)
                                            .clearance("deny")
                                            .keep(true)
                                            .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                                            .prompt("go on")
                                            .minutes(1)
                                            .repository("uc")
                                            .build())
                            .runAgentInExisting(
                                    "porelo-uc-shell",
                                    null,
                                    new PrintedNotices(new PrintWriter(out), new PrintWriter(err)))
                            .exitCode();
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }

        assertThat(code).as("the run went ahead: %s", err).isZero();
        assertThat(taskLog(context))
                .as("the agent is asked for its run on the model it was made with")
                .contains("--model model-a")
                .doesNotContain("model-b");
    }

    @Test
    void aTaskIsGivenItsValuesInItsEnvironmentAndRecordsWhereEachCameFrom(@TempDir Path dir)
            throws IOException {

        // The declaration's variable carries the value in; the record keeps the origin, so a branch
        // named from a value can be traced back after the shell that gave it is gone.
        final PoreloContext context = context(dir, true);
        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "--detach",
                "-p",
                projectFile(dir, WITH_PARAMETERS),
                "--set",
                "ticket=AB-12");

        assertThat(runner.only("create").environment())
                .containsEntry("TASK_TICKET", "AB-12")
                .containsEntry("PORELO_PARAM_TYPE", "feature")
                .doesNotContainKey("PORELO_PARAM_LABEL");
        final String recorded =
                Files.readString(
                        dir.resolve("state/porelo/tasks/porelo-uc_shell")
                                .resolve(TaskInventory.PARAMETERS_FILE));
        assertThat(recorded).contains("AB-12").contains("command line").contains("default");
        // And its agent is told, after the text every task shares.
        final String guide =
                Files.readString(new TaskGuide(context.paths(), "porelo-uc_shell").file());
        assertThat(guide)
                .startsWith(TaskGuideText.text(false).substring(0, 40))
                .contains("- `ticket`: `AB-12`, in `$TASK_TICKET`")
                .contains("- `type`: `feature`, in `$PORELO_PARAM_TYPE`");
    }

    /** Harm: the log outlives the task and is exported, so what it holds leaves the machine. */
    @Test
    void aStartedTasksLinesHoldNeitherItsValuesNorItsPrompt(@TempDir Path dir) throws IOException {
        final PoreloContext context = modelContext(dir, true);

        final int code = echoingStart(context, dir, WITH_PARAMETERS, "--set", "ticket=MARKER-12");

        assertThat(code).as("started and run: %s", err).isZero();
        assertThat(EventLog.of(context).entries(null))
                .extracting(line -> line.get("kind"))
                .containsExactly("task-created", "run-started", "run-ended", "run-numbers");
        assertThat(Files.readString(context.paths().eventLog()))
                .doesNotContain("MARKER-12")
                .as("its prompt")
                .doesNotContain("do the work");
    }

    @Test
    void aStartedTasksLinesHoldNoCredential(@TempDir Path dir) throws Exception {
        startWithBuilds(dir, "guarded", true, true, "");

        assertThat(Files.readString(made.eventLog()))
                .contains("run-started")
                .doesNotContain("fixture-forge-value");
    }

    @Test
    void nothingIsTakenFromTheShellUnasked(@TempDir Path dir) throws IOException {

        // A variable left in a shell from yesterday must not name today's task.
        final int code =
                execute(
                        context(dir, true, name -> "TASK_TICKET".equals(name) ? "ENV-1" : null),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_PARAMETERS),
                        "--dry-run");

        assertThat(code).isZero();
        assertThat(out.toString()).doesNotContain("ticket=");
    }

    @Test
    void aDryRunNamesAHostTheProjectRefusesAsRefusedAndNotAsReachable(@TempDir Path dir)
            throws IOException {
        // A plan that promises a refused dependency sends a build down an unusable path.
        final int code =
                execute(
                        context(dir, false),
                        "task",
                        "start",
                        "-p",
                        projectFile(
                                dir,
                                MINIMAL
                                        + "egress:\n  domains: [example.com]\n  refused: [example.com]\n"),
                        "--dry-run");

        assertThat(code).as("a preview needs neither hooks nor a container runtime").isZero();
        assertThat(out.toString().lines().map(line -> line.replaceAll("\\s+", " ").strip()))
                .as("the project's refusal wins over its grant")
                .contains("reachable example.com refused on purpose by project")
                .doesNotContain("reachable example.com project", "example.com project");
        assertThat(runner.invocations()).as("a dry run must touch nothing").isEmpty();
        assertThat(execCalls).as("a preview must not attach a session").isEmpty();
    }

    @Test
    void aDryRunIncludesTheChosenAgentsRefusalsAndItsProvidersHosts(@TempDir Path dir)
            throws IOException {
        // Selecting another installed agent must not silently preview the wrong network policy.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview");
        previewAgent(context, "other");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(
                                dir, MINIMAL + "egress:\n  domains: [raw.githubusercontent.com]\n"),
                        "--agent",
                        "preview",
                        "--dry-run");

        assertThat(code)
                .as("the named agent can be previewed without hooks or credentials: %s", err)
                .isZero();
        assertThat(out.toString().lines().map(line -> line.replaceAll("\\s+", " ").strip()))
                .as("the preview includes the selected agent, provider and overriding refusal")
                .contains(
                        "reachable agent.example.com agent preview",
                        "provider.example.com provider preview",
                        "raw.githubusercontent.com refused on purpose by agent preview")
                .doesNotContain("raw.githubusercontent.com project");
        assertThat(runner.invocations()).as("a dry run must touch no container runtime").isEmpty();
        assertThat(execCalls).as("a preview must not start a session").isEmpty();
        try (var sockets = Files.list(context.paths().xdg().runtime())) {
            assertThat(sockets).as("the metadata adapters leave no socket behind").isEmpty();
        }
    }

    @Test
    void aDryRunRefusesAProviderTheAgentCannotUseAsTheStartDoes(@TempDir Path dir)
            throws IOException {
        // A refusal the caller can fix is one line and 2, never a defect with a stack trace.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--provider",
                        "nosuch",
                        "--dry-run");

        assertThat(code).as("refused, not failed: %s", err).isEqualTo(2);
        assertThat(err.toString()).as("in one line naming the provider").contains("nosuch");
        assertThat(err.toString()).as("not a defect").doesNotContain("Exception");
        assertThat(runner.invocations()).as("a dry run must touch no container runtime").isEmpty();
    }

    @Test
    void anAgentThatSaysNothingOfSubagentsIsRefusedATaskAskingForOneBeforeAnythingIsMade(
            @TempDir Path dir) throws IOException {
        // Started anyway, its agent would run as many subagents as it likes while the task said
        // two: less enforced than was asked, and nobody told.
        final PoreloContext context = refusingProviderContext(dir, true);

        final int code = unattendedStart(context, dir, "--subagents", "2");

        assertThat(code).as("wrong use of this agent: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the agent, what it can enforce, and what was asked")
                .contains("preview can only switch its subagents off, so it can enforce 0")
                .contains("--subagents 2");
        assertThat(runner.lines())
                .as("nothing is built or created for a task its agent cannot hold")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
        assertThat(execCalls).as("a refused start enters no task").isEmpty();
    }

    @Test
    void anAgentThatCanOnlySwitchThemOffIsRefusedTheProjectFilesNumber(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: off\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL + "limits:\n  subagents: 1\n"),
                        "--agent",
                        "preview",
                        "--dry-run");

        assertThat(code).as("refused as wrong use: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names where the number came from")
                .contains("preview can only switch its subagents off")
                .contains("limits.subagents 1");
        assertThat(runner.invocations()).as("a dry run touches no container runtime").isEmpty();
    }

    @Test
    void canStartRefusesTheProjectFilesNumberAsStartRefusesIt(@TempDir Path dir)
            throws IOException {

        // An interface offered a start by CanStart would see Start refuse it, for a reason it was
        // never told.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: off\n");
        final String project =
                projectFile(
                        dir, MINIMAL + "limits:\n  subagents: 2\n" + "repositories:\n  backend:\n");

        final StartCheck.Result checked =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile(dir.resolve("project.yml"))
                                .taskName("shell")
                                .agentName("preview")
                                .providerName(null)
                                .credentialType(null)
                                .repository("backend")
                                .build());
        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        project,
                        "--repository",
                        "backend",
                        "--agent",
                        "preview",
                        "--dry-run");

        assertThat(started).as("Start refuses it: %s", err).isEqualTo(64);
        assertThat(checked.outcome())
                .as("CanStart says it cannot start: %s", checked.detail())
                .isEqualTo(StartCheck.Outcome.SUBAGENTS_REFUSED);
        assertThat(checked.ready()).isFalse();
        assertThat(checked.detail())
                .as("in the words Start refuses with, naming the project's key")
                .contains("limits.subagents 2");
        assertThat(err.toString()).contains("porelo: " + checked.detail());
    }

    @Test
    void canStartRefusesTheOwnRepositoryOfAProjectWithOthersAsStartRefusesIt(@TempDir Path dir)
            throws IOException {

        // Answered for its number, an interface showed a refusal of subagents where Start refuses
        // the repository, and the person changed the number to no avail.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: off\n");
        final String project =
                projectFile(
                        dir, MINIMAL + "limits:\n  subagents: 1\n" + "repositories:\n  backend:\n");

        final StartCheck.Result checked =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile(dir.resolve("project.yml"))
                                .taskName("shell")
                                .agentName("preview")
                                .providerName(null)
                                .credentialType(null)
                                .repository("uc")
                                .build());
        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        project,
                        "--repository",
                        "uc",
                        "--agent",
                        "preview",
                        "--dry-run");

        assertThat(started).as("Start refuses it: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("for its repository: %s", err)
                .doesNotContain("subagents off");
        assertThat(checked.outcome())
                .as("CanStart refuses the repository as Start does: %s", checked.detail())
                .isEqualTo(StartCheck.Outcome.UNKNOWN_REPOSITORY);
        assertThat(err.toString()).contains(checked.detail());
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "repository {0}")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"nosuch", "uc"})
    void canStartRefusesARepositoryStartRefusesWithoutAGateToo(String named, @TempDir Path dir)
            throws IOException {

        // Answered ready, an interface offered a start that Start then refused for its repository;
        // its host services, which Start says only after the repository, were said instead.
        final PoreloContext context = countingContext(dir);
        final String project =
                projectFile(
                        dir,
                        MINIMAL
                                + "egress:\n  host_services: [\"forge.internal.example\"]\n"
                                + "repositories:\n  backend:\n    agent: preview\n");

        final StartCheck.Result checked =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile(dir.resolve("project.yml"))
                                .taskName("shell")
                                .agentName("preview")
                                .providerName(null)
                                .credentialType(null)
                                .repository(named)
                                .needsRepository(false)
                                .build());
        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        project,
                        "--repository",
                        named,
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--dry-run");

        assertThat(started).as("Start refuses it: %s", err).isEqualTo(64);
        assertThat(checked.outcome())
                .as("CanStart refuses it as Start does: %s", checked.detail())
                .isEqualTo(StartCheck.Outcome.UNKNOWN_REPOSITORY);
    }

    @Test
    void canStartRefusesARepositoryBeforeItAsksWhichAgentAsStartDoes(@TempDir Path dir)
            throws IOException {

        // Told to choose an agent, a person chose one and was then refused for the repository,
        // which Start had named first.
        final PoreloContext context = countingContext(dir);
        previewAgent(context, "other");
        final String project = projectFile(dir, MINIMAL);

        final StartCheck.Result checked =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile(dir.resolve("project.yml"))
                                .taskName("shell")
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .repository("nosuch")
                                .build());
        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        project,
                        "--repository",
                        "nosuch",
                        "--dry-run");

        assertThat(started).as("Start refuses it: %s", err).isEqualTo(64);
        assertThat(err.toString()).as("for its repository").contains("has no repository");
        assertThat(checked.outcome())
                .as("CanStart refuses the repository first, as Start does: %s", checked.detail())
                .isEqualTo(StartCheck.Outcome.UNKNOWN_REPOSITORY);
    }

    @Test
    void canStartTakesTheAgentANamedRepositoryNamesWithoutAGateAsStartTakesIt(@TempDir Path dir)
            throws IOException {

        // Asked without the repository, CanStart said several agents are installed while Start
        // took the repository's own and its number.
        final PoreloContext context = countingContext(dir);
        previewAgent(context, "other", "subagents: off\n");
        final Path other = context.paths().xdg().data().resolve("adapters/other.yaml");
        final String declared = Files.readString(other);
        Files.writeString(
                other,
                declared.substring(0, declared.indexOf("provider:"))
                        + declared.substring(declared.indexOf("subagents:")));
        final String project =
                projectFile(
                        dir,
                        MINIMAL
                                + "limits:\n  subagents: 2\n"
                                + "repositories:\n  backend:\n    agent: preview\n");

        final StartCheck.Result checked =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile(dir.resolve("project.yml"))
                                .taskName("shell")
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .repository("backend")
                                .needsRepository(false)
                                .build());
        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        project,
                        "--repository",
                        "backend",
                        "--no-gate",
                        "--dry-run");

        assertThat(started).as("Start takes it: %s", err).isZero();
        assertThat(checked.outcome())
                .as("CanStart takes it too: %s", checked.detail())
                .isEqualTo(StartCheck.Outcome.READY);
        assertThat(checked.agent()).as("the repository's agent").isEqualTo("preview");
    }

    @Test
    void theStartsNumberWinsOverTheProjectFiles(@TempDir Path dir) throws IOException {
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: off\n");
        final String project = projectFile(dir, MINIMAL + "limits:\n  subagents: 3\n");

        final int none =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        project,
                        "--agent",
                        "preview",
                        "--subagents",
                        "0",
                        "--dry-run");

        assertThat(none)
                .as("--subagents 0 over the file's 3 is what the agent can hold: %s", err)
                .isZero();

        final int more =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--subagents",
                        "2",
                        "--dry-run");

        assertThat(more).as("--subagents 2 over the file's none is refused").isEqualTo(64);
        assertThat(err.toString()).contains("--subagents 2");
    }

    @Test
    void anAgentThatDeclaresACountIsStartedForTheNumberAsked(@TempDir Path dir) throws IOException {
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: count\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--subagents",
                        "3",
                        "--dry-run");

        assertThat(code).as("its adapter holds the task to three: %s", err).isZero();
        assertThat(err.toString()).as("nothing refused").doesNotContain("subagents");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "-1, 64, --subagents takes 0 or more",
        "two, 64, --subagents",
        "1.5, 64, --subagents"
    })
    void aNumberOfSubagentsBelowNoneOrNotWholeIsWrongUse(
            String value, int refused, String said, @TempDir Path dir) throws IOException {
        // Below none is refused by the start, as the daemon's is; what is no number at all is
        // refused by the parser, as every option's is; both are wrong use, 64.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: count\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--subagents=" + value,
                        "--dry-run");

        assertThat(code).as("refused as wrong use: %s", err).isEqualTo(refused);
        assertThat(err.toString()).as("naming the option").contains(said);
        assertThat(runner.invocations()).as("nothing touched").isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"0", "-5", "2.5", "2147483648", "'abc'"})
    void aTimeLimitOfNoMinutesOrFewerIsWrongUse(String value, @TempDir Path dir)
            throws IOException {
        // Zero or less ended the run at once; the call Start refuses it in the same words.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--prompt",
                        "go",
                        "--minutes=" + value.replace("'", ""),
                        "--dry-run");

        assertThat(code)
                .as("refused as wrong use, as the call Start refuses it: %s", err)
                .isEqualTo(64);
        assertThat(err.toString())
                .contains(
                        "porelo: --minutes takes a whole number of minutes from 1 to 2147483647,"
                                + " not "
                                + value);
        assertThat(runner.invocations()).as("nothing touched").isEmpty();
    }

    @Test
    void aDryRunWithSeveralAgentsAsksForAnAgentOptionWithoutPrompting(@TempDir Path dir)
            throws IOException {
        // A preview must not make a network-policy choice the operator never made.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview");
        previewAgent(context, "other");

        final int code = startAt(context, true, "-p", projectFile(dir, MINIMAL), "--dry-run");

        assertThat(code).as("ambiguity still permits a project-only preview").isZero();
        assertThat(out.toString().lines().filter(line -> line.contains("--agent")))
                .as("one line explains how to include an agent: %s %s", out, err)
                .hasSize(1);
        assertThat(out.toString())
                .as("no agent or provider is guessed")
                .doesNotContain("agent.example.com", "provider.example.com");
        assertThat(err.toString()).as("no interactive selection is offered").isEmpty();
        assertThat(runner.invocations()).as("a dry run must touch no container runtime").isEmpty();
    }

    @Test
    void reportsTheResolvedProject(@TempDir Path dir) throws IOException {

        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--dry-run");

        assertThat(code).isZero();
        assertThat(out.toString())
                .contains("project        uc")
                .contains("security class guarded")
                .contains("task image     porelo/uc");
        assertThat(runner.invocations()).as("a dry run must touch nothing").isEmpty();
    }

    @Test
    void aMissingInitIsRefusedBeforeResolvingAProject(@TempDir Path dir) throws IOException {
        // Project resolution can fetch and write organization state before the launch is called.
        final PoreloContext context = context(dir, false);
        runner.failing("porelo-init-check", 1, "");

        final int code = execute(context, "task", "start", "-p", "not-taken", "--no-input");

        assertThat(err.toString())
                .as("the init check must come before taking a project")
                .contains("catatonit");
        assertThat(code)
                .as("a missing init refuses even before a project has been taken")
                .isEqualTo(69);
        assertThat(runner.lines())
                .as("only the init may be checked")
                .allMatch(line -> line.contains("porelo-init-check"));
        assertThat(dir.resolve("data")).as("no project record is written").doesNotExist();
        assertThat(dir.resolve("state")).as("no task record is written").doesNotExist();
    }

    @Test
    void aStartOverARuntimeWithoutTheProcessRoleTakesNoProjectAndAsksNoHost(@TempDir Path dir)
            throws IOException {
        // Harm: an organization's project is cloned, fetched and recorded, and its host's key
        // asked, for a start the launch then refuses because it cannot enter its task.
        final List<String> asked = new ArrayList<>();
        startSet =
                start ->
                        start.starting =
                                context ->
                                        new TaskStarting(
                                                new TaskStarting.Parts() {
                                                    @Override
                                                    public void take(final String project) {
                                                        asked.add("take " + project);
                                                    }

                                                    @Override
                                                    public String unknownHost(
                                                            final Path projectFile,
                                                            final String repository,
                                                            final String upstream) {
                                                        asked.add("host " + upstream);
                                                        return null;
                                                    }

                                                    @Override
                                                    public String undeclared(
                                                            final Path projectFile,
                                                            final java.util.Map<String, String>
                                                                    credentials) {
                                                        asked.add("credentials");
                                                        return null;
                                                    }
                                                });
        final PoreloContext context =
                context(dir, true)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.withoutProcesses());

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--no-input",
                        "--upstream",
                        "git@given-host.example.org:uc/uc.git",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("refused: %s", err).isEqualTo(69);
        assertThat(refusedWith).containsExactly(StartRefusal.MACHINE_UNSUPPORTED);
        assertThat(err.toString())
                .contains(
                        "a task's start needs the container runtime's process role, which this"
                                + " machine's runtime does not have");
        assertThat(asked).as("no project taken, no host or credential asked").isEmpty();
        assertThat(runner.lines())
                .as("nothing cloned, fetched or scanned")
                .noneMatch(line -> line.startsWith("git") || line.contains("ssh-keyscan"));
        assertThat(context.vault().path()).as("no vault opened or made").doesNotExist();
        assertThat(context.paths().projects().organizationProjects())
                .as("nothing recorded")
                .doesNotExist();
    }

    @Test
    void aMissingInitMakesNothing(@TempDir Path dir) throws IOException {
        // Discovering a missing init after preparation leaves unusable task state behind.
        final PoreloContext context = context(dir, false);
        runner.failing("porelo-init-check", 1, "");

        final int code = execute(context, "task", "start", "-p", projectFile(dir, MINIMAL));

        assertThat(err.toString()).as("the missing init must be the reason").contains("catatonit");
        assertThat(code).as("a missing program refuses the start").isEqualTo(69);
        assertThat(runner.lines())
                .as("no image or container may be made")
                .noneMatch(line -> line.matches("podman (build|pull|create|run|start) .+"));
        assertThat(context.paths().hooksDirectory())
                .as("not even hooks are registered")
                .doesNotExist();
        assertThat(dir.resolve("state")).as("no task record is written").doesNotExist();
    }

    @Test
    void refusesToRunWhenTheHookBinariesAreNotInstalled(@TempDir Path dir) throws IOException {

        // A container started without its firewall looks completely normal, which is why this must
        // stop rather than warn. Writing descriptors would not help: they would name binaries that
        // are not there, which is a broken installation rather than a missing step.
        final int code =
                execute(context(dir, false), "task", "start", "-p", projectFile(dir, MINIMAL));

        assertThat(code).isEqualTo(69);
        assertThat(err.toString()).contains("binaries that are not installed");
        // Asking podman and ssh their versions comes first and reads nothing else; what must not
        // happen is a container existing without the hooks that give it a firewall.
        // Finding which checkout the start was run in, and whether the task exists, only reads.
        assertThat(runner.lines())
                .allMatch(
                        line ->
                                line.startsWith("podman version")
                                        || line.contains("porelo-init-check")
                                        || line.equals("ssh -V")
                                        || line.startsWith("podman ps ")
                                        || line.equals("git -C . rev-parse --show-toplevel")
                                        // Asking pasta which options it knows reads only.
                                        || line.endsWith("pasta --help")
                                        // How a container is connected, asked with a throwaway.
                                        || line.startsWith("podman info ")
                                        || line.startsWith("podman image exists ")
                                        || line.startsWith(
                                                "podman image inspect --format {{.Architecture}} ")
                                        || line.startsWith("podman run --rm ")
                                                && line.endsWith(" cat /etc/hosts"));
    }

    @Test
    void registersTheHooksItselfRatherThanAskingForACommand(@TempDir Path dir) throws IOException {

        // Being told to run 'porelo setup' is a thing people forget, which is how a machine ends up
        // with an installation nobody completed. The binaries are there and the descriptors are
        // not, which is the state after 'apt install' - the package deliberately does not write
        // them, because podman reads them per user and root does not know whose.
        hookBinaries(dir);

        final int code =
                execute(
                        context(dir, false),
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "--detach",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).isZero();
        // Said out loud: this writes into the operator's own podman configuration.
        assertThat(out.toString()).contains("hooks").contains("registered with podman");
        assertThat(dir.resolve("config/containers/oci/hooks.d/porelo-hook-nft-createRuntime.json"))
                .exists();
    }

    @Test
    void bringsDescriptorsAnUpgradeLeftBehindUpToDate(@TempDir Path dir) throws IOException {

        // The other repairable state. A package replaces the binaries and never touches these
        // files, so a release that changes what a descriptor says leaves the old one in place.
        final PoreloContext context = context(dir, true);
        final Path descriptor =
                dir.resolve("config/containers/oci/hooks.d/porelo-hook-nft-poststop.json");
        Files.writeString(descriptor, "{\"version\":\"1.0.0\",\"hook\":{}}");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "--detach",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).isZero();
        assertThat(out.toString()).contains("brought up to date");
        assertThat(Files.readString(descriptor)).contains("porelo-hook-nft");
    }

    @Test
    void writesThePolicyBeforeCreatingTheContainer(@TempDir Path dir) throws IOException {

        // The nft hook reads both files while the container is being created. Writing them
        // afterwards would leave a window with a container and no firewall.
        execute(
                context(dir, true),
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL));

        final Path state = root.resolve("run/porelo").resolve(containerName());
        assertThat(state.resolve("ruleset.nft")).exists();
        assertThat(state.resolve("sidecar.json")).exists();
        assertThat(Files.readString(state.resolve("ruleset.nft"))).contains("policy drop;");
    }

    @Test
    void aWindowAllowsAnImageLineNamingTheRepositoryByItsFullName(@TempDir Path dir)
            throws Exception {
        // CanStart takes the full name a person reads in the window; the yes takes it too.
        final String file = unallowedRepositoryImage(dir, "image:\n  run: \"RUN echo one\"\n");
        final PoreloContext context = context(dir, true);
        final var project = ProjectReader.plain().read(ProjectSource.resolve(context, file).file());
        String shown = "";
        try {
            ImageChoice.preview(context, project, project.repository("uc"));
        } catch (ImageChoice.NotAllowed ex) {
            shown = ex.hash();
        }
        assertThat(shown).as("the file asks first").isNotEmpty();

        assertThat(ImageChoice.allowIfUnchanged(context, file, "upstream", shown)).isTrue();
        assertThat(
                        ImageChoice.preview(context, project, project.repository("uc"))
                                .choice()
                                .snippet())
                .isEqualTo("RUN echo one");
    }

    @Test
    void aHandWrittenProjectsUnsignedImageLineIsBuiltOnlyOnceThisMachineAllowedIt(@TempDir Path dir)
            throws Exception {
        // Nobody signs it, and its lines run as root while the image is built.
        final String file =
                unallowedRepositoryImage(
                        dir, "image:\n  from: ubuntu:24.04\n  run: RUN echo upstream-line\n");
        final PoreloContext context = repositoryImageContext(dir);

        final int refused =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "--detach",
                        "--no-gate",
                        "-p",
                        file);

        assertThat(refused).as("nobody answered: %s", out).isNotZero();
        assertThat(err.toString())
                .contains("has not allowed", "+ image.run[1] = RUN echo upstream-line");
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));

        out.getBuffer().setLength(0);
        assertThat(execute(context, "task", "start", "--no-gate", "--dry-run", "-p", file))
                .as("a dry run shows what a start would ask: %s", err)
                .isZero();
        assertThat(out.toString())
                .contains(
                        "setting        + image.run[1] = RUN echo upstream-line",
                        "settings       1 not allowed on this machine yet; a start asks first");

        final Path projectFile = ProjectSource.resolve(context, file).file();
        final var project = ProjectReader.plain().read(projectFile);
        final StartCheck.Result asked =
                StartCheck.withSettings(
                        context,
                        new StartCheck.Result(StartCheck.Outcome.READY, "", "", "", ""),
                        projectFile,
                        "uc");
        assertThat(asked.outcome())
                .as("CanStart refuses it as Start does")
                .isEqualTo(StartCheck.Outcome.SETTINGS_NOT_ALLOWED);
        assertThat(asked.settingsToAllow())
                .extracting(each -> each.get("key") + " = " + each.get("value"))
                .contains("image.run[1] = RUN echo upstream-line");
        assertThat(
                        ImageChoice.allowIfUnchanged(
                                context, project, project.repository("uc"), "0".repeat(64)))
                .as("a hash nobody was shown allows nothing")
                .isFalse();
        assertThat(
                        ImageChoice.allowIfUnchanged(
                                context, project, project.repository("uc"), asked.settingsHash()))
                .isTrue();
        assertThat(
                        StartCheck.withSettings(
                                        context,
                                        new StartCheck.Result(
                                                StartCheck.Outcome.READY, "", "", "", ""),
                                        projectFile,
                                        "uc")
                                .outcome())
                .isEqualTo(StartCheck.Outcome.READY);

        err.getBuffer().setLength(0);
        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                "--attach",
                                "shell",
                                "--detach",
                                "--no-gate",
                                "-p",
                                file))
                .as("allowed, it starts unasked: %s", err)
                .isZero();
        assertThat(err.toString()).doesNotContain("has not allowed");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"y,true", "n,false"})
    void aPersonAtATerminalIsAskedForAnUnsignedImageLineOnce(
            final String answer, final boolean started, @TempDir Path dir) throws Exception {
        final String file =
                unallowedRepositoryImage(
                        dir, "image:\n  from: ubuntu:24.04\n  run: RUN echo upstream-line\n");
        final PoreloContext context = repositoryImageContext(dir);
        final Path projectFile = ProjectSource.resolve(context, file).file();
        final PrintWriter said = new PrintWriter(err, true);
        final List<String> questions = new ArrayList<>();

        final LaunchRequest launchRequest =
                LaunchRequest.builder()
                        .task("shell")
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
                        .minutes(60)
                        .repository("uc")
                        .build();
        final int code =
                new TaskLaunch(
                                context,
                                launchRequest,
                                new StartSteps(step -> {}, said),
                                LaunchOptions.builder(launchRequest)
                                        .offering(
                                                new Offer(
                                                        question -> {
                                                            questions.add(question);
                                                            return answer;
                                                        },
                                                        false,
                                                        false,
                                                        said))
                                        .build())
                        .launch(new PrintedNotices(new PrintWriter(out, true), said), running -> 0)
                        .exitCode();

        assertThat(questions)
                .as("asked once, naming the line")
                .singleElement()
                .asString()
                .contains("+ image.run[1] = RUN echo upstream-line");
        assertThat(code == 0).as("%s%s", out, err).isEqualTo(started);
        final var project = ProjectReader.plain().read(projectFile);
        assertThat(
                        new RepositoryAllowance(context, project.name())
                                .notAllowed(
                                        "uc",
                                        List.of(
                                                new org.fuin.porelo.core.project.file
                                                        .RepositorySettings.Asked(
                                                        "image.run[1]",
                                                        "RUN echo upstream-line",
                                                        "",
                                                        false))))
                .as("a yes is kept, a No keeps nothing")
                .hasSize(started ? 0 : 1);
    }

    @Test
    void aViewAloneIsAskedForOnceInFittingWordsAndNamedWithItsFileAtEveryStart(@TempDir Path dir)
            throws Exception {
        final String file = unallowedRepositoryImage(dir, "view: {}\n");
        final PoreloContext context = repositoryImageContext(dir);
        final Path projectFile = ProjectSource.resolve(context, file).file();
        final String named =
                "view           browser: false  (from porelo.yml at refs/heads/main of uc)";
        assertThat(execute(context, "task", "start", "--no-gate", "--dry-run", "-p", file))
                .isZero();
        assertThat(out.toString())
                .contains("settings       1 not allowed on this machine yet; a start asks first");

        out.getBuffer().setLength(0);
        final PrintWriter said = new PrintWriter(err, true);
        final List<String> questions = new ArrayList<>();

        final LaunchRequest launchRequest =
                LaunchRequest.builder()
                        .task("shell")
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
                        .minutes(60)
                        .repository("uc")
                        .build();
        final int code =
                new TaskLaunch(
                                context,
                                launchRequest,
                                new StartSteps(step -> {}, said),
                                LaunchOptions.builder(launchRequest)
                                        .offering(
                                                new Offer(
                                                        question -> {
                                                            questions.add(question);
                                                            return "y";
                                                        },
                                                        false,
                                                        false,
                                                        said))
                                        .build())
                        .launch(new PrintedNotices(new PrintWriter(out, true), said), running -> 0)
                        .exitCode();

        assertThat(code).as("%s%s", out, err).isZero();
        assertThat(questions)
                .singleElement()
                .asString()
                .contains(
                        "the porelo.yml at refs/heads/main of uc asks for what this machine has not"
                                + " allowed: + view = {}");
        assertThat(out.toString()).contains("settings       allowed for uc of uc", named);

        out.getBuffer().setLength(0);
        assertThat(execute(context, "task", "start", "--no-gate", "--dry-run", "-p", file))
                .isZero();
        assertThat(out.toString())
                .as("allowed earlier, it is named and not asked")
                .contains(named)
                .doesNotContain("setting        ", "settings       ");
    }

    @Test
    void aFileTheFirstFetchBringsIsAskedForAfterTheFetch(@TempDir Path dir) throws Exception {
        // A new repository has no mirror before its first fetch: the question comes after it.
        final String file =
                unallowedRepositoryImage(
                        dir, "image:\n  from: ubuntu:24.04\n  run: RUN echo upstream-line\n");
        final Path mirror = dir.resolve("data/porelo/mirrors/uc.git");
        try (var all = Files.walk(mirror)) {
            all.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
        final PoreloContext context = repositoryImageContext(dir);
        final Path projectFile = ProjectSource.resolve(context, file).file();
        final PrintWriter said = new PrintWriter(err, true);
        final List<String> questions = new ArrayList<>();

        final LaunchRequest launchRequest =
                LaunchRequest.builder()
                        .task("shell")
                        .projectFile(projectFile)
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .minutes(60)
                        .repository("uc")
                        .build();
        final int code =
                new TaskLaunch(
                                context,
                                launchRequest,
                                new StartSteps(step -> {}, said),
                                LaunchOptions.builder(launchRequest)
                                        .offering(
                                                new Offer(
                                                        question -> {
                                                            questions.add(question);
                                                            return "y";
                                                        },
                                                        false,
                                                        false,
                                                        said))
                                        .build())
                        .launch(new PrintedNotices(new PrintWriter(out, true), said), running -> 0)
                        .exitCode();

        assertThat(mirror).as("the start fetched it").exists();
        assertThat(questions)
                .as("asked once, after the fetch")
                .singleElement()
                .asString()
                .contains("+ image.run[1] = RUN echo upstream-line");
        assertThat(code).as("%s%s", out, err).isZero();
        assertThat(out.toString())
                .as("shown as before a fetch, line by line")
                .contains("setting        + image.run[1] = RUN echo upstream-line")
                .contains("settings       allowed for uc");
    }

    @Test
    void aStartRecordsItsChosenBranchForReviewAfterItReturns(@TempDir Path dir) throws Exception {
        // Without a durable choice, the next review silently falls back to main.
        final String file =
                changedRepositoryImage(
                        dir,
                        "image:\n  from: ubuntu:24.04\n",
                        "image:\n  from: ubuntu:24.04\n  run: RUN true\n");
        final Path mirror = dir.resolve("data/porelo/mirrors/uc.git");
        git(dir.resolve("upstream"), "branch", "develop", "main");
        final PoreloContext context = repositoryImageContext(dir);
        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "--detach",
                        "-p",
                        file,
                        "--from",
                        "develop");
        assertThat(code).as("the selected branch exists: %s", err).isZero();
        assertThat(TaskBase.recorded(context, containerName()))
                .as("review retains the actual starting branch after launch")
                .isEqualTo(new TaskBase("develop", "FROM"));
        Files.delete(
                context.paths().tasks().containerState(containerName()).resolve(TaskBase.FILE));
        new TaskState(context).forget(containerName());
        final var project = GateSupport.byName(context, "uc");
        assertThat(
                        TaskBase.waiting(
                                GateSupport.mirror(context, project, project.ownRepository()),
                                "shell"))
                .as(
                        "pending work keeps its starting branch for review after the task's state is removed")
                .isEqualTo(new TaskBase("develop", "FROM"));
        assertThat(out.toString())
                .as("the person sees the choice before work starts")
                .contains("starts from    develop (named with --from)");
    }

    @Test
    void aWorkspaceThatCannotCheckOutItsStartingBranchDoesNotStartWork(@TempDir Path dir)
            throws Exception {
        // A failed checkout must not start an agent with the wrong files or an empty workspace.
        final String file =
                changedRepositoryImage(
                        dir,
                        "image:\n  from: ubuntu:24.04\n",
                        "image:\n  from: ubuntu:24.04\n  run: RUN true\n");
        final PoreloContext context = repositoryImageContext(dir);
        PlantedLog.store(context);
        PlantedLog.open(context);
        final Path workspace = Files.createDirectories(dir.resolve("workspace"));
        Files.writeString(workspace.resolve("porelo.yml"), "a file supplied by the image\n");
        final Path script = dir.resolve("checkout.sh");
        Files.writeString(
                script,
                TaskWorkspace.cloneScript()
                        .replace(
                                "cd " + TaskWorkspace.MOUNT + ";",
                                "cd " + shellArgument(workspace.toString()) + ";"));
        final Path refused = dir.resolve("refused-podman");
        Files.writeString(
                refused,
                "#!/bin/sh\nexport PORELO_REMOTE_URL="
                        + shellArgument(dir.resolve("data/porelo/mirrors/uc.git").toString())
                        + "\nsh "
                        + shellArgument(script.toString())
                        + "\ncode=$?\n"
                        + PlantedLog.shell()
                        + "\nexit $code\n");
        refused.toFile().setExecutable(true);
        final String earlier = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, refused.toString());
        try {
            final int code =
                    execute(
                            context,
                            "task",
                            "start",
                            "--attach",
                            "shell",
                            "--detach",
                            "-p",
                            file,
                            "--from",
                            "main");
            assertThat(
                            Files.readString(
                                    context.paths()
                                            .tasks()
                                            .containerState(containerName())
                                            .resolve("workspace.log")))
                    // git's own words follow the machine's language; the file it names does not.
                    .as("the real checkout failed on an image file it would overwrite")
                    .contains("porelo.yml");
            assertThat(code)
                    .as("a selected branch that could not be checked out ends the start")
                    .isNotZero();
            PlantedLog.assertSaidWithoutVaultValues(err.toString());
            assertThat(execCalls).as("no session begins in a failed checkout").isEmpty();
        } finally {
            if (earlier == null) System.clearProperty(org.fuin.porelo.runtime.Podman.NAMED);
            else System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, earlier);
        }
    }

    @Test
    void anExistingTaskDoesNotTakeItsBranchFromADetachedCaller(@TempDir Path dir) throws Exception {
        // Bringing back existing work must not be changed or refused by the caller's current
        // branch.
        final PoreloContext context = context(dir, true);
        final Path checkout = Files.createDirectories(dir.resolve("checkout"));
        Files.writeString(checkout.resolve("project.yml"), MINIMAL);
        runner.answering("--show-toplevel", checkout.toString());
        runner.failing("symbolic-ref --quiet --short HEAD", 1, "detached");
        existing(RUNNING_SHELL);
        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--detach");
        assertThat(code).as("the existing task answers as already running: %s", err).isEqualTo(65);
        assertThat(err.toString())
                .as("the caller's detached branch is irrelevant to existing work")
                .doesNotContain("checkout is detached");
    }

    @Test
    void aFirstStartNeverClaimsToKeepSettingsFromAnEarlierStart(@TempDir Path dir)
            throws Exception {
        // A first start claiming earlier settings misleads the person about what the task holds.
        final PoreloContext context = repositoryImageContext(dir);
        final String file = changedSignedSettings(context, dir);
        final Path projectFile = dir.resolve("project.yml");
        final var project = ProjectReader.plain().read(projectFile);
        final var launch =
                new TaskLaunch(
                        context,
                        LaunchRequest.builder()
                                .task("shell")
                                .projectFile(projectFile)
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .tokenHours(8)
                                .upstream(null)
                                .noGate(false)
                                .dryRun(false)
                                .clearance("deny")
                                .keep(true)
                                .minutes(60)
                                .repository("uc")
                                .build());
        final var moved =
                TaskLaunch.class.getDeclaredMethod(
                        "settingsMovedOn",
                        Path.class,
                        String.class,
                        org.fuin.porelo.core.project.Repository.class,
                        StartNotices.class);
        moved.setAccessible(true);
        moved.invoke(
                launch,
                projectFile,
                "uc",
                project.repository("uc"),
                new PrintedNotices(new PrintWriter(out, true), new PrintWriter(out, true)));

        assertThat(out.toString())
                .as("new settings found with no earlier task record")
                .doesNotContain("settings it held before");

        assertThat(execute(context, "task", "start", "--attach", "shell", "--detach", "-p", file))
                .as("a first start succeeds: %s", err)
                .isZero();
        assertThat(out.toString())
                .as("no earlier task held settings")
                .doesNotContain("settings it held before");
    }

    @Test
    void aStartKeepsItsSettingsHashInTheDurableTaskRecord(@TempDir Path dir) throws Exception {
        // Without a durable hash a later start invents what settings the earlier task held.
        final PoreloContext context = repositoryImageContext(dir);
        final String file = changedSignedSettings(context, dir);
        final Path projectFile = dir.resolve("project.yml");
        final var project = ProjectReader.plain().read(projectFile);
        final var before =
                RepositoryOwnSettings.ofOrganization(
                        context, projectFile, project.name(), project.repository("uc"));
        assertThat(before).as("settings exist before this start fetches").isNotNull();

        assertThat(execute(context, "task", "start", "--attach", "shell", "--detach", "-p", file))
                .as("the task starts: %s", err)
                .isZero();
        final var record =
                (java.util.Map<?, ?>)
                        org.fuin.porelo.contracts.base.Json.parse(
                                Files.readString(
                                        context.paths()
                                                .tasks()
                                                .taskRecord(containerName())
                                                .resolve("task.json")));
        assertThat(record.get("settingsHash"))
                .as("the settings actually taken before the fetch")
                .isEqualTo(before.hash());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "different,true",
        "same,false",
        "absent,false",
        "empty,false"
    })
    void aStoppedTasksSettingsNoticeNeedsADifferentHashFromItsEarlierStart(
            String hash, boolean notice, @TempDir Path dir) throws Exception {
        // A notice without a saved hash invents history, while hiding a change misleads a restart.
        final PoreloContext context = repositoryImageContext(dir);
        final String file = changedSignedSettings(context, dir);
        final Path projectFile = dir.resolve("project.yml");
        final var project = ProjectReader.plain().read(projectFile);
        final String current =
                RepositoryOwnSettings.ofOrganization(
                                context, projectFile, "uc", project.repository("uc"))
                        .hash();
        final Path durable =
                Files.createDirectories(context.paths().tasks().taskRecord("porelo-uc-shell"));
        final var record = new java.util.LinkedHashMap<String, Object>();
        record.put("version", org.fuin.porelo.wire.TaskProfile.VERSION);
        record.put("mode", "shell");
        if (!hash.equals("absent"))
            record.put(
                    "settingsHash",
                    hash.equals("same") ? current : hash.equals("empty") ? "" : "earlier-hash");
        Files.writeString(
                durable.resolve("task.json"), org.fuin.porelo.contracts.base.Json.write(record));
        Files.writeString(
                durable.resolve(org.fuin.porelo.wire.Sidecar.RECORDED_ID), "0123456789abcdef");
        runner.answering("{{.Id}}", "0123456789abcdef");
        existing("porelo-uc-shell\tExited (0)\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        assertThat(execute(context, "task", "start", "shell", "--detach", "-p", file))
                .as("the stopped task resumes: %s", err)
                .isZero();

        assertThat(out.toString().contains("settings it held before"))
                .as("only a changed recorded hash justifies the notice: %s %s", out, err)
                .isEqualTo(notice);
        if (notice)
            assertThat(out.toString())
                    .as("only a new task takes changed settings")
                    .contains("a new task")
                    .doesNotContain("changed with the fetch", "the next start takes");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void aLegacyTaskStillStartsWhenItsRepositoryWasRemovedFromTheCurrentProject(
            boolean recordedHash, @TempDir Path dir) throws Exception {
        // A diagnostic must not prevent an existing task from resuming its saved workspace.
        final PoreloContext context = context(dir, true);
        projectFile(dir, MINIMAL + "repositories:\n  other: {}\n");
        final Path durable =
                Files.createDirectories(context.paths().tasks().taskRecord("porelo-uc-shell"));
        Files.writeString(
                durable.resolve("task.json"),
                recordedHash
                        ? "{\"version\":10,\"mode\":\"shell\",\"settingsHash\":\"earlier-hash\"}"
                        : "{\"version\":9,\"mode\":\"shell\"}");
        Files.writeString(
                durable.resolve(org.fuin.porelo.wire.Sidecar.RECORDED_ID), "0123456789abcdef");
        runner.answering("{{.Id}}", "0123456789abcdef");
        existing("porelo-uc-shell\tExited (0)\t1700000000\t1700000100\tuc\tguarded\told\t\n");

        recordedTasks(context);
        final var launch =
                new TaskLaunch(
                        context,
                        LaunchRequest.builder()
                                .task("shell")
                                .projectFile(dir.resolve("project.yml"))
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .tokenHours(8)
                                .upstream(null)
                                .noGate(false)
                                .dryRun(false)
                                .clearance("deny")
                                .keep(true)
                                .minutes(60)
                                .build());
        final var result =
                launch.startExisting(
                        new PrintedNotices(new PrintWriter(out, true), new PrintWriter(err, true)),
                        false);
        assertThat(result).as("the saved task was found").isNotNull();
        assertThat(result.code()).as("a legacy task still starts: %s", err).isZero();
        assertThat(out.toString())
                .as("no earlier settings were recorded")
                .doesNotContain("settings it held before");
        assertThat(err.toString().contains("cannot compare"))
                .as("only a recorded hash calls for a comparison diagnostic")
                .isEqualTo(recordedHash);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"", "--no-gate", "--dry-run"})
    void aRefusedLocalOverrideStopsBeforeHostSidePreparation(String option, @TempDir Path dir)
            throws IOException {
        // A fetch cannot repair a local file, so its refusal must precede host-side changes.
        final PoreloContext context = context(dir, false);
        hookBinaries(dir);
        final Path override = dir.resolve("config/porelo/projects/uc/uc/.porelo.yml");
        Files.createDirectories(override.getParent());
        Files.writeString(override, "egress: {}\n");
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "--attach",
                                "shell",
                                "-p",
                                projectFile(dir, MINIMAL)));
        if (!option.isEmpty()) {
            arguments.add(option);
        }

        final int exit = execute(context, arguments.toArray(String[]::new));

        assertThat(exit).as("a refused local source stops the start: %s", err).isEqualTo(64);
        assertThat(context.paths().hooksDirectory())
                .as("local refusal must not install hooks")
                .doesNotExist();
        assertThat(runner.lines())
                .as("local refusal must not clone or fetch a repository")
                .noneMatch(
                        line ->
                                line.startsWith("git ")
                                        && (line.contains("clone") || line.contains("fetch")));
        assertThat(err.toString())
                .as("a local refusal must name its own source")
                .contains("egress")
                .contains("(local override)")
                .contains("porelo: nothing was created")
                .doesNotContain("mirror");
    }

    @Test
    void aStartWhoseTransportBorrowsFromAShutVaultExits77AndMakesNothing(@TempDir Path dir)
            throws IOException {
        // Read as "she holds no token", the transport would refuse for the wrong reason, with the
        // one instruction that cannot help: 'vault unlock' is what it needs.
        final PoreloContext context = countingContext(dir);
        Files.createDirectories(context.vault().path().getParent());
        ProviderRecords.write(context, java.util.Map.of(), "test-passphrase".toCharArray());
        final Path adapters =
                TransportDirectory.of(context.paths().messaging()).locations().getFirst();
        Files.createDirectories(adapters);
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"secrets\":\"input\",\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\"],"
                        + "\"credentials\":[{\"name\":\"PORELO_ROOM_TOKEN\",\"lent\":[\"setup\"]}]}");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(
                                dir,
                                MINIMAL
                                        + "mail:\n  transports:\n    room: {}\n"
                                        + "  peers:\n    reviewer: { address: 'room:',"
                                        + " trust: vouched }\n"),
                        "--agent",
                        "preview",
                        "--conversation",
                        "plan-1",
                        "--no-gate");

        assertThat(started).as("the vault is shut, and says so: %s", err).isEqualTo(77);
        assertThat(err.toString()).contains("vault unlock", "nothing was created");
        assertThat(runner.lines())
                .as("the transport was not run: %s", runner.lines())
                .noneMatch(line -> line.contains(" setup ") || line.contains(" enroll "));
    }

    @Test
    void aStartWithoutAGateRefusesDeclaredHostServicesBeforeAnythingIsMade(@TempDir Path dir)
            throws IOException {
        // A host service is answered with the gate's address, which a start without a gate has
        // none of: it failed late, at the image, after the task had joined its conversation.
        final PoreloContext context = context(dir, false);
        hookBinaries(dir);
        final String file =
                projectFile(
                        dir,
                        MINIMAL
                                + """
                                egress:
                                  host_services: ["forge.internal.example"]
                                """);

        final int exit =
                execute(context, "task", "start", "--attach", "shell", "--no-gate", "-p", file);

        assertThat(exit).as("the combination is refused as a usage error: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the host service and that nothing exists")
                .contains("forge.internal.example")
                .contains("--no-gate")
                .contains("porelo: nothing was created")
                .doesNotContain("NullPointerException");
        assertThat(runner.lines())
                .as("a refused start must leave no image or container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
        assertThat(context.paths().tasks().containerState("porelo-uc-shell"))
                .as("nor its state, made when it joins its conversation")
                .doesNotExist();
    }

    @Test
    void aStartFetchesBeforeRefusingTheRepositorysImage(@TempDir Path dir) throws IOException {
        // A stale refusal must not prevent the fetch that can repair it.
        final String file = changedRepositoryImage(dir, "egress: {}\n", "limits: {}\n");
        final int exit =
                execute(
                        repositoryImageContext(dir),
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        file);

        assertThat(exit).as("the fetched file still names a forbidden key").isEqualTo(64);
        assertThat(err.toString())
                .as("the fetched file decides, not the stale mirror")
                .contains("limits")
                .doesNotContain("egress");
        assertThat(runner.invocations().stream().map(command -> command.arguments()))
                .as("a refused image must never be built")
                .noneMatch(arguments -> arguments.contains("build"));
    }

    @Test
    void aStartRecoversWhenTheFetchedRepositoryImageIsValid(@TempDir Path dir) throws IOException {
        final String file =
                changedRepositoryImage(
                        dir, "egress: {}\n", "image:\n  from: ubuntu:24.04\n  run: RUN true\n");
        final int exit =
                execute(
                        repositoryImageContext(dir),
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        file);

        assertThat(exit).as("the repaired upstream permits a start: %s", err).isZero();
        assertThat(out.toString())
                .as("the deferred choice must be reported even after a refused preview")
                .contains("read after the fetch")
                .contains("image lines    from porelo.yml at refs/heads/main of uc");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"--dry-run", "--no-gate"})
    void aStartWithoutAFetchRefusesAndNamesTheMirrorsFile(String option, @TempDir Path dir)
            throws IOException {
        final String file = changedRepositoryImage(dir, "egress: {}\n", "limits: {}\n");
        final int exit =
                execute(
                        repositoryImageContext(dir),
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        option,
                        "-p",
                        file);

        assertThat(exit).as("without a fetch the mirror's refusal stands").isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal must identify how current its source is")
                .contains("egress")
                .contains("mirror")
                .contains("last fetch")
                .contains("porelo: nothing was created")
                .doesNotContain("limits");
        assertThat(
                        git(
                                dir,
                                "--git-dir",
                                dir.resolve("data/porelo/mirrors/uc.git").toString(),
                                "show",
                                "HEAD:porelo.yml"))
                .as("a preview or an ungated start must not fetch")
                .isEqualTo("egress: {}");
    }

    @Test
    void aStartsSnippetLineNamesTheRepositoryFile(@TempDir Path dir) throws IOException {
        final String file =
                changedRepositoryImage(
                        dir,
                        "image:\n  from: ubuntu:24.04\n  run: RUN true\n",
                        "image:\n  from: ubuntu:24.04\n  run: RUN true\n  env: {FROM_UPSTREAM: yes}\n");
        final int exit =
                execute(
                        repositoryImageContext(dir),
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "--no-gate",
                        "-p",
                        file);

        assertThat(exit).as("a valid repository image starts: %s", err).isZero();
        assertThat(out.toString())
                .as("the build must attribute its snippet to the file that supplied it: %s", err)
                .contains("snippet   1 lines from porelo.yml at refs/heads/main of uc");
    }

    @Test
    void aNewGuardedTaskIsRefusedWhileWorkOfAnEarlierOneOfItsNameWaitsAtTheGate(@TempDir Path dir)
            throws IOException {
        // A removed task's work waited at the gate; a new task of the same name was refused its
        // plain push with "fetch first", and an agent that followed git's hint would have pulled
        // that work into its own.
        final String file = leftByARemovedTask(dir, "guarded");

        final int exit =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "second",
                        "--attach",
                        "shell",
                        "-p",
                        file);

        assertThat(exit).as("the start said:%n%s%n%s", out, err).isEqualTo(65);
        assertThat(err.toString())
                .contains("work of an earlier task called second waits at the gate")
                .contains("the removed task's work")
                .contains("nothing was created");
        assertThat(runner.invocations().stream().map(command -> command.describe()))
                .noneMatch(line -> line.contains("create") && line.contains("porelo-uc-second"));
    }

    @Test
    void aNewOnlineTaskStartsCleanSinceWhatAnEarlierOneOfItsNameLeftWentOnLongAgo(@TempDir Path dir)
            throws IOException {
        final String file = leftByARemovedTask(dir, "online");

        final int exit =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "second",
                        "--attach",
                        "shell",
                        "-p",
                        file);

        assertThat(exit).as("the start said:%n%s%n%s", out, err).isZero();
        assertThat(
                        git(
                                dir,
                                "--git-dir",
                                root.resolve("data/porelo/mirrors/uc.git").toString(),
                                "for-each-ref",
                                "refs/porelo/incoming/"))
                .as("what the removed task left")
                .doesNotContain("incoming/second");
    }

    @Test
    void anOnlineTaskReachesItsUpstreamOnlyThroughItsGateAndHoldsNoKeyOrSocketOfOne(
            @TempDir Path dir) throws IOException {

        // Its remote was the upstream, over ssh, with an ssh-agent socket that answered the forge
        // with the real key: the agent could push wherever that key reached. Now its gate passes
        // its own branch on, from the host. A repository on this machine: the host fills the gate
        // from it, which no container could reach.
        final Path upstream = dir.resolve("upstream.git");
        git(dir, "init", "-q", "--bare", "--initial-branch=main", upstream.toString());
        final PoreloContext context = context(dir, true);
        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(
                        dir,
                        """
                project:
                  name: "uc"
                  security_class: "online"
                  upstream: "file://%s"
                image:
                  from: "ubuntu:24.04"
                """
                                .formatted(upstream)));

        final Path state = root.resolve("run/porelo").resolve(containerName());
        assertThat(state.resolve("ruleset.nft")).as("the start said:%n%s%n%s", out, err).exists();
        assertThat(err.toString()).as("the start said:%n%s", out).doesNotContain("no git gate");
        assertThat(Files.readString(state.resolve("ruleset.nft")))
                .doesNotContain("upstream_v4")
                .doesNotContain("dport 22");
        assertThat(runner.only("create").describe())
                .as("the start said:%n%s%n%s", out, err)
                .doesNotContain("ssh-agent.sock")
                .doesNotContain("SSH_AUTH_SOCK")
                .doesNotContain("GIT_SSH_COMMAND")
                .contains("--env PORELO_TASK_REF");
        // That its gate passes the push on is GateServingTest's: the record of it exists only where
        // a 'porelo' started.
    }

    @Test
    void aGuardedTaskReachesNoUpstreamOverSshSinceItsWorkLeavesThroughTheGate(@TempDir Path dir)
            throws IOException {

        final PoreloContext context = context(dir, true);
        trustForge(context);
        final int exit =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(
                                dir,
                                """
                project:
                  name: "uc"
                  security_class: "guarded"
                  upstream: "git@forge.example:example/uc.git"
                image:
                  from: "ubuntu:24.04"
                """));

        assertThat(exit).as("the start said:%n%s%n%s", out, err).isZero();
        final Path state = root.resolve("run/porelo").resolve(containerName());
        assertThat(Files.readString(state.resolve("ruleset.nft")))
                .doesNotContain("upstream_v4")
                .doesNotContain("dport 22");
    }

    @Test
    void annotatesTheContainerSoTheHooksFire(@TempDir Path dir) throws IOException {

        execute(
                context(dir, true),
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL));

        assertThat(runner.only("create").describe())
                .contains("--annotation org.fuin.porelo.sidecar=")
                .contains("--security-opt no-new-privileges");
    }

    @Test
    void handsTheTerminalToTheShell(@TempDir Path dir) throws IOException {

        execute(
                context(dir, true),
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL),
                "--shell",
                "/bin/sh");

        // Through the task's ONE session, not beside it. A plain exec ran the agent as a child of
        // this terminal: closing the window took it with it, and attaching from anywhere else
        // created a second, empty session and showed a bare shell in the workspace.
        assertThat(execCalls).hasSize(1);
        assertThat(execCalls.getFirst())
                .startsWith(
                        "podman",
                        "exec",
                        "--user",
                        "root",
                        "--interactive",
                        "--tty",
                        "--env",
                        "BASH_ENV=",
                        "--env",
                        "ENV=",
                        containerName())
                .containsSequence(
                        "sh",
                        "-c",
                        org.fuin.porelo.runtime.PodmanSessions.SESSION_START,
                        "porelo-session");
        // One argument, because tmux joins several into one string with spaces and would take the
        // script apart at its quoting. The shell is a child, not an exec: the marker that says the
        // work ended is written after it returns, and 'exec' would leave nothing to write it.
        assertThat(execCalls.getFirst().getLast())
                .contains("/bin/sh -l; : > ")
                .doesNotContain("exec /bin/sh");
    }

    @Test
    void tellsTheContainerWhichTerminalTheOperatorIsAt(@TempDir Path dir) throws IOException {

        // End to end through the wiring, because the parts were right and the thread between them
        // was not: the context builds the runner, the runner builds podman, and each of them used
        // to fall back to this process's own environment. What that cost was not production - it
        // was a test that read the terminal of whoever ran it and asserted something different in
        // CI, which is the same class of defect as the one this feature fixes.
        final PoreloContext context =
                context(dir, true, name -> "TERM".equals(name) ? "xterm-256color" : null);
        runner.answering("podman exec " + containerName() + " infocmp xterm-256color", "");

        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL),
                "--shell",
                "/bin/sh");

        assertThat(execCalls.getFirst())
                .containsSubsequence("--env", "TERM=xterm-256color", containerName());
    }

    @Test
    void aTestContextReadsNoEnvironmentAtAll() {

        // The seam that keeps the test above honest. A context built the three-argument way - which
        // is how every test builds one - must read nothing from this process, or a suite passes on
        // a developer's machine and asserts something else where there is no terminal.
        assertThat(
                        new PoreloContext(runner, NoAccount.context().paths(), arguments -> 0)
                                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                                .withEnforcement(
                                        org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of)
                                .environment()
                                .apply("TERM"))
                .isNull();
    }

    @Test
    void askingForTheAgentsSessionWithNoAgentIsRefusedBeforeAnythingIsCreated(@TempDir Path dir)
            throws IOException {

        // It used to attach a plain shell and record the mode as AGENT, so a task said it was
        // something it was not - and the person who asked for an agent got a bare prompt with
        // nothing explaining why. CanStart already answered NO_AGENT for this, so the check and the
        // launch disagreed about the same machine.
        final int code =
                execute(context(dir, true), "task", "start", "-p", projectFile(dir, MINIMAL));

        assertThat(code).isEqualTo(69);
        assertThat(err.toString()).contains("no agent to attach");
        assertThat(execCalls).as("refused before a container exists to attach to").isEmpty();
    }

    @Test
    void aShellTaskNeedsNoAgentAtAll(@TempDir Path dir) throws IOException {

        // Working inside the container by hand is exactly what a shell task is for, so refusing it
        // for want of an agent would take away the case the refusal above points people at.
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).isZero();
        assertThat(execCalls).hasSize(1);
    }

    @Test
    void aShellTaskWithAModelButNoAgentIsRefusedBeforeAnythingIsMade(@TempDir Path dir)
            throws IOException {

        // No agent would run on it, yet its row would say the task runs on that model.
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--model",
                        "model-a");

        assertThat(code).as("refused: %s", err).isEqualTo(2);
        assertThat(runner.lines())
                .as("before a container is made: %s", runner.lines())
                .noneMatch(line -> line.contains("podman create"));
    }

    @Test
    void aPromptWithNoAgentIsRefusedRatherThanReportedAsDone(@TempDir Path dir) throws IOException {

        // The difference between "started" and "ran". A prompt asks for work to be performed, and a
        // run that answers success without an agent having done anything leaves somebody waiting
        // for output that was never going to come.
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "-P",
                        "fix the parser");

        assertThat(code).isEqualTo(69);
        assertThat(err.toString()).contains("a prompt needs an agent");
    }

    @Test
    void removesAContainerThatWasNeverCreated(@TempDir Path dir) throws IOException {

        // Nothing exists to hold, so the tidy-up runs as it always did.
        runner.failing("start", 125, "hook failed");
        runner.failing("{{.State.Status}}", 125, "no such container 0123456789abcdef");

        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--rm",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).isEqualTo(70);
        assertThat(err.toString()).contains("hook failed");
        assertThat(runner.lines()).anyMatch(line -> line.contains("rm --force"));
        assertThat(execCalls)
                .as("no shell is attached to a container that never started")
                .isEmpty();
    }

    @Test
    void holdsAFailedTaskInsteadOfRemovingIt(@TempDir Path dir) throws IOException {

        // --keep has to be decided before the run, and the run worth looking at is the one that
        // went wrong, which is known only afterwards. So a failure is held rather than swept up.
        // Built BEFORE the broad answers below: the fake takes the first key that matches, and
        // 'exec' would otherwise swallow the session check the fixture registers - reading a
        // container with no session as one somebody had detached from, so nothing would ever be
        // torn down.
        final PoreloContext prepared = context(dir, true);
        runner.answering("container inspect", "c0ffee\n");
        runner.failing("start", 125, "hook failed");

        final int code =
                execute(
                        prepared,
                        "task",
                        "start",
                        "--rm",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).isEqualTo(70);
        assertThat(runner.lines()).noneMatch(line -> line.contains("rm --force"));
        // The advice has to name commands the CLI still has. It named 'task resume' and 'task stop
        // --purge' - both removed at the lifecycle cut - so somebody following a failure report was
        // sent to two commands that refuse.
        assertThat(out.toString())
                .contains("kept")
                .contains("it failed, so nothing was removed")
                .contains("task attach")
                .contains("task remove")
                .doesNotContain("task resume")
                .doesNotContain("--purge");
        // Held, not abandoned: a task nobody is watching that still holds a firewall, a gate and a
        // credential proxy is not kept.
        assertThat(runner.lines()).anyMatch(line -> line.contains("podman stop"));
    }

    @Test
    void keepsTheContainerWhenAskedTo(@TempDir Path dir) throws IOException {

        runner.failing("start", 125, "hook failed");

        execute(context(dir, true), "task", "start", "-p", projectFile(dir, MINIMAL));

        assertThat(runner.lines()).noneMatch(line -> line.contains("rm --force"));
    }

    @Test
    void failsWithoutASubcommand(@TempDir Path dir) throws IOException {

        assertThat(execute(context(dir, true))).isEqualTo(2);
        assertThat(err.toString()).contains("Usage: porelo");
    }

    @Test
    void failsOnAProjectThisMachineDoesNotHave(@TempDir Path dir) throws IOException {

        // A name, not a path - so the answer is no longer "no file there" but "this machine has no
        // such project", which is the question a person actually asked. It names what there is,
        // because which projects a machine has is something only the machine can answer.
        projectFile(dir, MINIMAL);

        assertThat(execute(context(dir, true), "task", "start", "-p", "nowhere", "--dry-run"))
                .isEqualTo(2);
        assertThat(err.toString()).contains("no project 'nowhere'").contains("uc");
    }

    @Test
    void failsOnAnUnreadableProjectFile(@TempDir Path dir) throws IOException {

        final String name = projectFile(dir, "project:\n  name: uc\n");

        assertThat(execute(context(dir, true), "task", "start", "-p", name, "--dry-run"))
                .isEqualTo(2);
        assertThat(err.toString()).contains("'image' is required");
    }

    @Test
    void rejectsAnUnknownOption(@TempDir Path dir) throws IOException {

        assertThat(
                        execute(
                                context(dir, true),
                                "task",
                                "start",
                                "-p",
                                projectFile(dir, MINIMAL),
                                "--nope"))
                .as("an unknown option is wrong use, 64 as on every other command")
                .isEqualTo(64);
    }

    @Test
    void printsTheTwoLinesOtherRepositoriesReadFromIt(@TempDir Path dir) throws IOException {

        // These two lines are a contract, not decoration. The three agent repositories parse them
        // out of a start: all three take 'container' to know what to act on, and the third agent's
        // broker-check.sh takes 'sidecar' to find the state directory. Nothing guarded them, so a
        // tidy-up of this output would have gone out green here and turned six acceptance legs red
        // somewhere else. Asked for by name on the agent channel on 2026-09-11.
        execute(
                context(dir, true),
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL));

        assertThat(out.toString())
                .containsPattern("(?m)^container " + containerName() + "$")
                .containsPattern("(?m)^sidecar   \\S+sidecar\\.json$");
    }

    @Test
    void stopsTheHelpersWhenTheContainerNeverStarts(@TempDir Path dir) throws Exception {

        // A container that ran is reaped by the poststop hook. One that never started fires no
        // hook, and the vault proxy, gate and watcher launched before it then outlive the run:
        // measured on both test machines, where each failed run stranded three processes holding
        // their sockets, and the next run failed for a reason unrelated to what changed.
        final PoreloContext context = context(dir, true);
        runner.failing("start", 125, "OCI runtime error");
        anEarlierAttemptOfTheTask(context);

        final Path state = dir.resolve("run/porelo").resolve(containerName());
        Files.createDirectories(state);
        final Process helper = new ProcessBuilder("sleep", "120").start();
        // Id and start time, as a helper writes them: a bare id is refused, because by the time
        // anything reads a leftover file that number may belong to something else entirely.
        org.fuin.porelo.wire.HelperPid.record(state.resolve("vault.pid"), helper.toHandle());

        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL),
                "--detach");

        assertThat(helper.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
                .as("the helper must be stopped, not left holding its socket")
                .isTrue();
        assertThat(state.resolve("vault.pid")).doesNotExist();
    }

    @Test
    void leavesTheHelpersAloneWhileTheContainerRuns(@TempDir Path dir) throws Exception {

        // The mirror of the above: a running container owns its helpers, and reaping them here
        // would break every task that is working normally.
        final PoreloContext context = context(dir, true);
        runner.answering("container inspect", "4711");

        final Path state = dir.resolve("run/porelo").resolve(containerName());
        Files.createDirectories(state);
        Files.writeString(state.resolve("vault.pid"), "4711");

        execute(context, "task", "start", "-p", projectFile(dir, MINIMAL), "--detach");

        assertThat(state.resolve("vault.pid")).exists();
    }

    @Test
    void theImageAStartBuildsRecordsItsSettings(@TempDir Path dir) throws IOException {
        // The route every task takes: a record only a prepare wrote would leave them all unknown.
        final PoreloContext context = context(dir, true);

        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL),
                "--no-gate");

        final var settings = recordedFor(context, "uc");
        assertThat(settings.baseImage()).isEqualTo("ubuntu:24.04");
        assertThat(settings.baseImageSource()).isEqualTo("project.yml");
        assertThat(settings.securityClass()).isEqualTo("guarded");
    }

    @Test
    void theImageAStartBuildsRecordsTheAgentItCarries(@TempDir Path dir) throws IOException {
        final char[] passphrase = "test-passphrase".toCharArray();
        final PoreloContext context = countingContext(dir).asking(shown -> passphrase.clone());
        Files.createDirectories(context.vault().path().getParent());
        ProviderRecords.write(context, java.util.Map.of(), passphrase.clone());
        context.openerAsking(false, new PrintWriter(new StringWriter()));

        execute(
                context,
                "task",
                "start",
                "-p",
                projectFile(dir, MINIMAL),
                "--agent",
                "preview",
                "--no-gate");

        assertThat(recordedFor(context, "uc").agent()).isEqualTo("preview");
    }
}
