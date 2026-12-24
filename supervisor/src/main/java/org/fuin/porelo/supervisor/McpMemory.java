package org.fuin.porelo.supervisor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * What the gateway remembers of one MCP server for one task between its requests: the sessions and
 * events the server gave this task, and the tools it listed. All of it is bounded.
 */
final class McpMemory {

    /** Most sessions kept, the ones used last. */
    static final int SESSIONS = 256;

    /** Most event ids kept, the newest. */
    static final int EVENTS = 4096;

    /** Longest session or event id kept, in characters. */
    static final int ID_LIMIT = 1024;

    /** Most lists of tools read page by page at a time. */
    static final int OPEN_LISTS = 16;

    /** Longest name kept as it is; a longer one is cut and told apart by a digest. */
    static final int NAME_LIMIT = 200;

    private final Set<String> sessions = new LinkedHashSet<>();

    private final Set<String> events = new LinkedHashSet<>();

    /** The lists whose next page is still to come, by the cursor it is asked for with. */
    private final Map<String, Collected> open = new LinkedHashMap<>();

    private final Supplier<Map<String, String>> before;

    /** Each tool's digest in the last whole list; {@code null} until it is asked for. */
    private @Nullable Map<String, String> known;

    /** The tools of the last whole list before this gateway was started, once asked for. */
    private @Nullable Set<String> earlier;

    private final int limit;

    /**
     * Creates the memory.
     *
     * @param before Gives each tool's digest in the last list of an earlier gateway of the task,
     *     empty when there was none.
     * @param limit The largest list compared, over all its pages, in bytes.
     */
    McpMemory(final Supplier<Map<String, String>> before, final int limit) {
        this.before = before;
        this.limit = limit;
    }

    private static final class Collected {

        private final Map<String, String> digests = new TreeMap<>();

        private long bytes;

        /** Whether its first page was seen. */
        private boolean whole = true;
    }

    /**
     * What a page made of a list of tools.
     *
     * @param tools How many tools were seen so far.
     * @param digest The digest of them all.
     * @param complete Whether the list is complete.
     * @param tooLarge Whether it is too large to compare.
     * @param changes What differs from the list before, or {@code null} when there is none to
     *     compare with.
     * @param digests Each tool's digest, when the complete list is the first or another one.
     */
    record Page(
            int tools,
            String digest,
            boolean complete,
            boolean tooLarge,
            @Nullable Changes changes,
            @Nullable Map<String, String> digests) {}

    /**
     * The tools in which two lists differ, by name.
     *
     * @param added New ones.
     * @param changed Those with another description or schema.
     * @param gone Those no longer there.
     */
    record Changes(List<String> added, List<String> changed, List<String> gone) {

        boolean none() {
            return added.isEmpty() && changed.isEmpty() && gone.isEmpty();
        }
    }

    /**
     * Tells whether the last whole list the server gave this task holds a tool.
     *
     * @param tool The tool's name.
     * @return Whether it does.
     */
    synchronized boolean lists(final String tool) {
        if (known != null) {
            return known.containsKey(tool);
        }
        if (earlier == null) {
            earlier = Set.copyOf(before.get().keySet());
        }
        return earlier.contains(tool);
    }

    synchronized void session(final String id) {
        keep(sessions, id, SESSIONS);
    }

    synchronized void forget(final String session) {
        sessions.remove(session);
    }

    synchronized boolean hasSession(final String id) {
        if (!sessions.contains(id)) {
            return false;
        }
        // Used again, so it is not the next to be dropped.
        keep(sessions, id, SESSIONS);
        return true;
    }

    synchronized void event(final String id) {
        keep(events, id, EVENTS);
    }

    synchronized boolean hasEvent(final String id) {
        return events.contains(id);
    }

    private static void keep(final Set<String> ids, final String id, final int most) {
        if (id.isEmpty() || id.length() > ID_LIMIT) {
            return;
        }
        ids.remove(id);
        ids.add(id);
        if (ids.size() > most) {
            ids.remove(ids.iterator().next());
        }
    }

    /**
     * Takes one page of a list of tools.
     *
     * @param tools Each tool's digest on it, by its kept name.
     * @param bytes The page's size.
     * @param asked Whether the request is known.
     * @param cursor The cursor it was asked for with, or {@code null}.
     * @param next The cursor of the next page, or {@code null} on the last one.
     * @return What it made of the list.
     */
    synchronized Page page(
            final Map<String, String> tools,
            final int bytes,
            final boolean asked,
            final @Nullable String cursor,
            final @Nullable String next) {
        Collected list;
        if (cursor != null) {
            list = open.remove(cursor);
            if (list == null) {
                list = new Collected();
                list.whole = false;
            }
        } else if (!asked && open.size() == 1) {
            // On a resumed stream nobody says which page this is; one list waits for its next.
            list = open.remove(open.keySet().iterator().next());
        } else {
            list = new Collected();
        }
        final Collected taken = Objects.requireNonNull(list, "one of the three above");
        taken.bytes += bytes;
        final boolean tooLarge = taken.bytes > limit;
        if (tooLarge) {
            taken.digests.clear();
        } else {
            tools.forEach(
                    (name, digest) ->
                            taken.digests.merge(name, digest, (one, two) -> sha256(one + two)));
        }
        final String digest = tooLarge ? "" : sha256(Json.write(taken.digests));
        // One too long is kept no more than an id: the list then counts as not whole.
        if (next != null && next.length() <= ID_LIMIT) {
            open.put(next, taken);
            if (open.size() > OPEN_LISTS) {
                open.remove(open.keySet().iterator().next());
            }
        }
        final boolean complete = next == null && taken.whole;
        if (!complete || tooLarge) {
            return new Page(taken.digests.size(), digest, complete, tooLarge, null, null);
        }
        final Map<String, String> last = known == null ? before.get() : known;
        final boolean compared = known != null || !last.isEmpty();
        known = Map.copyOf(taken.digests);
        final Changes changes = compared ? changes(last, taken.digests) : null;
        return new Page(
                taken.digests.size(),
                digest,
                true,
                false,
                changes,
                changes != null && changes.none() ? null : new TreeMap<>(taken.digests));
    }

    private static Changes changes(
            final Map<String, String> before, final Map<String, String> now) {
        final List<String> added = new ArrayList<>();
        final List<String> changed = new ArrayList<>();
        now.forEach(
                (name, digest) -> {
                    final String last = before.get(name);
                    if (last == null) {
                        added.add(name);
                    } else if (!last.equals(digest)) {
                        changed.add(name);
                    }
                });
        final List<String> gone =
                before.keySet().stream().filter(name -> !now.containsKey(name)).sorted().toList();
        return new Changes(added, changed, gone);
    }

    /** A name as it is kept and written, so that a list of long names stays small. */
    static String kept(final String name) {
        return name.length() <= NAME_LIMIT
                ? name
                : name.substring(0, NAME_LIMIT - 20) + "..." + sha256(name).substring(0, 16);
    }

    /** The digest of what a tool says of itself, whatever the order of its members. */
    static String digest(final Map<?, ?> tool) {
        final Map<String, Object> said = new TreeMap<>();
        for (final String member : List.of("description", "inputSchema", "outputSchema")) {
            if (tool.containsKey(member)) {
                said.put(member, sorted(tool.get(member)));
            }
        }
        return sha256(Json.write(said));
    }

    private static @Nullable Object sorted(final @Nullable Object value) {
        if (value instanceof Map<?, ?> map) {
            final Map<String, @Nullable Object> members = new TreeMap<>();
            map.forEach((name, each) -> members.put(String.valueOf(name), sorted(each)));
            return members;
        }
        if (value instanceof List<?> list) {
            final List<@Nullable Object> elements = new ArrayList<>();
            list.forEach(each -> elements.add(sorted(each)));
            return elements;
        }
        return value;
    }

    private static String sha256(final String text) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (final NoSuchAlgorithmException ex) {
            throw new IllegalStateException("every Java platform has SHA-256", ex);
        }
    }
}
