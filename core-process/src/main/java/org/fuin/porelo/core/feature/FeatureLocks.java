package org.fuin.porelo.core.feature;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Takes, holds and reads feature locks as {@code doc/feature-locks.md} defines them: a shared
 * {@code flock} with a record to hold, an exclusive one without waiting to take a feature out, and
 * the holders read from {@code /proc/locks} and the live records.
 */
public final class FeatureLocks {

    /** What became of a hold. */
    public sealed interface HoldOutcome {}

    /**
     * The feature is held until the hold is closed.
     *
     * @param hold The hold.
     */
    public record Held(FeatureHold hold) implements HoldOutcome {}

    /** What became of a hold for one request, which writes no record. */
    public sealed interface RequestOutcome {}

    /**
     * The feature is held, with no record, until the lock is closed: for one command or one
     * request.
     *
     * @param lock The shared lock.
     */
    public record ForRequest(AutoCloseable lock) implements RequestOutcome {}

    /** The feature has no lock file: it is not installed, or its removal ended. */
    public record NotInstalled() implements HoldOutcome, RequestOutcome {}

    /** A removal holds the lock exclusively: the feature is being taken out. */
    public record BeingTakenOut() implements HoldOutcome, RequestOutcome {}

    /** What became of a take for a removal. */
    public sealed interface TakeOutcome {}

    /**
     * The lock is held exclusively until the removal closes it.
     *
     * @param lock The exclusive lock.
     */
    public record Taken(AutoCloseable lock) implements TakeOutcome {}

    /**
     * Somebody holds the feature; nothing was taken.
     *
     * @param holders Every holder, as far as they could be read.
     */
    public record HeldBy(List<FeatureHolder> holders) implements TakeOutcome {}

    /**
     * The lock could not be checked; nothing was taken.
     *
     * @param reason Why, for a person.
     */
    public record CannotCheck(String reason) implements TakeOutcome {}

    /** Reads the kernel's lock list once. */
    @FunctionalInterface
    interface LockList {
        String read() throws IOException;
    }

    /** How often the kernel's list is read before a file is said to be held by nobody. */
    private static final int READINGS = 3;

    private final Path directory;
    private final Path proc;
    private final LockList lockList;

    FeatureLocks(Path directory, Path proc) {
        this(
                directory,
                proc,
                () -> Files.readString(proc.resolve("locks"), StandardCharsets.US_ASCII));
    }

    FeatureLocks(Path directory, Path proc, LockList lockList) {
        this.directory = directory;
        this.proc = proc;
        this.lockList = lockList;
    }

    /**
     * Feature locks under another directory than the machine's, as a test lays them out; the
     * processes are still read from {@code /proc}.
     *
     * @param directory Where the lock files and records lie.
     * @return The locks there.
     */
    public static FeatureLocks at(Path directory) {
        return new FeatureLocks(directory, Path.of("/proc"));
    }

    /** The machine's feature locks under {@link Features#DIRECTORY}. */
    public static FeatureLocks system() {
        return new FeatureLocks(Path.of(Features.DIRECTORY), Path.of("/proc"));
    }

    /**
     * The file whose presence asks a kept lock of the feature to let go: only root can make it, as
     * the features' directory is root's.
     */
    public Path giveBackFile(String feature) {
        return directory.resolve(Features.requireName(feature) + ".give-back");
    }

    /**
     * Whether a lock taken for a removal still lies on the feature's lock file as it stands: false
     * once the file is gone or another took its place, as when the removal finished.
     *
     * @param taken The lock taken.
     * @param feature Its feature.
     * @return Whether it is still the feature's.
     */
    public boolean stillHolds(Taken taken, String feature) {
        if (!(taken.lock() instanceof FeatureFlock flock)) return false;
        try {
            return sameFile(flock, lockFile(feature));
        } catch (IOException ex) {
            return false;
        }
    }

    /**
     * Whether somebody holds the feature's lock exclusively, as a removal does: asked by taking a
     * shared lock for a moment, which is refused only then.
     *
     * @param feature The feature.
     * @return Whether it is held exclusively; false when it is not installed.
     * @throws IOException When the lock cannot be checked.
     */
    public boolean takenOut(String feature) throws IOException {
        final FeatureFlock flock;
        try {
            flock = FeatureFlock.open(lockFile(feature));
        } catch (NoSuchFileException ex) {
            return false;
        }
        try (flock) {
            final int error = flock.tryLock(FeatureFlock.LOCK_SH);
            if (error == FeatureFlock.EAGAIN) return true;
            if (error != 0)
                throw new IOException(
                        "Cannot lock " + lockFile(feature) + " (errno " + error + ")");
            return false;
        }
    }

    /** A feature's lock file. */
    public Path lockFile(String feature) {
        return directory.resolve(Features.requireName(feature) + ".lock");
    }

    /** A feature's records directory. */
    public Path records(String feature) {
        return directory.resolve(Features.requireName(feature) + ".d");
    }

    Path recordPath(FeatureRecord record) {
        return records(record.feature()).resolve(record.fileName());
    }

    /** Whether a feature is installed: whether its lock file exists. */
    public boolean installed(String feature) {
        return Files.exists(lockFile(feature), LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * The installed features, those the installation knows first in its order, then any other by
     * name.
     *
     * @return Their names.
     * @throws IOException When the features' directory exists and cannot be read.
     */
    public List<String> installed() throws IOException {
        final List<String> names = new ArrayList<>();
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return names;
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
            throw new IOException(directory + " is not a directory");
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*.lock")) {
            for (final Path file : files) {
                final String name = file.getFileName().toString();
                final String feature = name.substring(0, name.length() - ".lock".length());
                if (Features.NAME.matcher(feature).matches()) names.add(feature);
            }
        }
        names.sort(
                Comparator.comparingInt(
                                (String name) -> {
                                    final int known = Features.KNOWN.indexOf(name);
                                    return known < 0 ? Integer.MAX_VALUE : known;
                                })
                        .thenComparing(Comparator.naturalOrder()));
        return names;
    }

    /**
     * Holds a feature: opens its lock file, takes a shared lock without waiting, checks that the
     * file is still the feature's, then writes the record.
     *
     * @param feature The feature.
     * @param holder The holding program's name.
     * @param why What needs it, for every account to read.
     * @return The hold, or why there is none.
     * @throws IOException When the lock cannot be checked or the record cannot be written; nothing
     *     is held then.
     */
    public HoldOutcome hold(String feature, String holder, String why) throws IOException {
        final Path file = lockFile(feature);
        final long pid = ProcessHandle.current().pid();
        final FeatureRecord record =
                new FeatureRecord(
                        feature,
                        holder,
                        System.getProperty("user.name"),
                        pid,
                        startOf(pid)
                                .orElseThrow(
                                        () ->
                                                new IOException(
                                                        "Cannot read this process's start time")),
                        Instant.now(),
                        why);
        final FeatureFlock flock;
        try {
            flock = FeatureFlock.open(file);
        } catch (NoSuchFileException ex) {
            return new NotInstalled();
        }
        try {
            final int error = flock.tryLock(FeatureFlock.LOCK_SH);
            if (error == FeatureFlock.EAGAIN) {
                flock.close();
                return new BeingTakenOut();
            }
            if (error != 0) throw new IOException("Cannot lock " + file + " (errno " + error + ")");
            if (!sameFile(flock, file)) {
                flock.close();
                return new NotInstalled();
            }
            write(record);
            return new Held(new FeatureHold(this, flock, record));
        } catch (IOException | RuntimeException ex) {
            try {
                flock.close();
            } catch (IOException closing) {
                ex.addSuppressed(closing);
            }
            throw ex;
        }
    }

    /**
     * Holds a feature for one command or one request, writing no record: opens its lock file, takes
     * a shared lock without waiting and checks that the file is still the feature's.
     *
     * @param feature The feature.
     * @return The lock to close when the request ends, or why there is none.
     * @throws IOException When the lock cannot be checked; nothing is held then.
     */
    public RequestOutcome forRequest(String feature) throws IOException {
        final Path file = lockFile(feature);
        final FeatureFlock flock;
        try {
            flock = FeatureFlock.open(file);
        } catch (NoSuchFileException ex) {
            return new NotInstalled();
        }
        try {
            final int error = flock.tryLock(FeatureFlock.LOCK_SH);
            if (error == FeatureFlock.EAGAIN) {
                flock.close();
                return new BeingTakenOut();
            }
            if (error != 0) throw new IOException("Cannot lock " + file + " (errno " + error + ")");
            if (!sameFile(flock, file)) {
                flock.close();
                return new NotInstalled();
            }
            return new ForRequest(flock);
        } catch (IOException | RuntimeException ex) {
            try {
                flock.close();
            } catch (IOException closing) {
                ex.addSuppressed(closing);
            }
            throw ex;
        }
    }

    private static boolean sameFile(FeatureFlock flock, Path file) throws IOException {
        try {
            return flock.identity().equals(FeatureFlock.identity(file));
        } catch (NoSuchFileException ex) {
            return false;
        }
    }

    /**
     * Takes a feature's lock exclusively without waiting, for its removal.
     *
     * @param feature The feature.
     * @return The lock held, every holder, or why it could not be checked; never a reason to go on
     *     without the lock.
     */
    public TakeOutcome take(String feature) {
        final Path file = lockFile(feature);
        final FeatureFlock flock;
        try {
            flock = FeatureFlock.open(file);
        } catch (NoSuchFileException ex) {
            return new CannotCheck(file + " does not exist");
        } catch (IOException ex) {
            return new CannotCheck(ex.getMessage() == null ? file.toString() : ex.getMessage());
        }
        try {
            // A holder that lets go between the refused lock and the reading of the holders leaves
            // nobody to name: the lock is tried again, a few times, rather than said held by
            // nobody.
            for (int attempt = 0; ; attempt++) {
                final int error = flock.tryLock(FeatureFlock.LOCK_EX);
                if (error == 0) {
                    if (sameFile(flock, file)) return new Taken(flock);
                    flock.close();
                    return new CannotCheck(file + " was replaced while it was taken");
                }
                if (error != FeatureFlock.EAGAIN) {
                    flock.close();
                    return new CannotCheck("Cannot lock " + file + " (errno " + error + ")");
                }
                final Optional<List<FeatureHolder>> holders = holders(feature);
                if (holders.isEmpty()) {
                    flock.close();
                    return new CannotCheck(file + " went away while it was held");
                }
                if (!holders.get().isEmpty() || attempt == 2) {
                    flock.close();
                    if (holders.get().isEmpty())
                        return new CannotCheck(
                                file + " is held by a process /proc/locks does not name");
                    return new HeldBy(holders.get());
                }
            }
        } catch (IOException ex) {
            try {
                flock.close();
            } catch (IOException closing) {
                ex.addSuppressed(closing);
            }
            return new CannotCheck(ex.getMessage() == null ? file.toString() : ex.getMessage());
        }
    }

    /**
     * Every holder of a feature: each process {@code /proc/locks} names for its lock file, with its
     * live record where it wrote one.
     *
     * @param feature The feature.
     * @return The holders, or empty when the feature is not installed.
     * @throws IOException When {@code /proc/locks} or the lock file cannot be read: cannot check.
     */
    public Optional<List<FeatureHolder>> holders(String feature) throws IOException {
        final Path file = lockFile(feature);
        final FeatureFlock.FileIdentity identity;
        try {
            if (!Files.readAttributes(
                            file,
                            java.nio.file.attribute.BasicFileAttributes.class,
                            LinkOption.NOFOLLOW_LINKS)
                    .isRegularFile()) throw new IOException(file + " is not a regular file");
            identity = FeatureFlock.identity(file);
        } catch (NoSuchFileException ex) {
            return Optional.empty();
        }
        final Map<Long, FeatureHolder> holders = new LinkedHashMap<>();
        for (final ProcLocks.Entry entry : flocksOn(identity)) {
            if (holders.containsKey(entry.pid())) continue;
            holders.put(entry.pid(), holder(feature, entry.pid()));
        }
        return Optional.of(List.copyOf(holders.values()));
    }

    /**
     * Whether any process holds a {@code flock} on a file, as {@code /proc/locks} shows it: how a
     * reader tells a running change from a stopped one by a lock it never takes.
     *
     * @param file The file, its last part not followed when it is a link.
     * @return Whether a granted {@code flock} lies on it; {@code false} when it does not exist.
     * @throws IOException When the file or {@code /proc/locks} cannot be read: cannot say.
     */
    public boolean flockHeld(Path file) throws IOException {
        final FeatureFlock.FileIdentity identity;
        try {
            identity = FeatureFlock.identity(file);
        } catch (NoSuchFileException ex) {
            return false;
        }
        try {
            return !flocksOn(identity).isEmpty();
        } catch (IllegalArgumentException ex) {
            throw new IOException(ex.getMessage(), ex);
        }
    }

    /**
     * The granted locks on a file. The kernel's list can leave a held lock out of one reading while
     * other processes lock and unlock, so only a list read {@link #READINGS} times without one says
     * that there is none.
     */
    private List<ProcLocks.Entry> flocksOn(FeatureFlock.FileIdentity file) throws IOException {
        for (int reading = 1; ; reading++) {
            final List<ProcLocks.Entry> found =
                    ProcLocks.parse(lockList.read()).stream()
                            .filter(entry -> entry.on(file))
                            .toList();
            if (!found.isEmpty() || reading == READINGS) return found;
        }
    }

    private FeatureHolder holder(String feature, long pid) {
        final Optional<Long> start = pid > 0 ? Processes.start(proc, pid) : Optional.empty();
        if (start.isEmpty()) return new FeatureHolder(pid, null, null, null, null);
        final @Nullable Integer uid = uid(proc.resolve(Long.toString(pid)));
        final @Nullable String user = owner(pid);
        final @Nullable String comm = comm(pid);
        final @Nullable FeatureRecord record =
                user == null || uid == null ? null : record(feature, user, uid, pid, start.get());
        return new FeatureHolder(pid, user, start.get(), comm, record);
    }

    /**
     * The one record a live holder may have written: looked up by its name, never by listing a
     * directory every account writes to; read only when it is a regular file of the holder's own
     * account and no larger than a record, through a descriptor that follows no link and never
     * waits on a FIFO. Anything else counts as no record.
     */
    private @Nullable FeatureRecord record(
            String feature, String user, int uid, long pid, long start) {
        final String name = FeatureRecord.fileName(user, pid, start);
        try (var descriptor =
                org.fuin.porelo.core.hardening.LinuxReadDescriptor.open(
                        records(feature).resolve(name), false)) {
            final var attributes =
                    Files.readAttributes(descriptor.path(), "unix:uid,size,isRegularFile");
            if (!Boolean.TRUE.equals(attributes.get("isRegularFile"))
                    || !Integer.valueOf(uid).equals(attributes.get("uid"))
                    || !(attributes.get("size") instanceof Long size)
                    || size > FeatureRecord.MAX_BYTES) return null;
            final byte[] bytes = new byte[FeatureRecord.MAX_BYTES + 1];
            final int length;
            try (var in = Files.newInputStream(descriptor.path())) {
                length = in.readNBytes(bytes, 0, bytes.length);
            }
            if (length > FeatureRecord.MAX_BYTES) return null;
            final FeatureRecord record =
                    FeatureRecord.parse(new String(bytes, 0, length, StandardCharsets.UTF_8));
            return record.feature().equals(feature)
                            && record.pid() == pid
                            && record.start() == start
                            && record.fileName().equals(name)
                    ? record
                    : null;
        } catch (IOException | RuntimeException ex) {
            // Not a record: it explains no lock, and the lock alone is shown.
            return null;
        }
    }

    private static @Nullable Integer uid(Path path) {
        try {
            return (Integer) Files.getAttribute(path, "unix:uid", LinkOption.NOFOLLOW_LINKS);
        } catch (IOException ex) {
            return null;
        }
    }

    /** Writes a record under a temporary name in its directory and renames it into place. */
    void write(FeatureRecord record) throws IOException {
        final byte[] text = record.text().getBytes(StandardCharsets.UTF_8);
        if (text.length > FeatureRecord.MAX_BYTES)
            throw new IllegalArgumentException("A record is at most 4 KiB");
        final Path target = recordPath(record);
        // A fresh name made exclusively, so no other account can lay a file, a link or a FIFO in
        // its way; the sticky directory keeps it this account's until it is renamed.
        final Path temporary = Files.createTempFile(target.getParent(), ".", ".tmp");
        try {
            Files.write(
                    temporary,
                    text,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS);
            Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-r--r--"));
            Files.move(
                    temporary,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException ex) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException deleting) {
                ex.addSuppressed(deleting);
            }
            throw ex;
        }
    }

    /** A process's start time in clock ticks, or empty when it is gone. */
    Optional<Long> startOf(long pid) {
        return Processes.start(proc, pid);
    }

    private @Nullable String owner(long pid) {
        try {
            return Files.getOwner(proc.resolve(Long.toString(pid)), LinkOption.NOFOLLOW_LINKS)
                    .getName();
        } catch (IOException ex) {
            return null;
        }
    }

    private @Nullable String comm(long pid) {
        try {
            return Files.readString(
                            proc.resolve(Long.toString(pid)).resolve("comm"),
                            StandardCharsets.UTF_8)
                    .strip()
                    .replaceAll("\\p{Cntrl}", "?");
        } catch (IOException ex) {
            return null;
        }
    }
}
