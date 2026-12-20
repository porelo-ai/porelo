package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link TaskConversations}: which starts take part in a conversation. */
class TaskConversationsTest {

    @TempDir Path dir;

    private final FakeCommandRunner runner = new TransportTestRunner();

    @Test
    void aStartInDefaultTakesPartInTheConversationItNames() throws Exception {
        // Work without a project's file is planned too, and its agents agree as any others do.
        final PoreloContext context = context();
        final char[] passphrase = "fixture passphrase".toCharArray();
        final PoreloContext open = context.asking(prompt -> passphrase.clone());
        Files.createDirectories(open.vault().path().getParent());
        open.vault().write(java.util.Map.of(), passphrase);
        assertThat(open.openerAsking(false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its own vault without a kernel keyring")
                .isPresent();
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"conversations\":true,"
                        + "\"lifecycle\":[\"setup\",\"enroll\"]}");
        runner.answering(" enroll ", "{\"secrets\":{\"TASK_TOKEN\":\"t-12345678\"}}");

        final String refused =
                new TaskConversations(open)
                        .enroll(
                                namedDefault(),
                                "porelo-default-fix",
                                new Chat("default", "plan-1"),
                                null,
                                new StartSteps(step -> {}),
                                false);

        assertThat(refused).as("the start goes on").isNull();
        assertThat(runner.only(" setup ").arguments())
                .containsSubsequence("--project", "default", "--conversation", "plan-1");
        assertThat(runner.only(" enroll ").arguments())
                .containsSubsequence("--project", "default", "--conversation", "plan-1");
    }

    @Test
    void aStartThatNamesNoConversationSaysOnceThatItIsInNoneAndGoesOn() throws Exception {
        assertThat(saidWithoutATransport(placed(), null)).contains("No conversation");
    }

    @Test
    void aStartOfAnOfflineProjectGoesOnWithoutAChatAndSaysWhy() throws Exception {
        // Refused, not one task of an offline project's plan could start.
        final Path file = dir.resolve("off.yml");
        Files.writeString(
                file,
                "project:\n  name: \"off\"\n  security_class: \"offline\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n");
        final Project offline = ProjectReader.plain().read(file);

        assertThat(saidWithoutATransport(offline, new Chat("off", "plan-1")))
                .contains("no chat", "offline");
        assertThat(new TaskConversations(context()).refusal(offline))
                .as("asked before the start")
                .isNull();
    }

    /** Enrolls a start that runs no transport, and returns the one sentence it said. */
    private String saidWithoutATransport(
            final Project project, final @org.jspecify.annotations.Nullable Chat chat)
            throws Exception {
        final PoreloContext context = context();
        final List<StartStep> events = new ArrayList<>();

        final String refused =
                new TaskConversations(context)
                        .enroll(
                                project,
                                "porelo-" + project.name() + "-fix",
                                chat,
                                null,
                                new StartSteps(events::add),
                                false);

        assertThat(refused).as("the start goes on").isNull();
        assertThat(events).noneMatch(event -> event.state() == StartStep.State.FAILED);
        assertThat(runner.invocations()).as("no transport was run").isEmpty();
        final List<StartStep> started =
                events.stream().filter(event -> event.state() == StartStep.State.STARTED).toList();
        assertThat(started).as("said once").hasSize(1);
        assertThat(started.getFirst().step()).isEqualTo(StartStep.Step.CONVERSATION);
        return started.getFirst().text();
    }

    @Test
    void aNewStartThatReadsAnotherTasksWorkIsInNoConversationAndGoesOn() throws Exception {
        // Its record is written after the enrollment, so the start says what its parts are.
        final PoreloContext context = context();
        final List<StartStep> events = new ArrayList<>();

        final String refused =
                new TaskConversations(context)
                        .enroll(
                                placed(),
                                "porelo-uc-read",
                                new Chat("uc", "plan-1"),
                                null,
                                new StartSteps(events::add),
                                true);

        assertThat(refused).as("the start goes on").isNull();
        assertThat(events)
                .filteredOn(event -> event.state() == StartStep.State.STARTED)
                .singleElement()
                .satisfies(
                        event ->
                                assertThat(event.text())
                                        .as("said why")
                                        .contains("another task's work", "no conversation"));
        assertThat(runner.invocations()).as("no transport was run").isEmpty();
    }

    @Test
    void aTaskWhoseRecordReadsAnotherTasksWorkIsInNoConversation() throws Exception {
        final PoreloContext context = context();
        RunPlace.recordParts(
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-read")),
                TaskParts.anothersWork(List.of(Right.REPLY)));
        org.fuin.porelo.app.LegacyTaskFixture.inConversation(context, "porelo-uc-read", "plan-1");

        final String refused = new TaskConversations(context).enroll(placed(), "porelo-uc-read");

        assertThat(refused).as("the start goes on").isNull();
        assertThat(runner.invocations()).as("no transport was run").isEmpty();
    }

    @Test
    void aTaskReadsAnotherTasksWorkByItsStateThenItsDurableRecordAndWhenNeitherReads()
            throws Exception {
        final PoreloContext context = context();
        final TaskParts reading = TaskParts.anothersWork(List.of(Right.REPLY));
        RunPlace.recordParts(
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-own")),
                TaskParts.ownWork());
        RunPlace.recordParts(
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-state")),
                reading);
        RunPlace.recordParts(
                Files.createDirectories(context.paths().tasks().taskRecord("porelo-uc-durable")),
                reading);
        final Path broken =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-broken"));
        RunPlace.recordParts(broken, reading);
        Files.writeString(broken.resolve(RunPlace.FILE), "{not json");

        assertThat(ReadingTasks.readsAnothersWork(context, "porelo-uc-own"))
                .as("at its own work")
                .isFalse();
        assertThat(ReadingTasks.readsAnothersWork(context, "porelo-uc-none"))
                .as("no record at all")
                .isFalse();
        assertThat(ReadingTasks.readsAnothersWork(context, "porelo-uc-state"))
                .as("by its state")
                .isTrue();
        assertThat(ReadingTasks.readsAnothersWork(context, "porelo-uc-durable"))
                .as("by its durable record while its state holds none")
                .isTrue();
        assertThat(ReadingTasks.readsAnothersWork(context, "porelo-uc-broken"))
                .as("a record that does not read, fail closed")
                .isTrue();
    }

    @Test
    void aReaderWhoseRecordsWentBeforeItsMailboxStillReadsAnotherTasksWork() throws Exception {
        // A removal forgets the records before it deletes the mailbox, and a mailbox it cannot
        // delete stays: a pass in between took what waited in it for a task at its own work.
        final PoreloContext context = context();
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-read"));
        RunPlace.recordParts(state, TaskParts.anothersWork(List.of(Right.REPLY)));
        new Mailbox(context.paths().messaging().mailbox("porelo-uc-read")).create();
        new Mailbox(context.paths().messaging().mailbox("porelo-uc-own")).create();
        ReadingTasks.mark(context, "porelo-uc-read");
        ReadingTasks.mark(context, "porelo-uc-own");
        try (java.util.stream.Stream<Path> walk = Files.walk(state)) {
            for (final Path each : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(each);
            }
        }

        assertThat(ReadingTasks.readsAnothersWork(context, "porelo-uc-read"))
                .as("its mailbox says what its records said")
                .isTrue();
        assertThat(ReadingTasks.readsAnothersWork(context, "porelo-uc-own"))
                .as("a mailbox of no task that reads stays as it was")
                .isFalse();
    }

    /** A placed project with a room. */
    private Project placed() throws Exception {
        final Path file = dir.resolve("uc.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                mail:
                  transports:
                    room: {}
                  peers:
                    reviewer:
                      address: "room:"
                      trust: "vouched"
                """);
        final Project read = ProjectReader.plain().read(file);
        assertThat(read.mail().conversations()).as("the file names a room").isNotEmpty();
        return read;
    }

    private Project namedDefault() throws Exception {
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "default"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                mail:
                  peers:
                    room:
                      address: "room:"
                """);
        final Project named = ProjectReader.plain().read(file);
        assertThat(named.mail().conversations()).as("the file does name a room").isNotEmpty();
        return named;
    }

    private PoreloContext context() throws Exception {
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
        final Path adapter =
                org.fuin.porelo.testing.Adapters.file(dir.resolve("data/porelo/adapters"), "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        assertThat(adapter.toFile().setExecutable(true)).as("the transport runs").isTrue();
        runner.answering(" setup ", "{\"conversation\":\"room\",\"reaches\":[]}");
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }
}
