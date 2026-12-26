package org.fuin.porelo.containers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The life of a task's networks. A network goes only when no container of the task is in it, and
 * none is being made for it.
 */
final class Networks {

    /** How many networks a task has at most. */
    static final int MOST = 16;

    private final String task;

    private final ContainerRecords containers;

    private final NetworkRecords records;

    private final Engine engine;

    /** The names of the networks that are being made. */
    private final Set<String> making = new HashSet<>();

    /** The ids of the networks that are being removed. */
    private final Set<String> leaving = new HashSet<>();

    /** How many containers are being made for a network now, by its id. */
    private final Map<String, Integer> joining = new HashMap<>();

    Networks(final ContainerServer.Parts parts) {
        this.task = parts.task();
        this.containers = parts.records();
        this.records = parts.records().networks();
        this.engine = parts.engine();
    }

    NetworkRecord find(final String asked) {
        return records.find(asked);
    }

    List<NetworkRecord> all() {
        return records.all();
    }

    /** The containers in a network, those that do not run included. */
    List<ContainerRecord> in(final String network) {
        return containers.all().stream()
                .filter(each -> each.network() != null && each.network().id().equals(network))
                .toList();
    }

    NetworkRecord create(final NetworkRequest asked) {
        reserve(asked.name());
        try {
            final Engine.Network made = engine.createNetwork(task);
            final NetworkRecord record =
                    new NetworkRecord(
                            made,
                            asked.name(),
                            asked.labels(),
                            Instant.now().getEpochSecond(),
                            false);
            try {
                records.put(record);
            } catch (RuntimeException ex) {
                // One without a record would be nobody's until the task's clean-up.
                throw PodmanEngine.undone(
                        new EngineException("a network could not be recorded", ex),
                        made.name(),
                        () -> engine.removeNetwork(made));
            }
            return record;
        } finally {
            synchronized (this) {
                making.remove(asked.name());
            }
        }
    }

    private synchronized void reserve(final String name) {
        final List<NetworkRecord> there = records.all();
        if (making.contains(name) || there.stream().anyMatch(each -> each.name().equals(name))) {
            throw new Refused(409, "network with name " + name + " already exists");
        }
        if (there.size() + making.size() >= MOST) {
            throw new Refused(
                    409, "a task has at most " + MOST + " networks at once: remove one first");
        }
        making.add(name);
    }

    /**
     * Holds the network a new container is to join, so it stays until {@link #joined}.
     *
     * @param asked Every name or id the build gives for it; they have to mean one network.
     * @return Its record, or {@code null} when none is asked for.
     */
    synchronized @Nullable NetworkRecord join(final List<String> asked) {
        NetworkRecord network = null;
        for (final String each : asked) {
            final NetworkRecord found = records.find(each);
            if (network != null && !network.id().equals(found.id())) {
                throw new Refused(403, CreateRequest.ONE_NETWORK);
            }
            network = found;
        }
        if (network != null) {
            if (leaving.contains(network.id())) {
                throw new Refused(404, "No such network: " + network.name());
            }
            joining.merge(network.id(), 1, Integer::sum);
        }
        return network;
    }

    /** Ends what {@link #join} began, once the container's record is written or it failed. */
    synchronized void joined(final @Nullable NetworkRecord network) {
        if (network != null) {
            joining.computeIfPresent(network.id(), (id, many) -> many == 1 ? null : many - 1);
        }
    }

    NetworkRecord remove(final String asked) {
        final NetworkRecord network = leave(asked);
        try {
            engine.removeNetwork(network.network());
            records.removed(network);
            return network;
        } finally {
            synchronized (this) {
                leaving.remove(network.id());
            }
        }
    }

    private synchronized NetworkRecord leave(final String asked) {
        final NetworkRecord network = records.find(asked);
        if (joining.containsKey(network.id()) || !in(network.id()).isEmpty()) {
            throw new Refused(
                    403,
                    "the network " + network.name() + " has containers in it: remove them first");
        }
        if (!leaving.add(network.id())) {
            throw new Refused(404, "No such network: " + network.name());
        }
        return network;
    }

    /** Removes those of some networks that no container is in, and returns their names. */
    List<String> prune(final List<NetworkRecord> some) {
        final List<String> removed = new ArrayList<>();
        for (final NetworkRecord each : some) {
            try {
                removed.add(remove(each.id()).name());
            } catch (Refused ex) {
                // It is in use, or another call removes it.
                continue;
            }
        }
        return removed;
    }
}
