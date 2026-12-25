package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.MemoryCounts;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskBuilds;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.daemon.taskcontrol.HelperEndedBy;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm where it is wrong: a person raises a bound nobody reached or looks for another reason where
 * memory ran out, or every open window asks the journal twice a second.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class HelperWatchTest {

    private static final String TASK = StartRunPinTest.CONTAINER;

    private static final String ID = "a".repeat(64);

    private static final List<String> NAMES = List.of("gate", "mcp", "egress", TaskBuilds.HELPER);

    private static final String SINCE = "2026-11-14T08:00:00Z";

    private static final Instant START = Instant.parse("2026-11-14T09:00:00Z");

    private static final String ROW = "helpersEnded";

    private static final long GIB = 1024L * 1024 * 1024;

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final RecordingRuntime.Task task = new RecordingRuntime.Task(TASK, ID);

    private PoreloContext context;

    private MemoryCounts counts;

    private Path state;

    private Instant now = START;

    private HelperWatch watch;

    @BeforeEach
    void aRunningTaskWithItsHelpers() throws IOException {
        context = StartRunPinTest.context(runner, dir).withRuntimes(settings -> runtime);
        TaskIdentityFixture.running(context.paths(), TASK, "acme", "t1", ID);
        task.running = true;
        task.since = SINCE;
        task.labels.put(Sidecar.PROJECT_LABEL, "acme");
        task.labels.put(Sidecar.CLASS_LABEL, "online");
        task.labels.put(Sidecar.TASK_LABEL, "t1");
        runtime.state().tasks.put(TASK, task);
        counts = new MemoryCounts(context, task.pid);
        state = context.paths().tasks().containerState(TASK);
        for (final String name : NAMES) {
            HelperPid.record(state.resolve(name + ".pid"));
        }
        recorded(NAMES);
        watch = new HelperWatch(context, () -> now);
    }

    private void recorded(final List<String> names) throws IOException {
        final List<TaskHelpers.Helper> helpers = new ArrayList<>();
        for (final String name : names) {
            helpers.add(
                    new TaskHelpers.Helper(name, List.of("marker"), Map.of(), TaskHelpers.BEFORE));
        }
        new TaskHelpers(helpers).writeTo(state);
    }

    private void gone(final String helper) throws IOException {
        Files.writeString(state.resolve(helper + ".pid"), "999999999 1");
    }

    /** What the journal says of one helper: ended for memory just now, with its peak if known. */
    private String ended(final String helper, final Long peak) {
        return ended(helper, peak, now);
    }

    private static String ended(final String helper, final Long peak, final Instant at) {
        return ended(helper, peak, at, at);
    }

    private static String ended(
            final String helper, final Long peak, final Instant at, final Instant end) {
        final String started =
                Json.write(
                        Map.of(
                                "MESSAGE_ID",
                                HelperMemory.STARTED,
                                "USER_INVOCATION_ID",
                                helper,
                                "MESSAGE",
                                "Started run-1.scope - porelo " + TASK + " " + helper + "."));
        final String oom =
                Json.write(
                        Map.of(
                                "MESSAGE_ID",
                                HelperMemory.ENDED,
                                "USER_INVOCATION_ID",
                                helper,
                                "__REALTIME_TIMESTAMP",
                                String.valueOf(at.toEpochMilli() * 1000)));
        final String took =
                peak == null
                        ? ""
                        : Json.write(
                                Map.of(
                                        "MESSAGE_ID",
                                        HelperMemory.TOOK,
                                        "USER_INVOCATION_ID",
                                        helper,
                                        "__REALTIME_TIMESTAMP",
                                        String.valueOf(end.toEpochMilli() * 1000),
                                        "MEMORY_PEAK",
                                        String.valueOf(peak)));
        return String.join("\n", started, oom, took) + "\n";
    }

    private void look(final int seconds) throws IOException {
        now = START.plusSeconds(seconds);
        watch.look(TASK, SINCE);
    }

    private long questions() {
        return runner.lines().stream().filter(line -> line.startsWith("journalctl")).count();
    }

    private Map<String, Object> row() {
        return new TaskInventory(TaskInventory.Parts.of(context)).tasks().getFirst().asMap();
    }

    private void saysOfTheGate(final String word) {
        assertThat(row()).containsEntry(ROW, List.of(Map.of("name", "gate", "endedBy", word)));
    }

    private String status(final String... more) {
        final var out = new StringWriter();
        final var cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(out));
        final List<String> words = new ArrayList<>(List.of("task", "status", TASK));
        words.addAll(List.of(more));
        assertThat(cli.execute(words.toArray(String[]::new))).isZero();
        return out.toString();
    }

    @Test
    void anEndAtItsOwnBoundIsAskedOnceAndToldByEverySurface() throws Exception {
        look(0);
        assertThat(questions()).as("all of them run").isZero();
        assertThat(row()).doesNotContainKey(ROW);
        gone("gate");
        runner.answering("journalctl", ended("gate", GIB));

        look(60);
        look(120);
        look(180);

        saysOfTheGate(HelperEndedBy.HELPER_MEMORY_LIMIT);
        assertThat(((Map<?, ?>) Json.parse(status("--json"))).get(ROW)).isEqualTo(row().get(ROW));
        assertThat(status()).contains("gate ended: its memory limit of 1G was reached");
        assertThat(questions()).as("a list and a status ask nothing").isEqualTo(1);
    }

    @Test
    void theEndOfTheTasksResolverAndProxyIsToldAsTheGatesIs() throws Exception {
        look(0);
        gone("egress");
        runner.answering("journalctl", ended("egress", GIB));

        look(60);

        assertThat(row())
                .containsEntry(
                        ROW,
                        List.of(
                                Map.of(
                                        "name",
                                        "egress",
                                        "endedBy",
                                        HelperEndedBy.HELPER_MEMORY_LIMIT)));
        assertThat(status()).contains("egress ended: its memory limit of 1G was reached");
    }

    @Test
    void anEndBelowItsOwnBoundIsThePersonsWhereTheirCountRose() throws Exception {
        look(0);
        gone("gate");
        counts.person(1);
        runner.answering("journalctl", ended("gate", GIB / 2));

        look(60);

        saysOfTheGate(HelperEndedBy.PERSON_MEMORY_LIMIT);
    }

    @Test
    void anEndBelowItsOwnBoundIsTheMachinesWhereThePersonsCountStood() throws Exception {
        counts.person(3);
        look(0);
        gone("gate");
        runner.answering("journalctl", ended("gate", GIB / 2));

        look(60);

        saysOfTheGate(HelperEndedBy.MACHINE_MEMORY);
    }

    @Test
    void anEndWithoutAPeakNamesNoBound() throws Exception {
        look(0);
        gone("gate");
        runner.answering("journalctl", ended("gate", null));

        look(60);

        saysOfTheGate(HelperEndedBy.MEMORY);
    }

    @Test
    void anEndWhilePorelodDidNotRunNamesOnlyItsOwnBound() throws Exception {
        // Harm: a person stops another task for a rise that is hours old.
        gone("gate");
        gone("mcp");
        counts.person(1);
        runner.answering("journalctl", ended("gate", GIB / 2) + ended("mcp", GIB));

        look(0);

        assertThat(row())
                .containsEntry(
                        ROW,
                        List.of(
                                Map.of("name", "gate", "endedBy", HelperEndedBy.MEMORY),
                                Map.of(
                                        "name",
                                        "mcp",
                                        "endedBy",
                                        HelperEndedBy.HELPER_MEMORY_LIMIT)));
    }

    @Test
    void aCountThatCannotBeReadNamesNoBound() throws Exception {
        look(0);
        gone("gate");
        counts.unreadablePerson();
        runner.answering("journalctl", ended("gate", GIB / 2));

        look(60);

        saysOfTheGate(HelperEndedBy.MEMORY);
    }

    @Test
    void anAnswerBeforeSystemdWroteIsAskedForOnceMore() throws Exception {
        look(0);
        gone("gate");
        counts.person(1);
        look(60);
        assertThat(row()).doesNotContainKey(ROW);
        look(65);
        assertThat(questions()).as("ten seconds have not passed").isEqualTo(1);
        // The person's count did not rise again since the first question, which must not count.
        runner.answering("journalctl", ended("gate", GIB / 2, START.plusSeconds(59)));

        look(120);

        saysOfTheGate(HelperEndedBy.PERSON_MEMORY_LIMIT);
        look(180);
        assertThat(questions()).isEqualTo(2);
    }

    @Test
    void anotherEndIsAskedAboutTwiceAndNeverAgain() throws Exception {
        look(0);
        gone("gate");

        look(60);
        look(120);
        look(180);
        look(240);

        assertThat(row()).doesNotContainKey(ROW);
        assertThat(questions()).isEqualTo(2);
    }

    @Test
    void aJournalThatDoesNotAnswerIsAskedAgain() throws Exception {
        look(0);
        gone("gate");
        runner.failing("journalctl", 1, "");
        look(60);
        look(120);
        look(180);
        runner.answering("journalctl", ended("gate", GIB));

        look(240);

        saysOfTheGate(HelperEndedBy.HELPER_MEMORY_LIMIT);
    }

    @Test
    void aProcessTheHelperOutlivedDoesNotExplainItsEnd() throws Exception {
        // Harm: a gate whose git was ended for memory hours ago, then stopped by somebody, is said
        // to have ended for memory.
        look(0);
        look(3600);
        gone("gate");
        runner.answering("journalctl", ended("gate", GIB, START.plusSeconds(60)));

        look(3660);
        look(3720);

        assertThat(row()).doesNotContainKey(ROW);
    }

    @Test
    void withoutAnEarlierLookAnOldEntryDoesNotExplainALaterEnd() throws Exception {
        // Harm: porelod started again, and a gate that crashed is said to have ended for memory,
        // since its git was ended for memory hours before.
        gone("gate");
        gone("mcp");
        runner.answering(
                "journalctl",
                ended("gate", GIB, START.minusSeconds(7200), START.minusSeconds(60))
                        + ended("mcp", null, START.minusSeconds(60)));

        look(0);
        look(60);

        assertThat(row()).as("one ended long after, one with no end told").doesNotContainKey(ROW);
    }

    @Test
    void aLookAtAnEarlierRunSaysNothingOfThisOne() throws Exception {
        // Harm: a person stops another task for a rise from before this one was started again.
        look(0);
        counts.person(1);
        task.since = "2026-11-14T12:00:00Z";
        gone("gate");
        now = START.plusSeconds(4 * 3600);
        runner.answering("journalctl", ended("gate", GIB / 2));

        watch.look(TASK, task.since);

        saysOfTheGate(HelperEndedBy.MEMORY);
    }

    @Test
    void aListingThatFailsOnceDoesNotForgetTheLooks() throws Exception {
        final RunLimitWatch pass = new RunLimitWatch(context, Duration.ofMinutes(1), line -> {});
        pass.passOnce();
        runtime.state().refusing.put("taskCandidates", "marker");
        pass.passOnce();
        runtime.state().refusing.remove("taskCandidates");
        gone("gate");
        counts.person(1);
        runner.answering("journalctl", ended("gate", GIB / 2, Instant.now()));

        pass.passOnce();

        saysOfTheGate(HelperEndedBy.PERSON_MEMORY_LIMIT);
    }

    @Test
    void aNewWatcherTakesTheReasonOfTheOldOneAway() throws Exception {
        // Harm: a stopped task says that memory ended a clearance that ran until its stop.
        recorded(List.of("watcher"));
        gone("watcher");
        runner.answering("journalctl", ended("watcher", GIB));
        look(0);
        assertThat(row()).containsKey(ROW);

        assertThatThrownBy(() -> ClearanceWiring.startWatcher(context, TASK, List.of("false")))
                .as("one that ends at once")
                .isInstanceOf(IOException.class);

        Files.deleteIfExists(state.resolve("watcher.pid"));
        assertThat(row()).doesNotContainKey(ROW);
    }

    @Test
    void theBuildsTellTheirHelpersEndInWords() throws Exception {
        new TaskBuilds(context.paths().tasks()).reader(TASK, "host-forge", "");
        look(0);
        gone(TaskBuilds.HELPER);
        runner.answering("journalctl", ended(TaskBuilds.HELPER, GIB));

        look(60);

        assertThat(row()).doesNotContainKey(ROW);
        assertThat(row().get("buildProblem"))
                .asString()
                .startsWith(TaskInventory.BUILDS_GONE + ": its memory limit of 1G was reached;");
        assertThat(status()).containsOnlyOnce("its memory limit of 1G was reached");
        assertThat(questions()).isEqualTo(1);
    }

    @Test
    void theDaemonsPassLooksAndAStoppedTaskKeepsTheReasonUntilItsNextStart() throws Exception {
        gone("gate");
        runner.answering("journalctl", ended("gate", GIB));
        new RunLimitWatch(context, Duration.ofMinutes(1), line -> {}).passOnce();
        saysOfTheGate(HelperEndedBy.HELPER_MEMORY_LIMIT);

        task.running = false;
        for (final String name : NAMES) {
            Files.delete(state.resolve(name + ".pid"));
        }
        saysOfTheGate(HelperEndedBy.HELPER_MEMORY_LIMIT);
        assertThat(status()).contains("gate ended: its memory limit of 1G was reached");

        // Its helpers but the resolver and proxy cannot start here; the record stays as it was.
        recorded(List.of());
        org.fuin.porelo.app.LegacyTaskFixture.resolverAndProxy(context, TASK);
        task.image = "porelo-test";
        task.imageId = "sha256:0";
        assertThat(
                        new TaskControl(context.withEnforcement(RulesLoadedAsPrepared::of))
                                .resume(TASK)
                                .outcome())
                .isEqualTo(TaskControl.Outcome.RESUMED);
        recorded(NAMES);

        assertThat(row()).doesNotContainKey(ROW);
    }
}
