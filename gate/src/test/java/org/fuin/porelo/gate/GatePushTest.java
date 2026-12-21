package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Test for {@link GatePush} over a fake git, judge and upstream: the gate's push without a socket
 * or HTTP.
 */
class GatePushTest {

    private static final String REF = GitGate.INCOMING + "t";
    private static final String STAGE = GitGate.ARRIVING + "t";
    private static final String RESCUE = GitGate.INCOMING + "t-rescued";
    private static final String OLD = "1".repeat(40);
    private static final String NEW = "2".repeat(40);
    private static final String ZERO = GitHttpServer.ZERO;

    @TempDir Path dir;

    private Path mirror;
    private final FakeGit git = new FakeGit();
    private final List<String> heard = new ArrayList<>();
    private final ReentrantLock pushing = new ReentrantLock();

    @BeforeEach
    void mirror() {
        mirror = dir.resolve("mirror.git");
    }

    @Test
    void aJudgedPushMovesTheTasksRefOnlyOnceItIsJudgedPassedOnAndTold() throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);

        final GatePush.Answer answer =
                push(
                                (old, commit) -> {
                                    heard.add("judged " + old + " " + commit + " " + tip(REF));
                                    return null;
                                },
                                upstream(null))
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer)
                .isEqualTo(new GatePush.Landed("report".getBytes(StandardCharsets.UTF_8)));
        assertThat(heard)
                .as("the task's ref still held the old commit while the push was judged")
                .containsExactly(
                        "judged " + OLD + " " + NEW + " " + OLD,
                        "passed " + REF + " " + NEW,
                        "taken " + NEW);
        assertThat(git.refs).containsEntry(REF, NEW).doesNotContainKey(STAGE);
        assertThat(pushing.isLocked()).as("the next push may come").isFalse();
    }

    @Test
    void receivePackWritesTheStagingRefAloneWhichIsShownToItAndItsAnswerNamesTheTasksRef()
            throws Exception {
        // Harm: receive-pack wrote the task's ref before its judge decided.
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);
        git.answer = "000eunpack ok\n001eok " + STAGE + "\n0000";
        final Path body = body(command(REF));

        final GatePush.Answer answer =
                push((old, commit) -> null, null)
                        .push(receivePack(), body, commands(command(REF)), ok(REF));

        assertThat(new String(((GatePush.Landed) answer).response(), StandardCharsets.UTF_8))
                .isEqualTo("000eunpack ok\n001eok " + REF + "\n0000");
        assertThat(PktLine.commands(Files.readAllBytes(body)))
                .as("what receive-pack read")
                .singleElement()
                .satisfies(each -> assertThat(each[2]).isEqualTo(STAGE));
        assertThat(git.received)
                .containsExactly(
                        "--git-dir",
                        mirror.toString(),
                        "-c",
                        "receive.hideRefs=!" + STAGE,
                        "receive-pack",
                        "--stateless-rpc");
        assertThat(git.stagedAtReceive).as("set to the task's ref before").isEqualTo(OLD);
    }

    @Test
    void whatAnEndedGateLeftOnTheStagingRefIsSetBackBeforeReceivePack() throws Exception {
        // Harm: the next push was judged from work nobody had judged.
        git.refs.put(REF, OLD);
        git.refs.put(STAGE, "3".repeat(40));
        git.receives.put(STAGE, NEW);

        push(
                        (old, commit) -> {
                            heard.add("judged " + old + " " + commit);
                            return null;
                        },
                        null)
                .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(git.stagedAtReceive).isEqualTo(OLD);
        assertThat(heard).containsExactly("judged " + OLD + " " + NEW, "taken " + NEW);
        assertThat(git.refs).containsEntry(REF, NEW);
    }

    @Test
    void aJudgedRefusalLeavesTheTasksRefAndPassesOnAndTellsNothing() throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);

        final GatePush.Answer answer =
                push((old, commit) -> "unsigned", upstream(null))
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer).isEqualTo(new GatePush.Refused("unsigned"));
        assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
        assertThat(heard).isEmpty();
    }

    @Test
    void aJudgeThatCannotJudgeRefusesAsForARefusal() throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);

        final GatePush.Answer answer =
                push(
                                (old, commit) -> {
                                    throw new IOException("no key");
                                },
                                null)
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer)
                .isEqualTo(
                        new GatePush.Refused("commit " + NEW + " could not be judged; push again"));
        assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
    }

    @Test
    void aJudgeThatFailsUncheckedLeavesTheTasksRefAndNamesNoInternals() throws Exception {
        // Harm: the unjudged commit stays, and the next push takes it for checked history.
        for (final Throwable failure :
                List.of(new GateException("git --git-dir /srv/x"), new StackOverflowError("x"))) {
            git.refs.put(REF, OLD);
            git.receives.put(STAGE, NEW);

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
                                    receivePack(),
                                    body(command(REF)),
                                    commands(command(REF)),
                                    ok(REF));

            assertThat(answer)
                    .isEqualTo(
                            new GatePush.Refused(
                                    "commit " + NEW + " could not be judged; push again"));
            assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
        }
        assertThat(heard).as("nothing passed on or told").isEmpty();
    }

    @Test
    void anUpstreamThatRefusesLeavesTheJudgedTasksRefAndSaysItsWordsOnOneLine() throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, NEW);

        final GatePush.Answer answer =
                push((old, commit) -> null, upstream("  protected\nbranch "))
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer).isEqualTo(new GatePush.Refused("protected branch"));
        assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
        assertThat(heard).containsExactly("passed " + REF + " " + NEW);
    }

    @Test
    void anUnjudgedGatesUpstreamThatRefusesPutsTheRefBack() throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(REF, NEW);

        final GatePush.Answer answer =
                push(null, upstream("protected"))
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer).isEqualTo(new GatePush.Refused("protected"));
        assertThat(git.refs).containsEntry(REF, OLD);
    }

    @Test
    void aNewRefRefusedLeavesNoRef() throws Exception {
        git.receives.put(STAGE, NEW);
        final String[] create = {ZERO, NEW, REF};

        push((old, commit) -> "no", null)
                .push(receivePack(), body(create), commands(create), ok(REF));

        assertThat(git.refs).doesNotContainKey(REF).doesNotContainKey(STAGE);
    }

    @Test
    void aNewRefTakenIsCreatedOnlyWhereNoneStands() throws Exception {
        git.receives.put(STAGE, NEW);
        final String[] create = {ZERO, NEW, REF};
        // A ref that appears meanwhile, which a create must not replace.
        git.appearing.put(REF, OLD);

        final GatePush.Answer answer =
                push((old, commit) -> null, null)
                        .push(receivePack(), body(create), commands(create), ok(REF));

        assertThat(answer)
                .isEqualTo(
                        new GatePush.Refused(
                                "the task's ref moved while this push was judged; nothing was"
                                        + " taken - push again"));
        assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
    }

    @Test
    void whatReceivePackDidNotWriteIsNeitherJudgedNorPassedOn() throws Exception {
        // receive-pack refused it: the staging ref still stands where it was set.
        git.refs.put(REF, OLD);

        final GatePush.Answer answer =
                push((old, commit) -> "never asked", upstream("never asked"))
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok());

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
        assertThat(heard).as("judged, passed on and told of nothing").isEmpty();
        assertThat(git.refs).containsEntry(REF, OLD).doesNotContainKey(STAGE);
    }

    @Test
    void theRescueBesideTheTasksRefIsNeitherJudgedPassedOnNorTold() throws Exception {
        git.receives.put(RESCUE, NEW);

        final GatePush.Answer answer =
                push(
                                (old, commit) -> {
                                    heard.add("judged");
                                    return "no";
                                },
                                upstream(null))
                        .push(
                                receivePack(),
                                body(command(RESCUE)),
                                commands(command(RESCUE)),
                                ok(RESCUE));

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
        assertThat(heard).isEmpty();
        assertThat(git.refs).containsEntry(RESCUE, NEW).doesNotContainKey(REF);
    }

    @Test
    void whatReceivePackDidNotWriteIsNotToldAsTakenWhereItSentNoReport() throws Exception {
        // Harm: a push that asked for no report and was refused was recorded as taken, unjudged.
        git.refs.put(REF, OLD);

        push((old, commit) -> null, null)
                .push(receivePack(), body(command(REF)), commands(command(REF)), response -> null);

        assertThat(heard).isEmpty();
        assertThat(git.refs).containsEntry(REF, OLD);
    }

    @Test
    void aRefReceivePackDidNotReportOkIsNotToldAsTaken() throws Exception {
        git.receives.put(REF, NEW);

        push(null, null).push(receivePack(), body(command(REF)), commands(command(REF)), ok());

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
                    new GatePush(
                                    mirror,
                                    REF,
                                    git,
                                    pushing,
                                    Duration.ofMillis(50),
                                    (old, commit) -> null,
                                    null,
                                    null)
                            .push(
                                    receivePack(),
                                    body(command(REF)),
                                    commands(command(REF)),
                                    ok(REF));

            assertThat(answer)
                    .isEqualTo(
                            new GatePush.Busy(
                                    "another push of this task was judged or passed on for longer"
                                            + " than 0 seconds; nothing was taken - push again"));
            assertThat(git.calls).as("git never ran").isEmpty();
        } finally {
            done.countDown();
            other.join();
        }
    }

    @Test
    void aDeletionIsNeitherJudgedNorToldAndDeletesTheTasksRef() throws Exception {
        git.refs.put(REF, OLD);
        git.receives.put(STAGE, ZERO);
        final String[] delete = {OLD, ZERO, REF};

        final GatePush.Answer answer =
                push(
                                (old, commit) -> {
                                    heard.add("judged");
                                    return "no";
                                },
                                null)
                        .push(receivePack(), body(delete), commands(delete), ok(REF));

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
        assertThat(heard).as("judged and told of nothing").isEmpty();
        assertThat(git.refs).doesNotContainKey(REF).doesNotContainKey(STAGE);
    }

    @Test
    void aGateThatNeitherJudgesNorPassesOnReadsNoRefAndTellsTheListener() throws Exception {
        final GatePush.Answer answer =
                push(null, null)
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
        assertThat(git.calls).as("receive-pack alone ran").containsExactly(receivePack());
        assertThat(heard).containsExactly("taken " + NEW);
    }

    @Test
    void aListenerThatThrowsNeverRefusesThePush() throws Exception {
        final GatePush.Answer answer =
                new GatePush(
                                mirror,
                                REF,
                                git,
                                pushing,
                                Duration.ofSeconds(1),
                                null,
                                null,
                                commit -> {
                                    throw new IllegalStateException("no mailbox");
                                })
                        .push(receivePack(), body(command(REF)), commands(command(REF)), ok(REF));

        assertThat(answer).isInstanceOf(GatePush.Landed.class);
    }

    @Test
    void theGateIsLeftFreeWhenGitOrTheJudgeFails() throws Exception {
        git.failing = true;
        assertThatThrownBy(
                        () ->
                                push((old, commit) -> null, null)
                                        .push(
                                                receivePack(),
                                                body(command(REF)),
                                                commands(command(REF)),
                                                ok(REF)))
                .isInstanceOf(IOException.class);
        assertThat(pushing.isLocked()).isFalse();
        assertThat(git.refs).doesNotContainKey(REF).doesNotContainKey(STAGE);

        git.failing = false;
        git.receives.put(STAGE, NEW);
        assertThat(
                        push(
                                        (old, commit) -> {
                                            throw new IllegalStateException("broken");
                                        },
                                        null)
                                .push(
                                        receivePack(),
                                        body(command(REF)),
                                        commands(command(REF)),
                                        ok(REF)))
                .isInstanceOf(GatePush.Refused.class);
        assertThat(pushing.isLocked()).isFalse();
    }

    @Test
    void anInterruptedWaitThrowsAndKeepsTheInterrupt() throws Exception {
        final Path body = body(command(REF));
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(
                            () ->
                                    push(null, null)
                                            .push(
                                                    receivePack(),
                                                    body,
                                                    commands(command(REF)),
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
                mirror,
                REF,
                git,
                pushing,
                Duration.ofSeconds(1),
                judge,
                upstream,
                commit -> heard.add("taken " + commit));
    }

    private List<String> receivePack() {
        return List.of("--git-dir", mirror.toString(), "receive-pack", "--stateless-rpc");
    }

    private String tip(final String ref) {
        return git.refs.getOrDefault(ref, ZERO);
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

    private static List<String[]> commands(final String[]... commands) {
        return List.of(commands);
    }

    /** Writes a request whose commands are these, as a client sends them, and a pack after. */
    private Path body(final String[]... commands) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean first = true;
        for (final String[] command : commands) {
            out.writeBytes(
                    PktLine.packetLine(
                            String.join(" ", command)
                                    + (first ? "\0report-status side-band-64k" : "")
                                    + "\n"));
            first = false;
        }
        out.writeBytes("0000PACK".getBytes(StandardCharsets.US_ASCII));
        final Path body = Files.createTempFile(dir, "request-", ".git");
        Files.write(body, out.toByteArray());
        return body;
    }

    private static java.util.function.Function<byte[], @Nullable Set<String>> ok(
            final String... refs) {
        return response -> Set.of(refs);
    }

    /**
     * Keeps refs as git does: show-ref and for-each-ref read them, update-ref sets and deletes them
     * under its compare, and receive-pack writes what a test said it would.
     */
    private static final class FakeGit implements GitHttpServer.GitProcess {

        private final Map<String, String> refs = new HashMap<>();
        private final Map<String, String> receives = new HashMap<>();
        private final Map<String, String> appearing = new HashMap<>();
        private final List<List<String>> calls = new ArrayList<>();
        private List<String> received = List.of();
        private @Nullable String stagedAtReceive;
        private String answer = "report";
        private boolean failing;

        @Override
        public byte[] run(final List<String> arguments, final byte[] input) throws IOException {
            calls.add(arguments);
            if (arguments.contains("show-ref") || arguments.contains("for-each-ref")) {
                return refs.getOrDefault(arguments.getLast(), "")
                        .getBytes(StandardCharsets.US_ASCII);
            }
            final int at = arguments.indexOf("update-ref");
            if (at >= 0) {
                update(arguments.subList(at + 1, arguments.size()));
            }
            return new byte[0];
        }

        /** {@code [-d] <ref> [<new>] [<old>]}, as update-ref takes them. */
        private void update(final List<String> arguments) throws IOException {
            final boolean delete = "-d".equals(arguments.getFirst());
            final String ref = arguments.get(delete ? 1 : 0);
            refs.putAll(appearing);
            appearing.clear();
            if (arguments.size() > 2) {
                final String expected = arguments.get(2);
                final String now = refs.getOrDefault(ref, ZERO);
                if (!expected.equals(now)) {
                    throw new IOException("cannot lock ref '" + ref + "'");
                }
            }
            if (delete) {
                refs.remove(ref);
            } else {
                refs.put(ref, arguments.get(1));
            }
        }

        @Override
        public void stream(
                final List<String> arguments, final Path input, final OutputStream output)
                throws IOException {
            calls.add(arguments);
            if (failing) {
                throw new IOException("receive-pack died");
            }
            received = arguments;
            stagedAtReceive = refs.get(STAGE);
            receives.forEach(
                    (ref, commit) -> {
                        if (ZERO.equals(commit)) {
                            refs.remove(ref);
                        } else {
                            refs.put(ref, commit);
                        }
                    });
            receives.clear();
            output.write(answer.getBytes(StandardCharsets.UTF_8));
        }
    }
}
