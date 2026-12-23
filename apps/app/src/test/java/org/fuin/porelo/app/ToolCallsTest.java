package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.agent.api.ToolEvent;
import org.fuin.porelo.agent.api.ToolEvent.Kind;
import org.fuin.porelo.agent.api.ToolEvent.Phase;
import org.fuin.porelo.app.task.CommandMask;
import org.fuin.porelo.app.task.ToolCalls;
import org.junit.jupiter.api.Test;

/** Tests how a run's tool events become one entry per tool call in a task's record. */
class ToolCallsTest {

    /** A sub-agent named by an item id. */
    private static final String ITEM = "B622"; // not-a-citation

    private static final Instant ARRIVED = Instant.parse("2026-11-11T10:00:05Z");

    private static ToolEvent event(
            final String id,
            final Phase phase,
            final Kind kind,
            final String command,
            final boolean background,
            final String jobId,
            final String at,
            final String name,
            final String parent) {
        return new ToolEvent(
                0, id, phase, "Tool", kind, command, background, jobId, at, name, parent);
    }

    @Test
    void aShellCallWithoutACommandHasAnEmptyOneSoTheRecordCanBeRead() {
        // A reader takes a shell call's command as text and refuses the whole answer without it.
        final ToolCalls calls = calls();
        final ToolCalls unreadableVault = new ToolCalls("porelo-uc_work", CommandMask.whole());
        final var answer = Optional.of(List.of(start("c1", Kind.SHELL, null, null)));
        calls.read(answer, ARRIVED);
        unreadableVault.read(answer, ARRIVED);

        assertThat(calls.entries()).singleElement().extracting("command").isEqualTo("");
        assertThat(unreadableVault.entries())
                .as("no command is nothing to mask")
                .singleElement()
                .extracting("command")
                .isEqualTo("");
    }

    @Test
    void aCallsStartAndEndAreJoinedByItsIdAndItsCommandIsMasked() {
        final ToolCalls calls = calls();
        calls.read(
                Optional.of(
                        List.of(
                                event(
                                        "c1",
                                        Phase.START,
                                        Kind.SHELL,
                                        "deploy --token fake-vault-value",
                                        false,
                                        null,
                                        "2026-11-11T10:00:00Z",
                                        null,
                                        null),
                                event(
                                        "c1",
                                        Phase.END,
                                        Kind.SHELL,
                                        null,
                                        false,
                                        null,
                                        "2026-11-11T10:00:02Z",
                                        null,
                                        null))),
                ARRIVED);

        assertThat(calls.asked()).isEqualTo(ToolCalls.ASKED);
        assertThat(calls.entries())
                .singleElement()
                .satisfies(
                        entry -> {
                            assertThat(entry)
                                    .containsEntry("task", "porelo-uc_work")
                                    .containsEntry("tool", "Tool")
                                    .containsEntry("kind", "shell")
                                    .containsEntry("start", "2026-11-11T10:00:00Z")
                                    .containsEntry("end", "2026-11-11T10:00:02Z")
                                    .containsEntry("background", false);
                            assertThat(entry.get("command"))
                                    .as("the vault's value never stored")
                                    .isEqualTo("deploy --token ***");
                            assertThat(entry.get("subAgent")).as("outside any sub-agent").isNull();
                        });
    }

    @Test
    void aBackgroundCallEndsWhenItsJobEndsJoinedByTheJobsId() {
        final ToolCalls calls = calls();
        calls.read(
                Optional.of(
                        List.of(
                                event(
                                        "c2",
                                        Phase.START,
                                        Kind.SHELL,
                                        "sleep 60",
                                        true,
                                        "job7",
                                        null,
                                        null,
                                        null),
                                // The call returned at once; that is not its end.
                                event(
                                        "c2",
                                        Phase.END,
                                        Kind.SHELL,
                                        null,
                                        false,
                                        null,
                                        null,
                                        null,
                                        null))),
                ARRIVED);
        calls.read(
                Optional.of(
                        List.of(
                                event(
                                        "c9",
                                        Phase.END,
                                        Kind.SHELL,
                                        null,
                                        true,
                                        "job7",
                                        "2026-11-11T10:01:00Z",
                                        null,
                                        null))),
                ARRIVED.plusSeconds(60));

        assertThat(calls.entries())
                .singleElement()
                .satisfies(
                        entry ->
                                assertThat(entry)
                                        .as("its start stamped on arrival, its end the job's")
                                        .containsEntry("start", ARRIVED.toString())
                                        .containsEntry("end", "2026-11-11T10:01:00Z")
                                        .containsEntry("background", true));
    }

    @Test
    void aCallUnderANamedSubAgentCarriesItsNameThroughNestedOnes() {
        final ToolCalls calls = calls();
        calls.read(
                Optional.of(
                        List.of(
                                event(
                                        "s1",
                                        Phase.START,
                                        Kind.SUB_AGENT,
                                        null,
                                        false,
                                        null,
                                        null,
                                        ITEM,
                                        null),
                                event(
                                        "s2",
                                        Phase.START,
                                        Kind.SUB_AGENT,
                                        null,
                                        false,
                                        null,
                                        null,
                                        "helper",
                                        "s1"),
                                event(
                                        "c3",
                                        Phase.START,
                                        Kind.SHELL,
                                        "mvn test",
                                        false,
                                        null,
                                        null,
                                        null,
                                        "s2"),
                                event(
                                        "c4",
                                        Phase.START,
                                        Kind.READ,
                                        "not kept",
                                        false,
                                        null,
                                        null,
                                        null,
                                        null))),
                ARRIVED);

        final List<Map<String, Object>> entries = calls.entries();
        assertThat(entries).hasSize(4);
        assertThat(entries.get(2))
                .as("the shell call ran under the nearest named sub-agent")
                .containsEntry("kind", "shell")
                .containsEntry("subAgent", "helper");
        assertThat(entries.get(0))
                .containsEntry("kind", "sub-agent")
                .containsEntry("subAgent", ITEM);
        assertThat(entries.get(1))
                .containsEntry("kind", "sub-agent")
                .containsEntry("subAgent", "helper");
        assertThat(entries.get(3).get("subAgent")).as("outside any sub-agent").isNull();
        assertThat(entries.get(3).get("command")).as("only a shell call keeps one").isNull();
        assertThat(entries.get(2).get("end")).as("a call the run never ended").isNull();
    }

    @Test
    void anAgentThatCannotSayIsRecordedSoAndNeverAsNoToolRan() {
        final ToolCalls calls = calls();
        assertThat(calls.asked()).as("nothing read yet").isEqualTo(ToolCalls.DID_NOT_ASK);
        calls.read(Optional.empty(), ARRIVED);
        assertThat(calls.asked()).isEqualTo(ToolCalls.CANNOT_SAY);
        assertThat(calls.entries()).isEmpty();
    }

    private static ToolEvent ended(final String id, final String at, final Long durationMs) {
        return new ToolEvent(
                0,
                id,
                Phase.END,
                "Tool",
                Kind.SHELL,
                null,
                false,
                null,
                at,
                null,
                null,
                durationMs);
    }

    @Test
    void aBurstOfLinesReadTogetherSpansTheCallsTrueTimeByItsDuration() {
        // Both lines arrive in one read: by arrival alone the call took no time at all.
        final ToolCalls calls = calls();
        calls.read(
                Optional.of(
                        List.of(
                                event(
                                        "c5",
                                        Phase.START,
                                        Kind.SHELL,
                                        "make",
                                        false,
                                        null,
                                        null,
                                        null,
                                        null),
                                ended("c5", null, 4_250L))),
                ARRIVED);

        assertThat(calls.entries())
                .singleElement()
                .satisfies(
                        entry ->
                                assertThat(entry)
                                        .containsEntry(
                                                "start", ARRIVED.minusMillis(4_250).toString())
                                        .containsEntry("startFrom", "duration")
                                        .containsEntry("end", ARRIVED.toString())
                                        .containsEntry("endFrom", "arrival"));
    }

    @Test
    void anEndWithoutItsTimeIsTheStartsStreamTimeAndTheDuration() {
        final ToolCalls calls = calls();
        calls.read(
                Optional.of(
                        List.of(
                                event(
                                        "c6",
                                        Phase.START,
                                        Kind.SHELL,
                                        "make",
                                        false,
                                        null,
                                        "2026-11-11T09:00:00Z",
                                        null,
                                        null),
                                ended("c6", null, 1_500L))),
                ARRIVED);
        calls.read(
                Optional.of(
                        List.of(
                                event(
                                        "c7",
                                        Phase.START,
                                        Kind.SHELL,
                                        "make",
                                        false,
                                        null,
                                        null,
                                        null,
                                        null))),
                ARRIVED);
        calls.read(
                Optional.of(List.of(ended("c7", "2026-11-11T10:00:09Z", 2_000L))),
                ARRIVED.plusSeconds(30));

        final List<Map<String, Object>> entries = calls.entries();
        assertThat(entries.get(0))
                .containsEntry("start", "2026-11-11T09:00:00Z")
                .containsEntry("startFrom", "stream")
                .containsEntry("end", "2026-11-11T09:00:01.500Z")
                .containsEntry("endFrom", "duration");
        assertThat(entries.get(1))
                .as("the stream's end, and the start it took the duration back from")
                .containsEntry("start", "2026-11-11T10:00:07Z")
                .containsEntry("startFrom", "duration")
                .containsEntry("end", "2026-11-11T10:00:09Z")
                .containsEntry("endFrom", "stream");
    }

    private static Map<String, Object> only(final ToolCalls calls, final List<ToolEvent> events) {
        calls.read(Optional.of(events), ARRIVED);
        return calls.entries().getFirst();
    }

    @Test
    void aJobNamedOnASecondStartEndsItsCallWhenTheJobEnds() {

        // An agent names a background job only in a later line, for a call it already started; the
        // call's own early result must not end it, the job's end must.
        final Map<String, Object> entry =
                only(
                        calls(),
                        List.of(
                                event(
                                        "c1",
                                        Phase.START,
                                        Kind.SHELL,
                                        "make",
                                        false,
                                        null,
                                        "2026-11-11T10:00:00Z",
                                        null,
                                        null),
                                event(
                                        "c1",
                                        Phase.START,
                                        Kind.SHELL,
                                        null,
                                        true,
                                        "j1",
                                        "2026-11-11T10:00:01Z",
                                        null,
                                        null),
                                event(
                                        "c1",
                                        Phase.END,
                                        Kind.SHELL,
                                        null,
                                        false,
                                        null,
                                        "2026-11-11T10:00:02Z",
                                        null,
                                        null),
                                event(
                                        "j1-end",
                                        Phase.END,
                                        Kind.SHELL,
                                        null,
                                        true,
                                        "j1",
                                        "2026-11-11T10:00:30Z",
                                        null,
                                        null)));

        assertThat(entry)
                .as("the call ran in the background and ended with its job")
                .containsEntry("background", true)
                .containsEntry("start", "2026-11-11T10:00:00Z")
                .containsEntry("end", "2026-11-11T10:00:30Z");
    }

    @Test
    void aCallMovedPastItsTimeoutEndsWhenItsJobEnds() {

        // A foreground call moved to a job after its result came back early: the job's end is
        // the real one.
        final Map<String, Object> entry =
                only(
                        calls(),
                        List.of(
                                event(
                                        "c1",
                                        Phase.START,
                                        Kind.SHELL,
                                        "make",
                                        false,
                                        null,
                                        "2026-11-11T10:00:00Z",
                                        null,
                                        null),
                                event(
                                        "c1",
                                        Phase.END,
                                        Kind.SHELL,
                                        null,
                                        false,
                                        null,
                                        "2026-11-11T10:00:02Z",
                                        null,
                                        null),
                                event(
                                        "c1",
                                        Phase.START,
                                        Kind.SHELL,
                                        null,
                                        false,
                                        "j1",
                                        "2026-11-11T10:00:03Z",
                                        null,
                                        null),
                                event(
                                        "j1-end",
                                        Phase.END,
                                        Kind.SHELL,
                                        null,
                                        true,
                                        "j1",
                                        "2026-11-11T10:00:40Z",
                                        null,
                                        null)));

        assertThat(entry)
                .containsEntry("background", true)
                .containsEntry("end", "2026-11-11T10:00:40Z");
    }

    private static ToolEvent shell(
            final String id,
            final Phase phase,
            final boolean background,
            final String jobId,
            final String at) {
        return event(id, phase, Kind.SHELL, "make", background, jobId, at, null, null);
    }

    @Test
    void aCallMovedToAJobHasNoEndWhileItsJobRuns() {

        // Its early return is not its end: a run that ends before the job leaves it open.
        final Map<String, Object> entry =
                only(
                        calls(),
                        List.of(
                                shell("c1", Phase.START, false, null, "2026-11-11T10:00:00Z"),
                                shell("c1", Phase.END, false, null, "2026-11-11T10:00:02Z"),
                                shell("c1", Phase.START, false, "j1", "2026-11-11T10:00:03Z")));

        assertThat(entry).containsEntry("background", true).containsEntry("end", null);
    }

    @Test
    void aCallMovedToAJobIsNotEndedByItsLateReturn() {

        // The early return may come after the line that names the job.
        final Map<String, Object> entry =
                only(
                        calls(),
                        List.of(
                                shell("c1", Phase.START, false, null, "2026-11-11T10:00:00Z"),
                                shell("c1", Phase.START, false, "j1", "2026-11-11T10:00:01Z"),
                                shell("c1", Phase.END, false, null, "2026-11-11T10:00:02Z")));

        assertThat(entry).containsEntry("end", null);
    }

    @Test
    void aJobIdUsedAgainEndsTheCallThatTookItLast() {

        final ToolCalls calls = calls();
        calls.read(
                Optional.of(
                        List.of(
                                shell("c1", Phase.START, true, "j1", "2026-11-11T10:00:00Z"),
                                shell("j1-end", Phase.END, true, "j1", "2026-11-11T10:00:10Z"),
                                shell("c2", Phase.START, true, "j1", "2026-11-11T10:00:20Z"),
                                shell("j1-end", Phase.END, true, "j1", "2026-11-11T10:00:30Z"))),
                ARRIVED);

        assertThat(calls.entries())
                .extracting(entry -> entry.get("end"))
                .containsExactly("2026-11-11T10:00:10Z", "2026-11-11T10:00:30Z");
    }

    @Test
    void aForegroundCallsFirstEndIsItsEnd() {

        final Map<String, Object> entry =
                only(
                        calls(),
                        List.of(
                                shell("c1", Phase.START, false, null, "2026-11-11T10:00:00Z"),
                                shell("c1", Phase.END, false, null, "2026-11-11T10:00:10Z"),
                                shell("c1", Phase.END, false, null, "2026-11-11T10:00:20Z")));

        assertThat(entry).containsEntry("end", "2026-11-11T10:00:10Z");
    }

    @Test
    void aJobsFirstEndIsItsCallsEndAndARepeatedOneChangesNothing() {

        // Oh My Pi repeats a finished sub-agent's end on every later progress line.
        final Map<String, Object> entry =
                only(
                        calls(),
                        List.of(
                                event(
                                        "c1",
                                        Phase.START,
                                        Kind.SHELL,
                                        "task",
                                        true,
                                        "j1",
                                        "2026-11-11T10:00:00Z",
                                        null,
                                        null),
                                event(
                                        "c1",
                                        Phase.END,
                                        Kind.SHELL,
                                        null,
                                        true,
                                        "j1",
                                        "2026-11-11T10:00:30Z",
                                        null,
                                        null),
                                event(
                                        "c1",
                                        Phase.END,
                                        Kind.SHELL,
                                        null,
                                        true,
                                        "j1",
                                        "2026-11-11T10:00:45Z",
                                        null,
                                        null),
                                event(
                                        "c1",
                                        Phase.END,
                                        Kind.SHELL,
                                        null,
                                        true,
                                        "j1",
                                        "2026-11-11T10:01:00Z",
                                        null,
                                        null)));

        assertThat(entry)
                .as("a repeat moves no end later")
                .containsEntry("end", "2026-11-11T10:00:30Z");
    }

    /** The calls of a run of a task. */
    private static ToolCalls calls() {
        return new ToolCalls("porelo-uc_work", new CommandMask(List.of("fake-vault-value")));
    }

    private static ToolEvent start(
            final String id, final Kind kind, final String name, final String parent) {
        return new ToolEvent(
                0, id, Phase.START, "Tool", kind, null, false, null, null, name, parent);
    }

    private static ToolEvent end(final String id, final Kind kind) {
        return new ToolEvent(0, id, Phase.END, "Tool", kind, null, false, null, null);
    }

    private static Map<String, Object> byId(
            final List<Map<String, Object>> entries, final String id) {
        return entries.stream()
                .filter(entry -> id.equals(entry.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no entry " + id + " in " + entries));
    }

    @Test
    void aSubAgentNameWithAHyphenIsCarried() {
        final ToolCalls calls = calls();
        calls.read(
                Optional.of(
                        List.of(
                                start("s1", Kind.SUB_AGENT, "ITEM-1", null),
                                start("c2", Kind.SHELL, null, "s1"))),
                ARRIVED);

        assertThat(calls.entries().get(1).get("subAgent"))
                .as("an item id with a hyphen names an item")
                .isEqualTo("ITEM-1");
    }

    @Test
    void aSubAgentNamedByATrackersReferenceCarriesIt() {
        final String reference = "porelo-ai/porelo#270"; // not-a-citation
        final ToolCalls calls = calls();
        calls.read(
                Optional.of(
                        List.of(
                                start("s1", Kind.SUB_AGENT, reference, null),
                                start("c2", Kind.SHELL, null, "s1"),
                                start("s3", Kind.SUB_AGENT, "ITEM-1", null))),
                ARRIVED);

        final List<Map<String, Object>> entries = calls.entries();
        assertThat(byId(entries, "s1"))
                .as("a sub-agent named by an item of the work as its source names it")
                .containsEntry("subAgent", reference);
        assertThat(byId(entries, "c2"))
                .as("and a call under it")
                .containsEntry("subAgent", reference);
        assertThat(byId(entries, "s3"))
                .as("the work's other item")
                .containsEntry("subAgent", "ITEM-1");
    }

    @Test
    void aSubAgentCarriesItsOwnItemAndEachCallNamesItsIdAndTheSubAgentItRanUnder() {
        final ToolCalls calls = calls(); // not-a-citation
        calls.read(
                Optional.of(
                        List.of(
                                start("s1", Kind.SUB_AGENT, "B1", null), // not-a-citation
                                start("c2", Kind.SHELL, null, "s1"))),
                ARRIVED);

        final List<Map<String, Object>> entries = calls.entries();
        assertThat(entries.get(0))
                .as("the sub-agent's own span names the item it is named by")
                .containsEntry("id", "s1")
                .containsEntry("parent", null)
                .containsEntry("subAgent", "B1"); // not-a-citation
        assertThat(entries.get(1))
                .as("a call names the sub-agent call it ran under")
                .containsEntry("id", "c2")
                .containsEntry("parent", "s1")
                .containsEntry("subAgent", "B1"); // not-a-citation
    }

    @Test
    void aSubAgentCarriesItsNameAndTheCallsUnderItCarryItToo() {
        final ToolCalls calls = calls();
        calls.read(
                Optional.of(
                        List.of(
                                start("s1", Kind.SUB_AGENT, "B9", null),
                                start("c2", Kind.SHELL, null, "s1"))),
                ARRIVED);

        final List<Map<String, Object>> entries = calls.entries();
        assertThat(entries.get(0).get("subAgent")).isEqualTo("B9");
        assertThat(entries.get(1).get("subAgent")).as("and the calls under it").isEqualTo("B9");
    }

    @Test
    void aParentIsKeptOnlyWhenItNamesAnOpenSubAgentCallStartedBefore() {
        final ToolCalls calls = calls(); // not-a-citation
        calls.read(
                Optional.of(
                        List.of(
                                start("s1", Kind.SUB_AGENT, "B1", null), // not-a-citation
                                start("c0", Kind.SHELL, null, null),
                                start("c2", Kind.SHELL, null, "nobody"),
                                start("c3", Kind.SHELL, null, "c0"),
                                start("c5", Kind.SUB_AGENT, "helper", "c5"),
                                end("s1", Kind.SUB_AGENT),
                                start("c4", Kind.SHELL, null, "s1"),
                                start("c6", Kind.SHELL, null, "c7"),
                                start("c7", Kind.SUB_AGENT, "B1", null))), // not-a-citation
                ARRIVED);

        final List<Map<String, Object>> entries = calls.entries();
        for (final String id : List.of("c2", "c3", "c4", "c6")) {
            assertThat(byId(entries, id))
                    .as("%s names no started, open sub-agent call but itself as its parent", id)
                    .containsEntry("parent", null)
                    .containsEntry("subAgent", null);
        }
    }

    @Test
    void aSubAgentsTokensAreTakenFromItsFirstEndAndACallWithoutThemHasNone() {
        final ToolCalls calls = calls();
        calls.read(
                Optional.of(
                        List.of(
                                start("s1", Kind.SUB_AGENT, "helper", null),
                                usageEnd("s1", "sub-agent", Map.of("input", 100L, "output", 20L)),
                                usageEnd("s1", "sub-agent", Map.of("input", 999L)),
                                start("s2", Kind.SUB_AGENT, "other", null),
                                end("s2", Kind.SUB_AGENT),
                                start("c3", Kind.SHELL, null, null),
                                usageEnd("c3", "shell", Map.of("input", 5L)))),
                ARRIVED);

        final List<Map<String, Object>> entries = calls.entries();
        final Map<String, Object> tokens = new java.util.LinkedHashMap<>();
        tokens.put("input", 100L);
        tokens.put("cacheRead", null);
        tokens.put("cacheWrite", null);
        tokens.put("output", 20L);
        tokens.put("reasoning", null);
        assertThat(byId(entries, "s1"))
                .as("the sub-agent's tokens as its first end gave them, a repeat not added")
                .containsEntry("tokens", tokens);
        assertThat(byId(entries, "s2"))
                .as("a sub-agent whose agent gave no tokens has none, never zero")
                .containsEntry("tokens", null);
        assertThat(byId(entries, "c3"))
                .as("only a sub-agent's own tokens are counted")
                .containsEntry("tokens", null);
    }

    private static ToolEvent usageEnd(
            final String id, final String kind, final Map<String, ?> usage) {
        return new ToolEvent(
                0,
                id,
                Phase.END,
                "Tool",
                Kind.of(kind),
                null,
                false,
                null,
                null,
                null,
                null,
                null,
                new ToolEvent.Usage(
                        count(usage, "input"),
                        count(usage, "cacheRead"),
                        count(usage, "cacheWrite"),
                        count(usage, "output"),
                        count(usage, "reasoning")));
    }

    private static Long count(final Map<String, ?> usage, final String kind) {
        return usage.get(kind) instanceof Number number ? number.longValue() : null;
    }

    @Test
    void anEndBeforeItsStartIsHeldAtTheStart() {
        final Map<String, Object> entry =
                only(
                        calls(),
                        List.of(
                                event(
                                        "c1",
                                        Phase.START,
                                        Kind.SHELL,
                                        "make",
                                        false,
                                        null,
                                        "2026-11-11T10:00:05Z",
                                        null,
                                        null),
                                ended("c1", "2026-11-11T10:00:01Z", null)));

        assertThat(entry)
                .as("a call never ends before it starts")
                .containsEntry("start", "2026-11-11T10:00:05Z")
                .containsEntry("end", "2026-11-11T10:00:05Z");
    }

    @Test
    void aDurationThatWouldEndACallAfterItsEndWasReadFallsBackToTheArrival() {
        final ToolCalls calls = calls();
        calls.read(
                Optional.of(
                        List.of(
                                event(
                                        "c1",
                                        Phase.START,
                                        Kind.SHELL,
                                        "make",
                                        false,
                                        null,
                                        "2026-11-11T10:00:00Z",
                                        null,
                                        null),
                                ended("c1", null, Long.MAX_VALUE))),
                ARRIVED);

        final List<Map<String, Object>> entries = calls.entries();
        assertThat(entries.get(0))
                .as("an end later than the line that gave it is the line's arrival")
                .containsEntry("end", ARRIVED.toString())
                .containsEntry("endFrom", "arrival");
    }

    @Test
    void anIdOrParentThatIsNoShortPrintableTextIsNotKept() {
        final ToolCalls calls = calls();
        calls.read(
                Optional.of(
                        List.of(
                                start("c\u001b[1m", Kind.SHELL, null, null),
                                start("x".repeat(129), Kind.SHELL, null, null),
                                start("s1", Kind.SUB_AGENT, "helper", null),
                                start("c2", Kind.SHELL, null, "s1\n"),
                                new ToolEvent(
                                        0,
                                        "c3",
                                        Phase.START,
                                        "Bash\nforged",
                                        Kind.SHELL,
                                        null,
                                        false,
                                        null,
                                        null))),
                ARRIVED);

        final List<Map<String, Object>> entries = calls.entries();
        assertThat(entries)
                .as("a call whose id is no short printable text is no call")
                .extracting(entry -> entry.get("id"))
                .containsExactly("s1", "c2", "c3");
        assertThat(byId(entries, "c2"))
                .as("a parent that is no short printable text is dropped")
                .containsEntry("parent", null);
        assertThat(byId(entries, "c3"))
                .as("a tool's name that is no short printable text is not kept")
                .containsEntry("tool", "");
    }

    @Test
    void aRunKeepsEveryCallHoweverManyItMakes() {
        final ToolCalls calls = calls();
        final List<ToolEvent> events = new java.util.ArrayList<>();
        for (int i = 0; i <= 10_000; i++) {
            events.add(start("c" + i, Kind.READ, null, null));
        }
        calls.read(Optional.of(events), ARRIVED);

        assertThat(calls.entries())
                .as("a long run's calls are all kept, its last one too")
                .hasSize(10_001)
                .last()
                .satisfies(entry -> assertThat(entry).containsEntry("id", "c10000"));
    }
}
