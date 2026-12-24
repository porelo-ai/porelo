package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.gate.PullRequestPlace;
import org.fuin.porelo.app.gate.RecordedTaskRights;
import org.fuin.porelo.app.gate.RunPlaceCheck;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.task.PullRequestPins;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.PullRequestFacts;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.PullRequestState;
import org.fuin.porelo.gate.review.Push;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.testing.RecordedHere;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An author's pin at its own pull request, as the daemon assembles it: the real role over a
 * stand-in of what the task's gate forwarded, and a stand-in of where the task stands.
 */
class ReviewPartsTest {

    private static final String TASK = "porelo-uc-shop-1";

    private static final String ID = "c".repeat(64);

    private static final String HEAD = "a".repeat(40);

    private static final String UPSTREAM = "https://review.stub.invalid/uc/shop.git";

    private static final String BRANCH = "porelo/shop-1";

    private static final PullRequestRef REF =
            PullRequestRef.of(URI.create("https://review.stub.invalid/uc/shop/pull/7"));

    @TempDir Path dir;

    private final List<String> asked = new ArrayList<>();

    /** The real rights over a task that recorded own work, as a start naming no part does. */
    private RecordedTaskRights role(final Optional<String> forwarded) throws IOException {
        new RunPlace(TaskParts.ownWork(), null, TASK)
                .writeTo(Files.createDirectories(dir.resolve("state").resolve(TASK)));
        return new RecordedTaskRights(
                task -> dir.resolve("state").resolve(task),
                task -> dir.resolve("record").resolve(task),
                new RecordedTaskRights.Entries() {
                    @Override
                    public boolean held(final org.fuin.porelo.gate.review.ReviewNeed need) {
                        return false;
                    }
                },
                (ref, place, function) -> {
                    throw new org.fuin.porelo.gate.review.PlaceUnreadable(
                            org.fuin.porelo.gate.review.PlaceUnreadable.Reason.UNKNOWN_FORGE,
                            "no instance is named");
                },
                (forge, entry) -> {
                    throw new UnsupportedOperationException();
                },
                task -> Optional.empty(),
                (task, upstream, branch) -> {
                    asked.add(task + " " + upstream + " " + branch);
                    return forwarded;
                });
    }

    private ReviewParts.Author author() throws Exception {
        final Path state = Files.createDirectories(dir.resolve("state").resolve(TASK));
        return new ReviewParts.Author(
                new PullRequestPins.TaskGate(
                        dir.resolve("mirror"),
                        state,
                        dir.resolve("record"),
                        dir.resolve("pinned").resolve("shop-1.git"),
                        "shop-1",
                        "uc",
                        "shop",
                        "shop-1"),
                ID,
                UPSTREAM,
                BRANCH);
    }

    private static PullRequestFacts factsAt(final String head) {
        return new PullRequestFacts(
                REF,
                UPSTREAM,
                head,
                "b".repeat(40),
                "d".repeat(40),
                PullRequestState.OPEN,
                false,
                null,
                null,
                null,
                null);
    }

    @Test
    void anAuthorWhoseGateForwardedTheHeadIsPinnedThereAsItsOwnPush() throws Exception {
        final ReviewParts.Author at = author();
        final PullRequestPlace.AuthorPins pins =
                ReviewParts.authorPins(role(Optional.of(HEAD)), task -> at);

        final Push pinned = pins.pin(TASK, factsAt(HEAD));

        assertThat(asked)
                .as("the task's gate asked for its upstream and branch")
                .containsExactly(TASK + " " + UPSTREAM + " " + BRANCH);
        assertThat(pinned)
                .as("its own push at the head, against the merge base")
                .isEqualTo(new Push("uc", "shop", "shop-1", HEAD, "d".repeat(40), ID));
    }

    // Harm: a task's row and its records name another pull request than the author works at.
    @Test
    void anAuthorsPullRequestKeepsTheNumberTheForgeGave() throws Exception {
        final ReviewParts.Author at = author();
        final PullRequestPlace.AuthorPins pins =
                ReviewParts.authorPins(role(Optional.of(HEAD)), task -> at);
        final Path state = dir.resolve("state").resolve(TASK);
        final Path record = Files.createDirectories(dir.resolve("record"));
        for (final Path kept : List.of(state, record)) {
            RunPlace.atPullRequest(TaskParts.ownWork(), TASK, REF.url().toString()).writeTo(kept);
        }

        pins.pin(TASK, numbered(factsAt(HEAD), 41L));

        for (final Path kept : List.of(state, record)) {
            assertThat(RunPlace.readFrom(kept).pullRequestNumber()).as("in " + kept).isEqualTo(41L);
        }
    }

    // Harm: the two copies of a task's place differ, so the task can never be pinned again.
    @Test
    void aNumberThatCannotBeKeptLeavesBothCopiesAsTheyWere() throws Exception {
        final ReviewParts.Author at = author();
        final PullRequestPlace.AuthorPins pins =
                ReviewParts.authorPins(role(Optional.of(HEAD)), task -> at);
        final Path state = dir.resolve("state").resolve(TASK);
        final Path record = Files.createDirectories(dir.resolve("record"));
        final RunPlace before =
                RunPlace.atPullRequest(TaskParts.ownWork(), TASK, REF.url().toString());
        for (final Path kept : List.of(state, record)) {
            before.writeTo(kept);
        }
        Files.setPosixFilePermissions(
                state, java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"));
        try {
            assertThatThrownBy(() -> pins.pin(TASK, numbered(factsAt(HEAD), 41L)))
                    .isInstanceOf(PlaceUnreadable.class);
        } finally {
            Files.setPosixFilePermissions(
                    state, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }

        for (final Path kept : List.of(state, record)) {
            assertThat(RunPlace.readFrom(kept)).as("in " + kept).isEqualTo(before);
        }
    }

    private static PullRequestFacts numbered(final PullRequestFacts facts, final long number) {
        return new PullRequestFacts(
                facts.ref(),
                facts.repository(),
                facts.head(),
                facts.base(),
                facts.mergeBase(),
                facts.state(),
                facts.approved(),
                facts.mergeCommit(),
                facts.mergedHead(),
                facts.decidedAt(),
                facts.viewer(),
                number);
    }

    @Test
    void anAuthorWhoseGateForwardedAnotherHeadIsRefusedAsNotTheTasksPush() throws Exception {
        final ReviewParts.Author at = author();
        final PullRequestPlace.AuthorPins pins =
                ReviewParts.authorPins(role(Optional.of("e".repeat(40))), task -> at);

        assertThatThrownBy(() -> pins.pin(TASK, factsAt(HEAD)))
                .as("a head its gate never forwarded")
                .isInstanceOfSatisfying(
                        PlaceUnreadable.class,
                        ex ->
                                assertThat(ex.getCause())
                                        .as("the contract's refusal kept as its cause")
                                        .isInstanceOfSatisfying(
                                                RunPlaceCheck.Refused.class,
                                                refused ->
                                                        assertThat(refused.refusal().error())
                                                                .as("its error")
                                                                .isEqualTo("NotTheTasksPush")));
    }

    @Test
    void anAuthorWhoseTaskRecordsNoBranchIsNotPinnedAndItsGateIsNotAsked() throws IOException {
        final PullRequestPlace.AuthorPins pins =
                ReviewParts.authorPins(
                        role(Optional.of(HEAD)),
                        task -> {
                            throw new PlaceUnreadable(
                                    PlaceUnreadable.Reason.NOT_IN_PROJECT, "no branch recorded");
                        });

        assertThatThrownBy(() -> pins.pin(TASK, factsAt(HEAD)))
                .as("nothing to ask the gate about")
                .isInstanceOf(PlaceUnreadable.class);
        assertThat(asked).as("its gate not asked").isEmpty();
    }

    @Test
    void aTasksPassAndAPersonsAreEachInTheirOwnTraceOnTheOneSendingThread() throws Exception {
        // Harm: what a task sent is shown as a step of the person whose decision came before it.
        final List<String> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
        final List<String> asking = new ArrayList<>();
        final Runnable send = () -> seen.add(traceId(RunningTelemetry.trace()));
        try (RecordedHere recorded = new RecordedHere();
                var sending = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            for (int caller = 0; caller < 2; caller++) {
                try (Span span = recorded.span()) {
                    asking.add(traceId(span.trace()));
                    ReviewParts.pass(sending, send);
                }
            }
            ReviewParts.pass(sending, send);
            sending.submit(send).get();
        }

        assertThat(asking).doesNotHaveDuplicates().doesNotContain("none");
        assertThat(seen)
                .as("the person's, the task's, one nobody asked for, and what the thread keeps")
                .containsExactly(asking.getFirst(), asking.getLast(), "none", "none");
    }

    private static String traceId(final @Nullable String trace) {
        return trace == null ? "none" : trace.split("-")[1];
    }
}
