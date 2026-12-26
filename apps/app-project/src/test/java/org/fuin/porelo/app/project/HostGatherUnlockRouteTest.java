package org.fuin.porelo.app.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.ForgeToken;
import org.fuin.porelo.app.vault.HostGatherRefusal;
import org.fuin.porelo.app.vault.HostGatherRefusal.Unlock;
import org.junit.jupiter.api.Test;

/**
 * The route a gathered push names for a shut vault, chosen where the push finds it shut, and the
 * word and command each route carries; no socket, no vault.
 */
class HostGatherUnlockRouteTest {

    // Harm: a person is sent to a passphrase their vault does not have, or to the wrong machine.
    @Test
    void aShutVaultThatExistsIsOpenedFromItsHostByPassphraseOrByDevice() {
        assertThat(HostGatherPush.shutRoute(true, true, true)).isEqualTo(Unlock.HOST);
        assertThat(HostGatherPush.shutRoute(true, true, false)).isEqualTo(Unlock.HOST);
        assertThat(HostGatherPush.shutRoute(true, false, true)).isEqualTo(Unlock.PASSPHRASE);
        assertThat(HostGatherPush.shutRoute(true, false, false)).isEqualTo(Unlock.DEVICE);
    }

    // Harm: a person without a vault is sent to unlock one that is not there.
    @Test
    void aVaultThatDoesNotExistIsMadeFirstWhateverElseIsSaid() {
        for (final boolean hostVault : List.of(true, false)) {
            for (final boolean passphrase : List.of(true, false)) {
                assertThat(HostGatherPush.shutRoute(false, hostVault, passphrase))
                        .as("host vault %s, passphrase %s", hostVault, passphrase)
                        .isEqualTo(Unlock.INIT);
            }
        }
    }

    // Harm: a client shows a route whose command does not open the vault.
    @Test
    void eachRouteCarriesItsWordAndTheCommandThatOpensTheVault() {
        final Map<Unlock, Object> said = new java.util.EnumMap<>(Unlock.class);
        for (final Unlock unlock : Unlock.values()) {
            said.put(unlock, List.of(unlock.word(), unlock.command()));
        }

        assertThat(said)
                .containsExactly(
                        Map.entry(Unlock.INIT, List.of("init", List.of("porelo", "vault", "init"))),
                        Map.entry(
                                Unlock.PASSPHRASE,
                                List.of("passphrase", List.of("porelo", "vault", "unlock"))),
                        Map.entry(
                                Unlock.HOST,
                                List.of("host", List.of("porelo", "host", "unlock", "<host>"))),
                        Map.entry(Unlock.DEVICE, List.of("device", List.of())));
    }

    // Harm: a shut vault is refused without a route, and a client is left to guess one.
    @Test
    void onlyAShutVaultsRefusalNamesARouteAndItKeepsItWhenNamedFurther() {
        final HostGatherRefusal shut = HostGatherRefusal.vaultShut(69, "shut", Unlock.DEVICE);

        assertThat(shut.kind()).isEqualTo(HostGatherRefusal.Kind.VAULT_SHUT);
        assertThat(shut.withDetails(Map.of("marker", "x")).unlock()).isEqualTo(Unlock.DEVICE);
        assertThat(shut.redacted(ForgeToken.NONE, ForgeToken.NONE).unlock())
                .isEqualTo(Unlock.DEVICE);
        assertThat(HostGatherRefusal.host("selection", 64, "x").unlock()).isNull();
        assertThatThrownBy(
                        () ->
                                new HostGatherRefusal(
                                        HostGatherRefusal.Kind.VAULT_SHUT, 69, "shut", Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
