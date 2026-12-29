package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.OpenView;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.ViewScreen;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests for {@link TaskViewCommand}: who is refused a view, that one view is open at a time, and
 * that each opening and end is recorded once. The program in the task is a stand-in that gives back
 * what it is told and ends with its input, as the real one does.
 */
class TaskViewCommandTest {

    private static final String CONTAINER = "porelo-uc-view";

    @TempDir private Path dir;

    private final RecordingRuntime runtime = new RecordingRuntime();

    private RecordingRuntime.Task task;

    private PoreloContext context;

    private Path state;

    private record Ran(int code, String out, String err) {}

    @BeforeEach
    void aRunningTaskWithAScreen() throws IOException {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime);
        state = Files.createDirectories(context.paths().tasks().containerState(CONTAINER));
        madeWith("screen");
        task = new RecordingRuntime.Task(CONTAINER, "a".repeat(64));
        task.running = true;
        runtime.state().tasks.put(CONTAINER, task);
    }

    private void madeWith(final String view) throws IOException {
        Files.writeString(
                state.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\":12,\"mode\":\"agent\",\"view\":\"" + view + "\"}");
    }

    /** What the list says of the task's view. */
    private Boolean listed() {
        return new org.fuin.porelo.app.model.TaskInventory(context)
                .tasks().stream()
                        .filter(each -> each.name().equals(CONTAINER))
                        .findFirst()
                        .orElseThrow()
                        .viewOpen();
    }

    private Ran run(final InputStream in, final String... arguments) {
        final ByteArrayOutputStream screen = new ByteArrayOutputStream();
        final StringWriter err = new StringWriter();
        final TaskViewCommand command = new TaskViewCommand(in, screen);
        command.setContext(context);
        final int code =
                new CommandLine(command).setErr(new PrintWriter(err, true)).execute(arguments);
        return new Ran(code, screen.toString(StandardCharsets.UTF_8), err.toString());
    }

    private Ran view() {
        return run(
                new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)),
                CONTAINER,
                "--stdio");
    }

    private List<String> recorded() throws IOException {
        final List<String> kinds = new ArrayList<>();
        final Path log = context.paths().eventLog();
        if (Files.exists(log)) {
            for (final String line : Files.readAllLines(log)) {
                final java.util.Map<?, ?> event = (java.util.Map<?, ?>) Json.parse(line);
                assertThat(event.get("task")).isEqualTo(CONTAINER);
                kinds.add(String.valueOf(event.get("kind")));
            }
        }
        return kinds;
    }

    @Test
    void carriesBothWaysEndsWithItsInputAndRecordsTheViewOnce() throws IOException {
        final Ran ran = view();

        assertThat(ran).isEqualTo(new Ran(0, "hello", ""));
        assertThat(task.runs)
                .extracting(RecordingRuntime.Run::command)
                .containsExactly(ViewScreen.relay());
        assertThat(recorded()).containsExactly("view-opened", "view-ended");
        assertThat(OpenView.isOpen(state)).isFalse();
        assertThat(OpenView.record(state)).doesNotExist();
    }

    // Harm: two people's clicks and keys reach one program at once.
    @Test
    void aSecondViewIsRefusedAndTheFirstGoesOn() throws Exception {
        final CountDownLatch open = new CountDownLatch(1);
        final CountDownLatch close = new CountDownLatch(1);
        final Thread first =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        OpenView.holding(
                                                state,
                                                context.limits(),
                                                () -> {
                                                    open.countDown();
                                                    try {
                                                        close.await();
                                                    } catch (final InterruptedException ex) {
                                                        Thread.currentThread().interrupt();
                                                    }
                                                    return 0;
                                                });
                                    } catch (final IOException ex) {
                                        throw new java.io.UncheckedIOException(ex);
                                    }
                                });
        open.await();
        try {
            final Ran second = view();

            assertThat(second.code()).isEqualTo(69);
            assertThat(second.out()).isEmpty();
            assertThat(second.err()).contains("a view of " + CONTAINER + " is already open");
            assertThat(task.runs).isEmpty();
            assertThat(recorded()).isEmpty();
            assertThat(OpenView.isOpen(state)).isTrue();
            assertThat(listed()).isTrue();
        } finally {
            close.countDown();
            first.join();
        }
        assertThat(listed()).isFalse();
        madeWith("");
        assertThat(listed()).as("a task without a screen").isNull();
    }

    // Harm: a view somebody opened is recorded as never having ended.
    @Test
    void theEndOfAViewThatWasKilledIsRecordedByTheNextOne() throws IOException {
        Files.createDirectories(context.paths().tasks().taskRecord(CONTAINER));
        Files.createFile(context.paths().tasks().taskRecord(CONTAINER).resolve("view-open"));

        assertThat(view().code()).isZero();
        assertThat(recorded()).containsExactly("view-ended", "view-opened", "view-ended");

        assertThat(view().code()).isZero();
        assertThat(recorded()).as("said once, not again").hasSize(5);
    }

    // Harm: the log shows a view that never ended, and no later opening repairs it.
    @Test
    void anEndTheLogCouldNotTakeIsRecordedByTheNextOne() throws IOException {
        final Path log = context.paths().eventLog();
        final Path aside = log.resolveSibling("aside");
        final InputStream breaking =
                new InputStream() {
                    @Override
                    public int read() throws IOException {
                        // The view is open now; its end meets a log that is no file.
                        Files.move(log, aside);
                        Files.createDirectory(log);
                        return -1;
                    }
                };

        run(breaking, CONTAINER, "--stdio");
        Files.delete(log);
        Files.move(aside, log);
        assertThat(recorded()).containsExactly("view-opened");

        assertThat(view().code()).isZero();
        assertThat(recorded())
                .containsExactly("view-opened", "view-ended", "view-opened", "view-ended");
    }

    // Harm: a screen that stops reading keeps the view's command, and its lock, for good.
    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aScreenThatStopsReadingDoesNotHoldTheViewOnceItsViewerIsGone() throws IOException {
        task.relayed = List.of("sh", "-c", "echo there; exec sleep 300");
        final java.util.concurrent.atomic.AtomicLong sent =
                new java.util.concurrent.atomic.AtomicLong();
        final InputStream pasting =
                new InputStream() {
                    @Override
                    public int read() {
                        sent.incrementAndGet();
                        return 'x';
                    }
                };
        final java.io.OutputStream gone =
                new java.io.OutputStream() {
                    @Override
                    public void write(final int each) throws IOException {
                        // Until the paste stands still: the program takes no more of it.
                        long before = -1;
                        while (sent.get() == 0 || sent.get() != before) {
                            before = sent.get();
                            java.util.concurrent.locks.LockSupport.parkNanos(300_000_000L);
                        }
                        throw new IOException("the viewer is gone");
                    }
                };
        final TaskViewCommand command = new TaskViewCommand(pasting, gone);
        command.setContext(context);

        new CommandLine(command)
                .setErr(new PrintWriter(new StringWriter(), true))
                .execute(CONTAINER, "--stdio");

        assertThat(OpenView.isOpen(state)).isFalse();
        assertThat(recorded()).containsExactly("view-opened", "view-ended");
    }

    @Test
    void aTaskWithoutAScreenIsRefusedAndNothingIsOpened() throws IOException {
        madeWith("");

        refused("was started without a screen");
    }

    @Test
    void aTaskUnderGvisorIsRefusedAndNothingIsOpened() throws IOException {
        task.labels.put("org.fuin.porelo.runtime", "gvisor");

        refused("runs under gVisor");
    }

    @Test
    void aStoppedTaskIsRefusedAndNothingIsOpened() throws IOException {
        task.running = false;

        refused("is not running");
    }

    private void refused(final String why) throws IOException {
        final Ran ran = view();

        assertThat(ran.code()).as("said: %s", ran.err()).isEqualTo(69);
        assertThat(ran.err()).contains(why);
        assertThat(ran.out()).isEmpty();
        assertThat(task.runs).isEmpty();
        assertThat(recorded()).isEmpty();
        assertThat(OpenView.lockFile(state)).doesNotExist();
    }

    @Test
    void aNameThatLeavesTheRuntimeDirectoryIsRefusedBeforeAPathIsBuilt() {
        final Ran ran =
                run(InputStream.nullInputStream(), CONTAINER + "/../../elsewhere", "--stdio");

        assertThat(ran.code()).isEqualTo(64);
        assertThat(ran.err()).contains("is not a task of this machine");
    }
}
