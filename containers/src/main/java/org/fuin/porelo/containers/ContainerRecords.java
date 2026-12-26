package org.fuin.porelo.containers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * Which containers are the task's own: one file for each, in a folder of the task's on this host.
 * Whatever a build names is looked up here alone, so a container of another task, of an earlier run
 * or of the person is never found, whatever it is called.
 */
public final class ContainerRecords {

    private static final String ENDING = ".json";

    private static final Pattern ID = Pattern.compile("[0-9a-f]{64}");

    private static final Pattern PREFIX = Pattern.compile("[0-9a-f]{1,64}");

    /** The beginning of the name of a folder that tells one container's first program to go on. */
    private static final String WAITING = "waiting-";

    private final SecureRandom random = new SecureRandom();

    private final Path folder;

    private final Map<String, ContainerRecord> records = new ConcurrentHashMap<>();

    /** The containers' variables by id, which are never written: a value may be a secret. */
    private final Map<String, Environment> environments = new ConcurrentHashMap<>();

    private final NetworkRecords networks;

    private ContainerRecords(final Path folder) {
        this.folder = folder;
        this.networks = new NetworkRecords(folder);
    }

    /**
     * Makes the folder of a run that has no container yet.
     *
     * @param folder The folder, which must not be there.
     * @return The records, empty.
     * @throws IOException When it is there already or cannot be made.
     */
    public static ContainerRecords create(final Path folder) throws IOException {
        OwnFiles.folder(folder);
        return new ContainerRecords(folder);
    }

    /**
     * Reads the records of a run.
     *
     * @param folder The folder.
     * @return The records.
     * @throws IOException When the folder is missing, or a file in it cannot be read: that is never
     *     taken as no container.
     */
    public static ContainerRecords open(final Path folder) throws IOException {
        OwnFiles.requireFolder(folder);
        final ContainerRecords read = new ContainerRecords(folder);
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder)) {
            for (final Path file : files) {
                final String name = String.valueOf(file.getFileName());
                if (name.endsWith(OwnFiles.STAGED)) {
                    // Never answered to the build: the container it tells of is found by its label.
                    continue;
                }
                if (name.startsWith(WAITING)) {
                    continue;
                }
                if (name.startsWith(NetworkRecords.BEGINNING)) {
                    read.networks.load(file, name);
                } else {
                    read.load(file, name);
                }
            }
        } catch (java.nio.file.DirectoryIteratorException ex) {
            throw ex.getCause();
        }
        return read;
    }

    /** The records of the task's networks, which lie in the same folder. */
    NetworkRecords networks() {
        return networks;
    }

    /** Whether a container has a record. */
    boolean has(final String id) {
        return records.containsKey(id);
    }

    private void load(final Path file, final String name) throws IOException {
        final ContainerRecord record;
        try {
            record = ContainerRecord.read(StrictObject.parse(OwnFiles.read(file)));
        } catch (Refused | IllegalArgumentException | ArithmeticException ex) {
            throw new IOException(file + " cannot be read: " + ex.getMessage(), ex);
        }
        if (!ID.matcher(record.id()).matches() || !name.equals(record.id() + ENDING)) {
            throw new IOException(file + " is not the record of the container it names");
        }
        if (record.state() == ContainerState.REMOVED) {
            Files.delete(file);
            return;
        }
        records.put(record.id(), record);
    }

    /** Writes the record of a new container, and keeps its variables beside it in memory. */
    void put(final ContainerRecord record, final Environment environment) {
        write(record);
        // Before the record is found, so that nobody finds one without its variables.
        environments.put(record.id(), environment);
        records.put(record.id(), record);
    }

    /** The variables of a container, or {@code null} once they are forgotten. */
    @Nullable Environment environment(final String id) {
        return environments.get(id);
    }

    /** Forgets the variables of a container that podman has no more, whatever stays of it here. */
    void withoutEnvironment(final String id) {
        environments.remove(id);
    }

    /** Forgets the variables of every container. */
    void withoutEnvironments() {
        environments.clear();
    }

    /** Writes a record, and has it found only once it is on the disk. */
    void put(final ContainerRecord record) {
        write(record);
        records.put(record.id(), record);
    }

    /** Forgets a container that podman has no more. */
    void removed(final ContainerRecord record) {
        write(record.with(ContainerState.REMOVED));
        records.remove(record.id());
        try {
            Files.deleteIfExists(file(record.id()));
        } catch (IOException ex) {
            throw new UncheckedIOException("The record of a removed container stays", ex);
        }
        final String waiting = record.waiting();
        if (waiting != null) {
            waited(waiting);
        }
    }

    private void write(final ContainerRecord record) {
        if (!ID.matcher(record.id()).matches()) {
            throw new IllegalArgumentException("a container's id is 64 digits");
        }
        try {
            OwnFiles.replace(
                    file(record.id()),
                    Json.write(record.written()).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new UncheckedIOException("A container's record cannot be written", ex);
        }
    }

    /**
     * Makes the folder that tells one container's first program when to go on.
     *
     * @return Its name.
     */
    String waiting() {
        final byte[] bytes = new byte[8];
        random.nextBytes(bytes);
        final String name = WAITING + HexFormat.of().formatHex(bytes);
        final Path made = folder.resolve(name);
        try {
            Files.createDirectory(made);
            // Entered by whatever user the program runs as; the folder it lies in is this
            // account's alone.
            Files.setPosixFilePermissions(made, PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (IOException ex) {
            throw new UncheckedIOException("A container cannot be made to wait", ex);
        }
        return name;
    }

    /** Where such a folder lies on this host. */
    Path waiting(final String name) {
        return folder.resolve(name).toAbsolutePath();
    }

    /** Tells the container's first program to go on. */
    void go(final String name) {
        try {
            Files.createFile(waiting(name).resolve(FirstProgram.GO));
        } catch (IOException ex) {
            throw new UncheckedIOException("A waiting container cannot be told to go on", ex);
        }
    }

    /** Removes such a folder, once its container is gone. */
    void waited(final String name) {
        try {
            Files.deleteIfExists(waiting(name).resolve(FirstProgram.GO));
            Files.deleteIfExists(waiting(name));
        } catch (IOException ex) {
            throw new UncheckedIOException("The folder of a removed container stays", ex);
        }
    }

    private Path file(final String id) {
        return folder.resolve(id + ENDING);
    }

    /**
     * Returns the containers, oldest first.
     *
     * @return Their records.
     */
    public List<ContainerRecord> all() {
        return records.values().stream()
                .sorted(
                        Comparator.comparingLong(ContainerRecord::created)
                                .thenComparing(ContainerRecord::id))
                .toList();
    }

    /**
     * Finds a container by its full id, its name, or the beginning of its id, in this order.
     *
     * @param asked What the build calls it.
     * @return Its record.
     * @throws Refused When none of this task's is meant, or more than one.
     */
    ContainerRecord find(final String asked) {
        final ContainerRecord exact = records.get(asked);
        if (exact != null) {
            return exact;
        }
        final String name = asked.startsWith("/") ? asked.substring(1) : asked;
        for (final ContainerRecord each : records.values()) {
            if (each.name().equals(name)) {
                return each;
            }
        }
        final List<ContainerRecord> begun =
                PREFIX.matcher(asked).matches()
                        ? records.values().stream()
                                .filter(each -> each.id().startsWith(asked))
                                .toList()
                        : List.of();
        if (begun.size() > 1) {
            throw new Refused(400, "more than one container's id begins with " + asked);
        }
        if (begun.isEmpty()) {
            throw new Refused(404, "No such container: " + StrictObject.shown(asked));
        }
        return begun.getFirst();
    }
}
