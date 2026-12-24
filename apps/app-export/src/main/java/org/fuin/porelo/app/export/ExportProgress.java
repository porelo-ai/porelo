package org.fuin.porelo.app.export;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * How far one signal of one destination is.
 *
 * @param done The last line that needs nothing more: taken, refused for good or not chosen.
 * @param sent The number of the last line the collector took, 0 for none.
 * @param refused How many lines it refused for good.
 * @param last The last answer that did not take a batch, or {@code null}.
 * @param totals The metrics' totals up to the line {@code done}; empty for another signal.
 */
record ExportProgress(
        ExportMark done, long sent, long refused, @Nullable Refusal last, ExportTotals totals) {

    /**
     * An answer that did not take a batch.
     *
     * @param at When.
     * @param status Its HTTP status, 0 when none came.
     * @param words The collector's own words, or what stood in the way.
     */
    record Refusal(Instant at, int status, String words) {

        /** The status and the words as one text. */
        String said() {
            final String status = this.status == 0 ? "no answer" : String.valueOf(this.status);
            return words.isBlank() ? status : status + " " + words;
        }
    }

    static ExportProgress behind(final ExportMark start) {
        return new ExportProgress(start, 0, 0, null, ExportTotals.NONE);
    }

    ExportProgress done(final ExportMark mark) {
        return new ExportProgress(mark, sent, refused, last, totals);
    }

    ExportProgress sent(final long number) {
        return new ExportProgress(done, Math.max(sent, number), refused, last, totals);
    }

    ExportProgress refused(final long more) {
        // The collector says how many, so any number may come.
        final long all = more > Long.MAX_VALUE - refused ? Long.MAX_VALUE : refused + more;
        return new ExportProgress(done, sent, all, last, totals);
    }

    ExportProgress last(final int status, final String words) {
        return new ExportProgress(
                done, sent, refused, new Refusal(Instant.now(), status, words), totals);
    }

    ExportProgress totals(final ExportTotals all) {
        return new ExportProgress(done, sent, refused, last, all);
    }
}
