package org.fuin.porelo.containers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * One container of a task, as Porelo keeps it: what makes it the task's own, and what is started in
 * it. It holds the names of the variables' secrets and never a variable's value.
 *
 * @param id The full id podman gave it.
 * @param name The name the build knows it by.
 * @param image The image's name, in the short form Docker's tools compare with.
 * @param imageId The id of the image it was made from.
 * @param entrypoint The entrypoint in effect, the image's or the one asked for.
 * @param command The command in effect.
 * @param user The user in effect, empty for the image's root.
 * @param workingDir The working folder in effect, empty for the root folder.
 * @param labels The build's own labels, which are kept here alone.
 * @param exposed The ports it exposes and the task does not reach.
 * @param ports The ports the task reaches, each with the task's port it asked for, 0 for any.
 * @param bound The same ports with the task's port each has, once it is started.
 * @param gvisor Whether it runs under gVisor.
 * @param holder The full id of the holder whose network it is in, which is made for it alone and
 *     never shown to the build, or {@code null} for one with nothing but a loopback of its own.
 * @param network How it is in a network of the task, or {@code null} when it is in none.
 * @param waiting The name of the folder that tells its first program when to go on, or {@code null}
 *     for a container that waits for nothing.
 * @param dropped The names of the variables for whose sake it does not wait, since a waiting one
 *     would lose them.
 * @param secrets The podman secrets made for it that are not removed yet.
 * @param created When it was made, in seconds since 1970.
 * @param state How far it is.
 */
public record ContainerRecord(
        String id,
        String name,
        String image,
        String imageId,
        List<String> entrypoint,
        List<String> command,
        String user,
        String workingDir,
        Map<String, String> labels,
        List<Integer> exposed,
        Map<Integer, Integer> ports,
        Map<Integer, Integer> bound,
        boolean gvisor,
        @Nullable String holder,
        NetworkRecord.@Nullable Joined network,
        @Nullable String waiting,
        List<String> dropped,
        List<String> secrets,
        long created,
        ContainerState state) {

    /** Constructor that keeps its own copies. */
    public ContainerRecord {
        entrypoint = List.copyOf(entrypoint);
        command = List.copyOf(command);
        labels = Map.copyOf(labels);
        exposed = List.copyOf(exposed);
        ports = Map.copyOf(ports);
        bound = Map.copyOf(bound);
        dropped = List.copyOf(dropped);
        secrets = List.copyOf(secrets);
    }

    ContainerRecord with(
            final ContainerState reached,
            final Map<Integer, Integer> open,
            final List<String> kept) {
        return new ContainerRecord(
                id,
                name,
                image,
                imageId,
                entrypoint,
                command,
                user,
                workingDir,
                labels,
                exposed,
                ports,
                open,
                gvisor,
                holder,
                // Podman gives an ended one's address to another.
                network != null && reached == ContainerState.ENDED ? network.at("") : network,
                waiting,
                dropped,
                kept,
                created,
                reached);
    }

    ContainerRecord with(final ContainerState reached) {
        return with(reached, bound, secrets);
    }

    /** The same container with the address it has in its network now. */
    ContainerRecord at(final NetworkRecord.Joined now) {
        return new ContainerRecord(
                id,
                name,
                image,
                imageId,
                entrypoint,
                command,
                user,
                workingDir,
                labels,
                exposed,
                ports,
                bound,
                gvisor,
                holder,
                now,
                waiting,
                dropped,
                secrets,
                created,
                state);
    }

    /** The same container under another name. */
    ContainerRecord named(final String now) {
        return new ContainerRecord(
                id,
                now,
                image,
                imageId,
                entrypoint,
                command,
                user,
                workingDir,
                labels,
                exposed,
                ports,
                bound,
                gvisor,
                holder,
                network,
                waiting,
                dropped,
                secrets,
                created,
                state);
    }

    Map<String, Object> written() {
        final Map<String, Object> written = new LinkedHashMap<>();
        written.put("id", id);
        written.put("name", name);
        written.put("image", image);
        written.put("imageId", imageId);
        written.put("entrypoint", entrypoint);
        written.put("command", command);
        written.put("user", user);
        written.put("workingDir", workingDir);
        written.put("labels", labels);
        written.put("exposed", exposed.stream().map(String::valueOf).toList());
        written.put("ports", numbers(ports));
        written.put("bound", numbers(bound));
        written.put("gvisor", gvisor);
        if (holder != null) {
            written.put("holder", holder);
        }
        if (network != null) {
            written.put("network", network.written());
        }
        if (waiting != null) {
            written.put("waiting", waiting);
        }
        written.put("dropped", dropped);
        written.put("secrets", secrets);
        written.put("created", created);
        written.put("state", state.name());
        return written;
    }

    private static Map<String, Object> numbers(final Map<Integer, Integer> ports) {
        final Map<String, Object> written = new LinkedHashMap<>();
        new TreeMap<>(ports).forEach((port, at) -> written.put(String.valueOf(port), at));
        return written;
    }

    /** Reads what {@link #written} gives, and refuses anything else. */
    static ContainerRecord read(final StrictObject from) {
        final ContainerRecord record =
                new ContainerRecord(
                        from.required("id"),
                        from.required("name"),
                        from.required("image"),
                        from.required("imageId"),
                        orNone(from.texts("entrypoint")),
                        orNone(from.texts("command")),
                        orEmpty(from.text("user")),
                        orEmpty(from.text("workingDir")),
                        from.textMap("labels"),
                        orNone(from.texts("exposed")).stream().map(Integer::valueOf).toList(),
                        ports(from.object("ports")),
                        ports(from.object("bound")),
                        from.flag("gvisor"),
                        from.text("holder"),
                        from.given("network")
                                ? NetworkRecord.Joined.read(from.object("network"))
                                : null,
                        from.text("waiting"),
                        orNone(from.texts("dropped")),
                        orNone(from.texts("secrets")),
                        from.number("created"),
                        ContainerState.valueOf(from.required("state")));
        from.end(Map.of());
        return record;
    }

    private static Map<Integer, Integer> ports(final StrictObject from) {
        final Map<Integer, Integer> ports = new TreeMap<>();
        for (final String each : new ArrayList<>(from.names())) {
            ports.put(Integer.valueOf(each), Math.toIntExact(from.number(each)));
        }
        return ports;
    }

    private static List<String> orNone(final @Nullable List<String> read) {
        return read == null ? List.of() : read;
    }

    private static String orEmpty(final @Nullable String read) {
        return read == null ? "" : read;
    }
}
