package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.account.HostVaultAccess;
import org.fuin.porelo.app.account.VaultCache;
import org.fuin.porelo.app.base.HostVaultOwner;
import org.fuin.porelo.app.base.KernelHostShare;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.project.VaultClearing;
import org.fuin.porelo.app.vault.Keyslots;
import org.fuin.porelo.app.vault.VaultForgetting;
import org.fuin.porelo.app.vault.VaultLockCommand;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Guards lock and clear against leaving a second, usable way into a host vault. */
class HostVaultOwnerTest {

    private final VaultCache vaultCache = new VaultCache();

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"check", "keep"})
    void detectingASwappedVaultPermanentlyReleasesTheShare(String action, @TempDir Path dir)
            throws Exception {
        final var invalidations = new java.util.concurrent.atomic.AtomicInteger();
        try (HostVaultOwner owner = new HostVaultOwner(invalidations::incrementAndGet)) {
            final PoreloContext context = context(dir, owner);
            final var field = HostVaultOwner.class.getDeclaredField("secret");
            field.setAccessible(true);
            final var held = (org.fuin.porelo.vault.LockedSecret) field.get(owner);
            final Path saved = dir.resolve("saved.bin");
            java.nio.file.Files.move(context.vault().path(), saved);
            context.vault().write(Map.of(), new byte[32]);
            final int before = invalidations.get();
            if (action.equals("check")) assertThat(owner.isOpen()).isFalse();
            else
                assertThatThrownBy(() -> owner.keep(new byte[31]))
                        .isInstanceOf(VaultException.class);
            assertThatThrownBy(held::copy)
                    .as("obsolete locked pages are released immediately")
                    .isInstanceOf(VaultException.class);
            assertThat(invalidations.get()).isGreaterThan(before);
            java.nio.file.Files.move(
                    saved,
                    context.vault().path(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            assertThat(owner.isOpen()).as("moving back cannot restore an earlier unlock").isFalse();
        }
    }

    @Test
    void lockingDoesNotReadAMalformedReplacementAfterForgetting(@TempDir Path dir)
            throws Exception {
        try (HostVaultOwner owner = new HostVaultOwner()) {
            final PoreloContext context = context(dir, owner);
            java.nio.file.Files.write(context.vault().path(), new byte[] {1, 2, 3});
            final var output = new StringWriter();
            assertThat(VaultLockCommand.lock(context, new PrintWriter(output))).isZero();
            assertThat(output.toString()).contains("locked");
            assertThat(owner.isOpen()).isFalse();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"direct,true", "cli,true", "cli,false"})
    void clearingAMalformedReplacementStillReleasesTheHeldShare(
            String entry, boolean force, @TempDir Path dir) throws Exception {
        try (HostVaultOwner owner = new HostVaultOwner(vaultCache::drop)) {
            final PoreloContext context = context(dir, owner);
            final var field = HostVaultOwner.class.getDeclaredField("secret");
            field.setAccessible(true);
            final var held = (org.fuin.porelo.vault.LockedSecret) field.get(owner);
            vaultCache.hold();
            vaultCache.read(context.vault(), context.requireOpener());
            java.nio.file.Files.write(context.vault().path(), new byte[] {1, 2, 3});
            if (entry.equals("direct")) {
                assertThat(new VaultClearing(context).clear(false, force).refused())
                        .as("force clears an unread replacement")
                        .isFalse();
            } else {
                final var cli = PoreloCli.commandLine(context);
                final var args =
                        new java.util.ArrayList<>(java.util.List.of("vault", "clear", "--yes"));
                if (force) args.add("--force");
                assertThat(cli.execute(args.toArray(String[]::new)))
                        .as("without force the unread file is kept")
                        .isEqualTo(force ? 0 : 1);
            }
            assertThatThrownBy(held::copy)
                    .as("a malformed replacement cannot prevent forgetting the old share")
                    .isInstanceOf(VaultException.class);
            final var cache = VaultCache.class.getDeclaredField("kept");
            cache.setAccessible(true);
            assertThat(cache.get(vaultCache))
                    .as("malformed content cannot retain decrypted entries")
                    .isNull();
        } finally {
            vaultCache.stop();
        }
    }

    @Test
    void aRefusedClearOfAReplacedVaultStillReleasesTheOldShare(@TempDir Path dir) throws Exception {
        try (HostVaultOwner owner = new HostVaultOwner(vaultCache::drop)) {
            final PoreloContext context = context(dir, owner);
            final var field = HostVaultOwner.class.getDeclaredField("secret");
            field.setAccessible(true);
            final var held = (org.fuin.porelo.vault.LockedSecret) field.get(owner);
            vaultCache.hold();
            vaultCache.read(context.vault(), context.requireOpener());
            java.nio.file.Files.delete(context.vault().path());
            context.vault().write(Map.of(), new byte[32]);
            assertThat(new VaultClearing(context).clear(false, false).refused())
                    .as("an unread replacement requires force to delete")
                    .isTrue();
            assertThat(context.vault().exists())
                    .as("the refusal preserves the replacement file")
                    .isTrue();
            assertThatThrownBy(held::copy)
                    .as("refusing deletion still releases the obsolete host share")
                    .isInstanceOf(VaultException.class);
            final var cache = VaultCache.class.getDeclaredField("kept");
            cache.setAccessible(true);
            assertThat(cache.get(vaultCache))
                    .as("refusing deletion drops the obsolete decrypted entries")
                    .isNull();
        } finally {
            vaultCache.stop();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "lock,missing",
        "lock,moved",
        "lock,swapped",
        "clear,missing",
        "clear,moved",
        "clear,swapped"
    })
    void lockingAndClearingEraseSecretsWhenTheFileChanges(
            String operation, String state, @TempDir Path dir) throws Exception {
        try (HostVaultOwner owner = new HostVaultOwner(vaultCache::drop)) {
            final PoreloContext context = context(dir, owner);
            final var field = HostVaultOwner.class.getDeclaredField("secret");
            field.setAccessible(true);
            final var held = (org.fuin.porelo.vault.LockedSecret) field.get(owner);
            vaultCache.hold();
            vaultCache.read(context.vault(), context.requireOpener());
            final var cache = VaultCache.class.getDeclaredField("kept");
            cache.setAccessible(true);
            final Path saved = dir.resolve("saved.bin");
            if (state.equals("missing")) java.nio.file.Files.delete(context.vault().path());
            else java.nio.file.Files.move(context.vault().path(), saved);
            if (state.equals("swapped")) context.vault().write(Map.of(), new byte[32]);
            if (operation.equals("lock")) new VaultForgetting(context).forget();
            else
                assertThat(new VaultClearing(context).clear(false, true).refused())
                        .as("clear releases secrets despite the changed file")
                        .isFalse();
            assertThatThrownBy(held::copy)
                    .as("the original locked pages are released")
                    .isInstanceOf(VaultException.class);
            assertThat(cache.get(vaultCache))
                    .as("the decrypted cache is invalidated immediately")
                    .isNull();
        } finally {
            vaultCache.stop();
        }
    }

    @Test
    void replacingTheVaultClosesThePreviousLockedShare(@TempDir Path dir) throws Exception {
        try (HostVaultOwner owner = new HostVaultOwner()) {
            final PoreloContext context = context(dir, owner);
            final var field = HostVaultOwner.class.getDeclaredField("secret");
            field.setAccessible(true);
            final var held = (org.fuin.porelo.vault.LockedSecret) field.get(owner);
            java.nio.file.Files.delete(context.vault().path());
            final byte[] fresh = new byte[32];
            java.util.Arrays.fill(fresh, (byte) 37);
            context.vault().write(Map.of(), fresh);
            owner.keep(fresh);
            assertThatThrownBy(held::copy)
                    .as("replacement closes the previous locked allocation")
                    .isInstanceOf(VaultException.class);
            assertThat(owner.share()).as("the replacement share alone is usable").isEqualTo(fresh);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"forget", "lock", "clear"})
    void lockingImmediatelyDropsTheDecryptedCache(String operation, @TempDir Path dir)
            throws Exception {
        try (HostVaultOwner owner = new HostVaultOwner(vaultCache::drop)) {
            final PoreloContext context = context(dir, owner);
            vaultCache.hold();
            vaultCache.read(context.vault(), context.requireOpener());
            final var kept = VaultCache.class.getDeclaredField("kept");
            kept.setAccessible(true);
            assertThat(kept.get(vaultCache))
                    .as("the daemon has decrypted entries in memory")
                    .isNotNull();
            switch (operation) {
                case "forget" -> owner.forget();
                case "lock" -> VaultLockCommand.lock(context, new PrintWriter(new StringWriter()));
                case "clear" -> new VaultClearing(context).clear(false, true);
                default -> throw new AssertionError(operation);
            }
            assertThat(kept.get(vaultCache))
                    .as("%s drops entries before returning", operation)
                    .isNull();
        } finally {
            vaultCache.stop();
        }
    }

    @Test
    void aWrongLengthDecodeErasesTheRejectedBytes() {
        final byte[] decoded = new byte[] {7, 8, 9};
        assertThat(Keyslots.decoded(decoded)).as("wrong-length shares are refused").isNull();
        assertThat(decoded).as("rejected decoded bytes are erased").containsOnly((byte) 0);
    }

    @Test
    void lockStillErasesEveryLocalKeyringEntryWhenTheOwnerDoesNotAnswer(@TempDir Path dir) {
        final java.util.List<String> erased = new java.util.ArrayList<>();
        final HostVaultAccess absent =
                new HostVaultAccess() {
                    public void keep(byte[] share) {
                        throw new UnsupportedOperationException();
                    }

                    public boolean isOpen() {
                        return false;
                    }

                    public byte[] share() {
                        throw new UnsupportedOperationException();
                    }

                    public boolean forget() {
                        assertThat(erased)
                                .as("local erasure precedes any wait for the daemon")
                                .containsExactly("passphrase", "device", "host");
                        throw new VaultException("owner unavailable");
                    }
                };
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withHostVault(absent);
        assertThatThrownBy(
                        () ->
                                new VaultForgetting(
                                                () -> {
                                                    erased.add("passphrase");
                                                    return org.fuin.porelo.vault.KernelKeyring
                                                            .Forgotten.CLEARED;
                                                },
                                                () -> {
                                                    erased.add("device");
                                                    return org.fuin.porelo.vault.KernelKeyring
                                                            .Forgotten.CLEARED;
                                                },
                                                () -> {
                                                    erased.add("host");
                                                    return org.fuin.porelo.vault.KernelKeyring
                                                            .Forgotten.CLEARED;
                                                },
                                                context::forgetHostVault,
                                                context.limits())
                                        .forget())
                .as("an unanswered daemon still makes lock fail after local erasure")
                .isInstanceOf(VaultException.class)
                .hasMessageContaining(
                        "passphrase: CLEARED", "device share: CLEARED", "host share: CLEARED");
        assertThat(erased)
                .as("every local opening credential is erased")
                .containsExactly("passphrase", "device", "host");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"forget", "lock", "clear"})
    @org.junit.jupiter.api.Timeout(15)
    void aLockDuringVerificationCannotBeUndoneByTheUnlock(String operation, @TempDir Path dir)
            throws Exception {
        final var keeper = new KeptApart();
        try (HostVaultOwner owner = new HostVaultOwner(() -> {}, keeper)) {
            final PoreloContext context = context(dir, owner);
            final var reading = new java.util.concurrent.CountDownLatch(1);
            final var proceed = new java.util.concurrent.CountDownLatch(1);
            owner.bind(
                    new org.fuin.porelo.vault.VaultFile(context.vault().path()) {
                        @Override
                        public Map<String, VaultEntry> read(byte[] share) {
                            reading.countDown();
                            try {
                                if (!proceed.await(10, java.util.concurrent.TimeUnit.SECONDS)) {
                                    throw new AssertionError("verification was not released");
                                }
                            } catch (InterruptedException ex) {
                                throw new AssertionError(ex);
                            }
                            return super.read(share);
                        }
                    });
            final var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
            final byte[] share = new byte[32];
            java.util.Arrays.fill(share, (byte) 81);
            final Thread unlocking =
                    Thread.ofPlatform()
                            .start(
                                    () -> {
                                        try {
                                            owner.keep(share);
                                        } catch (Throwable ex) {
                                            failure.set(ex);
                                        }
                                    });
            try {
                assertThat(reading.await(10, java.util.concurrent.TimeUnit.SECONDS))
                        .as("unlock is verifying outside the monitor")
                        .isTrue();
                switch (operation) {
                    case "forget" -> owner.forget();
                    case "lock" ->
                            VaultLockCommand.lock(context, new PrintWriter(new StringWriter()));
                    case "clear" -> new VaultClearing(context).clear(false, true);
                    default -> throw new AssertionError(operation);
                }
            } finally {
                proceed.countDown();
                unlocking.join();
            }
            assertThat(failure.get())
                    .as("the interrupted unlock is refused")
                    .isInstanceOf(VaultException.class);
            assertThat(owner.isOpen()).as("%s wins over the in-flight unlock", operation).isFalse();
            assertThat(keeper.kept).as("and nothing was kept after it").isNull();
        }
    }

    @Test
    void lockReleasesTheOwnerAndInvalidatesAnEarlierOpener(@TempDir Path dir) {
        try (HostVaultOwner owner = new HostVaultOwner()) {
            final PoreloContext context = context(dir, owner);
            final var earlier = context.requireOpener();
            assertThat(context.vault().read(earlier))
                    .as("the owner opens the vault")
                    .containsKey("service");
            assertThat(VaultLockCommand.lock(context, new PrintWriter(new StringWriter())))
                    .as("lock reaches the owner without a kernel keyring")
                    .isZero();
            assertThat(owner.isOpen()).as("the share has been released").isFalse();
            assertThat(context.opener()).as("no later opener exists").isEmpty();
            assertThatThrownBy(() -> context.vault().read(earlier))
                    .as("an earlier opener retains no share of its own")
                    .isInstanceOf(VaultException.class);
        }
    }

    @Test
    void clearReleasesTheOwnerEvenWithoutAKeyring(@TempDir Path dir) {
        try (HostVaultOwner owner = new HostVaultOwner()) {
            final PoreloContext context = context(dir, owner);
            final var result = new VaultClearing(context).clear(false, true);
            assertThat(result.refused()).as("an idle host vault can be cleared").isFalse();
            assertThat(context.vault().exists()).as("the encrypted file is gone").isFalse();
            assertThat(owner.isOpen()).as("clearing also erases the held share").isFalse();
        }
    }

    @Test
    void stoppingTheOwnerRefusesFurtherUnlocks(@TempDir Path dir) {
        final HostVaultOwner owner = new HostVaultOwner();
        final PoreloContext context = context(dir, owner);
        owner.close();
        assertThat(context.opener()).as("a stopped owner holds no share").isEmpty();
        assertThatThrownBy(() -> owner.keep(new byte[32]))
                .as("a stopped owner cannot be revived")
                .isInstanceOf(VaultException.class);
    }

    @Test
    void replacingTheVaultNeverReleasesTheEarlierShare(@TempDir Path dir) throws Exception {
        try (HostVaultOwner owner = new HostVaultOwner()) {
            final PoreloContext context = context(dir, owner);
            final var replacement =
                    new org.fuin.porelo.vault.VaultFile(dir.resolve("replacement.bin"));
            replacement.write(Map.of(), new byte[32]);
            java.nio.file.Files.move(
                    replacement.path(),
                    context.vault().path(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            assertThat(owner.isOpen()).as("a replacement vault is locked").isFalse();
            assertThatThrownBy(owner::share)
                    .as("the earlier share cannot leave the owner")
                    .isInstanceOf(VaultException.class);
        }
    }

    @Test
    void clearRefusesBeforeDeletingWhenTheOwnerCannotForget(@TempDir Path dir) {
        try (HostVaultOwner owner = new HostVaultOwner()) {
            final PoreloContext context = context(dir, owner);
            final HostVaultAccess unavailable =
                    new HostVaultAccess() {
                        public void keep(byte[] share) {
                            owner.keep(share);
                        }

                        public boolean isOpen() {
                            return owner.isOpen();
                        }

                        public byte[] share() {
                            return owner.share();
                        }

                        public boolean forget() {
                            assertThat(context.vault().exists())
                                    .as("the file must still exist when the owner is asked")
                                    .isTrue();
                            throw new VaultException("owner unavailable");
                        }
                    };
            final var result =
                    new VaultClearing(context.withHostVault(unavailable)).clear(false, true);
            assertThat(result.refused()).as("an unanswered forget refuses clearing").isTrue();
            assertThat(context.vault().exists()).as("the encrypted vault stays").isTrue();
            assertThat(owner.isOpen()).as("the test simulates the owner still holding it").isTrue();
        }
    }

    /** A keeper outside any process, which refuses or waits as a test says. */
    private static final class KeptApart implements HostVaultOwner.Keeper {
        private volatile @Nullable Kept kept;
        private volatile boolean refuses;
        private volatile boolean silent;
        private Runnable whileKeeping = () -> {};

        @Override
        public void keep(Kept share) {
            whileKeeping.run();
            // A store that fails after its entry was made leaves the entry.
            kept = new Kept(share.path(), share.identity(), share.share().clone());
            if (refuses) throw new VaultException("the kernel refused");
        }

        @Override
        public java.util.Optional<Kept> held() {
            final Kept held = kept;
            return held == null
                    ? java.util.Optional.empty()
                    : java.util.Optional.of(
                            new Kept(held.path(), held.identity(), held.share().clone()));
        }

        @Override
        public KernelKeyring.Forgotten forget() {
            if (silent) return KernelKeyring.Forgotten.UNKNOWN;
            final boolean held = kept != null;
            kept = null;
            return held ? KernelKeyring.Forgotten.CLEARED : KernelKeyring.Forgotten.NOTHING_CACHED;
        }
    }

    /** Whether a daemon started now finds the vault open. */
    private static boolean opensAfterARestart(PoreloContext context, HostVaultOwner.Keeper keeper) {
        try (HostVaultOwner next = new HostVaultOwner(() -> {}, keeper)) {
            next.bind(context.vault());
            next.restore();
            return next.isOpen();
        }
    }

    @Test
    void aSecondOwnerFindsTheVaultOpenAfterTheFirstClosed(@TempDir Path dir) {
        final var keeper = new KeptApart();
        final HostVaultOwner first = new HostVaultOwner(() -> {}, keeper);
        final PoreloContext context = context(dir, first);

        first.close();

        assertThat(first.isOpen()).as("the ended process holds no copy").isFalse();
        try (HostVaultOwner second = new HostVaultOwner(() -> {}, keeper)) {
            final PoreloContext restarted = context.withHostVault(second);
            second.restore();
            assertThat(second.isOpen()).as("open until lock, clear or reboot").isTrue();
            assertThat(restarted.vault().read(restarted.requireOpener())).containsKey("service");
        }
    }

    /** Harm: a daemon that starts later opens a vault the person has shut. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"forget", "lock", "clear", "refused share", "other share", "replaced vault"})
    void nothingThatShutsTheVaultLeavesTheKeptShare(String how, @TempDir Path dir)
            throws Exception {
        final var keeper = new KeptApart();
        try (HostVaultOwner owner = new HostVaultOwner(() -> {}, keeper)) {
            final PoreloContext context = context(dir, owner);
            final Path saved =
                    java.nio.file.Files.copy(context.vault().path(), dir.resolve("saved.bin"));
            assertThat(keeper.kept).as("kept by the unlock").isNotNull();
            switch (how) {
                case "forget" -> owner.forget();
                case "lock" -> VaultLockCommand.lock(context, new PrintWriter(new StringWriter()));
                case "clear" -> new VaultClearing(context).clear(false, true);
                case "refused share" ->
                        assertThatThrownBy(() -> owner.keep(new byte[31]))
                                .isInstanceOf(VaultException.class);
                case "other share" ->
                        assertThatThrownBy(() -> owner.keep(new byte[32]))
                                .isInstanceOf(VaultException.class);
                case "replaced vault" -> {
                    java.nio.file.Files.delete(context.vault().path());
                    context.vault().write(Map.of(), new byte[32]);
                    assertThat(owner.held()).isEmpty();
                }
                default -> throw new AssertionError(how);
            }
            assertThat(keeper.kept).as("%s erases what outlives the daemon", how).isNull();
            java.nio.file.Files.move(
                    saved,
                    context.vault().path(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            assertThat(opensAfterARestart(context, keeper))
                    .as("a restart cannot undo %s, even with the first vault back", how)
                    .isFalse();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"replaced", "missing", "malformed", "moved", "other slot"})
    void aKeptShareThatNoLongerFitsIsDroppedAtTheStart(String state, @TempDir Path dir)
            throws Exception {
        final var keeper = new KeptApart();
        final HostVaultOwner first = new HostVaultOwner(() -> {}, keeper);
        final PoreloContext context = context(dir, first);
        first.close();
        final Path vault = context.vault().path();
        final Path saved = java.nio.file.Files.copy(vault, dir.resolve("saved.bin"));
        final var kept = java.util.Objects.requireNonNull(keeper.kept);
        switch (state) {
            case "replaced" -> {
                java.nio.file.Files.delete(vault);
                context.vault().write(Map.of(), new byte[32]);
            }
            case "missing" -> java.nio.file.Files.delete(vault);
            case "malformed" -> java.nio.file.Files.write(vault, new byte[] {1, 2, 3});
            case "moved" ->
                    keeper.kept =
                            new HostVaultOwner.Keeper.Kept(
                                    dir.resolve("elsewhere.bin").toString(),
                                    kept.identity(),
                                    kept.share());
            case "other slot" ->
                    keeper.kept =
                            new HostVaultOwner.Keeper.Kept(
                                    kept.path(), "0".repeat(64), kept.share());
            default -> throw new AssertionError(state);
        }

        assertThat(opensAfterARestart(context, keeper)).as("%s stays shut", state).isFalse();

        assertThat(keeper.kept).as("the unfit share is dropped").isNull();
        java.nio.file.Files.move(saved, vault, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertThat(opensAfterARestart(context, keeper)).as("the drop is final").isFalse();
    }

    /** Harm: the lock answers, and the share it raced is written after it. */
    @Test
    @org.junit.jupiter.api.Timeout(30)
    void aLockWhileTheShareIsBeingKeptErasesIt(@TempDir Path dir) throws Exception {
        final var keeper = new KeptApart();
        try (HostVaultOwner owner = new HostVaultOwner(() -> {}, keeper)) {
            final PoreloContext context = context(dir, owner);
            final var keeping = new java.util.concurrent.CountDownLatch(1);
            final var proceed = new java.util.concurrent.CountDownLatch(1);
            keeper.whileKeeping =
                    () -> {
                        keeping.countDown();
                        await(proceed);
                    };
            final byte[] share = new byte[32];
            java.util.Arrays.fill(share, (byte) 81);
            final Thread unlocking = Thread.ofPlatform().start(() -> owner.keep(share));
            await(keeping);
            final Thread locking = Thread.ofPlatform().start(owner::forget);
            // Either the lock waits for the write, or it has ended before it.
            while (locking.getState() != Thread.State.BLOCKED && locking.isAlive()) {
                Thread.onSpinWait();
            }
            proceed.countDown();
            unlocking.join();
            locking.join();

            assertThat(keeper.kept).as("the lock came last and erased the share").isNull();
            assertThat(owner.isOpen()).as("in the process too").isFalse();
            assertThat(opensAfterARestart(context, keeper)).as("and for the next one").isFalse();
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    void aLockDuringTheRestoreIsNotUndoneByIt(@TempDir Path dir) throws Exception {
        final var keeper = new KeptApart();
        final HostVaultOwner first = new HostVaultOwner(() -> {}, keeper);
        final PoreloContext context = context(dir, first);
        first.close();
        final var reading = new java.util.concurrent.CountDownLatch(1);
        final var proceed = new java.util.concurrent.CountDownLatch(1);
        try (HostVaultOwner next = new HostVaultOwner(() -> {}, keeper)) {
            next.bind(
                    new org.fuin.porelo.vault.VaultFile(context.vault().path()) {
                        @Override
                        public Map<String, VaultEntry> read(byte[] share) {
                            reading.countDown();
                            await(proceed);
                            return super.read(share);
                        }
                    });
            final Thread restoring = Thread.ofPlatform().start(next::restore);
            await(reading);
            next.forget();
            proceed.countDown();
            restoring.join();
            assertThat(next.isOpen()).as("the lock wins").isFalse();
            assertThat(keeper.kept).as("and the share is gone").isNull();
        }
    }

    private static void await(java.util.concurrent.CountDownLatch latch) {
        try {
            if (!latch.await(10, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new AssertionError("the other side did not come");
            }
        } catch (InterruptedException ex) {
            throw new AssertionError(ex);
        }
    }

    @Test
    void aRefusedKeeperLeavesTheVaultOpenUntilTheDaemonEnds(@TempDir Path dir) {
        final var keeper = new KeptApart();
        keeper.refuses = true;
        final HostVaultOwner owner = new HostVaultOwner(() -> {}, keeper);
        final PoreloContext context = context(dir, owner);

        assertThat(owner.isOpen()).as("held in this process as ever").isTrue();
        assertThat(keeper.kept).as("a refused store leaves nothing behind").isNull();
        owner.close();
        assertThat(opensAfterARestart(context, keeper)).as("a restart shuts it").isFalse();
    }

    @Test
    void aShareNeitherKeptNorErasedRefusesTheUnlock(@TempDir Path dir) {
        final var keeper = new KeptApart();
        try (HostVaultOwner owner = new HostVaultOwner(() -> {}, keeper)) {
            context(dir, owner);
            owner.forget();
            keeper.refuses = true;
            keeper.whileKeeping = () -> keeper.silent = true;
            final byte[] share = new byte[32];
            java.util.Arrays.fill(share, (byte) 81);

            assertThatThrownBy(() -> owner.keep(share))
                    .isInstanceOf(VaultException.class)
                    .hasMessageContaining("neither kept nor erased");
            assertThat(owner.isOpen()).as("a refused unlock holds nothing").isFalse();
        }
    }

    /** Harm: a lock reports the vault shut while the keyring still opens it at the next start. */
    @Test
    void aKeyringThatDoesNotAnswerIsNeverReportedAsLocked(@TempDir Path dir) {
        final var keeper = new KeptApart();
        try (HostVaultOwner owner = new HostVaultOwner(() -> {}, keeper)) {
            context(dir, owner);
            keeper.silent = true;

            assertThatThrownBy(owner::forget)
                    .isInstanceOf(VaultException.class)
                    .hasMessageContaining("retry 'porelo vault lock'");

            keeper.silent = false;
            assertThat(owner.isOpen()).as("this process erased its copy first").isFalse();
        }
    }

    /** Harm: with no daemon running, lock or clear answers and the next daemon opens the vault. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"nothing", "lock", "clear", "refused clear of a malformed replacement"})
    void theKernelsKeyringCarriesTheShareUntilItIsErasedWithoutADaemon(
            String how, @TempDir Path dir) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        // A socket of its own that nothing serves, never the one of a daemon this account runs.
        final PoreloPaths paths =
                new PoreloPaths(
                        new XdgPaths(
                                xdg.config(), xdg.data(), xdg.state(), dir.resolve("run"), dir),
                        dir.resolve("bin"));
        final var keeper = new KernelHostShare(paths);
        try {
            final HostVaultOwner owner = new HostVaultOwner(() -> {}, keeper);
            final PoreloContext context = context(dir, owner);
            owner.close();
            final PoreloContext alone =
                    new PoreloContext(new FakeCommandRunner(), paths, args -> 0)
                            .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
            final Path vault = context.vault().path();
            final Path saved = java.nio.file.Files.copy(vault, dir.resolve("saved.bin"));
            final var said = new StringWriter();
            switch (how) {
                case "nothing" -> {}
                case "lock" ->
                        assertThat(VaultLockCommand.lock(alone, new PrintWriter(said)))
                                .as("said: %s", said)
                                .isZero();
                case "clear" ->
                        assertThat(new VaultClearing(alone).clear(false, true).items())
                                .extracting(item -> item.what() + ": " + item.status())
                                .contains(
                                        "the host vault share kept in the kernel keyring: REMOVED");
                case "refused clear of a malformed replacement" -> {
                    java.nio.file.Files.write(vault, new byte[] {1, 2, 3});
                    assertThat(new VaultClearing(alone).clear(false, false).refused()).isTrue();
                }
                default -> throw new AssertionError(how);
            }
            assertThat(keeper.holds())
                    .as("the keyring after %s", how)
                    .isEqualTo(how.equals("nothing"));
            java.nio.file.Files.move(
                    saved, vault, java.nio.file.StandardCopyOption.REPLACE_EXISTING);

            assertThat(opensAfterARestart(context, keeper))
                    .as("after %s", how)
                    .isEqualTo(how.equals("nothing"));
        } finally {
            keeper.forget();
        }
    }

    /** Harm: a share stays in the keyring that no restart takes back and nobody is told of. */
    @Test
    void aShareWhosePathNoRestartCouldReadIsNotKept(@TempDir Path dir) {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        final var keeper =
                new KernelHostShare(
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")));
        final String identity = "a".repeat(64);
        try {
            keeper.keep(
                    new HostVaultOwner.Keeper.Kept("/" + "x".repeat(3987), identity, new byte[32]));
            assertThat(keeper.held()).as("the longest one that is read back").isPresent();
            keeper.forget();

            assertThatThrownBy(
                            () ->
                                    keeper.keep(
                                            new HostVaultOwner.Keeper.Kept(
                                                    "/" + "x".repeat(3988),
                                                    identity,
                                                    new byte[32])))
                    .isInstanceOf(VaultException.class)
                    .hasMessageContaining("too long");
            assertThat(keeper.forget())
                    .as("what is left of it")
                    .isEqualTo(KernelKeyring.Forgotten.NOTHING_CACHED);
        } finally {
            keeper.forget();
        }
    }

    @Test
    void aClearsPreviewNamesTheKeptShareAndLeavesIt(@TempDir Path dir) {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        final var keeper =
                new KernelHostShare(
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")));
        try (HostVaultOwner owner = new HostVaultOwner(() -> {}, keeper)) {
            final PoreloContext context = context(dir, owner);

            assertThat(new VaultClearing(context).clear(true, true).items())
                    .extracting(item -> item.what() + ": " + item.status())
                    .contains("the host vault share kept in the kernel keyring: WOULD_REMOVE");
            assertThat(keeper.holds()).as("a preview erases nothing").isTrue();
        } finally {
            keeper.forget();
        }
    }

    private PoreloContext context(Path dir, HostVaultOwner owner) {
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withHostVault(owner);
        final byte[] share = new byte[32];
        java.util.Arrays.fill(share, (byte) 81);
        context.vault().write(Map.of("service", VaultEntry.of("example-value")), share);
        owner.keep(share);
        java.util.Arrays.fill(share, (byte) 0);
        return context;
    }
}
