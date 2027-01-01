package org.fuin.porelo.daemon;

import java.util.Locale;
import org.fuin.porelo.app.gate.HeldItemRows;
import org.fuin.porelo.app.model.TrustMark;
import org.fuin.porelo.contracts.daemon.gate.HeldItem;
import org.fuin.porelo.contracts.daemon.gate.HeldItemUndelivered;
import org.fuin.porelo.contracts.daemon.gate.HeldItemUndeliveredOutcome;
import org.fuin.porelo.gate.review.Body;
import org.fuin.porelo.gate.review.Direction;
import org.fuin.porelo.gate.review.ForgeReply;
import org.fuin.porelo.gate.review.Held;
import org.fuin.porelo.gate.review.HeldState;
import org.fuin.porelo.gate.review.LineAnchor;
import org.fuin.porelo.gate.review.ReviewComment;
import org.fuin.porelo.gate.review.ReviewItem;
import org.fuin.porelo.gate.review.ReviewReply;
import org.fuin.porelo.gate.review.SenderProtection;
import org.fuin.porelo.gate.review.Suggestion;
import org.fuin.porelo.gate.review.ThreadResolve;
import org.jspecify.annotations.Nullable;

/** The held items as the contract has them, member for member as the command line prints them. */
final class HeldItems {

    private HeldItems() {}

    /**
     * Returns an item: its text and suggestion exact and unescaped, a resolve as its own operation,
     * its thread and no text.
     *
     * @param held The item.
     * @return It, as the contract has it.
     */
    static HeldItem item(final Held held) {
        final Body text = ReviewItem.text(held.item());
        final HeldItem.Builder item =
                HeldItem.builder()
                        .id(held.id())
                        .task(held.task())
                        .place(held.place())
                        .direction(held.direction().name().toLowerCase(Locale.ROOT))
                        .destination(HeldItemRows.destination(held))
                        .commit(held.commit())
                        .originalCommit(held.originalCommit())
                        .text(text == null ? null : text.text())
                        .digest(held.digest())
                        .from(held.from())
                        .mark(held.unsigned() ? TrustMark.UNSIGNED : null)
                        .edited(held.edited() ? Boolean.TRUE : null)
                        .undelivered(undelivered(held))
                        .at(held.at().toString())
                        .run(held.run());
        if (held.direction() == Direction.OUTGOING) {
            final SenderProtection sender = held.protection();
            item.runtime(sender == null ? null : sender.runtime())
                    .lacks(sender == null ? null : sender.lacks())
                    .weaker(held.weaker());
        }
        switch (held.item()) {
            case ReviewComment comment -> {
                item.operation("comment");
                switch (comment.anchor()) {
                    case LineAnchor line ->
                            item.path(line.path())
                                    .side(line.side().word())
                                    .startLine((long) line.startLine())
                                    .endLine((long) line.endLine());
                }
                final Suggestion suggestion = comment.suggestion();
                if (suggestion != null) {
                    item.suggestion(suggestion.replacement());
                }
            }
            case ReviewReply reply -> item.operation("reply").thread(reply.thread());
            case ForgeReply reply -> item.operation("reply").thread(reply.thread());
            case ThreadResolve resolve -> item.operation("resolve").thread(resolve.thread());
        }
        return item.build();
    }

    /** Why a released item did not arrive, or {@code null} for one that was never sent. */
    private static @Nullable HeldItemUndelivered undelivered(final Held held) {
        if (held.state() == HeldState.NOT_DELIVERED) {
            return HeldItemUndelivered.builder()
                    .outcome(HeldItemUndeliveredOutcome.REFUSED)
                    .reason(held.reason())
                    .build();
        }
        return held.state() == HeldState.OUTCOME_UNKNOWN
                ? HeldItemUndelivered.builder().outcome(HeldItemUndeliveredOutcome.UNKNOWN).build()
                : null;
    }
}
