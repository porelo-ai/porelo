package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/** Every cached access path is tried even when another cannot be cleared. */
class VaultForgettingTest {
    @Test
    void anUnknownKeyringStillClearsDeviceAndHostAccess() {
        final List<String> effects = new ArrayList<>();
        final var service =
                new VaultForgetting(
                        () -> {
                            effects.add("passphrase");
                            return KernelKeyring.Forgotten.UNKNOWN;
                        },
                        () -> {
                            effects.add("device");
                            return KernelKeyring.Forgotten.CLEARED;
                        },
                        () -> {
                            effects.add("host");
                            return true;
                        },
                        LimitFactors.DEFAULT);
        assertThat(service.forget())
                .as("unknown access cannot be reported locked")
                .isEqualTo(KernelKeyring.Forgotten.UNKNOWN);
        assertThat(effects)
                .as("all paths are tried with bounded retries")
                .containsExactly("passphrase", "passphrase", "passphrase", "device", "host");
    }

    @Test
    void aHostFailureReportsTheLocalResultsAndPreservesTheCause() {
        final VaultException cause = new VaultException("host unreachable");
        final var service =
                new VaultForgetting(
                        () -> KernelKeyring.Forgotten.CLEARED,
                        () -> KernelKeyring.Forgotten.NOTHING_CACHED,
                        () -> {
                            throw cause;
                        },
                        LimitFactors.DEFAULT);
        assertThatThrownBy(service::forget)
                .as("partial locking is not success")
                .isInstanceOf(VaultException.class)
                .hasCause(cause)
                .hasMessageContaining("CLEARED")
                .hasMessageContaining("NOTHING_CACHED");
    }
}
