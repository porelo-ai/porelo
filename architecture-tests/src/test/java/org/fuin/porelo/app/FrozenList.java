package org.fuin.porelo.app;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Compares what a scan finds with a frozen list that may only shrink: an entry found and not listed
 * fails, and so does a listed entry no longer found, until it is taken off the list.
 */
final class FrozenList {

    private FrozenList() {}

    /**
     * Returns what is wrong, sorted: each entry found that the list does not name, and each listed
     * entry the scan no longer finds.
     *
     * @param found What the scan finds.
     * @param frozen The frozen list.
     * @param unlisted Said after an entry found that is not listed.
     * @param stale Said after a listed entry that is not found.
     * @return The differences, empty when the list matches.
     */
    static List<String> differences(
            final Collection<String> found,
            final Collection<String> frozen,
            final String unlisted,
            final String stale) {
        final Set<String> wrong = new TreeSet<>();
        for (final String entry : found) {
            if (!frozen.contains(entry)) {
                wrong.add(entry + " " + unlisted);
            }
        }
        for (final String entry : frozen) {
            if (!found.contains(entry)) {
                wrong.add(entry + " " + stale);
            }
        }
        return new ArrayList<>(wrong);
    }
}
