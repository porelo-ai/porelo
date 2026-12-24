package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;

/**
 * Harm where it is wrong: a person gives a helper's machine more memory while the helper ended for
 * another reason, or looks for that other reason where memory ran out.
 */
class HelperMemoryTest {

    private static final String TASK = "porelo-uc-shell";

    private static final Set<String> BOTH = Set.of("mcp", "builds");

    private static String started(final String description, final String invocation) {
        return Json.write(
                Map.of(
                        "MESSAGE_ID",
                        HelperMemory.STARTED,
                        "USER_INVOCATION_ID",
                        invocation,
                        "MESSAGE",
                        "Started run-p1-i2.scope - " + description + "."));
    }

    private static String ended(final String invocation) {
        return Json.write(
                Map.of(
                        "MESSAGE_ID",
                        HelperMemory.ENDED,
                        "USER_INVOCATION_ID",
                        invocation,
                        "MESSAGE",
                        "words that another systemd may write otherwise"));
    }

    private static Set<String> among(final String... entries) {
        return HelperMemory.among(String.join("\n", entries), TASK, BOTH).keySet();
    }

    @Test
    void onlyTheNewestStartOfAHelperCounts() {
        final String first = started("porelo porelo-uc-shell mcp", "a");
        final String second = started("porelo porelo-uc-shell mcp", "b");

        assertThat(among(first, ended("a"), second)).as("an end of an earlier start").isEmpty();
        assertThat(among(first, second, ended("b"))).containsExactly("mcp");
    }

    @Test
    void anotherTasksHelperIsNotTakenForThisOnes() {
        assertThat(
                        among(
                                started("porelo porelo-uc-shell mcp", "a"),
                                started("porelo porelo-uc-shell-2 mcp", "b"),
                                started("porelo porelo-uc-shell mcp builds", "c"),
                                started("another porelo porelo-uc-shell mcp", "d"),
                                ended("b"),
                                ended("c"),
                                ended("d")))
                .isEmpty();
    }

    @Test
    void aLineThatDoesNotReadCostsOnlyItself() {
        assertThat(
                        among(
                                "{\"MESSAGE_ID\":",
                                started("porelo porelo-uc-shell builds", "a"),
                                "{\"MESSAGE_ID\":\"" + HelperMemory.STARTED + "\",\"MESSAGE\":[1]}",
                                "[]",
                                ended("a")))
                .containsExactly("builds");
    }

    @Test
    void aJournalThatCannotBeAskedNamesNothing() {
        final String since = "2026-09-07T10:00:00Z";

        assertThat(
                        HelperMemory.ended(
                                new FakeCommandRunner().missing("journalctl"), TASK, since, BOTH))
                .as("no journalctl")
                .isEmpty();
        assertThat(
                        HelperMemory.ended(
                                new FakeCommandRunner().timingOut("journalctl"), TASK, since, BOTH))
                .as("no answer in time")
                .isEmpty();
        assertThat(HelperMemory.ended(new FakeCommandRunner(), TASK, "", BOTH))
                .as("no start is known")
                .isEmpty();
    }

    @Test
    void theBoundIsSaidWithoutBeingBlamed() {
        assertThat(HelperMemory.said(List.of("MemoryMax=1G", "TasksMax=256")))
                .isEqualTo(
                        "; the kernel ended a process of this helper because memory ran out"
                                + " (it may use 1G)");
        assertThat(HelperMemory.said(List.of())).endsWith("because memory ran out");
    }
}
