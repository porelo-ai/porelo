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
                            effects.add("kept");
                            return KernelKeyring.Forgotten.NOTHING_CACHED;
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
                .containsExactly(
                        "passphrase", "passphrase", "passphrase", "device", "kept", "host");
    }

    @Test
    void aHostFailureReportsTheLocalResultsAndPreservesTheCause() {
        final VaultException cause = new VaultException("host unreachable");
        final var service =
                new VaultForgetting(
                        () -> KernelKeyring.Forgotten.CLEARED,
                        () -> KernelKeyring.Forgotten.NOTHING_CACHED,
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

    /** Harm: lock says shut while the next daemon would open the vault from the keyring. */
    @Test
    void aHostShareTheKeyringCannotAnswerForIsAskedAgainAndNeverReportedLocked() {
        final List<String> asked = new ArrayList<>();
        final var service =
                new VaultForgetting(
                        () -> KernelKeyring.Forgotten.NOTHING_CACHED,
                        () -> KernelKeyring.Forgotten.NOTHING_CACHED,
                        () -> {
                            asked.add("kept");
                            return KernelKeyring.Forgotten.UNKNOWN;
                        },
                        () -> true,
                        LimitFactors.DEFAULT);
        assertThat(service.forget()).isEqualTo(KernelKeyring.Forgotten.UNKNOWN);
        assertThat(asked).as("three tries").hasSize(3);
    }
}
