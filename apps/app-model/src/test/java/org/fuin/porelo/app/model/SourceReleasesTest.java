package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.kernel.GatePaths;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.SubtreeRelease;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What each source got is kept before and after it is sent, and one release runs at a time. */
class SourceReleasesTest {

    private static final String C1 = "1".repeat(40);

    private static final String C2 = "2".repeat(40);

    private static final String SPLIT = "a".repeat(40);

    private static final TaskSources SOURCES =
            new TaskSources("c".repeat(40), List.of(source("docs"), source("lib")));

    @TempDir Path mirror;

    private final List<String> asked = new ArrayList<>();

    private Instant now = Instant.parse("2026-01-01T00:00:00Z");

    private SourceReleases.Sender sender =
            (source, reviewed, sent, journal) -> {
                asked.add(source.directory() + " " + reviewed + " " + sent.size());
                if (!sent.contains(SPLIT)) {
                    journal.sending(SPLIT);
                }
                return new SubtreeRelease.Result(SubtreeRelease.State.PUSHED, SPLIT, "");
            };

    @BeforeEach
    void startedOnTwoSources() {
        SOURCES.writeForGate(mirror, "t");
    }

    @Test
    void whatWasReleasedIsKeptWithItsFirstTime() {
        releases().release(mirror, "t", C1);
        now = now.plusSeconds(60);
        final List<SourceReleases.Push> again = releases().release(mirror, "t", C1);

        assertThat(again).extracting(SourceReleases.Push::at).containsOnly("2026-01-01T00:00:00Z");
        assertThat(SourceReleases.kept(mirror, "t", SOURCES).values())
                .containsExactlyElementsOf(again);
        assertThat(asked)
                .containsExactly(
                        "docs " + C1 + " 0",
                        "lib " + C1 + " 0",
                        "docs " + C1 + " 1",
                        "lib " + C1 + " 1");
    }

    @Test
    void whatWasAboutToBeSentIsKeptEvenWhereTheSendingDies() {
        sender =
                (source, reviewed, sent, journal) -> {
                    journal.sending(SPLIT);
                    assertThat(SourceReleases.kept(mirror, "t", SOURCES).get(source.directory()))
                            .extracting(SourceReleases.Push::state)
                            .isEqualTo(SubtreeRelease.State.UNCERTAIN);
                    throw new GateException("marker-secret");
                };

        assertThat(releases().release(mirror, "t", C1))
                .allSatisfy(
                        push -> {
                            assertThat(push.state()).isEqualTo(SubtreeRelease.State.UNCERTAIN);
                            assertThat(push.detail()).doesNotContain("marker-secret");
                        });
        sender =
                (source, reviewed, sent, journal) -> {
                    assertThat(sent).containsExactly(SPLIT);
                    return new SubtreeRelease.Result(SubtreeRelease.State.PUSHED, SPLIT, "");
                };
        assertThat(releases().release(mirror, "t", C1)).allMatch(SourceReleases.Push::complete);
    }

    @Test
    void oneSourcesRefusalLeavesTheOthers() {
        final SourceReleases.Sender works = sender;
        sender =
                (source, reviewed, sent, journal) ->
                        source.directory().equals("docs")
                                ? new SubtreeRelease.Result(SubtreeRelease.State.REFUSED, "", "why")
                                : works.send(source, reviewed, sent, journal);

        assertThat(releases().release(mirror, "t", C1))
                .extracting(SourceReleases.Push::state)
                .containsExactly(SubtreeRelease.State.REFUSED, SubtreeRelease.State.PUSHED);
    }

    @Test
    void aWantedCommitIsReleasedOnceAndTheLastOneWins() {
        assertThat(SourceReleases.want(mirror, "t", C1)).isTrue();
        assertThat(SourceReleases.want(mirror, "t", C2)).isTrue();

        assertThat(releases().releaseWanted(mirror, "t")).hasSize(2);
        assertThat(releases().releaseWanted(mirror, "t")).isEmpty();

        assertThat(asked).containsExactly("docs " + C2 + " 0", "lib " + C2 + " 0");
    }

    @Test
    void aCommitStaysWantedUntilEverySourceHasIt() {
        final SourceReleases.Sender works = sender;
        sender =
                (source, reviewed, sent, journal) ->
                        new SubtreeRelease.Result(SubtreeRelease.State.REFUSED, "", "why");
        SourceReleases.want(mirror, "t", C1);
        releases().releaseWanted(mirror, "t");
        sender = works;

        assertThat(releases().releaseWanted(mirror, "t"))
                .hasSize(2)
                .allMatch(SourceReleases.Push::complete);
        assertThat(releases().releaseWanted(mirror, "t")).isEmpty();
    }

    @Test
    void aCommitWantedDuringAReleaseStaysWanted() {
        final SourceReleases.Sender works = sender;
        sender =
                (source, reviewed, sent, journal) -> {
                    if (reviewed.equals(C1)) {
                        SourceReleases.want(mirror, "t", C2);
                    }
                    return works.send(source, reviewed, sent, journal);
                };
        SourceReleases.want(mirror, "t", C1);

        releases().releaseWanted(mirror, "t");
        releases().releaseWanted(mirror, "t");

        assertThat(asked).hasSize(4).last().asString().contains(C2);
    }

    @Test
    void twoReleasesOfOneTaskNeverRunTogether() throws InterruptedException {
        final AtomicInteger inside = new AtomicInteger();
        final AtomicInteger most = new AtomicInteger();
        sender =
                (source, reviewed, sent, journal) -> {
                    most.accumulateAndGet(inside.incrementAndGet(), Math::max);
                    Thread.yield();
                    inside.decrementAndGet();
                    return new SubtreeRelease.Result(SubtreeRelease.State.UNCHANGED, "", "");
                };
        final List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            threads.add(Thread.ofVirtual().start(() -> releases().release(mirror, "t", C1)));
        }
        for (final Thread thread : threads) {
            thread.join();
        }

        assertThat(most).hasValue(1);
    }

    @Test
    void aNewTaskOfTheNameHasReleasedNothing() {
        releases().release(mirror, "t", C1);
        final TaskSources next = new TaskSources("d".repeat(40), List.of(source("lib")));

        next.writeForGate(mirror, "t");

        assertThat(SourceReleases.kept(mirror, "t", next)).isEmpty();
        assertThat(SourceReleases.kept(mirror, "t", SOURCES)).isEmpty();
    }

    @Test
    void aReleaseTheNextTaskOvertookWritesNothingIntoItsRecord() {
        final TaskSources next = new TaskSources("d".repeat(40), List.of(source("lib")));
        sender =
                (source, reviewed, sent, journal) -> {
                    next.writeForGate(mirror, "t");
                    journal.sending(SPLIT);
                    return new SubtreeRelease.Result(SubtreeRelease.State.PUSHED, SPLIT, "");
                };

        assertThatThrownBy(() -> releases().release(mirror, "t", C1))
                .isInstanceOf(ProjectException.class);
        assertThat(SourceReleases.kept(mirror, "t", next)).isEmpty();
    }

    @Test
    void aRecordThatDoesNotReadReleasesNothing() throws IOException {
        Files.writeString(
                GatePaths.taskStart(mirror, "t").resolve(SourceReleases.FILE), "{\"wanted\":1}");

        assertThatThrownBy(() -> releases().release(mirror, "t", C1))
                .isInstanceOf(ProjectException.class);
        assertThat(asked).isEmpty();
    }

    @Test
    void aTaskWithoutSourcesIsNeverAsked() {
        TaskSources.NONE.writeForGate(mirror, "t");

        assertThat(SourceReleases.want(mirror, "t", C1)).isFalse();
        assertThat(releases().release(mirror, "t", C1)).isEmpty();
        assertThat(SourceReleases.kept(mirror, "t", TaskSources.NONE)).isEqualTo(Map.of());
    }

    @Test
    void anOlderCommitAPersonNamesNeverUndoesANewerRelease() {
        SourceReleases.want(mirror, "t", C1);
        SourceReleases.want(mirror, "t", C2);

        assertThat(releases().releaseOpen(mirror, "t", C1)).isNull();
        assertThat(asked).isEmpty();
        assertThat(releases().releaseOpen(mirror, "t", C2)).hasSize(2);
        assertThat(SourceReleases.open(mirror, "t", SOURCES)).isEmpty();
    }

    @Test
    void whatTheUpstreamTookBeforeItsGateEndedIsStillReleased() {
        SourceReleases.prepare(mirror, "t", C1);
        assertThat(SourceReleases.open(mirror, "t", SOURCES)).isEqualTo(C1);
        assertThat(releases().releaseWanted(mirror, "t")).isEmpty();

        SourceReleases.settle(mirror, "t", C1::equals);

        assertThat(releases().releaseWanted(mirror, "t")).hasSize(2);
        assertThat(SourceReleases.open(mirror, "t", SOURCES)).isEmpty();
    }

    @Test
    void whatTheUpstreamNeverTookIsDroppedAndLeavesWhatIsOpen() {
        SourceReleases.want(mirror, "t", C1);
        SourceReleases.prepare(mirror, "t", C2);

        SourceReleases.settle(mirror, "t", commit -> false);

        assertThat(SourceReleases.open(mirror, "t", SOURCES)).isEqualTo(C1);
    }

    @Test
    void theFirstTimeOutlastsARefusalInBetween() {
        releases().release(mirror, "t", C1);
        final SourceReleases.Sender works = sender;
        sender =
                (source, reviewed, sent, journal) ->
                        new SubtreeRelease.Result(SubtreeRelease.State.REFUSED, "", "why");
        assertThat(releases().release(mirror, "t", C1))
                .extracting(SourceReleases.Push::at)
                .containsOnly("");
        sender = works;
        now = now.plusSeconds(60);

        assertThat(releases().release(mirror, "t", C1))
                .extracting(SourceReleases.Push::at)
                .containsOnly("2026-01-01T00:00:00Z");
    }

    private SourceReleases releases() {
        return new SourceReleases(sender, Clock.fixed(now, ZoneOffset.UTC));
    }

    private static TaskSources.Source source(final String directory) {
        return new TaskSources.Source(
                directory, "/srv/" + directory + ".git", "porelo/t", true, SPLIT, "b".repeat(40));
    }

    @Test
    void onlyAPushedSourceIsToldOnAndOnlyOnceItIsKept() {
        final List<String> told = new ArrayList<>();
        final SourceReleases.Sender works = sender;
        sender =
                (source, reviewed, sent, journal) ->
                        source.directory().equals("docs")
                                ? new SubtreeRelease.Result(SubtreeRelease.State.UNCHANGED, "", "")
                                : works.send(source, reviewed, sent, journal);

        new SourceReleases(
                        sender,
                        Clock.fixed(now, ZoneOffset.UTC),
                        (task, source) -> {
                            assertThat(SourceReleases.kept(mirror, task, SOURCES))
                                    .containsKey(source.directory());
                            told.add(task + " " + source.directory());
                        })
                .release(mirror, "t", C1);

        assertThat(told).containsExactly("t lib");
    }

    @Test
    void aBuildThatCannotBeFollowedNeverFailsTheRelease() {
        final List<SourceReleases.Push> pushes =
                new SourceReleases(
                                sender,
                                Clock.fixed(now, ZoneOffset.UTC),
                                (task, source) -> {
                                    throw new ProjectException("marker");
                                })
                        .release(mirror, "t", C1);

        assertThat(pushes).hasSize(2).allMatch(SourceReleases.Push::complete);
    }
}
