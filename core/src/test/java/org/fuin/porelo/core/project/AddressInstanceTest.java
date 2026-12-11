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

    private static final List<AdapterDescription> LOOPBACK =
            List.of(
                    adapter(
                            "loopback-forge",
                            "https://<host>/",
                            "http://127.0.0.1:<port>/",
                            "http://[::1]:<port>/",
                            "http://localhost:<port>/"),
                    adapter("other", "http://<host>/"));

    @Test
    void aFormForAnyPortOfANamedHostTakesTheAddresssOwnPortAndIsChosenBeforeAnyHost() {
        final AddressInstance.Found found =
                AddressInstance.of(LOOPBACK, "http://127.0.0.1:3001/acme/tool");

        assertThat(found.adapter()).isEqualTo("loopback-forge");
        assertThat(found.address()).isEqualTo("http://127.0.0.1:3001/");
        assertThat(found.path()).isEqualTo("acme/tool");
        assertThat(AddressInstance.of(LOOPBACK, "http://[::1]:3001/o/r").address())
                .isEqualTo("http://[::1]:3001/");
        assertThat(AddressInstance.of(LOOPBACK, "http://localhost/o/r").address())
                .isEqualTo("http://localhost/");
    }

    // Harm: a form for any port of a loopback host would declare a plain-http forge anywhere.
    @Test
    void aFormForAnyPortCoversNoOtherHost() {
        final AddressInstance.Found found =
                AddressInstance.of(
                        List.of(adapter("loopback-forge", "http://127.0.0.1:<port>/")),
                        "http://forge.example:3001/acme/tool");

        assertThat(found.found()).isFalse();
        assertThat(found.candidates()).isEmpty();
    }

    @Test
    void aFormForAnyHostAndAnyPortCoversNothing() {
        final AddressInstance.Found found =
                AddressInstance.of(
                        List.of(adapter("loopback-forge", "http://<host>:<port>/")),
                        "http://forge.example:3001/acme/tool");

        assertThat(found.found()).isFalse();
        assertThat(found.candidates()).isEmpty();
    }

    // An ssh address has no web port, so the instance's own address cannot be told from it.
    @Test
    void aFormForAnyPortDoesNotCoverAnSshAddress() {
        final AddressInstance.Found found =
                AddressInstance.of(
                        List.of(adapter("loopback-forge", "http://127.0.0.1:<port>/")),
                        "ssh://git@127.0.0.1:2222/acme/tool.git");

        assertThat(found.found()).isFalse();
    }

    @Test
    void anyPortStandsOnlyRightAfterTheHost() {
        final List<AdapterDescription> misplaced =
                List.of(
                        adapter("in-path", "http://127.0.0.1/x:<port>/"),
                        adapter("twice", "http://127.0.0.1:<port>/x:<port>/"));

        assertThat(AddressInstance.of(misplaced, "http://127.0.0.1/x/o/r").found()).isFalse();
        assertThat(AddressInstance.of(misplaced, "http://127.0.0.1:3001/x:3001/o/r").found())
                .isFalse();
    }

    @Test
    void aFormForAnyPortOverHttpDoesNotCoverAnHttpsAddress() {
        assertThat(
                        AddressInstance.of(
                                        List.of(
                                                adapter(
                                                        "loopback-forge",
                                                        "http://127.0.0.1:<port>/")),
                                        "https://127.0.0.1:3001/o/r")
                                .found())
                .isFalse();
    }

    // A form for any port and one for a single port of the same host stand alike: refused by name.
    @Test
    void aFormForAnyPortAndOneForItsPortOfTheSameHostAreRefusedByName() {
        final AddressInstance.Found found =
                AddressInstance.of(
                        List.of(
                                adapter("one", "http://127.0.0.1:3001/"),
                                adapter("any", "http://127.0.0.1:<port>/")),
                        "http://127.0.0.1:3001/o/r");

        assertThat(found.ambiguous()).isTrue();
        assertThat(found.candidates()).containsExactly("any", "one");
    }
}
