package org.fuin.porelo.daemon;

import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Remembers the name each listing of a task's folder goes on after. The contract's next page is a
 * number; a count of entries would skip or repeat some when the agent changes the folder between
 * two pages, so the number only stands for a name.
 */
final class FolderPages {

    /** How many are remembered; the oldest is forgotten first. */
    static final int MOST = 1000;

    private final SecureRandom random = new SecureRandom();

    private final Map<Long, Place> places = new LinkedHashMap<>();

    /**
     * What a next page belongs to.
     *
     * @param task The task.
     * @param path The folder.
     * @param hidden Whether hidden names are listed.
     * @param after The name it goes on after.
     */
    private record Place(String task, String path, boolean hidden, String after) {}

    /**
     * Remembers a place.
     *
     * @param task The task.
     * @param path The folder.
     * @param hidden Whether hidden names are listed.
     * @param after The name to go on after.
     * @return The number that stands for it.
     */
    synchronized long next(
            final String task, final String path, final boolean hidden, final String after) {
        long number;
        do {
            // Every client reads a whole number of 53 bits exactly.
            number = random.nextLong(1, 1L << 53);
        } while (places.containsKey(number));
        places.put(number, new Place(task, path, hidden, after));
        if (places.size() > MOST) {
            places.remove(places.keySet().iterator().next());
        }
        return number;
    }

    /**
     * Returns the name a page goes on after.
     *
     * @param number What the page before named.
     * @param task The task asked about.
     * @param path The folder asked about.
     * @param hidden Whether hidden names are asked for.
     * @return The name, or {@code null} when the number stands for no place in that listing.
     */
    synchronized @Nullable String after(
            final long number, final String task, final String path, final boolean hidden) {
        final Place place = places.get(number);
        return place != null && place.equals(new Place(task, path, hidden, place.after()))
                ? place.after()
                : null;
    }
}
