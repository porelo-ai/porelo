package org.fuin.porelo.core.feature;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature locks taken for real with {@code flock} on files of a temporary directory. */
class FeatureLocksTest {

    @TempDir Path directory;

    private FeatureLocks locks;

    @BeforeEach
    void install() throws Exception {
        locks = new FeatureLocks(directory, Path.of("/proc"));
        Files.createFile(directory.resolve("forge.lock"));
        Files.createDirectory(directory.resolve("forge.d"));
    }

    @Test
    void knownFeaturesEndWithGvisor() {
        assertThat(Features.KNOWN)
                .containsExactly("matrix", "forge", "kvm", "vm-pool", "filter", "gvisor");
    }

    @Test
    void aHoldWritesItsRecordAndIsShownWithIt() throws Exception {
        final var outcome = locks.hold("forge", "porelod", "lends a forge token to one task");

        assertThat(outcome).isInstanceOf(FeatureLocks.Held.class);
        try (FeatureHold hold = ((FeatureLocks.Held) outcome).hold()) {
            final Path record = directory.resolve("forge.d").resolve(hold.record().fileName());
            assertThat(FeatureRecord.parse(Files.readString(record)).why())
                    .isEqualTo("lends a forge token to one task");
            assertThat(Files.getPosixFilePermissions(record))
                    .as("every account reads every record")
                    .hasSize(4);

            final List<FeatureHolder> holders = locks.holders("forge").orElseThrow();
            assertThat(holders).hasSize(1);
            assertThat(holders.getFirst().pid()).isEqualTo(ProcessHandle.current().pid());
            assertThat(holders.getFirst().record()).isEqualTo(hold.record());
        }
        assertThat(directory.resolve("forge.d")).isEmptyDirectory();
        assertThat(locks.holders("forge").orElseThrow()).isEmpty();
    }

    @Test
    void aRemovalIsRefusedWhileHeldAndTakesTheLockOnceFree() throws Exception {
        final var held = (FeatureLocks.Held) locks.hold("forge", "porelod", "lends a token");
        final var refused = locks.take("forge");
        assertThat(refused).isInstanceOf(FeatureLocks.HeldBy.class);
        assertThat(((FeatureLocks.HeldBy) refused).holders())
                .extracting(FeatureHolder::line)
                .singleElement()
                .asString()
                .contains("porelod")
                .endsWith("lends a token");

        held.hold().close();
        final var taken = locks.take("forge");
        assertThat(taken).isInstanceOf(FeatureLocks.Taken.class);
        try (AutoCloseable lock = ((FeatureLocks.Taken) taken).lock()) {
            assertThat(locks.hold("forge", "porelod", "lends a token"))
                    .as("a holder arriving during a removal is refused, never waits")
                    .isInstanceOf(FeatureLocks.BeingTakenOut.class);
        }
    }

    @Test
    void aFeatureWithoutItsLockFileIsNotInstalledAndCannotBeCheckedForRemoval() throws Exception {
        assertThat(locks.hold("matrix", "porelod", "polls a conversation"))
                .isInstanceOf(FeatureLocks.NotInstalled.class);
        assertThat(locks.take("matrix")).isInstanceOf(FeatureLocks.CannotCheck.class);
        assertThat(locks.holders("matrix")).isEmpty();
    }

    @Test
    void aLockWithoutARecordIsShownByItsProcess() throws Exception {
        try (FeatureFlock bare = FeatureFlock.open(directory.resolve("forge.lock"))) {
            assertThat(bare.tryLock(FeatureFlock.LOCK_SH)).isZero();
            final FeatureHolder holder = locks.holders("forge").orElseThrow().getFirst();
            assertThat(holder.gaveReason()).isFalse();
            assertThat(holder.comm()).isNotBlank();
            assertThat(holder.json()).containsEntry("why", null).containsKey("comm");
        }
    }

    @Test
    void aRecordWithoutItsLockHoldsNothing() throws Exception {
        final long pid = ProcessHandle.current().pid();
        final FeatureRecord stale =
                new FeatureRecord(
                        "forge",
                        "porelod",
                        System.getProperty("user.name"),
                        pid,
                        locks.startOf(pid).orElseThrow(),
                        Instant.now(),
                        "lends a token");
        locks.write(stale);

        assertThat(locks.holders("forge").orElseThrow()).isEmpty();
        assertThat(locks.take("forge")).isInstanceOf(FeatureLocks.Taken.class);
    }

    @Test
    void theReasonIsRewrittenUnderTheSameNameWhileHeld() throws Exception {
        try (FeatureHold hold =
                ((FeatureLocks.Held) locks.hold("forge", "porelod", "lends a token to one task"))
                        .hold()) {
            hold.why("lends tokens to two tasks");
            final Path record = directory.resolve("forge.d").resolve(hold.record().fileName());
            assertThat(Files.readString(record)).contains("lends tokens to two tasks");
            try (var files = Files.list(directory.resolve("forge.d"))) {
                assertThat(files).hasSize(1);
            }
            assertThat(locks.take("forge")).isInstanceOf(FeatureLocks.HeldBy.class);
        }
    }

    @Test
    void installedListsTheKnownFeaturesInTheirOrder() throws Exception {
        Files.createFile(directory.resolve("matrix.lock"));
        Files.createFile(directory.resolve("filter.lock"));
        Files.createFile(directory.resolve("gvisor.lock"));
        Files.createFile(directory.resolve("Bad.lock"));
        assertThat(locks.installed()).containsExactly("matrix", "forge", "filter", "gvisor");
    }

    @Test
    void aRecordRefusesWhatTheContractRefusesAndReadsPastALaterField() {
        final String base =
                "{\"version\":1,\"feature\":\"forge\",\"holder\":\"x\",\"user\":\"u\",\"pid\":1,\"start\":1,";
        assertThat(
                        FeatureRecord.parse(
                                        base
                                                + "\"since\":\"2026-12-13T08:00:00Z\",\"why\":\"w\",\"later\":1}")
                                .why())
                .as("a field added without raising the version is read past")
                .isEqualTo("w");
        assertThatThrownBy(
                        () ->
                                FeatureRecord.parse(
                                        base.replace("\"version\":1", "\"version\":2")
                                                + "\"since\":\"2026-12-13T08:00:00Z\",\"why\":\"w\"}"))
                .hasMessageContaining("version 2");
        assertThatThrownBy(
                        () ->
                                FeatureRecord.parse(
                                        base + "\"since\":\"2026-99-99T00:00:00Z\",\"why\":\"w\"}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no time");
        assertThatThrownBy(() -> FeatureRecord.requireWhy("two\nlines"))
                .hasMessageContaining("line break");
        assertThatThrownBy(() -> FeatureRecord.requireWhy("x".repeat(201)))
                .hasMessageContaining("200");
        assertThatThrownBy(() -> Features.requireName("Forge")).hasMessageContaining("Forge");
    }

    @Test
    void aRecordThatIsAFifoOrALinkIsNoRecordAndNeverHangsTheReader() throws Exception {
        try (FeatureFlock bare = FeatureFlock.open(directory.resolve("forge.lock"))) {
            assertThat(bare.tryLock(FeatureFlock.LOCK_SH)).isZero();
            final long pid = ProcessHandle.current().pid();
            final String name =
                    FeatureRecord.fileName(
                            System.getProperty("user.name"), pid, locks.startOf(pid).orElseThrow());
            final Path record = directory.resolve("forge.d").resolve(name);
            assertThat(new ProcessBuilder("mkfifo", record.toString()).start().waitFor()).isZero();
            assertThat(locks.holders("forge").orElseThrow().getFirst().gaveReason()).isFalse();
            Files.delete(record);
            final Path elsewhere = Files.writeString(directory.resolve("elsewhere.json"), "{}");
            Files.createSymbolicLink(record, elsewhere);
            assertThat(locks.holders("forge").orElseThrow().getFirst().gaveReason()).isFalse();
        }
    }

    @Test
    void aLockFileThatIsALinkCannotBeChecked() throws Exception {
        Files.createSymbolicLink(directory.resolve("matrix.lock"), directory.resolve("forge.lock"));
        assertThatThrownBy(() -> locks.holders("matrix")).isInstanceOf(java.io.IOException.class);
        assertThatThrownBy(() -> locks.hold("matrix", "porelod", "a test"))
                .as("opened without following the link: refused, never held through it")
                .isInstanceOf(java.io.IOException.class)
                .hasMessageContaining("errno 40");
    }

    @Test
    void aZombieOrAnUnreadableStatIsNoRunningProcess() throws Exception {
        final Path proc = Files.createDirectories(directory.resolve("proc/42"));
        final String fields = " 1 1 1 0 -1 0 0 0 0 0 0 0 0 0 20 0 1 0 777 0 0";
        Files.writeString(proc.resolve("stat"), "42 (a (b) c) S" + fields);
        assertThat(Processes.start(directory.resolve("proc"), 42)).contains(777L);
        Files.writeString(proc.resolve("stat"), "42 (a) Z" + fields);
        assertThat(Processes.start(directory.resolve("proc"), 42)).isEmpty();
        Files.writeString(proc.resolve("stat"), "42 (a)");
        assertThat(Processes.start(directory.resolve("proc"), 42)).isEmpty();
        Files.writeString(proc.resolve("stat"), "42 no name");
        assertThat(Processes.start(directory.resolve("proc"), 42)).isEmpty();
    }

    @Test
    void procLocksReadsGrantedFlocksOnly() {
        final String text =
                "1: FLOCK  ADVISORY  WRITE 4242 00:1a:1234 0 EOF\n"
                        + "1: -> FLOCK  ADVISORY  WRITE 4343 00:1a:1234 0 EOF\n"
                        + "2: POSIX  ADVISORY  READ 4444 00:1a:1234 0 EOF\n"
                        + "3: FLOCK  ADVISORY  READ 4545 fd:01:99 0 EOF\n";
        assertThat(ProcLocks.parse(text))
                .containsExactly(
                        new ProcLocks.Entry(4242, 0, 0x1a, 1234, true),
                        new ProcLocks.Entry(4545, 0xfd, 1, 99, false));
    }

    @Test
    void aFlockOnAFileIsSeenWithoutTakingIt() throws Exception {
        final Path lock = directory.resolve("installation.lock");
        assertThat(locks.flockHeld(lock)).as("no file is held by nobody").isFalse();
        Files.createFile(lock);
        assertThat(locks.flockHeld(lock)).isFalse();
        try (FeatureFlock held = FeatureFlock.open(lock)) {
            assertThat(held.tryLock(FeatureFlock.LOCK_EX)).isZero();
            assertThat(locks.flockHeld(lock)).isTrue();
            assertThat(locks.flockHeld(directory.resolve("forge.lock")))
                    .as("another file's lock is not this one's")
                    .isFalse();
        }
        assertThat(locks.flockHeld(lock)).as("the lock went with its holder").isFalse();
    }

    @Test
    void aLockListThatCannotBeReadCannotSay() throws Exception {
        final Path proc = Files.createDirectory(directory.resolve("proc"));
        final FeatureLocks unread = new FeatureLocks(directory, proc);
        assertThatThrownBy(() -> unread.flockHeld(directory.resolve("forge.lock")))
                .isInstanceOf(java.io.IOException.class);
        Files.writeString(proc.resolve("locks"), "1: FLOCK  ADVISORY  WRITE 4242 broken 0 EOF\n");
        assertThatThrownBy(() -> unread.flockHeld(directory.resolve("forge.lock")))
                .isInstanceOf(java.io.IOException.class)
                .hasMessageContaining("names no file");
    }

    // Harm: a feature in use is called free, and what it serves is taken for unused.
    @Test
    void aHeldLockLeftOutOfOneOrTwoReadingsOfTheListIsStillHeld() throws Exception {
        final Path lock = directory.resolve("forge.lock");
        final String held = granted(lock);

        for (final int leftOut : new int[] {1, 2}) {
            assertThat(listing(leftOut, held).holders("forge").orElseThrow())
                    .as("the holder, left out of %s readings", leftOut)
                    .extracting(FeatureHolder::pid)
                    .containsExactly(4242L);
            assertThat(listing(leftOut, held).flockHeld(lock))
                    .as("the lock, left out of %s readings", leftOut)
                    .isTrue();
        }
    }

    @Test
    void aFreeLockIsFreeAfterThreeReadingsAndANamedHolderCountsAtOnce() throws Exception {
        final Path lock = directory.resolve("forge.lock");
        readings = 0;
        assertThat(listing(Integer.MAX_VALUE, "").holders("forge").orElseThrow()).isEmpty();
        assertThat(readings).as("readings before the feature is called free").isEqualTo(3);

        readings = 0;
        assertThat(listing(0, granted(lock)).holders("forge").orElseThrow()).hasSize(1);
        assertThat(readings).as("readings when the first names a holder").isEqualTo(1);
    }

    private int readings;

    /** Locks whose list leaves everything out of its first readings; no process of it is alive. */
    private FeatureLocks listing(final int leftOut, final String afterwards) {
        final int before = readings;
        return new FeatureLocks(
                directory,
                directory.resolve("proc"),
                () -> readings++ - before < leftOut ? "" : afterwards);
    }

    /** The kernel's line for a shared lock on a file. */
    private static String granted(final Path file) throws Exception {
        final FeatureFlock.FileIdentity identity = FeatureFlock.identity(file);
        return "1: FLOCK  ADVISORY  READ 4242 %02x:%02x:%d 0 EOF\n"
                .formatted(identity.major(), identity.minor(), identity.inode());
    }
}
