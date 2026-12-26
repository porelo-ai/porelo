package org.fuin.porelo.app.messaging.parts;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.account.VaultEntries;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.MessagingParts;
import org.fuin.porelo.app.messaging.TransportLifecycle;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TransportLifecyclePartsTest {
    @Test
    void aLockedVaultDropsDecryptedEntriesWithoutRunningATransport(@TempDir Path dir) {
        final AtomicInteger dropped = new AtomicInteger();
        final VaultEntries cache =
                new VaultEntries() {
                    @Override
                    public Map<String, VaultEntry> read(VaultFile file, VaultFile.Opener opener) {
                        throw new AssertionError("a locked vault must never be read");
                    }

                    @Override
                    public void drop() {
                        dropped.incrementAndGet();
                    }

                    @Override
                    public void hold() {}

                    @Override
                    public String counted() {
                        throw new AssertionError("no journal in this operation");
                    }
                };
        final TransportLifecycle lifecycle =
                MessagingParts.lifecycle(
                        PartsFakes.lifecycle(dir, Optional::empty, cache),
                        new TransportDirectory(java.util.List.of()));

        assertThat(lifecycle.secrets("relay", "project/web/plan-1"))
                .as("a lock prevents reuse of decrypted secrets")
                .isEmpty();
        assertThat(dropped.get()).as("the shared retained entries go at the lock").isEqualTo(1);
    }
}
