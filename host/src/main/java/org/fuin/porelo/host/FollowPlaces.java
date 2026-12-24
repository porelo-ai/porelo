package org.fuin.porelo.host;

import static org.fuin.porelo.host.HostJson.*;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/** How many people the host is for, and who waits for a place on it, as the last follow left it. */
final class FollowPlaces {
    /** Each login that waits, with the reason, beside the projects' progress. */
    static final String RECORD = FollowContext.ORG + "waiting.json";

    private static final String CONF = "/etc/porelo-host/forge.conf";

    private FollowPlaces() {}

    /**
     * Says why the host has no place for one person more.
     *
     * @param files The host's checked file tree.
     * @param held How many people have an account.
     * @return The reason and what to do about it, or {@code null} while a place is free.
     */
    static @Nullable String refusal(HostFiles files, long held) {
        final List<String> rows =
                files.read(CONF).lines().filter(line -> line.startsWith("people=")).toList();
        if (rows.size() != 1 || !rows.getFirst().matches("people=[1-9][0-9]{0,4}")) {
            return "this host names no number of people it is for: "
                    + CONF
                    + " needs exactly one line people=<whole number above 0>, which up writes;"
                    + " run up";
        }
        final int people = Integer.parseInt(rows.getFirst().substring("people=".length()));
        return held < people
                ? null
                : "this host is for "
                        + people
                        + " people and holds "
                        + held
                        + "; raise the number in its inventory and run up";
    }

    /**
     * Reads who waits for a place.
     *
     * @param files The host's checked file tree.
     * @return The reason by login, sorted; empty where no follow has written it yet.
     */
    static Map<String, String> waiting(HostFiles files) {
        final var path = files.path(RECORD);
        if (!files.check(path, 69, false, false, 0600)) {
            return Map.of();
        }
        final Object parsed =
                ProjectRecords.json(files.read(path), "the waiting people do not read", 65);
        if (!(parsed instanceof Map<?, ?> rows)
                || rows.entrySet().stream()
                        .anyMatch(
                                row ->
                                        !FollowState.login(row.getKey())
                                                || !(row.getValue() instanceof String))) {
            throw new HostRefusal(65, "the record of the waiting people is malformed");
        }
        final Map<String, String> waiting = new TreeMap<>();
        object(parsed).forEach((login, why) -> waiting.put(login, string(why)));
        return waiting;
    }
}
