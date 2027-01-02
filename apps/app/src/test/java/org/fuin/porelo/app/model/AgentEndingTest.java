package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.fuin.porelo.agent.api.AgentEnd;
import org.fuin.porelo.runtime.container.AgentExit;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link AgentEnding}: a task whose agent ended says so, with the error and whose it was.
 */
class AgentEndingTest {

    private static final Instant NOW = Instant.parse("2026-10-03T13:30:00Z");

    @Test
    void anAgentThatEndedWithAProvidersRefusalIsSaidSoWithTheTextAndWhatWasLeftUnpushed(
            @TempDir Path dir) throws IOException {

        // The provider answered 402 and the agent ended; the task said 'idle', then 'working', and
        // nothing pointed the person at what had happened, nor at the report it had written and
        // never pushed.
        final Path log =
                Files.writeString(
                        dir.resolve("task.log"),
                        "{\"type\":\"start\"}\n{\"type\":\"agent_end\",\"error\":\"402 more credits\"}\n\n");
        Files.setLastModifiedTime(log, FileTime.from(NOW.minusSeconds(120)));
        final FakeCommandRunner runner = new FakeCommandRunner().answering("git status", "1 0");
        final AgentEnding ending =
                new AgentEnding(
                        new org.fuin.porelo.runtime.Podman(runner),
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        (agent, lines) ->
                                lines.stream().anyMatch(line -> line.contains("agent_end"))
                                        ? new AgentEnd(
                                                false, "402 more credits", AgentEnd.PROVIDER, 402)
                                        : null);

        final AgentEnding.Ended ended =
                ending.about("porelo-default-contracts", true, "example", dir);

        assertThat(ended).isNotNull();
        assertThat(ended.finished()).isFalse();
        assertThat(ended.error()).isEqualTo("402 more credits");
        assertThat(ended.source()).isEqualTo("provider");
        assertThat(ended.status()).isEqualTo(402);
        assertThat(ended.unpushed()).isEqualTo(1);
        assertThat(ended.at()).isEqualTo(NOW.minusSeconds(120).toString());
    }

    @Test
    void aLogStillGrowingIsNotAskedAndAnUnchangedOneIsNotAskedTwice(@TempDir Path dir)
            throws IOException {

        // Asked on every pass, every running task would start every agent twice a second.
        final Path log = Files.writeString(dir.resolve("task.log"), "{\"type\":\"agent_end\"}\n");
        final AtomicInteger asked = new AtomicInteger();
        final AgentEnding ending =
                new AgentEnding(
                        new org.fuin.porelo.runtime.Podman(
                                new FakeCommandRunner().answering("git status", "0 0")),
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        (agent, lines) -> {
                            asked.incrementAndGet();
                            return new AgentEnd(true, "", AgentEnd.AGENT, null);
                        });

        Files.setLastModifiedTime(log, FileTime.from(NOW.minusSeconds(2)));
        assertThat(ending.about("porelo-p-t", true, "example", dir))
                .as("still being written")
                .isNull();
        assertThat(asked).hasValue(0);

        Files.setLastModifiedTime(log, FileTime.from(NOW.minusSeconds(60)));
        assertThat(ending.about("porelo-p-t", true, "example", dir)).isNotNull();
        assertThat(ending.about("porelo-p-t", true, "example", dir)).isNotNull();
        assertThat(asked).hasValue(1);
    }

    @Test
    void aWatchAsksTheAgentOncePerQuietLogAndNeitherTheWorkspaceNorAGrowingOne(@TempDir Path dir)
            throws IOException {
        final Path log = Files.writeString(dir.resolve("task.log"), "{\"type\":\"agent_end\"}\n");
        final AtomicInteger asked = new AtomicInteger();
        final FakeCommandRunner runner = new FakeCommandRunner();
        final AgentEnding ending =
                new AgentEnding(
                        new org.fuin.porelo.runtime.Podman(runner),
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        (agent, lines) -> {
                            asked.incrementAndGet();
                            return new AgentEnd(true, "", AgentEnd.AGENT, null);
                        });

        Files.setLastModifiedTime(log, FileTime.from(NOW.minusSeconds(2)));
        assertThat(ending.hasEnded("porelo-p-t", "example", dir)).as("still written").isFalse();
        assertThat(asked).hasValue(0);

        Files.setLastModifiedTime(log, FileTime.from(NOW.minusSeconds(60)));
        for (int look = 0; look < 200; look++) {
            assertThat(ending.hasEnded("porelo-p-t", "example", dir)).isTrue();
        }
        assertThat(asked).hasValue(1);
        assertThat(ending.hasEnded("porelo-p-t", null, dir)).as("a shell").isFalse();
        assertThat(runner.invocations()).as("the workspace is not asked").isEmpty();
    }

    @Test
    void anAgentThatKeepsPausingItsLogIsAskedAboutOnceAMinute(@TempDir Path dir)
            throws IOException {
        // A line every eleven seconds had every installed agent started as often.
        final Path log = dir.resolve("task.log");
        final AtomicInteger asked = new AtomicInteger();
        final java.util.concurrent.atomic.AtomicReference<Instant> now =
                new java.util.concurrent.atomic.AtomicReference<>(NOW);
        final AgentEnding ending =
                new AgentEnding(
                        new org.fuin.porelo.runtime.Podman(new FakeCommandRunner()),
                        new Clock() {
                            @Override
                            public java.time.ZoneId getZone() {
                                return ZoneOffset.UTC;
                            }

                            @Override
                            public Clock withZone(final java.time.ZoneId zone) {
                                return this;
                            }

                            @Override
                            public Instant instant() {
                                return now.get();
                            }
                        },
                        (agent, lines) -> {
                            asked.incrementAndGet();
                            return lines.getFirst().equals("end")
                                    ? new AgentEnd(true, "", AgentEnd.AGENT, null)
                                    : null;
                        });
        for (int pause = 0; pause < 60; pause++) {
            Files.writeString(log, "x\n".repeat(pause + 1));
            Files.setLastModifiedTime(log, FileTime.from(now.get()));
            now.set(now.get().plusSeconds(11));
            assertThat(ending.hasEnded("porelo-p-t", "example", dir)).isFalse();
        }
        assertThat(asked.get()).as("in eleven minutes").isBetween(9, 11);

        Files.writeString(log, "end\n");
        Files.setLastModifiedTime(log, FileTime.from(now.get()));
        now.set(now.get().plusSeconds(61));
        assertThat(ending.hasEnded("porelo-p-t", "example", dir)).as("a real end").isTrue();
    }

    @Test
    void anEndLineThatCarriesTheWholeRunIsStillOfferedWhole(@TempDir Path dir) throws IOException {

        // An agent's end event can hold every message of its run, the output of every tool it ran
        // included: a run that read a few files writes an end line past 64 KiB.
        final String run = "x".repeat(300 * 1024);
        final String end = "{\"type\":\"agent_end\",\"messages\":[\"" + run + "\"]}";
        final Path log =
                Files.writeString(dir.resolve("task.log"), "{\"type\":\"start\"}\n" + end + "\n");
        Files.setLastModifiedTime(log, FileTime.from(NOW.minusSeconds(120)));
        final AgentEnding ending =
                new AgentEnding(
                        new org.fuin.porelo.runtime.Podman(
                                new FakeCommandRunner().answering("git status", "0 0")),
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        (agent, lines) ->
                                lines.contains(end)
                                        ? new AgentEnd(
                                                false, "402 more credits", AgentEnd.PROVIDER, 402)
                                        : null);

        assertThat(ending.about("porelo-p-t", true, "example", dir))
                .as("the end line, whole, is offered to the agent")
                .isNotNull();
    }

    @Test
    void aTaskWithoutALogOrAnAgentThatSaysNothingHasNoEnd(@TempDir Path dir) throws IOException {
        final AgentEnding ending =
                new AgentEnding(
                        new org.fuin.porelo.runtime.Podman(new FakeCommandRunner()),
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        (agent, lines) -> null);
        assertThat(ending.about("porelo-p-t", true, "example", dir)).isNull();

        final Path log = Files.writeString(dir.resolve("task.log"), "working\n");
        Files.setLastModifiedTime(log, FileTime.from(NOW.minusSeconds(60)));
        assertThat(ending.about("porelo-p-t", true, "example", dir)).isNull();
        assertThat(ending.about("porelo-p-t", true, null, dir)).isNull();
    }

    @Test
    void aTaskWhoseContainerStoppedWhenItsAgentEndedStillSaysHowAndWhatItLeftUnpushed(
            @TempDir Path dir) throws IOException {

        // Measured with a second agent on the VM: its container stopped with its run, and the task
        // said only 'dead'.
        final Path log = Files.writeString(dir.resolve("task.log"), "{\"type\":\"agent_end\"}\n");
        Files.setLastModifiedTime(log, FileTime.from(NOW.minusSeconds(120)));
        UnhandedWork.note(dir, UnhandedWork.census("2 1"));
        final AgentEnding ending =
                new AgentEnding(
                        new org.fuin.porelo.runtime.Podman(new FakeCommandRunner()),
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        (agent, lines) ->
                                new AgentEnd(
                                        false,
                                        "401 Missing Authentication header",
                                        AgentEnd.PROVIDER,
                                        401));

        final AgentEnding.Ended ended = ending.about("porelo-refused-talk", false, "example", dir);

        assertThat(ended).isNotNull();
        assertThat(ended.status()).isEqualTo(401);
        assertThat(ended.unpushed()).as("as recorded when it stopped").isEqualTo(3);
    }

    /** Where the stub agent of these tests declares its last message. */
    private static final org.fuin.porelo.agent.api.Waiting.LastMessage RESULT =
            new org.fuin.porelo.agent.api.Waiting.LastMessage(
                    java.util.Map.of("type", "result"), "result");

    /** A quiet log of an unattended run that said {@code said} last and then ended. */
    private static void ranAndSaid(Path dir, String said) throws IOException {
        final Path log =
                Files.writeString(
                        dir.resolve("task.log"),
                        "{\"type\":\"start\"}\n"
                                + org.fuin.porelo.contracts.base.Json.write(
                                        java.util.Map.of("type", "result", "result", "earlier"))
                                + "\n"
                                + org.fuin.porelo.contracts.base.Json.write(
                                        java.util.Map.of("type", "result", "result", said))
                                + "\n{\"type\":\"agent_end\"}\n");
        Files.setLastModifiedTime(log, FileTime.from(NOW.minusSeconds(120)));
    }

    private static AgentEnding declaring(
            java.util.function.Function<
                            String,
                            org.fuin.porelo.agent.api.Waiting.@org.jspecify.annotations.Nullable
                            LastMessage>
                    declared) {
        return new AgentEnding(
                new org.fuin.porelo.runtime.Podman(
                        new FakeCommandRunner().answering("git status", "0 0")),
                Clock.fixed(NOW, ZoneOffset.UTC),
                (agent, lines) ->
                        lines.stream().anyMatch(line -> line.contains("agent_end"))
                                ? new AgentEnd(true, "", AgentEnd.AGENT, null)
                                : null,
                declared);
    }

    @Test
    void aLongAnswerKeepsItsEndWhereTheWorkOrdersLastLineStandsAndSaysItWasCut(@TempDir Path dir)
            throws IOException {

        // A work order reads its outcome from the answer's last line: a cut that kept the start
        // lost exactly that line.
        final String said = "report line\n".repeat(20 * 1024 / 12) + "Outcome: done";
        ranAndSaid(dir, said);

        final AgentEnding.Ended ended =
                declaring(agent -> RESULT).about("porelo-p-t", true, "example", dir);

        assertThat(ended).isNotNull();
        assertThat(ended.answer()).endsWith("\nOutcome: done");
        assertThat(said).endsWith(ended.answer());
        assertThat(ended.answer().getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .hasSizeLessThanOrEqualTo(16 * 1024)
                .hasSizeGreaterThan(16 * 1024 - 4);
        assertThat(ended.answerCut()).isTrue();
        assertThat(ended.asMap())
                .containsEntry("answer", ended.answer())
                .containsEntry("answerCut", true);
    }

    @Test
    void aShortAnswerIsWholeAndNotCut(@TempDir Path dir) throws IOException {

        // A short answer said to be cut sends a person to the log for nothing it lacks.
        ranAndSaid(dir, "All three files fixed.\nOutcome: done");

        final AgentEnding.Ended ended =
                declaring(agent -> RESULT).about("porelo-p-t", true, "example", dir);

        assertThat(ended).isNotNull();
        assertThat(ended.answer()).isEqualTo("All three files fixed.\nOutcome: done");
        assertThat(ended.answerCut()).isFalse();
    }

    @Test
    void anAgentDeclaringNoLastMessageAnswersNothing(@TempDir Path dir) throws IOException {

        // An answer guessed from lines no agent declared as its word would be read as its word.
        ranAndSaid(dir, "Outcome: done");

        final AgentEnding.Ended ended =
                declaring(agent -> null).about("porelo-p-t", true, "example", dir);

        assertThat(ended).isNotNull();
        assertThat(ended.answer()).isEmpty();
        assertThat(ended.answerCut()).isFalse();
    }

    @Test
    void aCutInsideAMultiByteCharacterKeepsAValidString(@TempDir Path dir) throws IOException {

        // A cut through a character sends a broken string a client may refuse, and a reply with it.
        for (final String character : java.util.List.of("\u20ac", "\ud83d\ude00")) {
            final String said = character.repeat(6000) + "\nOutcome: done";
            ranAndSaid(dir, said);

            final AgentEnding.Ended ended =
                    declaring(agent -> RESULT)
                            .about("porelo-" + character.length(), true, "a", dir);

            assertThat(ended).isNotNull();
            assertThat(ended.answerCut()).isTrue();
            assertThat(ended.answer()).doesNotContain("\ufffd").endsWith("Outcome: done");
            assertThat(said).endsWith(ended.answer());
            assertThat(ended.answer().getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .hasSizeLessThanOrEqualTo(16 * 1024);
        }
    }

    @Test
    void theSameLogSizeIsNotReadTwiceForItsAnswer(@TempDir Path dir) throws IOException {

        // Read on every pass, a listing twice a second parses 2 MiB of every ended task's log.
        ranAndSaid(dir, "first");
        final AtomicInteger asked = new AtomicInteger();
        final AgentEnding ending =
                declaring(
                        agent -> {
                            asked.incrementAndGet();
                            return RESULT;
                        });

        assertThat(ending.about("porelo-p-t", true, "example", dir).answer()).isEqualTo("first");
        ranAndSaid(dir, "other");
        assertThat(ending.about("porelo-p-t", true, "example", dir).answer())
                .as("the same size is not read again")
                .isEqualTo("first");
        assertThat(asked).hasValue(1);
        ranAndSaid(dir, "longer");
        assertThat(ending.about("porelo-p-t", true, "example", dir).answer()).isEqualTo("longer");
    }

    @Test
    void aLineTheAgentFailsOnDoesNotHideTheEndBeforeIt() {
        // One bad line stopped the search, and the end was recorded as never said for that size.
        final AgentEnd end = new AgentEnd(false, "402 more credits", AgentEnd.PROVIDER, 402);

        assertThat(
                        AgentEnding.lastEnd(
                                line -> {
                                    if (line.equals("garbled")) {
                                        throw new org.fuin.porelo.agent.api.AgentCallFailed(
                                                "Failed", "it broke");
                                    }
                                    return end;
                                },
                                java.util.List.of("garbled", "the end")))
                .isEqualTo(end);
    }

    @Test
    void anAgentThatCannotBeReachedIsNotAskedAboutEveryLine() {
        // A connection that is gone fails at once on each line, for up to 2 MiB of them.
        final java.util.concurrent.atomic.AtomicInteger asked =
                new java.util.concurrent.atomic.AtomicInteger();

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                AgentEnding.lastEnd(
                                        line -> {
                                            asked.incrementAndGet();
                                            throw new org.fuin.porelo.agent.api.AgentCallFailed(
                                                    "connection lost");
                                        },
                                        java.util.List.of("one", "two", "three")))
                .isInstanceOf(org.fuin.porelo.agent.api.AgentCallFailed.class);
        assertThat(asked).as("stopped at the first line").hasValue(1);
    }

    @Test
    void aRunningTasksWorkspaceIsAskedTheCensusAsTheAgentThroughPodman(@TempDir Path dir)
            throws IOException {

        final Path log = Files.writeString(dir.resolve("task.log"), "{\"type\":\"agent_end\"}\n");
        Files.setLastModifiedTime(log, FileTime.from(NOW.minusSeconds(120)));
        final FakeCommandRunner runner = new FakeCommandRunner().answering("git status", "0 0");

        new AgentEnding(
                        new org.fuin.porelo.runtime.Podman(runner)
                                .recognizing(name -> "a1b2c3d4e5f6"),
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        (agent, lines) -> new AgentEnd(true, "", AgentEnd.AGENT, null))
                .about("porelo-p-t", true, "example", dir);

        assertThat(runner.only("git status").arguments())
                .containsExactly(
                        "podman",
                        "exec",
                        "--user",
                        "agent",
                        "a1b2c3d4e5f6",
                        "sh",
                        "-c",
                        UnhandedWork.CENSUS);
    }

    /** Harm: a task whose container does not answer keeps every other from the listing. */
    @Test
    @org.junit.jupiter.api.Timeout(20)
    void aSessionThatDoesNotAnswerHoldsUpNoOtherAndIsLeftAloneForAWhile(@TempDir Path dir) {
        final AtomicInteger silent = new AtomicInteger();
        final AgentEnding ending =
                attended(
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        container -> {
                            if (container.equals("silent")) {
                                silent.incrementAndGet();
                                try {
                                    new java.util.concurrent.CountDownLatch(1).await();
                                } catch (final InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                            return new AgentEnding.Session(
                                    null, new AgentExit(0, NOW.minusSeconds(30)));
                        });
        final List<AgentEnding.Attended> both =
                List.of(attended("silent", dir), attended("answers", dir));

        assertThat(ending.ofSessions(both)).containsOnlyKeys("answers");
        assertThat(ending.ofSessions(both)).containsOnlyKeys("answers");
        assertThat(silent).as("asked again only after a while").hasValue(1);
    }

    /** Harm: a list says for a minute that an agent works whose end was asked for once too soon. */
    @Test
    @org.junit.jupiter.api.Timeout(40)
    void aSessionThatWasLateOnceIsAskedAgainSoonAndOneThatStaysSilentEverMoreRarely(
            @TempDir final Path dir) {
        final AtomicReference<java.time.Instant> now = new AtomicReference<>(NOW);
        final Clock clock = reading(now);
        final AtomicReference<AgentEnding.Session> says =
                new AtomicReference<>(new AgentEnding.Session(NOW, null));
        final java.util.concurrent.atomic.AtomicBoolean late =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        final AgentEnding ending =
                impatient(
                        clock,
                        container -> {
                            if (late.get()) {
                                try {
                                    new java.util.concurrent.CountDownLatch(1).await();
                                } catch (final InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                            return says.get();
                        });
        final List<AgentEnding.Attended> task = List.of(attended("task", dir));

        for (final int wait : new int[] {5, 10, 20, 40, 60, 60}) {
            assertThat(ending.ofSessions(task)).isEmpty();
            now.set(now.get().plusSeconds(wait - 1));
            assertThat(ending.asksSession("task")).as("before %s s", wait).isFalse();
            now.set(now.get().plusSeconds(1));
            assertThat(ending.asksSession("task")).as("after %s s", wait).isTrue();
            assertThat(ending.asksSession("task", AgentEnding.ASKED_AGAIN))
                    .as("by the journal's watch after %s s", wait)
                    .isEqualTo(wait == 60);
        }
        late.set(false);
        assertThat(ending.ofSessions(task)).as("it answers that its agent runs").isEmpty();
        now.set(now.get().plusSeconds(5));
        late.set(true);
        assertThat(ending.ofSessions(task)).isEmpty();
        now.set(now.get().plusSeconds(5));
        assertThat(ending.asksSession("task")).as("an answer begins the count anew").isTrue();
        late.set(false);
        says.set(new AgentEnding.Session(null, new AgentExit(0, NOW.minusSeconds(30))));
        assertThat(ending.ofSessions(task)).containsOnlyKeys("task");
    }

    /** Harm: the more windows show the list, the longer all of them say that an agent works. */
    @Test
    @org.junit.jupiter.api.Timeout(20)
    void oneSilenceThatTwoListingsMetCountsOnce(@TempDir final Path dir) throws Exception {
        final AtomicReference<java.time.Instant> now = new AtomicReference<>(NOW);
        final java.util.concurrent.CountDownLatch first =
                new java.util.concurrent.CountDownLatch(1);
        final AgentEnding ending =
                impatient(
                        reading(now),
                        container -> {
                            first.countDown();
                            try {
                                new java.util.concurrent.CountDownLatch(1).await();
                            } catch (final InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            return new AgentEnding.Session(NOW, null);
                        });
        final List<AgentEnding.Attended> task = List.of(attended("task", dir));

        final Thread other = Thread.ofPlatform().start(() -> ending.ofSessions(task));
        first.await();
        Thread.sleep(300);
        assertThat(ending.ofSessions(task)).isEmpty();
        other.join();

        now.set(NOW.plusSeconds(5));
        assertThat(ending.asksSession("task")).isTrue();
    }

    /** Harm: a list takes an end back, and what waits for the end waits on. */
    @Test
    @org.junit.jupiter.api.Timeout(20)
    void anEndThatWasReadIsNotTakenBackByAMissingAnswer(@TempDir final Path dir) {
        final AtomicReference<java.time.Instant> now = new AtomicReference<>(NOW);
        final SessionStandIn session = new SessionStandIn();
        final AgentEnding ending = attended(reading(now), session);
        final List<AgentEnding.Attended> task = List.of(attended("task", dir));
        final AgentEnding.Ended ended = ending.ofSessions(task).get("task");
        assertThat(ended).isNotNull();

        session.late = true;
        now.set(NOW.plusSeconds(5));
        assertThat(ending.ofSessions(task)).as("no answer in time").containsEntry("task", ended);
        assertThat(ending.ofSessions(task)).as("left alone").containsEntry("task", ended);

        session.late = false;
        session.says = new AgentEnding.Session(null, null);
        now.set(NOW.plusSeconds(60));
        assertThat(ending.ofSessions(task)).as("nothing said").containsEntry("task", ended);
    }

    /** Harm: the questions of every list open keep a small machine too busy to answer them. */
    @Test
    void aSessionWhoseAgentEndedIsAskedEveryFewSecondsHoweverOftenItIsListed(
            @TempDir final Path dir) {
        final AtomicReference<java.time.Instant> now = new AtomicReference<>(NOW);
        final SessionStandIn session = new SessionStandIn();
        final AgentEnding ending = attended(reading(now), session);
        final List<AgentEnding.Attended> task = List.of(attended("task", dir));

        for (int listing = 0; listing < 20; listing++) {
            assertThat(ending.ofSessions(task)).containsOnlyKeys("task");
        }
        assertThat(session.asked).as("every question to the runtime").hasValue(1);

        now.set(NOW.plusSeconds(5));
        assertThat(ending.ofSessions(task)).containsOnlyKeys("task");
        assertThat(ending.ofSessions(task)).containsOnlyKeys("task");
        assertThat(session.asked).hasValue(2);
    }

    /** Harm: the same, where the lists ask at the same moment. */
    @Test
    @org.junit.jupiter.api.Timeout(20)
    void ofTwoListingsAtTheSameMomentOneAsksTheSession(@TempDir final Path dir) throws Exception {
        final AtomicReference<java.time.Instant> now = new AtomicReference<>(NOW);
        final SessionStandIn session = new SessionStandIn();
        final AgentEnding ending = attended(reading(now), session);
        final List<AgentEnding.Attended> task = List.of(attended("task", dir));
        assertThat(ending.ofSessions(task)).containsOnlyKeys("task");

        now.set(NOW.plusSeconds(5));
        session.hold = new java.util.concurrent.CountDownLatch(1);
        final Thread other = Thread.ofPlatform().start(() -> ending.ofSessions(task));
        session.begun.acquire(2);
        assertThat(ending.ofSessions(task)).containsOnlyKeys("task");
        session.hold.countDown();
        other.join();

        assertThat(session.asked).hasValue(2);
    }

    /** Harm: an agent at work counts as ended for good by a look that began before it. */
    @Test
    @org.junit.jupiter.api.Timeout(20)
    void anOlderLookDoesNotBringBackAnEndANewerOneSawPassed(@TempDir final Path dir)
            throws Exception {
        final AtomicReference<java.time.Instant> now = new AtomicReference<>(NOW);
        final SessionStandIn session = new SessionStandIn();
        final AgentEnding ending = attended(reading(now), session);
        final List<AgentEnding.Attended> task = List.of(attended("task", dir));
        assertThat(ending.ofSessions(task)).containsOnlyKeys("task");

        now.set(NOW.plusSeconds(5));
        session.hold = new java.util.concurrent.CountDownLatch(1);
        final Thread older = Thread.ofPlatform().start(() -> ending.ofSessions(task));
        session.begun.acquire(2);
        final java.util.concurrent.CountDownLatch held = session.hold;
        session.hold = new java.util.concurrent.CountDownLatch(0);
        now.set(NOW.plusSeconds(5).plus(AgentEnding.SESSIONS_ANSWER));
        session.works = now.get();
        assertThat(ending.ofSessions(task)).isEmpty();
        session.works = null;
        held.countDown();
        older.join();

        now.set(now.get().plusSeconds(5));
        assertThat(ending.ofSessions(task).get("task").error()).contains("started again by hand");
    }

    /** Harm: an end is taken back by a file that cannot be read for a moment. */
    @Test
    void anEndIsNotTakenBackByAnAnswerWithoutATime(@TempDir final Path dir) {
        final AtomicReference<java.time.Instant> now = new AtomicReference<>(NOW);
        final SessionStandIn session = new SessionStandIn();
        final AgentEnding ending = attended(reading(now), session);
        final List<AgentEnding.Attended> task = List.of(attended("task", dir));
        final AgentEnding.Ended ended = ending.ofSessions(task).get("task");

        session.says = new AgentEnding.Session(null, new AgentExit(0, null));
        now.set(NOW.plusSeconds(5));

        assertThat(ending.ofSessions(task)).containsEntry("task", ended);
    }

    /** Harm: an agent started again by hand counts as ended, and what waits for it acts on that. */
    @Test
    void anAgentStartedAgainAfterItsEndWorksOnceItsSessionIsAskedAgain(@TempDir final Path dir) {
        final AtomicReference<java.time.Instant> now = new AtomicReference<>(NOW);
        final SessionStandIn session = new SessionStandIn();
        final AgentEnding ending = attended(reading(now), session);
        final List<AgentEnding.Attended> task = List.of(attended("task", dir));
        assertThat(ending.ofSessions(task)).containsOnlyKeys("task");

        session.works = now.get();
        now.set(NOW.plusSeconds(4));
        assertThat(ending.ofSessions(task)).as("not asked yet").containsOnlyKeys("task");
        now.set(NOW.plusSeconds(5));
        assertThat(ending.ofSessions(task)).as("it runs again").isEmpty();

        session.works = null;
        now.set(NOW.plusSeconds(10));
        final AgentEnding.Ended again = ending.ofSessions(task).get("task");
        assertThat(again.finished()).isFalse();
        assertThat(again.error()).contains("started again by hand");
    }

    /** Harm: a task brought up again counts as ended by the run before. */
    @Test
    void anEndIsNotKeptForALaterRunOfTheContainer(@TempDir final Path dir) {
        final AtomicReference<java.time.Instant> now = new AtomicReference<>(NOW);
        final SessionStandIn session = new SessionStandIn();
        final AgentEnding ending = attended(reading(now), session);
        assertThat(ending.ofSessions(List.of(attended("task", dir)))).containsOnlyKeys("task");

        session.says = new AgentEnding.Session(null, null);
        now.set(NOW.plusSeconds(1));

        assertThat(
                        ending.ofSessions(
                                List.of(
                                        new AgentEnding.Attended(
                                                "task", "example", NOW.plusSeconds(1), dir))))
                .isEmpty();
    }

    /** Harm: on a small, busy machine every list says forever that an ended agent works. */
    @Test
    @org.junit.jupiter.api.Timeout(20)
    void aSlowAnswerIsWaitedForByAListAskedOnceAndTakenByALaterListingOfTheDaemon(
            @TempDir final Path dir) throws Exception {
        final AtomicInteger asked = new AtomicInteger();
        final AgentEnding.SessionEnd slow =
                (container, agent) -> {
                    asked.incrementAndGet();
                    try {
                        Thread.sleep(3000);
                    } catch (final InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    return new AgentEnding.Session(null, new AgentExit(0, NOW.minusSeconds(30)));
                };
        final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        final List<AgentEnding.Attended> task = List.of(attended("task", dir));

        assertThat(
                        new AgentEnding(
                                        parts(clock, slow),
                                        null,
                                        AgentEnding.SESSIONS_ANSWER,
                                        AgentEnding.SESSIONS_ANSWER)
                                .ofSessions(task))
                .containsOnlyKeys("task");

        asked.set(0);
        final AgentEnding daemon = attended(clock, slow);
        assertThat(daemon.ofSessions(task)).as("does not hold the listing up").isEmpty();
        assertThat(daemon.ofSessions(task)).isEmpty();
        assertThat(asked).as("asked once, however often it is listed").hasValue(1);
        Thread.sleep(2000);
        assertThat(daemon.ofSessions(task)).containsOnlyKeys("task");
    }

    /** Harm: what waits for an agent acts on an end while the agent works again. */
    @Test
    void anAgentThatWorksAgainIsNotCalledEndedByWhatWasSaidBefore(@TempDir Path dir) {
        final AtomicReference<AgentEnding.Session> says =
                new AtomicReference<>(
                        new AgentEnding.Session(null, new AgentExit(0, NOW.minusSeconds(30))));
        final AtomicReference<java.time.Instant> now = new AtomicReference<>(NOW);
        final AgentEnding ending = attended(reading(now), container -> says.get());
        final List<AgentEnding.Attended> task = List.of(attended("task", dir));

        assertThat(ending.ofSessions(task)).containsOnlyKeys("task");
        says.set(new AgentEnding.Session(NOW, null));
        now.set(NOW.plusSeconds(5));

        assertThat(ending.ofSessions(task)).isEmpty();
    }

    /** Harm: a run started by hand that failed is taken for the finished one before it. */
    @Test
    void aRunStartedByHandHasNotTheOutcomeOfTheOneBefore(@TempDir Path dir) {
        final AtomicReference<Instant> now = new AtomicReference<>(NOW);
        final AtomicReference<AgentEnding.Session> says =
                new AtomicReference<>(new AgentEnding.Session(NOW, null));
        final AgentEnding ending =
                attended(
                        new Clock() {
                            @Override
                            public java.time.ZoneId getZone() {
                                return ZoneOffset.UTC;
                            }

                            @Override
                            public Clock withZone(final java.time.ZoneId zone) {
                                return this;
                            }

                            @Override
                            public Instant instant() {
                                return now.get();
                            }
                        },
                        container -> says.get());
        final List<AgentEnding.Attended> task = List.of(attended("task", dir));
        ending.ofSessions(task);
        now.set(NOW.plusSeconds(60));
        says.set(new AgentEnding.Session(null, new AgentExit(0, NOW.minusSeconds(30))));

        final AgentEnding.Ended ended = ending.ofSessions(task).get("task");

        assertThat(ended.finished()).isFalse();
        assertThat(ended.error()).contains("not known");
        assertThat(ended.at()).isEqualTo(NOW.plusSeconds(60).toString());
        now.set(NOW.plusSeconds(120));
        assertThat(ending.ofSessions(task).get("task").at())
                .as("the end does not move with each look")
                .isEqualTo(ended.at());
    }

    /** Harm: a run started by hand that failed is shown with the success of the one before. */
    @Test
    void aRestartSeenWithinThePreviousEndSecondDoesNotReuseItsOutcome(@TempDir final Path dir) {
        final AtomicReference<Instant> now = new AtomicReference<>(NOW.plusMillis(500));
        final AtomicReference<AgentEnding.Session> says =
                new AtomicReference<>(new AgentEnding.Session(now.get(), null));
        final AgentEnding ending = attended(reading(now), container -> says.get());
        final List<AgentEnding.Attended> task = List.of(attended("task", dir));
        assertThat(ending.ofSessions(task)).as("it runs again").isEmpty();

        now.set(now.get().plusSeconds(5));
        says.set(new AgentEnding.Session(null, new AgentExit(0, NOW.plusMillis(200))));
        final AgentEnding.Ended ended = ending.ofSessions(task).get("task");

        assertThat(ended.finished()).isFalse();
        assertThat(ended.error()).contains("started again by hand").contains("not known");
    }

    /** Harm: the same, where the question took so long that the restart came while it ran. */
    @Test
    void aRestartSeenLateInASlowQuestionDoesNotReuseTheOutcomeBeforeIt(@TempDir final Path dir) {
        final AtomicReference<Instant> now = new AtomicReference<>(NOW.plusMillis(100));
        final AtomicReference<AgentExit> exit = new AtomicReference<>();
        final AgentEnding ending =
                attended(
                        reading(now),
                        container -> {
                            if (exit.get() != null) {
                                return new AgentEnding.Session(null, exit.get());
                            }
                            now.set(NOW.plusMillis(500));
                            return new AgentEnding.Session(now.get(), null);
                        });
        final List<AgentEnding.Attended> task = List.of(attended("task", dir));
        assertThat(ending.ofSessions(task)).as("it runs again").isEmpty();

        exit.set(new AgentExit(0, NOW.plusMillis(200)));
        now.set(NOW.plusSeconds(6));

        final AgentEnding.Ended ended = ending.ofSessions(task).get("task");
        assertThat(ended.finished()).isFalse();
        assertThat(ended.error()).contains("not known");
    }

    /** Harm: a run that went well is shown as one whose outcome nobody knows. */
    @Test
    void aFirstRunSeenInTheSecondItEndedInKeepsItsOwnOutcome(@TempDir final Path dir) {
        // NOW is the end as an image writes it whose date knows whole seconds alone.
        for (final Instant end : List.of(NOW.plusMillis(700), NOW)) {
            final AtomicReference<Instant> now = new AtomicReference<>(NOW.plusMillis(500));
            final AtomicReference<AgentEnding.Session> says =
                    new AtomicReference<>(new AgentEnding.Session(now.get(), null));
            final AgentEnding ending = attended(reading(now), container -> says.get());
            final List<AgentEnding.Attended> task = List.of(attended("task", dir));
            ending.ofSessions(task);

            now.set(now.get().plusSeconds(5));
            says.set(new AgentEnding.Session(null, new AgentExit(0, end)));

            assertThat(ending.ofSessions(task).get("task").finished())
                    .as("a run that ended at %s", end)
                    .isTrue();
        }
    }

    /** What the readers of an ending answer, which a test changes, and what they do meanwhile. */
    private static final class Answers {

        private volatile String error = "first";
        private volatile String census = "1 0";
        private volatile Runnable reading = () -> {};
        private volatile Runnable counting = () -> {};
        private final List<String> read = new java.util.concurrent.CopyOnWriteArrayList<>();

        private AgentEnding ending(final Clock clock) {
            return new AgentEnding(
                    new AgentEnding.Parts(
                            () -> {
                                final var commands =
                                        new org.fuin.porelo.runtime.Podman(
                                                        new FakeCommandRunner()
                                                                .answering("git status", census))
                                                .commands();
                                counting.run();
                                return commands;
                            },
                            clock,
                            (agent, lines) -> {
                                read.add(agent);
                                final AgentEnd answer =
                                        new AgentEnd(false, error, AgentEnd.AGENT, null);
                                reading.run();
                                return answer;
                            },
                            agent -> null,
                            container -> {},
                            (container, agent) ->
                                    new AgentEnding.Session(
                                            null, new AgentExit(0, NOW.minusSeconds(30)))));
        }
    }

    private static Path quietLog(final Path state) throws IOException {
        final Path log =
                Files.writeString(
                        Files.createDirectories(state).resolve("task.log"), "its last line\n");
        Files.setLastModifiedTime(log, FileTime.from(NOW.minusSeconds(120)));
        return state;
    }

    /** Harm: a daemon grows with each task removed, and a new task shows the end of an old one. */
    @Test
    void forgettingATaskDropsItsLogAndWorkspaceResults(@TempDir final Path dir) throws IOException {
        final AtomicReference<Instant> now = new AtomicReference<>(NOW);
        final Answers answers = new Answers();
        final AgentEnding ending = answers.ending(reading(now));
        final Path gone = quietLog(dir.resolve("gone"));
        final Path stays = quietLog(dir.resolve("stays"));
        final List<AgentEnding.Attended> sessions =
                List.of(attended("gone-session", gone), attended("stays-session", stays));
        assertThat(ending.about("gone", true, "gone", gone).error()).isEqualTo("first");
        assertThat(ending.about("stays", true, "stays", stays).error()).isEqualTo("first");
        assertThat(ending.ofSessions(sessions).values())
                .extracting(AgentEnding.Ended::unpushed)
                .containsExactly(1, 1);

        ending.forget("gone");
        ending.forget("gone-session");
        answers.error = "second";
        answers.census = "3 0";
        now.set(NOW.plusSeconds(5));

        assertThat(ending.about("gone", true, "gone", gone))
                .satisfies(
                        again -> {
                            assertThat(again.error()).isEqualTo("second");
                            assertThat(again.unpushed()).isEqualTo(3);
                        });
        assertThat(ending.about("stays", true, "stays", stays).error())
                .as("a task that is there is not read again")
                .isEqualTo("first");
        final java.util.Map<String, AgentEnding.Ended> again = ending.ofSessions(sessions);
        assertThat(again.get("gone-session").unpushed()).isEqualTo(3);
        assertThat(again.get("stays-session").unpushed()).as("counted once per end").isEqualTo(1);
    }

    /** Harm: the same, by a read that was under way as the task went. */
    @Test
    void aReadThatEndsWhileItsTaskIsForgottenBringsNothingBack(@TempDir final Path dir)
            throws IOException {
        final AtomicReference<Instant> now = new AtomicReference<>(NOW);
        final Answers answers = new Answers();
        final AgentEnding ending = answers.ending(reading(now));
        final Path state = quietLog(dir);
        final List<AgentEnding.Attended> session = List.of(attended("session", dir));

        answers.reading = () -> ending.forget("about");
        ending.about("about", true, "about", state);
        answers.reading = () -> ending.forget("watched");
        assertThat(ending.hasEnded("watched", "watched", state)).isTrue();
        answers.reading = () -> {};
        answers.counting = () -> ending.forget("session");
        ending.ofSessions(session);
        answers.counting = () -> {};
        answers.error = "second";
        answers.census = "3 0";

        assertThat(ending.about("about", true, "about", state).error()).isEqualTo("second");
        ending.hasEnded("watched", "watched", state);
        assertThat(answers.read).filteredOn("watched"::equals).as("read anew").hasSize(2);
        assertThat(ending.ofSessions(session).get("session").unpushed()).isEqualTo(3);
    }

    /** A session whose agent ended, until a test says otherwise. */
    private static final class SessionStandIn implements AgentEnding.SessionEnd {

        private final AtomicInteger asked = new AtomicInteger();
        private volatile AgentEnding.Session says =
                new AgentEnding.Session(null, new AgentExit(0, NOW.minusSeconds(30)));
        private volatile boolean late;
        private volatile Instant works;
        private final java.util.concurrent.Semaphore begun = new java.util.concurrent.Semaphore(0);
        private volatile java.util.concurrent.CountDownLatch hold =
                new java.util.concurrent.CountDownLatch(0);

        @Override
        public AgentEnding.Session of(final String container, final String agent) {
            asked.incrementAndGet();
            final AgentEnding.Session answer = says;
            final java.util.concurrent.CountDownLatch held = hold;
            begun.release();
            try {
                held.await();
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            if (late) {
                try {
                    new java.util.concurrent.CountDownLatch(1).await();
                } catch (final InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            return works != null ? new AgentEnding.Session(works, null) : answer;
        }
    }

    /** A clock that says what a test sets. */
    private static Clock reading(final AtomicReference<java.time.Instant> now) {
        return new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(final java.time.ZoneId zone) {
                return this;
            }

            @Override
            public java.time.Instant instant() {
                return now.get();
            }
        };
    }

    private static AgentEnding.Attended attended(final String container, final Path state) {
        return new AgentEnding.Attended(container, "example", NOW.minusSeconds(600), state);
    }

    private static AgentEnding attended(
            final Clock clock, final Function<String, AgentEnding.Session> session) {
        return attended(
                clock, (AgentEnding.SessionEnd) (container, agent) -> session.apply(container));
    }

    private static AgentEnding attended(final Clock clock, final AgentEnding.SessionEnd session) {
        return new AgentEnding(parts(clock, session));
    }

    /** One that gives the sessions little time and waits for all of it. */
    private static AgentEnding impatient(
            final Clock clock, final Function<String, AgentEnding.Session> session) {
        return new AgentEnding(
                parts(clock, (container, agent) -> session.apply(container)),
                null,
                Duration.ofSeconds(10),
                Duration.ofMillis(500));
    }

    private static AgentEnding.Parts parts(
            final Clock clock, final AgentEnding.SessionEnd session) {
        final var podman =
                new org.fuin.porelo.runtime.Podman(
                        new FakeCommandRunner().answering("git status", "0 0"));
        return new AgentEnding.Parts(
                podman::commands,
                clock,
                (agent, lines) -> null,
                agent -> null,
                container -> {},
                session);
    }
}
