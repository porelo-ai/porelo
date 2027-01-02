package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.app.TaskProcessFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.model.AgentWaiting;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.taskstate.ScreenFile;
import org.fuin.porelo.app.taskstate.TaskDone;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.runtime.container.AgentExit;
import org.fuin.porelo.runtime.recording.BareRuntime;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.fuin.porelo.wire.Waiting;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests {@link ActivityWatch} on the account's own files and a runtime that records what it is
 * asked. Harm: a program for every look, a line that says other than {@code task status}, or one
 * that holds what an agent wrote.
 */
class ActivityWatchMachineTest {

    private static final String TASK = "porelo-p_work";

    private static final String MARKER = "marker-of-the-screen";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final MovingClock clock = new MovingClock();

    private final List<String> lines = Collections.synchronizedList(new ArrayList<>());

    private final StepLog.Installed installed = StepLog.install(StepLog.of("porelod", lines::add));

    private PoreloContext context;

    private TaskInventory inventory;

    private ActivityWatch watch;

    @BeforeEach
    void machine() {
        context =
                new PoreloContext(
                                runner,
                                new PoreloPaths(
                                        XdgPaths.of(TaskProcessFixture.inside(dir)::apply, dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime);
        final var asker =
                AgentDefinitionReader.read(
                        new StringReader(
                                """
                                name: asker
                                binary: asker
                                git_identity: { name: A, email: a@example.com }
                                headless: { prompt_flag: "-p" }
                                session:
                                  waiting:
                                    screen:
                                      - { contains: "Trust this folder?", in_last_lines: 3 }
                                    not_its_screen:
                                      - { contains: "(END)", in_last_lines: 1 }
                                  at_rest:
                                    shows: ["ready for the next turn"]
                                    lacks: ["working on it"]
                                """),
                        "asker.yaml");
        inventory =
                new TaskInventory(
                        context,
                        new AgentWaiting(
                                new AgentWaiting.Parts(
                                        context::paths,
                                        context::limits,
                                        container -> context.sessions().shown(container),
                                        () -> Map.of("asker", Optional.of(asker))),
                                clock));
        watch = new ActivityWatch(ActivityWatch.Parts.of(context, inventory));
    }

    @AfterEach
    void putBack() {
        installed.close();
    }

    private Path state() {
        return context.paths().tasks().containerState(TASK);
    }

    private RecordingRuntime.Task task(final TaskMode mode) throws IOException {
        return task(TASK, "a", mode);
    }

    private RecordingRuntime.Task task(
            final String container, final String digit, final TaskMode mode) throws IOException {
        final Path state = context.paths().tasks().containerState(container);
        final RecordingRuntime.Task task = new RecordingRuntime.Task(container, digit.repeat(64));
        task.running = true;
        task.session = true;
        task.labels.put(Sidecar.PROJECT_LABEL, "p");
        task.labels.put(Sidecar.CLASS_LABEL, "guarded");
        runtime.state().tasks.put(container, task);
        Files.createDirectories(state);
        Files.writeString(state.resolve(Sidecar.RECORDED_ID), task.id);
        new TaskProfile(
                        TaskProfile.VERSION,
                        "asker",
                        mode,
                        MARKER,
                        "refs/porelo/incoming/work",
                        "2026-09-07T10:00:00Z",
                        "deny")
                .writeTo(state);
        return task;
    }

    private void look(final int times) {
        for (int i = 0; i < times; i++) {
            clock.now = clock.now.plus(ActivityWatch.INTERVAL);
            watch.look();
        }
    }

    private void drawn(final String screen) throws IOException {
        final Path written = ScreenFile.prepare(state());
        Files.writeString(written.resolve(ScreenFile.SCREEN), screen);
        Files.writeString(written.resolve(ScreenFile.ALIVE), "");
        Files.setLastModifiedTime(written.resolve(ScreenFile.ALIVE), FileTime.from(clock.now));
    }

    /** What the runtime was asked that costs a program: all but the reading of /proc. */
    private List<String> programs() {
        return runtime.state().asked.stream()
                .filter(asked -> !asked.startsWith("processOf ") && !asked.startsWith("holds "))
                .toList();
    }

    private List<String> written() {
        synchronized (lines) {
            return lines.stream().map(line -> line.substring(line.indexOf("event="))).toList();
        }
    }

    @Test
    void withoutAStateDirectoryNoProgramIsStarted() {
        look(200);

        assertThat(runtime.state().asked).isEmpty();
        assertThat(runner.invocations()).isEmpty();
        assertThat(lines).isEmpty();
    }

    @Test
    void aTaskWithoutAScreenWriterCostsOneCaptureAMinuteAndNoOtherProgram() throws IOException {
        task(TaskMode.AGENT).screen.add("Trust this folder? " + MARKER);
        look(1);
        assertThat(programs()).containsExactly("poreloTasks", "markOf " + TASK, "shown " + TASK);

        runtime.state().asked.clear();
        look(200);

        assertThat(programs()).as("in ten minutes").hasSize(10).containsOnly("shown " + TASK);
        assertThat(runner.invocations()).isEmpty();
        assertThat(written())
                .containsExactly(
                        "event=agent-activity task=" + TASK + " unknown",
                        "event=agent-question task=" + TASK + " waiting");
        assertThat(lines).noneMatch(line -> line.contains(MARKER));
    }

    @Test
    void anAgentsTurnIsReadFromTheScreenItsTaskWrites() throws IOException {
        task(TaskMode.AGENT);
        drawn("working on it " + MARKER);
        look(1);
        for (int look = 0; look < 3; look++) {
            drawn("ready for the next turn " + MARKER);
            look(1);
        }

        assertThat(written())
                .containsExactly(
                        "event=agent-activity task=" + TASK + " working",
                        "event=agent-activity task=" + TASK + " at rest");
        assertThat(programs()).containsExactly("poreloTasks", "markOf " + TASK);
    }

    @Test
    void whatWaitsForThePersonOutsideTheScreenIsReadFromFilesAsAListingSaysIt() throws IOException {
        task(TaskMode.UNATTENDED);
        final Path log = Files.writeString(state().resolve("task.log"), "x\n");
        // Far from now on either side, so no pause of this test moves it past the quiet time.
        Files.setLastModifiedTime(log, FileTime.from(Instant.now().plusSeconds(86_400)));
        final Path mirror = GateSupport.mirror(context, "p", null);
        final Path loose = mirror.resolve("refs/porelo/incoming/work");
        Files.createDirectories(loose.getParent());
        look(1);

        Files.writeString(loose, "0123456789abcdef0123456789abcdef01234567\n");
        look(1);
        Files.delete(loose);
        Files.setLastModifiedTime(log, FileTime.from(Instant.now().minusSeconds(86_400)));
        look(1);
        Files.writeString(
                mirror.resolve("packed-refs"),
                "# pack-refs with: peeled\n0123456789abcdef0123456789abcdef01234567"
                        + " refs/porelo/incoming/work\n");
        look(1);
        Files.writeString(mirror.resolve("packed-refs"), "# pack-refs with: peeled\n");
        look(1);
        new Waiting(state()).asking("api.example.org:443");
        look(1);
        new Waiting(state()).answered();
        new TaskDone(context.paths()).record(TASK, TaskDone.Outcome.DONE, MARKER);
        look(1);

        assertThat(written())
                .extracting(line -> line.substring(line.lastIndexOf(' ') + 1))
                .containsExactly(
                        "working", "waiting", "idle", "waiting", "idle", "waiting", "done");
        assertThat(lines).noneMatch(line -> line.contains(MARKER) || line.contains("example"));
        assertThat(runner.invocations()).as("no git is asked").isEmpty();
        assertThat(inventory.tasks().getFirst().activity())
                .as("as a listing says it")
                .isEqualTo(TaskInventory.Activity.DONE);
    }

    /** The lines over one course of screens, a client asking once a pager covers it or never. */
    private List<String> course(final boolean client) throws IOException {
        final String rests = "ready for the next turn";
        for (final String screen :
                List.of(
                        "working on it",
                        rests,
                        rests,
                        "a transcript\n(END)",
                        "a transcript\n(END)")) {
            drawn(screen);
            if (client && screen.contains("(END)")) {
                // The first listing sees only the pager, so it knows nothing of the agent; it reads
                // after the watch's last look, so its reading would be the newer one.
                clock.now = clock.now.plusSeconds(2);
                inventory.tasks();
                clock.now = clock.now.minusSeconds(2);
            }
            look(1);
        }
        return written();
    }

    @Test
    void aClientThatAsksOrNoneLeavesTheSameLines() throws IOException {
        task(TaskMode.AGENT);
        final List<String> alone = course(false);
        assertThat(alone)
                .containsExactly(
                        "event=agent-activity task=" + TASK + " working",
                        "event=agent-activity task=" + TASK + " at rest");

        lines.clear();
        machine();
        assertThat(course(true)).isEqualTo(alone);
    }

    @Test
    void aRuntimeWithoutProcessesHereIsWatchedToo() throws IOException {
        final BareRuntime bare = new BareRuntime();
        context = context.withRuntimes(settings -> bare);
        inventory = new TaskInventory(context);
        watch = new ActivityWatch(ActivityWatch.Parts.of(context, inventory));
        final RecordingRuntime.Task task = task(TaskMode.UNATTENDED);
        bare.state().tasks.put(TASK, task);
        look(3);
        new Waiting(state()).asking("api.example.org:443");
        look(1);

        assertThat(written())
                .extracting(line -> line.substring(line.lastIndexOf(' ') + 1))
                .containsExactly("unknown", "waiting");
    }

    @Test
    void aStoppedTaskIsDeadOrDoneAsAListingSays() throws IOException {
        final RecordingRuntime.Task task = task(TaskMode.UNATTENDED);
        look(1);
        new TaskDone(context.paths()).record(TASK, TaskDone.Outcome.DONE, "");
        task.running = false;
        look(2);

        assertThat(written())
                .extracting(line -> line.substring(line.lastIndexOf(' ') + 1))
                .containsExactly("unknown", "done");
    }

    /** Watches with a reader of the task's own session, whose questions it counts. */
    private AtomicInteger readingTheSessionOf(final RecordingRuntime.Task task) {
        final AtomicInteger asked = new AtomicInteger();
        reading(
                (container, agent) -> {
                    asked.incrementAndGet();
                    return new AgentEnding.Session(task.exit == null ? clock.now : null, task.exit);
                });
        return asked;
    }

    private void reading(final AgentEnding.SessionEnd sessions) {
        inventory =
                new TaskInventory(
                        context,
                        null,
                        new AgentEnding(
                                new AgentEnding.Parts(
                                        context::commands,
                                        clock,
                                        (agent, lines) -> null,
                                        agent -> null,
                                        container -> {},
                                        sessions)));
        watch = new ActivityWatch(ActivityWatch.Parts.of(context, inventory));
    }

    /** Harm: a few slow tasks keep what every other one does out of the journal for a minute. */
    @Test
    void sessionsThatDoNotAnswerHoldAPassUpOnlyAsLongAsOneDoes() throws IOException {
        final List<String> attended = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            attended.add(TASK + i);
            task(TASK + i, String.valueOf(i), TaskMode.AGENT).since = clock.now.toString();
        }
        task(TASK, "a", TaskMode.UNATTENDED).since = clock.now.toString();
        task(TASK + "6", "6", TaskMode.SHELL).since = clock.now.toString();
        final List<String> asked = Collections.synchronizedList(new ArrayList<>());
        reading(
                (container, agent) -> {
                    asked.add(container);
                    try {
                        new CountDownLatch(1).await();
                    } catch (final InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    return new AgentEnding.Session(null, null);
                });

        final long began = System.nanoTime();
        look(1);
        final Duration took = Duration.ofNanos(System.nanoTime() - began);

        assertThat(took).as("one wait, not five").isLessThan(Duration.ofSeconds(5));
        assertThat(asked)
                .as("only what is attended runs a program")
                .containsExactlyInAnyOrderElementsOf(attended);
        runtime.state().asked.clear();
        look(1);
        assertThat(asked).as("none a second time so soon").hasSize(5);
        assertThat(programs()).isEmpty();
        assertThat(written())
                .as("every task's activity, known without a screen at the second look")
                .hasSize(7);
    }

    /** Harm: who reads the journal waits for good for an agent whose program has ended. */
    @ParameterizedTest
    @ValueSource(ints = {0, 143})
    void anAttendedAgentEndingIsJournaledOnceWithoutAnOpenWatch(final int code) throws IOException {
        final RecordingRuntime.Task task = task(TaskMode.AGENT);
        task.since = clock.now.toString();
        final AtomicInteger asked = readingTheSessionOf(task);
        look(3);
        assertThat(written()).containsExactly("event=agent-activity task=" + TASK + " unknown");

        task.exit = new AgentExit(code, clock.now.plusSeconds(1));
        asked.set(0);
        look(20);

        assertThat(written())
                .containsExactly(
                        "event=agent-activity task=" + TASK + " unknown",
                        "event=agent-activity task=" + TASK + " ended");
        assertThat(asked).as("questions in a minute").hasValueLessThanOrEqualTo(2);
        assertThat(inventory.tasks().getFirst().activity())
                .as("as a listing says it")
                .isEqualTo(TaskInventory.Activity.ENDED);
    }

    /** Harm: standing tasks nobody looks at keep the machine busy. */
    @Test
    void anAttendedSessionNobodyListsIsAskedOnceAMinute() throws IOException {
        final List<RecordingRuntime.Task> tasks = new ArrayList<>();
        for (int i = 0; i < 13; i++) {
            final RecordingRuntime.Task task =
                    task(TASK + i, Integer.toHexString(i), TaskMode.AGENT);
            task.since = clock.now.toString();
            tasks.add(task);
        }
        final AtomicInteger asked = readingTheSessionOf(tasks.getFirst());

        look(1);
        assertThat(asked).as("all at the first look").hasValue(13);
        look(19);
        assertThat(asked).as("none again within a minute").hasValue(13);
        look(1);
        assertThat(asked).as("each once after it").hasValue(26);
    }

    /** Harm: the journal is silent about an end a list already shows, or pays to learn it again. */
    @Test
    void anEndAListingLearnedIsJournaledAtTheNextLookWithoutAQuestion() throws IOException {
        final RecordingRuntime.Task task = task(TaskMode.AGENT);
        task.since = clock.now.toString();
        final AtomicInteger asked = readingTheSessionOf(task);
        look(2);
        task.exit = new AgentExit(0, clock.now);
        clock.now = clock.now.plusSeconds(3);
        assertThat(inventory.tasks().getFirst().activity())
                .as("a listing keeps its own pace")
                .isEqualTo(TaskInventory.Activity.ENDED);
        assertThat(asked).hasValue(2);

        look(1);
        assertThat(written())
                .containsExactly(
                        "event=agent-activity task=" + TASK + " unknown",
                        "event=agent-activity task=" + TASK + " ended");
        look(18);

        assertThat(asked).as("nothing asked anew for what is known").hasValue(2);
        assertThat(written()).as("said once").hasSize(2);
    }

    /** Harm: the daemon grows with each task that came and went between two looks. */
    @Test
    void aTaskOnlyAListingSawIsForgottenOnceItIsGone() throws IOException {
        final RecordingRuntime.Task task = task(TaskMode.AGENT);
        task.since = clock.now.toString();
        final AtomicInteger asked = readingTheSessionOf(task);
        inventory.tasks();
        assertThat(asked).hasValue(1);

        runtime.state().tasks.remove(TASK);
        final Path away = Files.move(state(), dir.resolve("away"));
        look(1);
        Files.move(away, state());
        runtime.state().tasks.put(TASK, task);
        inventory.tasks();

        assertThat(asked).as("asked anew, as one never seen").hasValue(2);
    }

    /** Harm: what is known of a task is lost, and a run started by hand takes an older outcome. */
    @Test
    void aTaskWhoseFilesAreNotAllThereOrCannotBeReadIsNotForgotten() throws IOException {
        final RecordingRuntime.Task task = task(TaskMode.AGENT);
        task.since = clock.now.toString();
        final AtomicInteger asked = readingTheSessionOf(task);
        inventory.tasks();

        final Path id = state().resolve(Sidecar.RECORDED_ID);
        Files.delete(id);
        watch.look();
        Files.writeString(id, task.id);
        final Path runtimeDirectory = context.paths().xdg().runtime();
        final var mode = Files.getPosixFilePermissions(runtimeDirectory);
        Files.setPosixFilePermissions(runtimeDirectory, java.util.Set.of());
        try {
            watch.look();
        } finally {
            Files.setPosixFilePermissions(runtimeDirectory, mode);
        }
        inventory.tasks();

        assertThat(asked).as("what was learned a moment ago still holds").hasValue(1);
    }

    /** Harm: an agent at work is journaled as ended by what an earlier run left behind. */
    @Test
    void anExitFromAnEarlierRunOfTheContainerIsNotJournaledAsTheEndOfThisOne() throws IOException {
        final RecordingRuntime.Task task = task(TaskMode.AGENT);
        task.since = clock.now.toString();
        task.exit = new AgentExit(0, clock.now.minusSeconds(60));
        readingTheSessionOf(task);

        look(20);

        assertThat(written()).containsExactly("event=agent-activity task=" + TASK + " unknown");
    }

    /** A clock a test moves. */
    private static final class MovingClock extends Clock {

        private Instant now = Instant.parse("2026-01-02T03:04:05Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(final ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
