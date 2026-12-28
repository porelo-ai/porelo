package org.fuin.porelo.daemon;

import java.nio.file.Path;
import java.time.Instant;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.CommentIntake;
import org.fuin.porelo.app.gate.ReviewOpen;
import org.fuin.porelo.app.kernel.AnswerSize;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.gate.review.ReviewHolds;
import org.fuin.porelo.testing.FakeCommandRunner;

/**
 * The gate contract's parts over an empty machine, with the one a test is about put in its place.
 */
final class GateParts {

    private static final SignedMergeMethods NO_MERGES =
            new SignedMergeMethods(
                    new SignedMergeMethods.Merges(
                            asked -> {
                                throw new AssertionError("nothing is merged here");
                            },
                            (id, commit, branchCommit, fingerprint) -> {
                                throw new AssertionError("nothing is merged here");
                            },
                            id -> {}),
                    AnswerSize.MOST);

    private GateParts() {}

    /** The review's parts given, everything else an empty machine's. */
    static GateMethods.Parts comments(final Path dir, final CommentIntake.Parts comments) {
        final PoreloContext context = context(dir);
        return parts(context, comments, ReviewOpen.of(context), holds(context), () -> {});
    }

    /** The reader of open places given, everything else an empty machine's. */
    static GateMethods.Parts open(final Path dir, final ReviewOpen open) {
        final PoreloContext context = context(dir);
        return parts(context, CommentIntake.Parts.of(context), open, holds(context), () -> {});
    }

    /** The held items and their sending given, everything else an empty machine's. */
    static GateMethods.Parts holds(
            final Path dir, final ReviewHolds holds, final Runnable released) {
        final PoreloContext context = context(dir);
        return parts(
                context, CommentIntake.Parts.of(context), ReviewOpen.of(context), holds, released);
    }

    /** The held items and the mirror of every task given, everything else an empty machine's. */
    static GateMethods.Parts files(
            final Path dir, final ReviewHolds holds, final GateMethods.Mirrors mirrors) {
        final GateMethods.Parts parts = holds(dir, holds, () -> {});
        return new GateMethods.Parts(
                parts.context(),
                parts.comments(),
                parts.open(),
                parts.holds(),
                parts.released(),
                parts.begin(),
                parts.pullRequests(),
                parts.reviews(),
                parts.merges(),
                mirrors);
    }

    /** What shows and makes merges given, everything else an empty machine's. */
    static GateMethods.Parts merges(final Path dir, final SignedMergeMethods merges) {
        final PoreloContext context = context(dir);
        final GateMethods.Parts parts =
                parts(
                        context,
                        CommentIntake.Parts.of(context),
                        ReviewOpen.of(context),
                        holds(context),
                        () -> {});
        return new GateMethods.Parts(
                context,
                parts.comments(),
                parts.open(),
                parts.holds(),
                parts.released(),
                parts.begin(),
                parts.pullRequests(),
                parts.reviews(),
                merges,
                parts.mirrors());
    }

    private static GateMethods.Parts parts(
            final PoreloContext context,
            final CommentIntake.Parts comments,
            final ReviewOpen open,
            final ReviewHolds holds,
            final Runnable released) {
        return new GateMethods.Parts(
                context,
                comments,
                open,
                holds,
                released,
                task -> {
                    throw new AssertionError("no run is begun here");
                },
                new PullRequestPages(Instant::now),
                new KeptReviews(Instant::now),
                NO_MERGES,
                held -> {
                    throw new AssertionError("no mirror is read here");
                });
    }

    private static ReviewHolds holds(final PoreloContext context) {
        return new HoldJournal(context.paths().gate().reviewHolds());
    }

    private static PoreloContext context(final Path dir) {
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                args -> 0);
    }
}
