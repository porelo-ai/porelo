package org.fuin.porelo.daemon;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.jspecify.annotations.Nullable;

/**
 * The OpenAPI document {@code GET /openapi} answers, cut to the calls a socket serves its caller:
 * by the routes themselves, so that it names no call their admission would refuse.
 */
final class DaemonDocument {

    /** Where every document says how it is asked for itself. */
    private static final String ITSELF = "/openapi";

    /** What a call's marker begins with when none is; its reason follows. */
    private static final String WITHHELD = "false ";

    /** Names the function an input of a start belongs to. */
    private static final String FUNCTION = "x-porelo-function";

    private static final String SCHEMAS = "#/components/schemas/";

    /** The person's document, with every call of every contract. */
    private static final Map<String, @Nullable Object> PERSON = read("daemon.json");

    /** A task's document, without the members no task may send. */
    private static final Map<String, @Nullable Object> TASK = read("daemon-task.json");

    private static final Map<String, Optional<String>> MARKERS = markers(PERSON);

    private static final StartInputs.Marks START_MARKS = startMarks(PERSON);

    private DaemonDocument() {}

    /**
     * Returns the function each input of a start belongs to, as a document marks them.
     *
     * @param document The document.
     * @return The marked inputs of {@code Start} and of {@code CanStart}, in the document's order.
     * @throws IllegalStateException When it describes no such request, or a mark is no name.
     */
    static StartInputs.Marks startMarks(final Map<String, @Nullable Object> document) {
        final Map<String, @Nullable Object> schemas =
                members(members(document.get("components")).get("schemas"));
        return new StartInputs.Marks(
                functions(schemas, "StartRequest"), functions(schemas, "CanStartRequest"));
    }

    /**
     * Returns the function each input of a start belongs to in this daemon's contract.
     *
     * @return The marked inputs of {@code Start} and of {@code CanStart}, in the contract's order.
     */
    static StartInputs.Marks startMarks() {
        return START_MARKS;
    }

    /** Each mark stands at the member itself, beside a reference to a type too. */
    private static Map<String, String> functions(
            final Map<String, @Nullable Object> schemas, final String request) {
        final Map<String, @Nullable Object> inputs =
                members(members(schemas.get(request)).get("properties"));
        if (inputs.isEmpty()) {
            throw new IllegalStateException("The document describes no input of " + request);
        }
        final Map<String, String> functions = new LinkedHashMap<>();
        inputs.forEach(
                (input, described) -> {
                    final Object mark = members(described).get(FUNCTION);
                    if (mark instanceof String function) {
                        functions.put(input, function);
                    } else if (mark != null) {
                        throw new IllegalStateException(
                                request + "." + input + ": " + FUNCTION + " is no name");
                    }
                });
        return Collections.unmodifiableMap(functions);
    }

    /**
     * Returns the markers of a document's calls.
     *
     * @param document The document.
     * @return Each marked call's name, with empty for one meant for agents and the reason for one
     *     that is not.
     */
    static Map<String, Optional<String>> markers(final Map<String, @Nullable Object> document) {
        final Map<String, Optional<String>> markers = new TreeMap<>();
        members(document.get("paths"))
                .forEach(
                        (path, item) -> {
                            final Object marker = members(members(item).get("post")).get("x-mcp");
                            final String name = path.substring(path.lastIndexOf('/') + 1);
                            if (Boolean.TRUE.equals(marker)) {
                                markers.put(name, Optional.empty());
                            } else if (marker instanceof String text && text.startsWith(WITHHELD)) {
                                markers.put(
                                        name,
                                        Optional.of(text.substring(WITHHELD.length()).strip()));
                            }
                        });
        return Map.copyOf(markers);
    }

    /**
     * Returns the markers of the calls this daemon's contracts have, which are all of them.
     *
     * @return Each call's name, with empty for one meant for agents and the reason for one that is
     *     not.
     */
    static Map<String, Optional<String>> markers() {
        return MARKERS;
    }

    /**
     * Tells whether a call is meant for agents.
     *
     * @param call Its name.
     * @return True only for one its contract marks so.
     */
    static boolean offered(final String call) {
        final Optional<String> marker = MARKERS.get(call);
        return marker != null && marker.isEmpty();
    }

    /**
     * Says why a call is not meant for agents.
     *
     * @param call Its name.
     * @return The marker's reason; a fixed sentence for a call without one; empty when it is meant
     *     for them.
     */
    static Optional<String> withheld(final String call) {
        final Optional<String> marker = MARKERS.get(call);
        return marker == null
                ? Optional.of("it carries no marker saying it is meant for agents")
                : marker;
    }

    /**
     * Returns the document of the calls a caller may make now.
     *
     * @param routes The routes its socket serves, as they are cut at this moment.
     * @param caller The caller; a task's document leaves out the members no task may send.
     * @return The document, in JSON.
     */
    static byte[] of(final Collection<ContractRoutes> routes, final Caller caller) {
        final Set<String> kept = new HashSet<>();
        for (final ContractRoutes contract : routes) {
            for (final ContractRoutes.Route route : contract.routes()) {
                contract.route(route.operation().call())
                        .filter(offered -> offered.allowed().admits(caller))
                        .ifPresent(offered -> kept.add(offered.operation().path()));
            }
        }
        return cut(caller instanceof Caller.Task ? TASK : PERSON, kept);
    }

    /** Keeps the paths named, and of the types and contracts what these paths use. */
    private static byte[] cut(
            final Map<String, @Nullable Object> document, final Set<String> kept) {
        final Map<String, @Nullable Object> paths =
                new LinkedHashMap<>(members(document.get("paths")));
        paths.keySet().removeIf(path -> !ITSELF.equals(path) && !kept.contains(path));
        final Map<String, @Nullable Object> components =
                new LinkedHashMap<>(members(document.get("components")));
        final Map<String, @Nullable Object> schemas =
                new LinkedHashMap<>(members(components.get("schemas")));
        schemas.keySet().retainAll(used(paths, schemas));
        components.put("schemas", schemas);
        final List<@Nullable Object> contracts = new ArrayList<>();
        if (document.get("x-porelo-contracts") instanceof List<?> all) {
            for (final Object contract : all) {
                final String prefix = "/" + members(contract).get("contract") + "/";
                if (kept.stream().anyMatch(path -> path.startsWith(prefix))) {
                    contracts.add(contract);
                }
            }
        }
        final Map<String, @Nullable Object> cut = new LinkedHashMap<>(document);
        cut.put("paths", paths);
        cut.put("components", components);
        cut.put("x-porelo-contracts", contracts);
        return Json.write(cut).getBytes(StandardCharsets.UTF_8);
    }

    /** The names of the types some paths refer to, themselves or through another type. */
    private static Set<String> used(
            final Map<String, @Nullable Object> paths,
            final Map<String, @Nullable Object> schemas) {
        final Set<String> used = new HashSet<>();
        final Deque<Object> open = new ArrayDeque<>();
        open.push(paths);
        while (!open.isEmpty()) {
            final Object next = open.pop();
            if (next instanceof Map<?, ?> fields) {
                for (final Object value : fields.values()) {
                    if (value != null) {
                        open.push(value);
                    }
                }
            } else if (next instanceof List<?> values) {
                for (final Object value : values) {
                    if (value != null) {
                        open.push(value);
                    }
                }
            } else if (next instanceof String text && text.startsWith(SCHEMAS)) {
                // A reference, and a discriminator's mapping, which is one written as plain text.
                final String name = text.substring(SCHEMAS.length());
                final Object schema = schemas.get(name);
                if (schema != null && used.add(name)) {
                    open.push(schema);
                }
            }
        }
        return used;
    }

    private static Map<String, @Nullable Object> members(final @Nullable Object value) {
        final Map<String, @Nullable Object> members = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> fields) {
            fields.forEach((key, each) -> members.put(String.valueOf(key), each));
        }
        return members;
    }

    /** Reads a document of porelo-contracts-daemon; a missing one is a broken build. */
    private static Map<String, @Nullable Object> read(final String name) {
        try (InputStream in =
                DaemonDocument.class.getResourceAsStream("/porelo-contracts/" + name)) {
            if (in == null) {
                throw new IllegalStateException(
                        "porelo-contracts/" + name + " is not in the build");
            }
            return members(Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
