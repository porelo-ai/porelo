package org.fuin.porelo.containers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.base.Json;

/**
 * Which networks are the task's own: one file for each, beside those of its containers. Whatever a
 * build names is looked up here alone.
 */
final class NetworkRecords {

    /** What the file of a network begins with; that of a container begins with its id. */
    static final String BEGINNING = "network-";

    private static final String ENDING = ".json";

    private static final Pattern PREFIX = Pattern.compile("[0-9a-f]{1,64}");

    private final Path folder;

    private final Map<String, NetworkRecord> records = new ConcurrentHashMap<>();

    NetworkRecords(final Path folder) {
        this.folder = folder;
    }

    void load(final Path file, final String name) throws IOException {
        final NetworkRecord record;
        try {
            record = NetworkRecord.read(StrictObject.parse(OwnFiles.read(file)));
        } catch (Refused | IllegalArgumentException ex) {
            throw new IOException(file + " cannot be read: " + ex.getMessage(), ex);
        }
        if (!name.equals(BEGINNING + record.id() + ENDING)) {
            throw new IOException(file + " is not the record of the network it names");
        }
        if (record.removed()) {
            Files.delete(file);
            return;
        }
        records.put(record.id(), record);
    }

    /** Writes a record, and has it found only once it is on the disk. */
    void put(final NetworkRecord record) {
        write(record);
        records.put(record.id(), record);
    }

    /** Forgets a network that podman has no more. */
    void removed(final NetworkRecord record) {
        write(record.gone());
        records.remove(record.id());
        try {
            Files.deleteIfExists(file(record.id()));
        } catch (IOException ex) {
            throw new UncheckedIOException("The record of a removed network stays", ex);
        }
    }

    private void write(final NetworkRecord record) {
        try {
            OwnFiles.replace(
                    file(record.id()),
                    Json.write(record.written()).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new UncheckedIOException("A network's record cannot be written", ex);
        }
    }

    private Path file(final String id) {
        return folder.resolve(BEGINNING + id + ENDING);
    }

    /** The networks, oldest first. */
    List<NetworkRecord> all() {
        return records.values().stream()
                .sorted(
                        Comparator.comparingLong(NetworkRecord::created)
                                .thenComparing(NetworkRecord::id))
                .toList();
    }

    /** Finds a network by its full id, its name, or the beginning of its id, in this order. */
    NetworkRecord find(final String asked) {
        final NetworkRecord exact = records.get(asked);
        if (exact != null) {
            return exact;
        }
        final List<NetworkRecord> named =
                records.values().stream().filter(each -> each.name().equals(asked)).toList();
        if (!named.isEmpty()) {
            return named.getFirst();
        }
        final List<NetworkRecord> begun =
                PREFIX.matcher(asked).matches()
                        ? records.values().stream()
                                .filter(each -> each.id().startsWith(asked))
                                .toList()
                        : List.of();
        if (begun.size() > 1) {
            throw new Refused(400, "more than one network's id begins with " + asked);
        }
        if (begun.isEmpty()) {
            throw new Refused(404, "No such network: " + StrictObject.shown(asked));
        }
        return begun.getFirst();
    }
}
