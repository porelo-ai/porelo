package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.account.HostVaultAccess;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.account.VaultPrompt;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A context hands binding and factors to any host vault access implementation. */
class HostVaultAccessContextTest {

    private static PoreloContext context(Path dir, HostVaultAccess access) {
        return new PoreloContext(
                command -> {
                    throw new AssertionError("No command runs here");
                },
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                arguments -> 0,
                name -> null,
                false,
                VaultPrompt.NOBODY,
                StandardInput.none(),
                () -> PoreloContext.TEST_MACHINE,
                access);
    }

    @Test
    void withLimitsHandsTheFactorsToAnyHostVaultAccess(@TempDir Path dir) {
        final var access = new RecordingAccess();
        final LimitFactors factors = LimitFactors.parse("services=2.5");

        final PoreloContext copy = context(dir, access).withLimits(factors);

        assertThat(access.followed)
                .singleElement()
                .satisfies(limits -> assertThat(limits.get()).isSameAs(factors));
        assertThat(copy.hostVault()).isSameAs(access);
    }

    @Test
    void withAccountHandsTheAccountsFactorsToAnyHostVaultAccess(@TempDir Path dir) {
        final var access = new RecordingAccess();
        final AccountConfig account =
                AccountConfig.read(new StringReader("limits:\n  services: 3\n"), "config.yml");

        final PoreloContext copy = context(dir, access).withAccount(account);

        assertThat(access.followed)
                .singleElement()
                .satisfies(limits -> assertThat(limits.get()).isSameAs(account.limits()));
        assertThat(copy.hostVault()).isSameAs(access);
    }

    @Test
    void readingAccountHandsLazyFactorsToAnyHostVaultAccess(@TempDir Path dir) throws IOException {
        final var access = new RecordingAccess();
        final PoreloContext copy = context(dir, access).readingAccount();
        final Path config = copy.paths().xdg().config().resolve(AccountConfig.FILE);
        Files.createDirectories(config.getParent());
        Files.writeString(config, "limits:\n  services: 4\n");

        assertThat(access.followed)
                .singleElement()
                .satisfies(
                        limits ->
                                assertThat(limits.get())
                                        .isEqualTo(LimitFactors.parse("services=4")));
        assertThat(copy.hostVault()).isSameAs(access);
    }

    @Test
    void withHostVaultBindsAnyHostVaultAccessToTheContextsVault(@TempDir Path dir) {
        final var access = new RecordingAccess();
        final PoreloContext context = context(dir, access);

        final PoreloContext copy = context.withHostVault(access);

        assertThat(access.bound)
                .extracting(VaultFile::path)
                .containsExactly(context.vault().path());
        assertThat(copy.hostVault()).isSameAs(access);
    }

    private static final class RecordingAccess implements HostVaultAccess {
        private final List<Supplier<LimitFactors>> followed = new ArrayList<>();
        private final List<VaultFile> bound = new ArrayList<>();

        @Override
        public HostVaultAccess following(Supplier<LimitFactors> limits) {
            followed.add(limits);
            return this;
        }

        @Override
        public HostVaultAccess boundTo(VaultFile vault) {
            bound.add(vault);
            return this;
        }

        @Override
        public void keep(byte[] share) {
            throw new AssertionError("No share is kept here");
        }

        @Override
        public boolean isOpen() {
            throw new AssertionError("No share is queried here");
        }

        @Override
        public byte[] share() {
            throw new AssertionError("No share is read here");
        }

        @Override
        public boolean forget() {
            throw new AssertionError("No share is forgotten here");
        }
    }
}
