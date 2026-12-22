package org.fuin.porelo.daemon;

import java.time.Duration;
import java.time.InstantSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.fuin.porelo.app.kernel.AnswerSize;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.projects.ForgeReadingGone;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.jspecify.annotations.Nullable;

/**
 * Answers one kind of list that cost a question to a forge: whole when it fits one message, else
 * its first rows and the rest page by page, and searched again without asking the forge.
 *
 * <p>A reading's name stands for all its rows. The rows paged have a name of their own: the whole
 * reading's, a dash and which rows they are. The whole ones are paged from the reading itself, so a
 * search takes nothing from them; the rows a search found are kept apart, the newest search of a
 * reading alone, so a person's typing never drives a whole reading out. A use of a reading keeps it
 * {@link #KEPT} from then on.
 *
 * <p>The rows name a person's private repositories: they are held in memory alone and never logged.
 */
final class SearchedReadings {

    /** How long a reading is kept after it was last used. */
    static final Duration KEPT = Duration.ofMinutes(10);

    /**
     * How many whole readings are kept at most; a new one takes the least recently used's place.
     */
    static final int MOST_READINGS = 16;

    /** How many bytes the whole readings hold together at most, and those searched as many. */
    static final long MOST_BYTES = 64L * 1024 * 1024;

    /** What follows the dash in the name of a whole reading's own rows. */
    private static final String ALL = "all";

    private final String list;

    private final String searched;

    private final KeptReadings<String, Reading> whole;

    private final KeptReadings<String, Found> found;

    /**
     * A reading.
     *
     * @param of What it is a reading of, or "" where the method has only one thing to read.
     * @param rows All its rows, as the wire has them.
     * @param beside What each reply carries beside the rows.
     */
    record Reading(String of, List<Map<String, Object>> rows, Map<String, Object> beside) {

        /** Keeps copies. */
        Reading {
            rows = List.copyOf(rows);
            beside = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(beside));
        }
    }

    /** The rows the newest search of a whole reading found, under that reading's name. */
    private record Found(String name, List<Map<String, Object>> rows) {}

    /**
     * Creates the readings of one kind.
     *
     * @param clock When a reading is made and when it is asked for.
     * @param list The reply's field that holds the rows.
     * @param searched The row's field a search looks in.
     */
    SearchedReadings(final InstantSource clock, final String list, final String searched) {
        this.list = list;
        this.searched = searched;
        this.whole = new KeptReadings<>(clock, KEPT, MOST_READINGS, MOST_BYTES);
        this.found = new KeptReadings<>(clock, KEPT, MOST_READINGS, MOST_BYTES);
    }

    /**
     * Keeps a new reading and returns the reply to the call that made it.
     *
     * @param reading The reading.
     * @param search What a row must hold, case ignored, or {@code null} for every row.
     * @return The reply.
     */
    Map<String, Object> first(final Reading reading, final @Nullable String search) {
        final String name = KeptReadings.name();
        whole.keep(
                name,
                reading,
                MessagePages.sent(reading.rows()) + MessagePages.sent(reading.beside()));
        return reply(name, reading, search);
    }

    /**
     * Searches a kept reading.
     *
     * @param name The reading's name.
     * @param of What it must be a reading of.
     * @param search What a row must hold, case ignored, or {@code null} for every row.
     * @return The reply.
     * @throws ForgeReadingGone When it is not kept or is of another thing.
     */
    Map<String, Object> again(final String name, final String of, final @Nullable String search) {
        final Reading reading = whole.use(name);
        if (reading == null || !reading.of().equals(of)) {
            throw new ForgeReadingGone(name);
        }
        return reply(name, reading, search);
    }

    private Map<String, Object> reply(
            final String name, final Reading reading, final @Nullable String search) {
        final int limit = AnswerSize.MOST;
        final List<Map<String, Object>> rows =
                search == null ? reading.rows() : matching(reading.rows(), search);
        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put(list, rows);
        reply.putAll(reading.beside());
        reply.put("reading", name);
        if (MessagePages.sent(reply) <= limit) {
            return reply;
        }
        final String own = name + "-" + (search == null ? ALL : KeptReadings.name());
        final Map<String, Object> paged = new LinkedHashMap<>();
        paged.put("reading", own);
        paged.put("total", (long) rows.size());
        paged.put("next", Long.MAX_VALUE);
        reply.put(list, List.of());
        reply.put("paged", paged);
        final int count =
                MessagePages.fitting(
                        rows, 0, limit - MessagePages.ENVELOPE - MessagePages.sent(reply));
        if (count == 0) {
            throw new Failed("What is beside the rows leaves no room for one in a message");
        }
        paged.put("next", (long) count);
        reply.put(list, rows.subList(0, count));
        if (search != null) {
            found.keep(name, new Found(own, rows), MessagePages.sent(rows));
        }
        return checked(reply);
    }

    /**
     * Returns the paged rows from a position this daemon gave.
     *
     * @param name What {@code paged} named.
     * @param from Where the page starts.
     * @return The rows and {@code next}, absent at their end.
     * @throws ForgeReadingGone For rows no longer kept.
     * @throws InvalidParameter Naming {@code from}, for a position outside them.
     */
    Map<String, Object> page(final String name, final long from) {
        final int limit = AnswerSize.MOST;
        final List<Map<String, Object>> rows = paged(name);
        if (from < 0 || from >= rows.size()) {
            throw new InvalidParameter("from");
        }
        final int start = (int) from;
        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put(list, List.of());
        reply.put("next", Long.MAX_VALUE);
        final int count =
                MessagePages.fitting(
                        rows, start, limit - MessagePages.ENVELOPE - MessagePages.sent(reply));
        if (count == 0) {
            throw new Failed("A row does not fit one message");
        }
        final int end = start + count;
        reply.put(list, rows.subList(start, end));
        if (end < rows.size()) {
            reply.put("next", (long) end);
        } else {
            reply.remove("next");
        }
        return checked(reply);
    }

    private List<Map<String, Object>> paged(final String name) {
        final int dash = name.indexOf('-');
        if (dash < 0) {
            throw new ForgeReadingGone(name);
        }
        final String of = name.substring(0, dash);
        // Paging what a search found is a use of the reading it came from too.
        final Reading reading = whole.use(of);
        if (name.substring(dash + 1).equals(ALL)) {
            if (reading == null) {
                throw new ForgeReadingGone(name);
            }
            return reading.rows();
        }
        final Found kept = found.use(of);
        if (kept == null || !kept.name().equals(name)) {
            throw new ForgeReadingGone(name);
        }
        return kept.rows();
    }

    /** Releases the readings whose keep time has passed; the daemon's sweep calls this. */
    void release() {
        whole.release();
        found.release();
    }

    private List<Map<String, Object>> matching(
            final List<Map<String, Object>> rows, final String search) {
        final String folded = search.toLowerCase(Locale.ROOT);
        return rows.stream()
                .filter(
                        row ->
                                String.valueOf(row.get(searched))
                                        .toLowerCase(Locale.ROOT)
                                        .contains(folded))
                .toList();
    }

    /** Measures a reply whole before it is sent: an estimate never lets one be too large. */
    private static Map<String, Object> checked(final Map<String, Object> reply) {
        if (MessagePages.sent(reply) > AnswerSize.MOST) {
            throw new Failed("A page did not fit one message");
        }
        return reply;
    }
}
