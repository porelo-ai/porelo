package org.fuin.porelo.app.export;

import java.net.URI;
import java.time.Instant;
import java.util.Set;

/**
 * A collector a person named, and what it gets.
 *
 * @param id Made when it was added, so one that is removed and added again starts anew.
 * @param address Its address, without a user, a query or a fragment.
 * @param kinds What is sent, at least one.
 * @param projects The projects whose tasks it gets, at least one.
 * @param start The line it starts behind.
 * @param added When it was added, from which its totals count.
 */
record ExportDestination(
        String id,
        URI address,
        Set<ExportKind> kinds,
        Set<String> projects,
        ExportMark start,
        Instant added) {

    /** Keeps the choices as they are. */
    ExportDestination {
        kinds = Set.copyOf(kinds);
        projects = Set.copyOf(projects);
        if (id.isBlank() || kinds.isEmpty() || projects.isEmpty()) {
            throw new IllegalArgumentException("a destination has an id, a kind and a project");
        }
    }
}
