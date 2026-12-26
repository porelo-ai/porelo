package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.fuin.porelo.app.account.VaultCache;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VaultCacheTest {

    private final VaultCache vaultCache = new VaultCache();

    @Test
    void droppingOneCompositionDoesNotDiscardAnotherCompositionsEntries() {
        final VaultFile vault = new VaultFile(dir.resolve("vault.bin"));
        vault.write(Map.of("a", secret("one")), PASSPHRASE);
        final VaultFile.Opener opener = VaultFile.Opener.passphrase(PASSPHRASE);
        final VaultCache other = new VaultCache();
        vaultCache.hold();
        other.hold();
        final Map<String, VaultEntry> first = vaultCache.read(vault, opener);
        final Map<String, VaultEntry> second = other.read(vault, opener);

        vaultCache.drop();

        assertThat(vaultCache.read(vault, opener))
                .as("a lock drops only the composition it belongs to")
                .isNotSameAs(first);
        assertThat(other.read(vault, opener))
                .as("another composition still holds its own unchanged entries")
                .isSameAs(second);
    }

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    @TempDir Path dir;

    @AfterEach
    void off() {
        vaultCache.stop();
    }

    private static VaultEntry secret(final String value) {
        return VaultEntry.of(value);
    }

    @Test
    void theDaemonReadsTheVaultOnceWhileItIsUnchangedAndAgainOnceItChanges() {
        // Each lookup of a conversation's secrets decrypted the whole vault, 150 ms of CPU each: 18
        // % of a core with two idle tasks in a conversation.
        final VaultFile vault = new VaultFile(dir.resolve("vault.bin"));
        vault.write(Map.of("a", secret("one")), PASSPHRASE);
        final VaultFile.Opener opener = VaultFile.Opener.passphrase(PASSPHRASE);
        vaultCache.hold();

        final Map<String, VaultEntry> first = vaultCache.read(vault, opener);
        assertThat(vaultCache.read(vault, opener)).as("unchanged: what was held").isSameAs(first);

        vault.write(Map.of("a", secret("one"), "b", secret("two")), PASSPHRASE);
        assertThat(vaultCache.read(vault, opener)).as("changed: read again").containsKey("b");
    }

    @Test
    void whatWasHeldGoesWhenTheVaultIsFoundShutAndWhenHoldingStops() {
        final VaultFile vault = new VaultFile(dir.resolve("vault.bin"));
        vault.write(Map.of("a", secret("one")), PASSPHRASE);
        final VaultFile.Opener opener = VaultFile.Opener.passphrase(PASSPHRASE);
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0);
        final VaultCache cache = (VaultCache) context.vaultEntries();
        cache.hold();
        final Map<String, VaultEntry> held = cache.read(vault, opener);

        // The daemon's look finds the vault shut.
        MessageWatch.of(
                        MessageWatch.Parts.of(context).withVaultOpen(() -> false),
                        Duration.ofMinutes(1))
                .opened();
        final Map<String, VaultEntry> afterTheLock = cache.read(vault, opener);
        assertThat(afterTheLock).as("read again after the lock").isNotSameAs(held).isEqualTo(held);

        cache.drop();
        assertThat(cache.read(vault, opener)).as("dropped").isNotSameAs(afterTheLock);

        cache.stop();
        final Map<String, VaultEntry> once = cache.read(vault, opener);
        assertThat(cache.read(vault, opener)).as("a command holds nothing").isNotSameAs(once);
    }

    @Test
    void theJournalSaysWhatWasDecryptedAndWhatCameFromMemory() {
        // "0 vault read(s), 3 held" read as three held messages beside 'talk held'; they were three
        // lookups answered from what the daemon holds, and no decryption.
        final VaultFile vault = new VaultFile(dir.resolve("vault.bin"));
        vault.write(Map.of("a", secret("one")), PASSPHRASE);
        final VaultFile.Opener opener = VaultFile.Opener.passphrase(PASSPHRASE);
        vaultCache.hold();
        vaultCache.counted();

        vaultCache.read(vault, opener);
        vaultCache.read(vault, opener);
        vaultCache.read(vault, opener);

        assertThat(vaultCache.counted()).isEqualTo("vault: 1 decrypted, 2 from memory");
    }
}
