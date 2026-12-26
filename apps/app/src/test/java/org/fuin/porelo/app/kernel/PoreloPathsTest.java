package org.fuin.porelo.app.kernel;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.account.VaultPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests for {@link PoreloPaths}. */
@Isolated("The keyring prefix is shared by every vault in this JVM")
class PoreloPathsTest {

    @Test
    void aTestContextsHostPathsStayUnderItsOwnDataDirectory(@TempDir Path dir) {
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        final PoreloPaths paths = new PoreloPaths(xdg, dir.resolve("bin"));

        assertThat(paths.hostProgram())
                .as("unit tests must never ask the installed privileged helper")
                .isEqualTo(xdg.data().resolve("host/usr/sbin/porelo-host"));
        assertThat(paths.hostDirectory())
                .as("unit tests must never read the machine's host configuration")
                .isEqualTo(xdg.data().resolve("host/etc/porelo-host"));
    }

    @Test
    void realHostPathsKeepThePackagesLocationsAfterTheContextIsBuilt(@TempDir Path dir) {
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        final String previous =
                System.setProperty(org.fuin.porelo.core.config.RealAccount.REFUSED, "false");
        final PoreloPaths paths;
        try {
            paths = new PoreloPaths(xdg, dir.resolve("bin"));
        } finally {
            if (previous == null) {
                System.clearProperty(org.fuin.porelo.core.config.RealAccount.REFUSED);
            } else {
                System.setProperty(org.fuin.porelo.core.config.RealAccount.REFUSED, previous);
            }
        }

        assertThat(paths.hostProgram())
                .as("a real context keeps the exact helper path allowed by sudo")
                .isEqualTo(Path.of("/usr/sbin/porelo-host"));
        assertThat(paths.hostDirectory())
                .as("a real context keeps the packaged host configuration directory")
                .isEqualTo(Path.of("/etc/porelo-host"));
    }

    // Harm: the app finds no adapter on Windows, while the rule itself knows where they lie.
    @Test
    void onWindowsTheAppLooksInTheAccountsLocalFolderAndBesideItsProgram(@TempDir Path dir) {
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        final String system = System.setProperty("os.name", "Windows 11");
        final java.util.List<Path> roots;
        try {
            roots = new PoreloPaths(xdg, dir, dir, AdapterDirectory.packaged()).adapterRoots();
        } finally {
            System.setProperty("os.name", system);
        }

        assertThat(roots.get(0)).endsWithRaw(Path.of("AppData", "Local", "porelo", "adapters"));
        assertThat(roots.get(1))
                .as("beside this test's own program")
                .isEqualTo(
                        Path.of(ProcessHandle.current().info().command().orElseThrow())
                                .resolveSibling("adapters"));
    }

    @Test
    void adapterDiscoveryChecksTheAccountBeforeTheRedirectedPackages(@TempDir Path dir) {
        final String previous = System.getProperty(PoreloPaths.PACKAGED_ROOT);
        final Path packages = dir.resolve("packages");
        System.setProperty(PoreloPaths.PACKAGED_ROOT, packages.toString());
        try {
            final XdgPaths xdg = XdgPaths.of(name -> null, dir);
            final PoreloPaths paths = new PoreloPaths(xdg, dir.resolve("bin"));
            assertThat(paths.adapterRoots())
                    .as(
                            "adapter discovery checks the account before the redirected package directory")
                    .containsExactly(
                            xdg.data().resolve("adapters"),
                            packages.resolve("usr/libexec/porelo/adapters"));
        } finally {
            if (previous == null) {
                System.clearProperty(PoreloPaths.PACKAGED_ROOT);
            } else {
                System.setProperty(PoreloPaths.PACKAGED_ROOT, previous);
            }
        }
    }

    @Test
    void prefersTheOperatorsOwnBuildOverThePackage(@TempDir Path dir) throws IOException {

        // Given
        final Path own = Files.createDirectory(dir.resolve("local"));
        final Path packaged = Files.createDirectory(dir.resolve("libexec"));
        Files.writeString(own.resolve("porelo-hook-nft"), "");
        Files.writeString(packaged.resolve("porelo-hook-nft"), "");

        // When & Then
        assertThat(PoreloPaths.hookBinaries(own, packaged)).isEqualTo(own);
    }

    @Test
    void fallsBackToThePackagedLocation(@TempDir Path dir) throws IOException {

        // A packaged install is the normal case: the hooks are in /usr/libexec/porelo/hooks and
        // nothing is in ~/.local/bin. Looking only at the latter made "porelo setup" fail there.
        final Path own = Files.createDirectory(dir.resolve("local"));
        final Path packaged = Files.createDirectory(dir.resolve("libexec"));
        Files.writeString(packaged.resolve("porelo-hook-nft"), "");

        assertThat(PoreloPaths.hookBinaries(own, packaged)).isEqualTo(packaged);
    }

    @Test
    void namesTheOperatorsDirectoryWhenNothingIsInstalled(@TempDir Path dir) {

        // So the error tells a developer where their build should have put them.
        final Path own = dir.resolve("local");
        assertThat(PoreloPaths.hookBinaries(own, dir.resolve("libexec"))).isEqualTo(own);
    }

    @Test
    void anEmptyDirectoryDoesNotCount(@TempDir Path dir) throws IOException {

        final Path own = Files.createDirectory(dir.resolve("local"));
        final Path packaged = Files.createDirectory(dir.resolve("libexec"));
        Files.writeString(packaged.resolve("porelo-hook-nft"), "");

        // ~/.local/bin exists on almost every machine and is usually not empty; existence of the
        // directory says nothing about whether the hooks are in it.
        Files.writeString(own.resolve("something-else"), "");

        assertThat(PoreloPaths.hookBinaries(own, packaged)).isEqualTo(packaged);
    }

    @Test
    void namesThePackagedHooksItHides(@TempDir Path dir) throws IOException {

        // Silent shadowing runs yesterday's firewall code after installing today's package.
        final Path own = Files.createDirectory(dir.resolve("local"));
        final Path packaged = Files.createDirectory(dir.resolve("libexec"));
        Files.writeString(own.resolve("porelo-hook-nft"), "");
        Files.writeString(packaged.resolve("porelo-hook-nft"), "");

        assertThat(PoreloPaths.shadowedHooks(own, packaged)).isEqualTo(packaged);
    }

    @Test
    void reportsNothingShadowedOnAPlainPackagedInstall(@TempDir Path dir) throws IOException {

        // A warning that is always printed is a warning nobody reads.
        final Path packaged = Files.createDirectory(dir.resolve("libexec"));
        Files.writeString(packaged.resolve("porelo-hook-nft"), "");

        assertThat(PoreloPaths.shadowedHooks(packaged, packaged)).isNull();
    }

    @Test
    void keysThePassphraseCacheToTheVaultItUnlocks(@TempDir Path dir) {

        // One shared name meant unlocking one vault silently replaced the cached passphrase of
        // another. An acceptance run could log the operator out of their own vault that way.
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        final PoreloPaths one = new PoreloPaths(xdg, dir.resolve("bin"));

        assertThat(one.vault().vaultKeyringKey())
                .as("the process's configured prefix isolates its cached passphrases")
                .startsWith(System.getProperty("porelo.keyring.prefix", "porelo") + ":vault:");
        assertThat(one.vault().vaultKeyringKey())
                .as("the same vault has a stable cache key")
                .isEqualTo(one.vault().vaultKeyringKey());
    }

    /** Harm: a lock with no daemon running misses the share a daemon left by another spelling. */
    @Test
    void aHostsShareHasOneNameHoweverItsDirectoryIsSpelled(@TempDir Path dir) throws Exception {
        final Path home = Files.createDirectories(dir.resolve("home"));
        final Path link = Files.createSymbolicLink(dir.resolve("link"), home);
        final VaultPaths real =
                new PoreloPaths(XdgPaths.of(name -> null, home), dir.resolve("bin")).vault();
        final VaultPaths linked =
                new PoreloPaths(XdgPaths.of(name -> null, link), dir.resolve("bin")).vault();
        Files.createDirectories(real.ownVaultFile().getParent());

        assertThat(linked.hostShareKeyringKey()).isEqualTo(real.hostShareKeyringKey());
        assertThat(real.hostShareKeyringKey())
                .as("never the name of the passphrase or a device's share")
                .isNotEqualTo(real.vaultKeyringKey())
                .isNotEqualTo(real.vaultShareKeyringKey());
    }

    /** Harm: a lock through a link in the vault's place leaves the share of the vault behind it. */
    @Test
    void aHostsShareHasOneNameWhenTheVaultItselfIsALink(@TempDir Path dir) throws Exception {
        final VaultPaths real =
                new PoreloPaths(XdgPaths.of(name -> null, dir.resolve("a")), dir.resolve("bin"))
                        .vault();
        final VaultPaths linked =
                new PoreloPaths(XdgPaths.of(name -> null, dir.resolve("b")), dir.resolve("bin"))
                        .vault();
        Files.createDirectories(real.ownVaultFile().getParent());
        Files.createDirectories(linked.ownVaultFile().getParent());
        Files.writeString(real.ownVaultFile(), "a vault");
        Files.createSymbolicLink(linked.ownVaultFile(), real.ownVaultFile());

        assertThat(linked.hostShareKeyringKey())
                .as("the name behind the link")
                .isEqualTo(real.hostShareKeyringKey());
    }

    @Test
    void anUnsetKeyringPrefixKeepsTheAccountsExistingCacheNames(@TempDir Path dir) {
        final String before = System.clearProperty("porelo.keyring.prefix");
        try {
            final VaultPaths vault =
                    new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")).vault();
            assertThat(vault.vaultKeyringKey())
                    .as("the product's default cache name stays compatible")
                    .startsWith("porelo:vault:");
            assertThat(vault.vaultShareKeyringKey())
                    .as("shares use the same default prefix")
                    .isEqualTo(vault.vaultKeyringKey() + ":share");
        } finally {
            restoreKeyringPrefix(before);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "a",
                "porelo-test-another-jvm",
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
            })
    void aConfiguredPrefixKeepsBothVaultSecretsApartFromOtherProcesses(
            String prefix, @TempDir Path dir) {
        final String before = System.setProperty("porelo.keyring.prefix", prefix);
        try {
            final VaultPaths vault =
                    new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")).vault();
            assertThat(vault.vaultKeyringKey())
                    .as("only the configured process prefix owns this cache")
                    .startsWith(prefix + ":vault:");
            assertThat(vault.vaultShareKeyringKey())
                    .as("the device share is isolated with its vault")
                    .isEqualTo(vault.vaultKeyringKey() + ":share");
        } finally {
            restoreKeyringPrefix(before);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "Porelo",
                "with space",
                "porelo:vault",
                "porelo\n",
                "../other",
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
            })
    void anInvalidKeyringPrefixFallsBackToTheAccountsDefault(String prefix, @TempDir Path dir) {
        final String before = System.clearProperty("porelo.keyring.prefix");
        try {
            final VaultPaths vault =
                    new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")).vault();
            final String defaultName = vault.vaultKeyringKey();
            System.setProperty("porelo.keyring.prefix", prefix);
            assertThat(vault.vaultKeyringKey())
                    .as("arbitrary property input never becomes a key description")
                    .isEqualTo(defaultName);
            assertThat(vault.vaultShareKeyringKey())
                    .as("invalid input cannot change the share's prefix either")
                    .isEqualTo(defaultName + ":share");
        } finally {
            restoreKeyringPrefix(before);
        }
    }

    private static void restoreKeyringPrefix(String before) {
        if (before == null) {
            System.clearProperty("porelo.keyring.prefix");
        } else {
            System.setProperty("porelo.keyring.prefix", before);
        }
    }

    @Test
    void aReviewersServedRepositoryLiesInTheStateDirectoryNotInTheRuntimeOne(@TempDir Path dir) {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        final Path served =
                new PoreloPaths(xdg, dir.resolve("bin")).tasks().pinnedRepository("porelo-shop-1");

        assertThat(served)
                .as("one bare repository per task, under the state directory")
                .isEqualTo(xdg.state().resolve("pinned").resolve("porelo-shop-1.git"));
        assertThat(served.startsWith(xdg.runtime()))
                .as("outside the runtime directory, which a reboot clears")
                .isFalse();
    }

    @Test
    void putsAReviewCopyWhereSomebodyWillFindIt(@TempDir Path dir) {

        // Two things this pins, and the second is easy to undo by accident. It must not land in the
        // operator's repository - the default used to be beside the project file, so a review left
        // 'porelo-review-shell/' untracked in a checkout Porelo promises not to touch; one had sat
        // on a test machine for two days. And it must not land under the data directory either:
        // this is the one thing Porelo makes for a person to open in their own editor, and a file
        // dialog does not show .local/share.
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        final Path review =
                new PoreloPaths(xdg, dir.resolve("bin")).gate().reviewCheckout("utils4j", "shell");

        assertThat(review)
                .isEqualTo(dir.resolve("porelo").resolve("reviews").resolve("utils4j-shell"));
        assertThat(review.startsWith(xdg.data()))
                .as("visible, not under the data directory")
                .isFalse();
    }

    @Test
    void usesTheOperatorsOwnVaultWhenNothingOverridesIt(@TempDir Path dir) {

        // The negative case: an override that leaked in by accident would send every command at a
        // vault the operator never chose.
        assertThat(
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin"))
                                .vault()
                                .vaultFile())
                .isEqualTo(XdgPaths.of(name -> null, dir).data().resolve("vault.bin"));
    }
}
