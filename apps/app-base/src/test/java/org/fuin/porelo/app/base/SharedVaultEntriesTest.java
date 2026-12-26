package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.account.VaultPrompt;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that what a process holds of its vault decrypted is one cache per root context: every copy
 * of a context hands out the same one, and a context built apart has its own.
 */
class SharedVaultEntriesTest {

    @TempDir private Path dir;

    private PoreloContext root() {
        return new PoreloContext(
                command -> {
                    throw new AssertionError("no command runs here");
                },
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                arguments -> 0);
    }

    @Test
    void everyCopyOfAContextHandsOutItsCache() {
        final PoreloContext root = root();

        assertThat(
                        java.util.List.of(
                                root.recognizingTasks(),
                                root.asking(VaultPrompt.NOBODY),
                                root.reading(StandardInput.none()),
                                root.namedAs(() -> "copy"),
                                root.withAccount(AccountConfig.DEFAULT),
                                root.withLimits(LimitFactors.DEFAULT),
                                root.withRuntimes(root.runtimes()),
                                root.withProjectReader(ProjectReader.plain()),
                                root.withEnforcement(root.enforcements()),
                                root.withHostVault(new HostVaultOwner()),
                                root.readingAccount().recognizingTasks()))
                .as("each copy shares the root's decrypted entries")
                .allSatisfy(copy -> assertThat(copy.vaultEntries()).isSameAs(root.vaultEntries()));
    }

    @Test
    void twoRootsHoldTwoCaches() {
        assertThat(root().vaultEntries())
                .as("a context built apart shares nothing it decrypted")
                .isNotSameAs(root().vaultEntries());
    }
}
