package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.fuin.porelo.core.process.BoundedCommandRunner;
import org.fuin.porelo.core.process.BoundedPrograms;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.BoundedCommand;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What a task pushes is read under a limit: a push past it is said to be too large, stays waiting
 * and can be rejected, and nobody else's work and no other program on the machine suffers for it.
 */
class ReviewLimitTest extends GitGateFixture {

    private static final long SMALL = 64L * 1024 * 1024;

    private final List<List<String>> asked = new CopyOnWriteArrayList<>();

    private final CommandRunner watched =
            command -> {
                asked.add(command.arguments());
                return runner.run(command);
            };

    private GitGate gate(final GateMode mode, final long listed) {
        return new GitGate(watched, mirror, mode, root.resolve("upstream.git").toString(), null)
                .limitedBy(LimitFactors.DEFAULT)
                .readingAtMost(listed);
    }

    private GitGate gate(final long memory) {
        return new GitGate(watched, mirror, GateMode.OFFLINE, null)
                .readingWithin(
                        new BoundedGit.Limit(
                                memory, Duration.ofMinutes(1), BoundedGit.Limit.PRLIMIT));
    }

    private static void refused(final String commit, final ThrowingCallable read) {
        assertThat(catchThrowable(read))
                .isInstanceOfSatisfying(
                        GateException.TooLargeToReview.class,
                        ex -> assertThat(ex.commit()).isEqualTo(commit))
                .hasMessageContaining("too large");
    }

    @BeforeEach
    void mirror() {
        git(root, "init", "-q", "--bare", "-b", "main", mirror.toString());
    }

    /** Lets a commit wait whose message alone takes more than {@link #SMALL}. */
    private String heavy(final String name) throws IOException {
        final Path message = root.resolve("message");
        Files.writeString(message, "a line of a message\n".repeat(6_000_000));
        final String commit =
                git(work, "commit-tree", "HEAD^{tree}", "-p", "HEAD", "-F", message.toString())
                        .trimmedOutput();
        git(work, "push", mirror.toString(), commit + ":" + GitGate.refOf(name));
        return commit;
    }

    @Test
    void aPushPastTheLimitIsRefusedBeforeItIsCompared() throws Exception {
        pushAs("large");
        final GitGate gate = gate(BoundedGit.Limit.MEMORY).readingAtMost(3);
        final String commit = gate.pendingWork("large").commit();
        asked.clear();

        refused(commit, () -> gate.rankedReview("large", null));
        refused(commit, () -> gate.review("large", null));
        refused(commit, () -> gate.checkout("large", root.resolve("opened")));
        refused(commit, () -> gate(GateMode.GATEKEEPING, 3).approvable("large"));
        refused(commit, () -> gate(GateMode.GATEKEEPING, 3).approve("large", "main", commit));

        assertThat(asked).noneMatch(each -> each.contains("diff"));
        assertThat(root.resolve("opened")).doesNotExist();
        assertThat(gate.pending()).containsExactly("large");
    }

    @Test
    void aPushWithinTheLimitIsReadAsBefore() throws Exception {
        pushAs("plain");
        final GitGate gate = gate(BoundedGit.Limit.MEMORY);

        final ReviewRanking.Review review = gate.rankedReview("plain", null);

        assertThat(review.files()).extracting(ReviewRanking.File::path).contains("plain.txt");
        assertThat(review.patch()).contains("written by the agent");
        assertThat(asked)
                .filteredOn(each -> each.contains("diff"))
                .isNotEmpty()
                .allMatch(each -> each.contains("--data=" + BoundedGit.Limit.MEMORY));
    }

    @Test
    void aPushPastTheLimitHidesNobodyElsesWork() throws Exception {
        pushAs("plain");
        final String commit = heavy("large");
        final GitGate gate = gate(SMALL);

        refused(commit, () -> gate.made(gate.pendingWork("large"), null));

        assertThat(gate.pendingDetail())
                .extracting(PendingPush::name)
                .containsExactlyInAnyOrder("plain", "large");
        assertThat(gate.pendingDetail())
                .filteredOn(each -> each.name().equals("plain"))
                .singleElement()
                .satisfies(
                        each -> {
                            assertThat(each.subject()).isEqualTo("add plain.txt");
                            assertThat(each.at()).isAfter(java.time.Instant.EPOCH);
                        });
        assertThat(gate.pendingWork("large").commit()).isEqualTo(commit);
        assertThat(gate.rankedReview("plain", null).files()).isNotEmpty();
    }

    // Harm: the watch over every project compares a crafted push and takes the machine's memory,
    // or one such push ends the measure of the whole repository.
    @Test
    void whatWaitsIsComparedWithTheUpstreamUnderTheLimit() throws Exception {
        pushAs("landed");
        final Path upstream = root.resolve("central.git");
        git(root, "init", "-q", "--bare", "-b", "main", upstream.toString());
        git(work, "push", "-q", upstream.toString(), "HEAD:refs/heads/main");
        git(work, "push", "-q", mirror.toString(), "HEAD:refs/heads/main");
        git(root, "--git-dir", mirror.toString(), "remote", "add", "origin", upstream.toString());
        heavy("large");
        final BoundedGit small =
                new BoundedGit(
                        runner,
                        new BoundedGit.Limit(
                                SMALL, Duration.ofMinutes(1), BoundedGit.Limit.PRLIMIT));

        final UpstreamDistance.Distance measured =
                UpstreamDistance.measure(
                        runner,
                        () -> small::runAsIs,
                        mirror,
                        GateMode.GATEKEEPING,
                        GitCredentials.NONE);
        asked.clear();
        UpstreamDistance.measure(
                watched, mirror, GateMode.GATEKEEPING, GitCredentials.NONE, LimitFactors.DEFAULT);

        assertThat(measured.reason())
                .as("%s", measured.detail())
                .isEqualTo(UpstreamDistance.Reason.MEASURED);
        assertThat(measured.alreadyUpstream()).containsExactly("landed");
        assertThat(asked)
                .filteredOn(each -> each.contains("merge-base"))
                .hasSize(2)
                .allMatch(each -> each.contains("--data=" + BoundedGit.Limit.MEMORY));
    }

    // Harm: asking whether waiting work landed takes the machine's memory.
    @Test
    void whetherWorkLandedIsAskedUnderTheLimit() throws Exception {
        pushAs("plain");
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "-q", "--bare", "-b", "main", upstream.toString());
        git(work, "push", "-q", upstream.toString(), "HEAD:refs/heads/main");
        final GitGate gate = gate(GateMode.GATEKEEPING, BoundedGit.Limit.MEMORY);

        assertThat(gate.landed("plain", "main").landed()).isTrue();

        assertThat(asked)
                .filteredOn(each -> each.contains("merge-base"))
                .isNotEmpty()
                .allMatch(each -> each.contains("--data=" + BoundedGit.Limit.MEMORY));
    }

    @Test
    void aPatchIsNotWrittenPastWhatOneReviewReads() throws Exception {
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit("wide.txt", "written by the agent");
        final Path file = root.resolve("written");
        final BoundedGit git =
                new BoundedGit(
                                runner,
                                new BoundedGit.Limit(
                                        BoundedGit.Limit.MEMORY,
                                        Duration.ofMinutes(1),
                                        BoundedGit.Limit.PRLIMIT))
                        .writingAtMost(10);

        assertThat(
                        catchThrowable(
                                () ->
                                        git.run(
                                                Command.of(
                                                        "git",
                                                        "-C",
                                                        work.toString(),
                                                        "log",
                                                        "-p",
                                                        "--output=" + file))))
                .isInstanceOf(BoundedGit.Exceeded.class);
        assertThat(Files.size(file)).isLessThanOrEqualTo(10);
    }

    @Test
    void whatActsOnAWaitingPushIsHeldToTheMemoryToo() throws Exception {
        pushAs("plain");
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "-q", "--bare", "-b", "main", upstream.toString());
        final String began = git(work, "rev-parse", "HEAD").trimmedOutput();
        git(work, "push", "-q", upstream.toString(), began + ":refs/heads/main");
        Files.writeString(work.resolve("wide.txt"), "a line of a file\n".repeat(8_000_000));
        git(work, "add", "wide.txt");
        git(work, "commit", "-q", "-m", "a wide file");
        final String commit = git(work, "rev-parse", "HEAD").trimmedOutput();
        git(work, "push", "-q", mirror.toString(), commit + ":" + GitGate.refOf("large"));
        final GitGate gate =
                gate(GateMode.GATEKEEPING, Long.MAX_VALUE / 4)
                        .readingWithin(
                                new BoundedGit.Limit(
                                        SMALL, Duration.ofMinutes(1), BoundedGit.Limit.PRLIMIT));

        refused(commit, () -> gate.checkout("large", root.resolve("opened")));
        refused(commit, () -> gate.approveSigned("large", "main", root.resolve("merge"), commit));

        assertThat(gate.pending()).contains("large");
        assertThat(git(root, "--git-dir", upstream.toString(), "rev-parse", "main").trimmedOutput())
                .isEqualTo(began);

        asked.clear();
        gate.approve("plain", "porelo/plain", gate.pendingWork("plain").commit());

        assertThat(asked)
                .filteredOn(each -> each.contains("push"))
                .isNotEmpty()
                .allMatch(each -> each.contains("--data=" + SMALL));
    }

    // Harm: a crafted repository takes the machine's memory while its main is written for a task.
    @Test
    void aReadingCopyOfMainPastTheLimitIsRefused() throws Exception {
        pushAs("plain");
        Files.writeString(work.resolve("wide.txt"), "a line of a file\n".repeat(8_000_000));
        git(work, "add", "wide.txt");
        git(work, "commit", "-q", "-m", "a wide file");
        git(work, "push", "-q", mirror.toString(), "HEAD:refs/heads/main");
        final GitGate gate = gate(SMALL);

        assertThat(catchThrowable(() -> gate.readMain(root.resolve("read"))))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("git " + BoundedCommand.reached(SMALL));
        assertThat(asked)
                .filteredOn(each -> each.contains("porelo-read-main"))
                .singleElement()
                .satisfies(each -> assertThat(each).contains("--data=" + SMALL));
    }

    // Harm: over a runner with a bound of its own a review's refusal turns into a failed command.
    @Test
    void aHeldGitOverABoundedRunnerRefusesInItsOwnWords() throws Exception {
        pushAs("plain");
        final String commit = heavy("large");
        final BoundedGit small =
                new BoundedGit(
                        new BoundedCommandRunner(),
                        new BoundedGit.Limit(
                                SMALL, Duration.ofMinutes(1), BoundedGit.Limit.PRLIMIT));

        assertThat(
                        catchThrowable(
                                () ->
                                        small.run(
                                                Command.of(
                                                        "git",
                                                        "--git-dir",
                                                        mirror.toString(),
                                                        "log",
                                                        "-1",
                                                        commit))))
                .isInstanceOf(BoundedGit.Exceeded.class);
    }

    // Harm: one project whose git met its bound is measured as nothing, and nobody hears why.
    @Test
    void aMeasureWhoseGitMetItsBoundIsRecordedAsFailedWithTheReason() throws Exception {
        final Path upstream = root.resolve("central.git");
        pushAs("plain");
        git(root, "init", "-q", "--bare", "-b", "main", upstream.toString());
        git(work, "push", "-q", upstream.toString(), "HEAD:refs/heads/main");
        git(root, "--git-dir", mirror.toString(), "remote", "add", "origin", upstream.toString());
        final CommandRunner exhausted =
                command -> {
                    if (command.arguments().contains("rev-list")) {
                        throw CommandException.outOfMemory(
                                new CommandResult(command, 128, "", ""), BoundedPrograms.GIT);
                    }
                    return runner.run(command);
                };

        final UpstreamDistance.Distance measured =
                UpstreamDistance.measure(
                        exhausted,
                        mirror,
                        GateMode.GATEKEEPING,
                        GitCredentials.NONE,
                        LimitFactors.DEFAULT);

        assertThat(measured.reason()).isEqualTo(UpstreamDistance.Reason.FAILED);
        assertThat(measured.detail()).endsWith(BoundedCommand.reached(BoundedPrograms.GIT));
    }
}
