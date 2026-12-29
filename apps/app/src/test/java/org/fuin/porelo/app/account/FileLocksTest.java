package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Prevents simultaneous writers after a waiting process's lock file is unlinked. */
class FileLocksTest {

    private static final boolean LINUX = HostSystem.current() == HostSystem.LINUX;

    // Harm: on Windows, which tells no identity of a file, two processes hold one lock at once.
    @Test
    void aFilePutInTheLocksPlaceIsToldApartOnWindows(@TempDir Path dir) throws Exception {
        final Path lock = Files.createFile(dir.resolve("windows.lock"));
        try (java.nio.channels.FileChannel channel =
                java.nio.channels.FileChannel.open(lock, StandardOpenOption.WRITE)) {
            final Object before = FileLocks.fileKey(lock, HostSystem.WINDOWS);
            assertThat(FileLocks.lockedKey(lock, channel, HostSystem.WINDOWS))
                    .as("the file that was locked")
                    .isEqualTo(before);

            Files.delete(lock);
            Files.createFile(lock);

            assertThat(FileLocks.lockedKey(lock, channel, HostSystem.WINDOWS))
                    .as("another file of the same name")
                    .isNotEqualTo(before);
        }
    }

    @Test
    void aLockFileThatIsNotThereIsFree(@TempDir Path dir) {
        // Read as held, a sign-in that never ran kept its leftover container from every sweep.
        assertThat(FileLocks.free(dir.resolve("logins").resolve("gone.lock")))
                .as("nobody can hold a lock file that does not exist")
                .isTrue();
    }

    @Test
    @EnabledOnOs(value = OS.LINUX, disabledReason = "reads the list of locks of Linux' kernel")
    void aProbeNeverDropsTheLockAnotherThreadOfThisProcessHolds(@TempDir Path dir)
            throws Exception {
        heldBeside(FileLocks::free, dir);
    }

    // Harm: a list asking for a task's open view drops its lock, and a second view opens beside it.
    @Test
    @EnabledOnOs(value = OS.LINUX, disabledReason = "reads the list of locks of Linux' kernel")
    void aQuestionNeverDropsTheLockAnotherThreadOfThisProcessHolds(@TempDir Path dir)
            throws Exception {
        heldBeside(FileLocks::inUse, dir);
    }

    private static void heldBeside(final java.util.function.Predicate<Path> probe, final Path dir)
            throws Exception {
        // A probe's channel closing drops every lock this process holds on the file: a sign-in
        // in the daemon lost its lock to a listing, and a terminal's login then took it.
        final Path lock = dir.resolve("logins").resolve("example.lock");
        final java.util.concurrent.atomic.AtomicBoolean stop =
                new java.util.concurrent.atomic.AtomicBoolean();
        final Thread probing =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    while (!stop.get()) {
                                        probe.test(lock);
                                    }
                                });
        int dropped = 0;
        int holds = 0;
        try {
            final long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (System.nanoTime() - until < 0) {
                final java.util.Optional<Boolean> kept =
                        FileLocks.holdingIfFree(
                                lock,
                                org.fuin.porelo.wire.LimitFactors.DEFAULT,
                                () -> {
                                    Thread.onSpinWait();
                                    return heldHere(lock);
                                });
                if (kept.isPresent()) {
                    holds++;
                }
                if (kept.isPresent() && !kept.get()) {
                    dropped++;
                }
            }
        } finally {
            stop.set(true);
            probing.join();
        }
        assertThat(holds).as("the lock was taken beside the probes").isPositive();
        assertThat(dropped).as("holds whose lock the kernel no longer had").isZero();
    }

    @Test
    void aHeldLockIsWaitedForItsProbeTimesTheMachinesFactor(@TempDir Path dir) throws Exception {
        final Path lock = dir.resolve("logins").resolve("held.lock");
        final java.util.concurrent.CountDownLatch taken =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release =
                new java.util.concurrent.CountDownLatch(1);
        final Thread holder =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        FileLocks.holding(
                                                lock,
                                                () -> {
                                                    taken.countDown();
                                                    try {
                                                        release.await();
                                                    } catch (InterruptedException ex) {
                                                        Thread.currentThread().interrupt();
                                                    }
                                                    return null;
                                                });
                                    } catch (IOException ex) {
                                        throw new IllegalStateException(ex);
                                    }
                                });
        try {
            assertThat(taken.await(10, TimeUnit.SECONDS)).isTrue();

            assertThat(waitedFor(lock, org.fuin.porelo.wire.LimitFactors.parse("machines=2")))
                    .as("two seconds at 2.0")
                    .isGreaterThanOrEqualTo(Duration.ofSeconds(2));
            assertThat(waitedFor(lock, org.fuin.porelo.wire.LimitFactors.DEFAULT))
                    .as("one second at 1.0")
                    .isGreaterThanOrEqualTo(Duration.ofSeconds(1))
                    .isLessThan(Duration.ofSeconds(2));
        } finally {
            release.countDown();
            holder.join();
        }
    }

    private static Duration waitedFor(
            final Path lock, final org.fuin.porelo.wire.LimitFactors limits) throws IOException {
        final long start = System.nanoTime();
        assertThat(FileLocks.holdingIfFree(lock, limits, () -> true))
                .as("held by another thread throughout")
                .isEmpty();
        return Duration.ofNanos(System.nanoTime() - start);
    }

    @Test
    void readsOfTheKernelsListThatMissTheLineStillReadTheLockAsHeld() throws IOException {
        // The kernel writes /proc/locks in pieces while every process takes and drops locks; one
        // read during a busy build missed a held lock, and so did two in a row: either failed the
        // probe test above.
        final String line = "1: POSIX  ADVISORY  WRITE 4242 00:2a:77 0 EOF";
        final java.util.Iterator<List<String>> reads =
                List.of(List.<String>of(), List.<String>of(), List.of(line)).iterator();
        assertThat(heldIn(reads::next, "4242", 77))
                .as("a lock missing from two reads in a row but listed by the next is held")
                .isTrue();
        assertThat(heldIn(List::of, "4242", 77)).as("a lock no read lists is not held").isFalse();
    }

    /** Says whether the kernel lists a lock of this process on the file. */
    private static boolean heldHere(final Path lock) throws IOException {
        final long inode = (long) Files.getAttribute(lock, "unix:ino");
        final String pid = Long.toString(ProcessHandle.current().pid());
        return heldIn(() -> Files.readAllLines(Path.of("/proc/locks")), pid, inode);
    }

    /** One read of the kernel's lock list. */
    private interface LockList {
        List<String> read() throws IOException;
    }

    /**
     * Reads the list at most five times, until a read lists the lock: the kernel leaves a held lock
     * out of a read now and then, but lists none that is not held.
     */
    private static boolean heldIn(final LockList list, final String pid, final long inode)
            throws IOException {
        for (int read = 0; read < 5; read++) {
            if (listed(list.read(), pid, inode)) {
                return true;
            }
        }
        return false;
    }

    private static boolean listed(final List<String> lines, final String pid, final long inode) {
        for (final String line : lines) {
            final String[] fields = line.trim().split("\\s+");
            if (fields.length > 5 && fields[4].equals(pid) && fields[5].endsWith(":" + inode)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void waitingProcessesRetryAnUnlinkedLockBeforeEntering(@TempDir Path dir) throws Exception {
        final Path lock = dir.resolve("clone.lock");
        final Path events = Files.createFile(dir.resolve("events"));
        final List<Process> children = new ArrayList<>();
        try {
            final Process waiter =
                    FileLocks.holding(
                            lock,
                            () -> {
                                final long oldInode = inode(lock);
                                final Process queued = start(dir, "waiter");
                                children.add(queued);
                                await(
                                        () -> waits(queued, "waiter", dir, oldInode),
                                        "the second process is waiting on the original inode");
                                // Unlink while held, as cleanup must: a queued opener must recheck
                                // its identity.
                                Files.delete(lock);
                                final Process third = start(dir, "third");
                                children.add(third);
                                await(
                                        () -> Files.exists(dir.resolve("third.begin")),
                                        "the third process holds the replacement inode");
                                return queued;
                            });
            assertThat(FileLocks.holdingIfFree(lock, LimitFactors.DEFAULT, () -> true))
                    .as("refused while another process holds it")
                    .isEmpty();
            final long replacementInode = inode(lock);
            await(
                    () ->
                            Files.exists(dir.resolve("waiter.begin"))
                                    || waits(waiter, "waiter", dir, replacementInode),
                    "the waiter enters or retries on the replacement inode");
            Files.createFile(dir.resolve("release"));
            for (final Process child : children) {
                assertThat(child.waitFor(10, TimeUnit.SECONDS)).as("the child finishes").isTrue();
                assertThat(child.exitValue())
                        .as(
                                "the child succeeds: "
                                        + Files.readString(
                                                dir.resolve(
                                                        child == waiter
                                                                ? "waiter.log"
                                                                : "third.log")))
                        .isZero();
            }
            assertThat(Files.readAllLines(events))
                    .as("process critical sections never interleave")
                    .containsExactly("third begin", "third end", "waiter begin", "waiter end");
        } finally {
            for (final Process child : children) {
                child.destroyForcibly();
                child.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private static Process start(Path dir, String role) throws IOException {
        return new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-cp",
                        System.getProperty(
                                "surefire.test.class.path", System.getProperty("java.class.path")),
                        Locker.class.getName(),
                        dir.toString(),
                        role)
                .redirectErrorStream(true)
                .redirectOutput(dir.resolve(role + ".log").toFile())
                .start();
    }

    /** The number of a file where the kernel lists who waits for it, else none. */
    private static long inode(final Path lock) throws IOException {
        return LINUX ? (long) Files.getAttribute(lock, "unix:ino") : 0;
    }

    /**
     * Says whether a process waits for the lock. Where no kernel tells, it is given a second from
     * its last word before the lock.
     */
    private static boolean waits(
            final Process process, final String role, final Path dir, final long inode) {
        if (LINUX) {
            return blocked(process, inode);
        }
        try {
            final Path asking = dir.resolve(role + ".asking");
            return Files.exists(asking)
                    && System.currentTimeMillis() - Files.getLastModifiedTime(asking).toMillis()
                            > 1000;
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static boolean blocked(Process process, long inode) {
        try (var input = Files.newInputStream(Path.of("/proc/locks"))) {
            final String locks =
                    new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            return locks.lines()
                    .anyMatch(
                            line ->
                                    line.contains("->")
                                            && line.matches(
                                                    ".*\\s"
                                                            + process.pid()
                                                            + "\\s.*:"
                                                            + inode
                                                            + "\\s.*"));
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static void await(BooleanSupplier ready, String reason) throws IOException {
        final long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!ready.getAsBoolean()) {
            if (System.nanoTime() > end) {
                throw new IOException("Timed out: " + reason);
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException(ex);
            }
        }
    }

    /** Runs in a separate JVM so a pending file lock really waits in the kernel. */
    public static final class Locker {
        /**
         * Enters one critical section, keeping the third process there until the test releases it.
         */
        public static void main(String[] args) throws IOException {
            final Path dir = Path.of(args[0]);
            final String role = args[1];
            Files.createFile(dir.resolve(role + ".asking"));
            FileLocks.holding(
                    dir.resolve("clone.lock"),
                    () -> {
                        Files.writeString(
                                dir.resolve("events"),
                                role + " begin\n",
                                StandardOpenOption.APPEND);
                        Files.createFile(dir.resolve(role + ".begin"));
                        await(
                                () -> Files.exists(dir.resolve("release")),
                                "the parent releases the critical section");
                        Files.writeString(
                                dir.resolve("events"), role + " end\n", StandardOpenOption.APPEND);
                        return true;
                    });
        }
    }
}
