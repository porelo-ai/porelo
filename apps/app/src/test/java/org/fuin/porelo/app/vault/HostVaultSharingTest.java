package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** An unauthorized or rejected share cannot change or leave cached access. */
class HostVaultSharingTest {
    @TempDir Path dir;

    private Path vault() {
        return dir.resolve("vault");
    }

    @Test
    void ownershipIsCheckedBeforeMalformedInputCanForgetAnything() {
        final List<String> effects = new ArrayList<>();
        final var service =
                new HostVaultSharing(
                        this::vault,
                        () -> true,
                        bytes -> effects.add("keep"),
                        () -> effects.add("forget"));
        assertThatThrownBy(
                        () ->
                                service.keep(
                                        new HostVaultSharing.Request(
                                                dir.resolve("other-vault"), "%%%")))
                .as("another vault cannot clear this vault's access")
                .isInstanceOf(org.fuin.porelo.vault.VaultException.class);
        assertThat(effects).as("ownership failure leaves access alone").isEmpty();
    }

    @Test
    void malformedInputForgetsAccessAndDecodedSharesAreWipedAfterFailure() {
        final List<String> effects = new ArrayList<>();
        final AtomicReference<byte[]> held = new AtomicReference<>();
        final var service =
                new HostVaultSharing(
                        this::vault,
                        () -> true,
                        bytes -> {
                            held.set(bytes);
                            throw new org.fuin.porelo.vault.VaultException("refused");
                        },
                        () -> effects.add("forget"));
        assertThatThrownBy(() -> service.keep(new HostVaultSharing.Request(vault(), "%%%")))
                .as("malformed share")
                .isInstanceOf(HostVaultSharing.InvalidShare.class);
        assertThatThrownBy(() -> service.keep(new HostVaultSharing.Request(vault(), "AQID")))
                .as("rejected share")
                .isInstanceOf(org.fuin.porelo.vault.VaultException.class);
        assertThat(effects)
                .as("both failures clear prior access")
                .containsExactly("forget", "forget");
        assertThat(held.get()).as("decoded bytes are cleared on failure").containsOnly((byte) 0);
    }

    @Test
    void successfulShareIsAlsoWipedAndItsRequestNeverPrintsIt() {
        final AtomicReference<byte[]> held = new AtomicReference<>();
        final var request = new HostVaultSharing.Request(vault(), "AQID");
        new HostVaultSharing(this::vault, () -> true, held::set, () -> {}).keep(request);
        assertThat(held.get()).as("decoded bytes are cleared after keeping").containsOnly((byte) 0);
        assertThat(request.toString())
                .as("request diagnostics withhold secret material")
                .doesNotContain("AQID");
    }

    @Test
    void anIneligibleVaultClearsOldAccessAndNeverKeepsTheNewShare() {
        final List<String> effects = new ArrayList<>();
        final var service =
                new HostVaultSharing(
                        this::vault,
                        () -> false,
                        bytes -> {
                            throw new AssertionError("keep");
                        },
                        () -> effects.add("forget"));
        assertThatThrownBy(() -> service.keep(new HostVaultSharing.Request(vault(), "AQID")))
                .as("host access cannot be installed in a passphrase vault")
                .isInstanceOf(org.fuin.porelo.vault.NotAHostVaultException.class);
        assertThat(effects).as("ineligible shares clear old access").containsExactly("forget");
    }
}
