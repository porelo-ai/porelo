package org.fuin.porelo.daemon;

import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.kernel.AnswerSize;
import org.fuin.porelo.app.model.HostPullRequestReader;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.gate.HostPullRequest;
import org.fuin.porelo.contracts.daemon.gate.HostPullRequestRefusal;
import org.fuin.porelo.contracts.daemon.gate.HostPullRequestsRefused;
import org.fuin.porelo.contracts.daemon.gate.PullRequestsAnswer;
import org.fuin.porelo.contracts.daemon.gate.PullRequestsPageAnswer;
import org.fuin.porelo.contracts.daemon.gate.PullRequestsPaged;
import org.fuin.porelo.contracts.daemon.gate.PullRequestsReadingGone;
import org.fuin.porelo.contracts.http.InvalidParameter;

/**
 * Answers a project's open reviews in replies of one message each: the first rows with the
 * reading's reply, the rest page by page from the reading this daemon keeps for them.
 *
 * <p>A reading is the one forge read a first reply answered, a {@code PullRequests} reply or a
 * watch's snapshot, so every page is of the same rows: a second forge read for a page could have
 * moved them. Positions run through the open rows and then the ended ones. A reading is kept {@link
 * #KEPT} after its first reply, and at most the {@link #MOST_READINGS} newest, so a client asking
 * again and again holds no more; one no longer kept is answered by name, never as an empty page.
 */
final class PullRequestPages {

    /** How long a reading is kept for its pages. */
    static final Duration KEPT = Duration.ofMinutes(10);

    /** How many readings are kept at most; a new one takes the oldest one's place. */
    static final int MOST_READINGS = 16;

    private final KeptReadings<String, Reading> readings;

    /** The rows of one forge read, open first, and how many of them are open. */
    private record Reading(String project, List<HostPullRequest> rows, int open) {}

    /**
     * Creates the readings of one daemon.
     *
     * @param clock When a reading is made and when it is asked.
     */
    PullRequestPages(final InstantSource clock) {
        // No bound in bytes: a forge answer is bounded where it is read.
        this.readings = new KeptReadings<>(clock, KEPT, MOST_READINGS, Long.MAX_VALUE);
    }

    /**
     * What a reading answers, as the wire has it: a watch compares two of them to send only a
     * changed snapshot, never by its reply, whose reading is named anew each time.
     *
     * @param open The open rows.
     * @param ended The ended rows.
     * @param refused The refused repositories, empty when every repository answered.
     */
    record Snapshot(
            List<HostPullRequest> open,
            List<HostPullRequest> ended,
            List<HostPullRequestRefusal> refused) {

        /**
         * Returns what a reading answers.
         *
         * @param round The reading.
         * @return Its rows as the wire has them.
         */
        static Snapshot of(final HostPullRequestReader.Round round) {
            return new Snapshot(
                    round.open().stream().map(Snapshot::row).toList(),
                    round.ended().stream().map(Snapshot::row).toList(),
                    round.refused().stream().map(Snapshot::refusal).toList());
        }

        private static HostPullRequest row(final HostPullRequestReader.Pull pull) {
            return HostPullRequest.builder()
                    .repository(pull.repository())
                    .number(pull.number())
                    .title(pull.title())
                    .head(pull.head())
                    .author(pull.author())
                    .committer(pull.committer())
                    .trailers(pull.trailers())
                    .state(pull.state())
                    .build();
        }

        private static HostPullRequestRefusal refusal(final HostPullRequestReader.Refusal refusal) {
            final Integer status = refusal.status();
            return HostPullRequestRefusal.builder()
                    .repository(refusal.repository())
                    .reason(refusal.reason())
                    .status(status == null ? null : (Long) status.longValue())
                    .path(refusal.path())
                    .message(refusal.message())
                    .build();
        }
    }

    /**
     * Returns the reply to a reading: whole when it fits one message, else its first rows and what
     * pages the rest, the reading kept for them.
     *
     * @param project The project read.
     * @param round The reading.
     * @return The reply.
     * @throws HostPullRequestsRefused With reason {@code bounds} when the refused repositories and
     *     one row do not fit one message.
     */
    PullRequestsAnswer first(final String project, final HostPullRequestReader.Round round) {
        return first(project, Snapshot.of(round));
    }

    /**
     * Returns the reply to a reading: whole when it fits one message, else its first rows and what
     * pages the rest, the reading kept for them.
     *
     * @param project The project read.
     * @param snapshot What the reading answers.
     * @return The reply.
     * @throws HostPullRequestsRefused With reason {@code bounds} when the refused repositories and
     *     one row do not fit one message.
     */
    PullRequestsAnswer first(final String project, final Snapshot snapshot) {
        final int limit = AnswerSize.MOST;
        final List<HostPullRequest> open = snapshot.open();
        final List<HostPullRequest> ended = snapshot.ended();
        final PullRequestsAnswer whole =
                PullRequestsAnswer.builder()
                        .pullRequests(open)
                        .ended(ended)
                        // Absent when every repository answered.
                        .refused(snapshot.refused().isEmpty() ? null : snapshot.refused())
                        .build();
        if (ReviewCut.bytes(whole) <= limit) {
            return whole;
        }
        final List<HostPullRequest> rows = new ArrayList<>(open);
        rows.addAll(ended);
        final String name = KeptReadings.name();
        final PullRequestsAnswer empty =
                paged(whole, List.of(), List.of(), name, Integer.MAX_VALUE);
        final long room = limit - MessagePages.ENVELOPE - ReviewCut.bytes(empty);
        final int count = MessagePages.fitting(documents(rows), 0, room);
        if (count == 0) {
            throw new HostPullRequestsRefused(
                    "bounds", "the refused repositories and one review do not fit one message");
        }
        final PullRequestsAnswer reply =
                paged(
                        whole,
                        openOf(rows, open.size(), 0, count),
                        endedOf(rows, open.size(), 0, count),
                        name,
                        count);
        readings.keep(name, new Reading(project, List.copyOf(rows), open.size()), 0);
        return checked(reply, limit);
    }

    /** A reading's first reply: these rows, and how many the reading has and where it goes on. */
    private static PullRequestsAnswer paged(
            final PullRequestsAnswer whole,
            final List<HostPullRequest> open,
            final List<HostPullRequest> ended,
            final String reading,
            final int next) {
        return whole.toBuilder()
                .pullRequests(open)
                .ended(ended)
                .paged(
                        PullRequestsPaged.builder()
                                .reading(reading)
                                .pullRequests(whole.pullRequests().size())
                                .ended(whole.ended().size())
                                .next(next)
                                .build())
                .build();
    }

    /**
     * Returns the rows of a kept reading from a position this daemon gave.
     *
     * @param project The project the reading is of.
     * @param reading The reading's name.
     * @param from Where the page starts.
     * @return {@code pullRequests}, {@code ended} and {@code next}, absent at the reading's end.
     * @throws PullRequestsReadingGone For a reading not kept or of another project.
     * @throws InvalidParameter Naming {@code from} for a position outside the reading.
     */
    PullRequestsPageAnswer page(final String project, final String reading, final long from) {
        final int limit = AnswerSize.MOST;
        final Reading kept = readings.get(reading);
        if (kept == null || !kept.project().equals(project)) {
            throw new PullRequestsReadingGone(project, reading);
        }
        if (from < 0 || from >= kept.rows().size()) {
            throw new InvalidParameter("from");
        }
        final int start = (int) from;
        final List<HostPullRequest> rows = kept.rows();
        final long room =
                limit
                        - MessagePages.ENVELOPE
                        - ReviewCut.bytes(
                                new PullRequestsPageAnswer(
                                        List.of(), List.of(), (long) Integer.MAX_VALUE));
        final int count =
                MessagePages.fitting(documents(rows.subList(start, rows.size())), 0, room);
        if (count == 0) {
            throw new Failed("A review does not fit one message");
        }
        final int next = start + count;
        return checked(
                PullRequestsPageAnswer.builder()
                        .pullRequests(openOf(rows, kept.open(), start, count))
                        .ended(endedOf(rows, kept.open(), start, count))
                        .next(next < rows.size() ? (Long) (long) next : null)
                        .build(),
                limit);
    }

    /**
     * Returns how many readings are kept now.
     *
     * @return The count.
     */
    int kept() {
        return readings.kept();
    }

    /** Releases the readings whose keep time has passed; the daemon's sweep calls this. */
    void release() {
        readings.release();
    }

    /** The open rows of a page: a reading's rows are the open ones and then the ended ones. */
    private static List<HostPullRequest> openOf(
            final List<HostPullRequest> rows, final int open, final int from, final int count) {
        return rows.subList(Math.min(from, open), Math.min(from + count, open));
    }

    /** The ended rows of a page. */
    private static List<HostPullRequest> endedOf(
            final List<HostPullRequest> rows, final int open, final int from, final int count) {
        return rows.subList(Math.max(from, open), Math.max(from + count, open));
    }

    private static List<?> documents(final List<HostPullRequest> rows) {
        return rows.stream().map(HostPullRequest::toDocument).toList();
    }

    /** An answer measured whole; an estimate never lets one be larger than a message. */
    private static <A extends WireRecord> A checked(final A answer, final int limit) {
        if (ReviewCut.bytes(answer) > limit) {
            throw new Failed("A page did not fit one message");
        }
        return answer;
    }
}
