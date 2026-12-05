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
                    adapter("github", "https://github.com/"),
                    adapter("forgejo", "https://<host>/"),
                    adapter("git"));

    @Test
    void aNamedHostIsChosenBeforeAFormStandingForAnyHost() {
        final AddressInstance.Found found =
                AddressInstance.of(ADAPTERS, "https://github.com/acme/tool.git");

        assertThat(found.adapter()).isEqualTo("github");
        assertThat(found.address()).isEqualTo("https://github.com/");
        assertThat(found.path()).isEqualTo("acme/tool.git");
    }

    @Test
    void anSshAddressBelongsToTheInstanceAtItsHost() {
        final AddressInstance.Found found =
                AddressInstance.of(ADAPTERS, "git@github.com:acme/tool.git");

        assertThat(found.adapter()).isEqualTo("github");
        assertThat(found.address()).isEqualTo("https://github.com/");
    }

    @Test
    void aFormForAnyHostTakesTheAddresssOwnHostAndPort() {
        final AddressInstance.Found found =
                AddressInstance.of(ADAPTERS, "https://forge.example:8443/acme/tool");

        assertThat(found.adapter()).isEqualTo("forgejo");
        assertThat(found.address()).isEqualTo("https://forge.example:8443/");
    }

    // Harm: Porelo guesses between two adapters and lends a credential to the wrong one.
    @Test
    void twoAdaptersCoveringAnAddressEquallyAreRefusedByName() {
        final AddressInstance.Found found =
                AddressInstance.of(
                        List.of(
                                adapter("forgejo", "https://<host>/"),
                                adapter("gitlab", "https://<host>/")),
                        "https://forge.example/acme/tool");

        assertThat(found.found()).isFalse();
        assertThat(found.ambiguous()).isTrue();
        assertThat(found.candidates()).containsExactly("forgejo", "gitlab");
    }

    @Test
    void anAddressNoFormCoversBelongsToNoInstance() {
        final AddressInstance.Found found =
                AddressInstance.of(
                        List.of(adapter("github", "https://github.com/")),
                        "https://forge.example/x");

        assertThat(found.found()).isFalse();
        assertThat(found.ambiguous()).isFalse();
        assertThat(AddressInstance.of(ADAPTERS, "/srv/git/tool").found()).isFalse();
    }

    @Test
    void aHostThatOnlyBeginsWithAnInstancesHostIsNotIt() {
        assertThat(
                        AddressInstance.of(
                                        List.of(adapter("github", "https://github.com/")),
                                        "https://github.com.evil.example/acme/tool")
                                .found())
                .isFalse();
    }
}
