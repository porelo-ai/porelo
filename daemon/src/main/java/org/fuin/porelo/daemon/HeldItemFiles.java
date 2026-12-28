package org.fuin.porelo.daemon;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Base64;
import org.fuin.porelo.contracts.daemon.common.PlaceUnreadable;
import org.fuin.porelo.contracts.daemon.gate.HeldItemFileAnswer;
import org.fuin.porelo.contracts.daemon.gate.HeldItemFileRequest;
import org.fuin.porelo.contracts.daemon.gate.HeldItemFileSide;
import org.fuin.porelo.contracts.daemon.gate.HeldItemFileWithheld;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.gate.review.Held;
import org.fuin.porelo.gate.review.HeldFile;
import org.fuin.porelo.gate.review.HeldFiles;
import org.fuin.porelo.gate.review.HeldState;
import org.fuin.porelo.gate.review.HoldRefused;
import org.fuin.porelo.gate.review.LineAnchor;
import org.fuin.porelo.gate.review.ReviewComment;
import org.fuin.porelo.gate.review.ReviewHolds;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/** Answers the file a held comment refers to, for what {@code HeldItems} lists. */
final class HeldItemFiles {

    private HeldItemFiles() {}

    /**
     * Reads the file on both sides.
     *
     * @param holds The held items.
     * @param mirrors Finds the mirror of the item's run.
     * @param limits The account's factors for how long Git may take.
     * @param request Which item.
     * @return The file.
     */
    static HeldItemFileAnswer answer(
            final ReviewHolds holds,
            final GateMethods.Mirrors mirrors,
            final LimitFactors limits,
            final HeldItemFileRequest request) {
        final String id = request.id();
        final Held held =
                holds.find(request.task(), id)
                        .orElseThrow(() -> refused(HoldRefused.Reason.NO_SUCH_ITEM, id));
        if (!(held.item() instanceof ReviewComment comment)) {
            throw new InvalidParameter("id");
        }
        if (held.state() == HeldState.LAPSED) {
            throw refused(HoldRefused.Reason.LAPSED, id);
        }
        if (!held.state().awaitsOwner()) {
            throw refused(HoldRefused.Reason.ALREADY_DECIDED, id);
        }
        final String path =
                switch (comment.anchor()) {
                    case LineAnchor line -> line.path();
                };
        final Path mirror;
        try {
            mirror = mirrors.of(held);
        } catch (org.fuin.porelo.gate.review.PlaceUnreadable ex) {
            throw new PlaceUnreadable(ex.reason().wireName(), String.valueOf(ex.getMessage()));
        }
        final HeldFile file;
        try {
            file = read(new HeldFiles(limits), mirror, held, path);
        } catch (UncheckedIOException ex) {
            // Its text names local paths and stays out of the answer.
            throw new PlaceUnreadable("Unreachable", "the task's mirror could not be read");
        }
        return HeldItemFileAnswer.builder()
                .commit(file.commit())
                .base(file.base())
                .old(side(file.before()))
                .new_(side(file.after()))
                .build();
    }

    /**
     * Reads an outdated thread's comment at the commit it was written against, which its lines are
     * of; what that commit was compared with is not known.
     */
    private static HeldFile read(
            final HeldFiles files, final Path mirror, final Held held, final String path) {
        final String original = held.originalCommit();
        return original == null
                ? files.read(mirror, held.commit(), held.compared(), path)
                : files.read(mirror, original, null, path);
    }

    private static @Nullable HeldItemFileSide side(final HeldFile.@Nullable Content content) {
        return switch (content) {
            case null -> null;
            case HeldFile.Whole whole ->
                    HeldItemFileSide.builder()
                            .content(Base64.getEncoder().encodeToString(whole.bytes()))
                            .build();
            case HeldFile.Withheld withheld ->
                    HeldItemFileSide.builder()
                            .withheld(
                                    switch (withheld) {
                                        case TOO_LARGE -> HeldItemFileWithheld.TOO_LARGE;
                                        case NOT_A_REGULAR_FILE ->
                                                HeldItemFileWithheld.NOT_AREGULAR_FILE;
                                        case COMMIT_GONE -> HeldItemFileWithheld.COMMIT_GONE;
                                    })
                            .build();
        };
    }

    private static RuntimeException refused(final HoldRefused.Reason reason, final String id) {
        return GateRefusals.hold(new HoldRefused(reason, id));
    }
}
