package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Test for {@link GatePush} over a fake git, judge and upstream: the gate's push without a socket
 * or HTTP.
 */
class GatePushTest {

    private static final String REF = GitGate.INCOMING + "t";
    private static final String RESCUE = GitGate.INCOMING + "t-rescued";
    private static final String OLD = "1".repeat(40);
    private static final String NEW = "2".repeat(40);
    private static final Path MIRROR = Path.of("mirror.git");
    private static final Path BODY = Path.of("request.git");

    private final FakeGit git = new FakeGit();
    private final List<String> heard = new ArrayList<>();
    private final ReentrantLock pushing = new ReentrantLock();

    @Test
    void aPushNothingRefusesIsTakenWithReceivePacksAnswerAndTheListenerTold() throws Exception {
        git.refs.put(REF, NEW);

        final GatePush.Answer answer =
                push(
                                (old, commit) -> {
                                    heard.add("judged " + old + " " + commit);
                                    return null;
                                },
                                upstream(null))
                        .push(
                                List.of("receive-pack"),
                                MIRROR,
                                List.<String[]>of(command(REF)),
                                ok(REF));

        assertThat(answer)
                .isEqualTo(new GatePush.Landed("report".getBytes(StandardCharsets.UTF_8)));
        assertThat(heard)
                .containsExactly(
                        "judged " + OLD + " " + NEW, "passed " + REF + " " + NEW, "taken " + NEW);
        assertThat(git.putBack()).as("nothing put back").isEmpty();
        assertThat(pushing.isLocked()).as("the next push may come").isFalse();
    }

    @Test
    void aJudgedRefusalAsksGitToPutTheRefBackFromWhatThePushWroteAndNothingIsPassedOnOrTold()
            throws Exception {
        git.refs.put(REF, NEW);

        final GatePush.Answer answer =
                push((old, commit) -> "unsigned", upstream(null))
                        .push(
                                List.of("receive-pack"),
                                MIRROR,
                                List.<String[]>of(command(REF)),
                                ok(REF));

        assertThat(answer).isEqualTo(new GatePush.Refused("unsigned"));
        assertThat(git.putBack())
                .containsExactly(
                        List.of("--git-dir", MIRROR.toString(), "update-ref", REF, OLD, NEW));
        assertThat(heard).isEmpty();
    }

    @Test
    void aJudgeThatCannotJudgeRefusesAsForARefusal() throws Exception {
        git.refs.put(REF, NEW);

        final GatePush.Answer answer =
                push(
                                (old, commit) -> {
                                    throw new IOException("no key");
                                },
                                null)
                        .push(
                                List.of("receive-pack"),
                                MIRROR,
                                List.<String[]>of(command(REF)),
                                ok(REF));

        assertThat(answer)
                .isEqualTo(
                        new GatePush.Refused("commit " + NEW + " could not be judged; push again"));
        assertThat(git.putBack()).hasSize(1);
    }

    @Test
    void aJudgeThatFailsUncheckedPutsTheRefBackAndNamesNoInternals() throws Exception {
        // Harm: the unjudged commit stays, and the next push takes it for checked history.
        for (final Throwable failure :
                List.of(new GateException("git --git-dir /srv/x"), new StackOverflowError("x"))) {
            git.refs.put(REF, NEW);
            final int before = git.putBack().size();

            final GatePush.Answer answer =
                    push(
                                    (old, commit) -> {
                                        if (failure instanceof Error error) {
                                            throw error;
                                        }
                                        throw (RuntimeException) failure;
                                    },
                                    upstream(null))
                            .push(
                                    List.of("receive-pack"),
                                    MIRROR,
                                    List.<String[]>of(command(REF)),
                                    ok(REF));

            assertThat(answer)
                    .isEqualTo(
                            new GatePush.Refused(
                                    "commit " + NEW + " could not be judged; push again"));
            assertThat(git.putBack()).hasSize(before + 1);
        }
        assertThat(heard).as("nothing passed on or told").isEmpty();
    }

    @Test
    void anUpstreamThatRefusesPutsTheRefBackAndSaysItsWordsOnOneLine() throws Exception {
        git.refs.put(REF, NEW);

        final GatePush.Answer answer =
                push(null, upstream("  protected\nbranch "))
                        .push(
                                List.of("receive-pack"),
                                MIRROR,
                                List.<String[]>of(command(REF)),
                                ok(REF));

        assertThat(answer).isEqualTo(new GatePush.Refused("protected branch"));
        assertThat(git.putBack()).hasSize(1);
        assertThat(heard).containsExactly("passed " + REF + " " + NEW);
    }

    @Test
    void aNewRefRefusedIsDeletedOnlyWhileItHoldsWhatThePushWrote() throws Exception {
        git.refs.put(REF, NEW);

        push((old, commit) -> "no", null)
                .push(
                        List.of("receive-pack"),
                        BODY,
                        List.<String[]>of(new String[] {GitHttpServer.ZERO, NEW, REF}),
                        ok(REF));

        assertThat(git.putBack())
                .containsExactly(
                        List.of("--git-dir", MIRROR.toString(), "update-ref", "-d", REF, NEW));
    }

    @Test
    void whatReceivePackDidNotWriteIsNeitherJudgedNorPassedOn() throws Exception {
        // receive-pack refused it: the mirror's ref still stands where it was.
        git.refs.put(REF, OLD);

        final GatePush.Answer answer =
                push((old, commit) -> "never asked", upstream("never asked"))
                        .push(
                                List.of("receive-pack"),
                                MIRROR,
                                List.<String[]>of(command(REF)),
                                ok());

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
        assertThat(heard).as("judged, passed on and told of nothing").isEmpty();
        assertThat(git.putBack()).isEmpty();
    }

    @Test
    void theRescueBesideTheTasksRefIsNeitherJudgedPassedOnNorTold() throws Exception {
        git.refs.put(RESCUE, NEW);

        final GatePush.Answer answer =
                push(
                                (old, commit) -> {
                                    heard.add("judged");
                                    return "no";
                                },
                                upstream(null))
                        .push(
                                List.of("receive-pack"),
                                BODY,
                                List.<String[]>of(command(RESCUE)),
                                ok(RESCUE));

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
        assertThat(heard).isEmpty();
    }

    @Test
    void aRefReceivePackDidNotReportOkIsNotToldAsTaken() throws Exception {
        git.refs.put(REF, NEW);

        push(null, null).push(List.of("receive-pack"), BODY, List.<String[]>of(command(REF)), ok());

        assertThat(heard).isEmpty();
    }

    @Test
    void aPushThatFindsAnotherHoldingTheGateIsBusyAndRunsNothing() throws Exception {
        final CountDownLatch held = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(1);
        final Thread other =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    pushing.lock();
                                    held.countDown();
                                    try {
                                        done.await();
                                    } catch (InterruptedException ex) {
                                        Thread.currentThread().interrupt();
                                    } finally {
                                        pushing.unlock();
                                    }
                                });
        held.await();
        try {
            final GatePush.Answer answer =
                    new GatePush(MIRROR, REF, git, pushing, Duration.ofMillis(50), null, null, null)
                            .push(
                                    List.of("receive-pack"),
                                    MIRROR,
                                    List.<String[]>of(command(REF)),
                                    ok(REF));

            assertThat(answer)
                    .isEqualTo(
                            new GatePush.Busy(
                                    "another push of this task was judged or passed on for longer"
                                            + " than 0 seconds; nothing was taken - push again"));
            assertThat(git.calls).as("receive-pack never ran").isEmpty();
        } finally {
            done.countDown();
            other.join();
        }
    }

    @Test
    void aDeletionIsNeitherJudgedNorTold() throws Exception {
        // Gone from the mirror: receive-pack carried it out. The handler refuses a deletion before
        // a gate that passes on gets here.
        final GatePush.Answer answer =
                push(
                                (old, commit) -> {
                                    heard.add("judged");
                                    return "no";
                                },
                                null)
                        .push(
                                List.of("receive-pack"),
                                BODY,
                                List.<String[]>of(new String[] {OLD, GitHttpServer.ZERO, REF}),
                                ok(REF));

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
        assertThat(heard).as("judged and told of nothing").isEmpty();
        assertThat(git.putBack()).isEmpty();
    }

    @Test
    void aGateThatNeitherJudgesNorPassesOnReadsNoRefAndTellsTheListener() throws Exception {
        final GatePush.Answer answer =
                push(null, null)
                        .push(
                                List.of("receive-pack"),
                                BODY,
                                List.<String[]>of(command(REF)),
                                ok(REF));

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
        assertThat(git.calls).as("receive-pack alone ran").containsExactly(List.of("receive-pack"));
        assertThat(heard).containsExactly("taken " + NEW);
    }

    @Test
    void aListenerThatThrowsNeverRefusesThePush() throws Exception {
        final GatePush.Answer answer =
                new GatePush(
                                MIRROR,
                                REF,
                                git,
                                pushing,
                                Duration.ofSeconds(1),
                                null,
                                null,
                                commit -> {
                                    throw new IllegalStateException("no mailbox");
                                })
                        .push(
                                List.of("receive-pack"),
                                BODY,
                                List.<String[]>of(command(REF)),
                                ok(REF));

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
    }

    @Test
    void theGateIsLeftFreeWhenGitOrTheJudgeFails() throws Exception {
        git.failing = true;
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                push(null, null)
                                        .push(
                                                List.of("receive-pack"),
                                                BODY,
                                                List.<String[]>of(command(REF)),
                                                ok(REF)))
                .isInstanceOf(IOException.class);
        assertThat(pushing.isLocked()).isFalse();

        git.failing = false;
        git.refs.put(REF, NEW);
        assertThat(
                        push(
                                        (old, commit) -> {
                                            throw new IllegalStateException("broken");
                                        },
                                        null)
                                .push(
                                        List.of("receive-pack"),
                                        BODY,
                                        List.<String[]>of(command(REF)),
                                        ok(REF)))
                .isInstanceOf(GatePush.Refused.class);
        assertThat(pushing.isLocked()).isFalse();
    }

    @Test
    void anInterruptedWaitThrowsAndKeepsTheInterrupt() {
        Thread.currentThread().interrupt();
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () ->
                                    push(null, null)
                                            .push(
                                                    List.of("receive-pack"),
                                                    BODY,
                                                    List.<String[]>of(command(REF)),
                                                    ok(REF)))
                    .isInstanceOf(IOException.class)
                    .hasMessage("interrupted while waiting for another push");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        assertThat(git.calls).isEmpty();
    }

    private GatePush push(
            final GitHttpServer.@Nullable Arrivals judge,
            final GitHttpServer.@Nullable Upstream upstream) {
        return new GatePush(
                MIRROR,
                REF,
                git,
                pushing,
                Duration.ofSeconds(1),
                judge,
                upstream,
                commit -> heard.add("taken " + commit));
    }

    private GitHttpServer.Upstream upstream(final @Nullable String said) {
        return new GitHttpServer.Upstream() {
            @Override
            public void refresh() {}

            @Override
            public @Nullable String passOn(final String ref, final String commit) {
                heard.add("passed " + ref + " " + commit);
                return said;
            }
        };
    }

    private static String[] command(final String ref) {
        return new String[] {OLD, NEW, ref};
    }

    private static java.util.function.Function<byte[], @Nullable Set<String>> ok(
            final String... refs) {
        return response -> Set.of(refs);
    }

    /** Answers show-ref from its refs, receive-pack with a fixed report, and records the rest. */
    private static final class FakeGit implements GitHttpServer.GitProcess {

        private final Map<String, String> refs = new HashMap<>();
        private final List<List<String>> calls = new ArrayList<>();
        private boolean failing;

        @Override
        public byte[] run(final List<String> arguments, final byte[] input) {
            calls.add(arguments);
            if (arguments.contains("show-ref")) {
                return refs.getOrDefault(arguments.getLast(), "")
                        .getBytes(StandardCharsets.US_ASCII);
            }
            return new byte[0];
        }

        @Override
        public void stream(
                final List<String> arguments, final Path input, final OutputStream output)
                throws IOException {
            calls.add(arguments);
            if (failing) {
                throw new IOException("receive-pack died");
            }
            output.write("report".getBytes(StandardCharsets.UTF_8));
        }

        List<List<String>> putBack() {
            return calls.stream().filter(each -> each.contains("update-ref")).toList();
        }
    }
}
