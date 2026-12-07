package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;

class AddressInstanceTest {

    private static AdapterDescription adapter(final String name, final String... forms) {
        return new AdapterDescription(name, List.of(), List.of(forms));
    }

    private static final List<AdapterDescription> ADAPTERS =
            List.of(
                    adapter("forge-b", "https://named.forge.example/"),
                    adapter("forge-a", "https://<host>/"),
                    adapter("git"));

    @Test
    void aNamedHostIsChosenBeforeAFormStandingForAnyHost() {
        final AddressInstance.Found found =
                AddressInstance.of(ADAPTERS, "https://named.forge.example/acme/tool.git");

        assertThat(found.adapter()).isEqualTo("forge-b");
        assertThat(found.address()).isEqualTo("https://named.forge.example/");
        assertThat(found.path()).isEqualTo("acme/tool.git");
    }

    @Test
    void anSshAddressBelongsToTheInstanceAtItsHost() {
        final AddressInstance.Found found =
                AddressInstance.of(ADAPTERS, "git@named.forge.example:acme/tool.git");

        assertThat(found.adapter()).isEqualTo("forge-b");
        assertThat(found.address()).isEqualTo("https://named.forge.example/");
    }

    @Test
    void aFormForAnyHostTakesTheAddresssOwnHostAndPort() {
        final AddressInstance.Found found =
                AddressInstance.of(ADAPTERS, "https://forge.example:8443/acme/tool");

        assertThat(found.adapter()).isEqualTo("forge-a");
        assertThat(found.address()).isEqualTo("https://forge.example:8443/");
    }

    // Harm: Porelo guesses between two adapters and lends a credential to the wrong one.
    @Test
    void twoAdaptersCoveringAnAddressEquallyAreRefusedByName() {
        final AddressInstance.Found found =
                AddressInstance.of(
                        List.of(
                                adapter("forge-a", "https://<host>/"),
                                adapter("forge-c", "https://<host>/")),
                        "https://forge.example/acme/tool");

        assertThat(found.found()).isFalse();
        assertThat(found.ambiguous()).isTrue();
        assertThat(found.candidates()).containsExactly("forge-a", "forge-c");
    }

    @Test
    void anAddressNoFormCoversBelongsToNoInstance() {
        final AddressInstance.Found found =
                AddressInstance.of(
                        List.of(adapter("forge-b", "https://named.forge.example/")),
                        "https://forge.example/x");

        assertThat(found.found()).isFalse();
        assertThat(found.ambiguous()).isFalse();
        assertThat(AddressInstance.of(ADAPTERS, "/srv/git/tool").found()).isFalse();
    }

    @Test
    void aHostThatOnlyBeginsWithAnInstancesHostIsNotIt() {
        assertThat(
                        AddressInstance.of(
                                        List.of(adapter("forge-b", "https://named.forge.example/")),
                                        "https://named.forge.example.evil.example/acme/tool")
                                .found())
                .isFalse();
    }
}
