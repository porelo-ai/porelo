package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.taskstate.HelperEndings.Bound;
import org.fuin.porelo.contracts.daemon.taskcontrol.HelperEndedBy;
import org.fuin.porelo.contracts.daemon.taskcontrol.HelperName;
import org.fuin.porelo.wire.HelperPid;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm where it is wrong: a person is told that memory ended a helper that runs, that somebody
 * stopped or that ended for something else, or is not told while the task cannot push.
 */
class HelperEndingsTest {

    private static final Instant NOW = Instant.parse("2026-11-14T09:00:00Z");

    @TempDir Path state;

    private void recorded(final String... names) throws IOException {
        final List<TaskHelpers.Helper> helpers = new ArrayList<>();
        for (final String name : names) {
            helpers.add(
                    new TaskHelpers.Helper(name, List.of("marker"), Map.of(), TaskHelpers.BEFORE));
        }
        new TaskHelpers(helpers).writeTo(state);
    }

    /** Its pid file names a process that is not there, as after an end by itself. */
    private void gone(final String helper, final int start) throws IOException {
        Files.writeString(state.resolve(helper + ".pid"), "999999999 " + start);
    }

    private void runs(final String helper) throws IOException {
        HelperPid.record(state.resolve(helper + ".pid"));
    }

    private void endedBy(final Bound bound, final String... names) throws IOException {
        final HelperEndings endings = new HelperEndings(state);
        final Map<String, Bound> by = new java.util.HashMap<>();
        for (final String name : names) {
            by.put(name, bound);
        }
        endings.keep(endings.untold(NOW), by, NOW);
    }

    /** What a new reader answers, as after a restart of porelod. */
    private List<Map<String, Object>> told() {
        return new HelperEndings(state).ended().stream().map(HelperEndings.Ended::asMap).toList();
    }

    private static Map<String, Object> entry(final String name, final String word) {
        return Map.of("name", name, "endedBy", word);
    }

    @Test
    void eachHelperHasTheContractsNameInTheOrderOfTheRecordAndARelayItsHelpers() throws Exception {
        final String[] names = {
            "watcher",
            "relay",
            "vault",
            "builds",
            "builds-1-ab",
            "repository-relay",
            "gate",
            "mcp",
            "egress"
        };
        recorded(names);
        for (final String name : names) {
            gone(name, 1);
        }
        endedBy(Bound.HELPER, names);

        assertThat(told())
                .containsExactly(
                        entry(HelperName.CLEARANCE, HelperEndedBy.HELPER_MEMORY_LIMIT),
                        entry(HelperName.BROKER, HelperEndedBy.HELPER_MEMORY_LIMIT),
                        entry(HelperName.REPOSITORY, HelperEndedBy.HELPER_MEMORY_LIMIT),
                        entry(HelperName.GATE, HelperEndedBy.HELPER_MEMORY_LIMIT),
                        entry(HelperName.MCP, HelperEndedBy.HELPER_MEMORY_LIMIT),
                        entry(HelperName.EGRESS, HelperEndedBy.HELPER_MEMORY_LIMIT));
        assertThat(new HelperEndings(state).builds()).as("the builds tell it").isNotNull();
    }

    @Test
    void eachBoundHasTheContractsWord() {
        assertThat(Bound.values())
                .extracting(Bound::word)
                .containsExactly(
                        HelperEndedBy.HELPER_MEMORY_LIMIT,
                        HelperEndedBy.PERSON_MEMORY_LIMIT,
                        HelperEndedBy.MACHINE_MEMORY,
                        HelperEndedBy.MEMORY);
    }

    @Test
    void anEntryGoesAsSoonAsItsHelperRunsAgain() throws Exception {
        recorded("gate");
        gone("gate", 1);
        endedBy(Bound.MACHINE, "gate");
        assertThat(told()).hasSize(1);

        runs("gate");

        assertThat(told()).as("before any look").isEmpty();
        assertThat(new HelperEndings(state).untold(NOW)).as("it runs").isEmpty();
        gone("gate", 2);
        assertThat(told()).as("another process has an end of its own").isEmpty();
        assertThat(new HelperEndings(state).untold(NOW)).containsOnlyKeys("gate");
    }

    @Test
    void aStopKeepsTheReasonAndIsNoEnd() throws Exception {
        recorded("gate", "vault");
        gone("gate", 1);
        final Process vault = new ProcessBuilder("sleep", "60").start();
        try {
            HelperPid.record(state.resolve("vault.pid"), vault.toHandle());
            endedBy(Bound.PERSON, "gate");

            TaskLifecycle.stopHelpers(state);
            vault.waitFor();
        } finally {
            vault.destroyForcibly();
        }

        assertThat(told()).containsExactly(entry(HelperName.GATE, "person_memory_limit"));
        assertThat(new HelperEndings(state).untold(NOW)).as("nothing to ask").isEmpty();
    }

    @Test
    void aStopWhileTheJournalIsAskedIsNoEnd() throws Exception {
        recorded("gate");
        gone("gate", 1);
        final HelperEndings endings = new HelperEndings(state);
        final Map<String, String> asked = endings.untold(NOW);

        Files.delete(state.resolve("gate.pid"));
        endings.keep(asked, Map.of("gate", Bound.HELPER), NOW);

        assertThat(told()).isEmpty();
    }

    @Test
    void theNextStartForgetsAllAndAHelperThatStaysAwayIsNotToldAgain() throws Exception {
        recorded("gate", "mcp");
        gone("gate", 1);
        gone("mcp", 1);
        endedBy(Bound.HELPER, "gate");

        new HelperEndings(state).forget();

        assertThat(told()).isEmpty();
        assertThat(new HelperEndings(state).untold(NOW.plusSeconds(60)))
                .as("ended in the run before")
                .isEmpty();
    }

    @Test
    void anAnswerThatComesAfterTheNextStartIsNeitherKeptNorShown() throws Exception {
        // Harm: once stopped again, the task says that memory ended a gate that ran until its stop.
        recorded("gate");
        gone("gate", 1);
        final HelperEndings before = new HelperEndings(state);
        final Map<String, String> asked = before.untold(NOW);

        new HelperEndings(state).forget();
        before.keep(asked, Map.of("gate", Bound.HELPER), NOW);

        Files.delete(state.resolve("gate.pid"));
        assertThat(told()).isEmpty();
        assertThat(before.ended()).as("for the one that asked").isEmpty();
    }
}
