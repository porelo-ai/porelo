package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

import java.time.Duration;
import java.time.InstantSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.fuin.porelo.wire.varlink.VarlinkConnection;
import org.fuin.porelo.wire.varlink.VarlinkException;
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
     * @throws VarlinkException {@code ForgeReadingGone} when it is not kept or is of another thing.
     */
    Map<String, Object> again(final String name, final String of, final @Nullable String search) {
        final Reading reading = whole.use(name);
        if (reading == null || !reading.of().equals(of)) {
            throw gone(name);
        }
        return reply(name, reading, search);
    }

    private Map<String, Object> reply(
            final String name, final Reading reading, final @Nullable String search) {
        final int limit = VarlinkConnection.MAX_MESSAGE;
        final List<Map<String, Object>> rows =
                search == null ? reading.rows() : matching(reading.rows(), search);
        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put(list, rows);
        reply.putAll(reading.beside());
        reply.put("reading", name);
        if (ReviewCut.bytes(reply) <= limit) {
            return reply;
        }
        final String own = name + "-" + (search == null ? ALL : KeptReadings.name());
        final Map<String, Object> paged = new LinkedHashMap<>();
        paged.put("reading", own);
        paged.put("total", rows.size());
        paged.put("next", Integer.MAX_VALUE);
        reply.put(list, List.of());
        reply.put("paged", paged);
        final int count =
                MessagePages.fitting(
                        rows, 0, limit - MessagePages.ENVELOPE - ReviewCut.bytes(reply));
        if (count == 0) {
            throw LogPages.failed("What is beside the rows leaves no room for one in a message");
        }
        paged.put("next", count);
        reply.put(list, rows.subList(0, count));
        if (search != null) {
            found.keep(name, new Found(own, rows), MessagePages.sent(rows));
        }
        return MessagePages.checked(reply, limit);
    }

    /**
     * Returns the paged rows from a position this daemon gave.
     *
     * @param name What {@code paged} named.
     * @param from Where the page starts.
     * @return The rows and {@code next}, absent at their end.
     * @throws VarlinkException {@code ForgeReadingGone} for rows no longer kept; InvalidParameter
     *     naming {@code from} for a position outside them.
     */
    Map<String, Object> page(final String name, final long from) {
        final int limit = VarlinkConnection.MAX_MESSAGE;
        final List<Map<String, Object>> rows = paged(name);
        if (from < 0 || from >= rows.size()) {
            throw MessagePages.invalid("from");
        }
        final int start = (int) from;
        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put(list, List.of());
        reply.put("next", Integer.MAX_VALUE);
        final int count =
                MessagePages.fitting(
                        rows, start, limit - MessagePages.ENVELOPE - ReviewCut.bytes(reply));
        if (count == 0) {
            throw LogPages.failed("A row does not fit one message");
        }
        final int end = start + count;
        reply.put(list, rows.subList(start, end));
        if (end < rows.size()) {
            reply.put("next", end);
        } else {
            reply.remove("next");
        }
        return MessagePages.checked(reply, limit);
    }

    private List<Map<String, Object>> paged(final String name) {
        final int dash = name.indexOf('-');
        if (dash < 0) {
            throw gone(name);
        }
        final String of = name.substring(0, dash);
        // Paging what a search found is a use of the reading it came from too.
        final Reading reading = whole.use(of);
        if (name.substring(dash + 1).equals(ALL)) {
            if (reading == null) {
                throw gone(name);
            }
            return reading.rows();
        }
        final Found kept = found.use(of);
        if (kept == null || !kept.name().equals(name)) {
            throw gone(name);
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

    private static VarlinkException gone(final String name) {
        return new VarlinkException(INTERFACE + ".ForgeReadingGone", Map.of("reading", name));
    }
}
