package org.fuin.porelo.shield;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link EgressPolicy}, the part of the nft enforcement that edits the live sets. What it
 * refuses is refused when a {@link Destination} is made, and tested through the enforcement.
 *
 * <p>That an added element really unblocks the next attempt was verified against a running
 * container: blocked, added, open, with every other address still blocked. What is asserted here is
 * the command that does it.
 */
class EgressPolicyTest {

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final EgressPolicy policy =
            new EgressPolicy(runner, 4711L, name -> java.nio.file.Path.of("/usr/sbin", name));

    @Test
    void theFirewallCommandUsesCheckedAbsolutePrograms() {
        policy.allow(Destination.host("1.1.1.1"));
        assertThat(runner.only("nft").arguments())
                .as("PATH must not choose either program that changes the firewall")
                .containsExactly(
                        "podman",
                        "unshare",
                        "/usr/sbin/nsenter",
                        "--target",
                        "4711",
                        "--net",
                        org.fuin.porelo.wire.SystemProgram.find("setpriv").toString(),
                        "--no-new-privs",
                        "--",
                        "/usr/sbin/nft",
                        "add",
                        "element",
                        "inet",
                        "porelo",
                        "allowed_v4",
                        "{ 1.1.1.1 }");
    }

    @Test
    void addsAnIpv4AddressToTheLiveSet() {

        policy.allow(Destination.host("1.1.1.1"));

        // Adding to the live set rather than reloading the ruleset: a reload drops conntrack state
        // and kills every connection the agent already had open.
        assertThat(runner.only("nft").describe())
                .as("the requested address reaches the container firewall")
                .isEqualTo(
                        "podman unshare /usr/sbin/nsenter --target 4711 --net"
                                + " "
                                + org.fuin.porelo.wire.SystemProgram.find("setpriv")
                                + " --no-new-privs -- /usr/sbin/nft add element inet porelo"
                                + " allowed_v4 { 1.1.1.1 }");
    }

    @Test
    void addsAnIpv6AddressToTheOtherSet() {

        policy.allow(Destination.host("2606:50c0::1"));

        assertThat(runner.only("nft").describe())
                .as("the requested address reaches the container firewall")
                .contains("allowed_v6 { 2606:50c0::1 }");
    }

    @Test
    void entersTheContainersNetworkNamespace() {

        policy.allow(Destination.host("1.1.1.1"));

        // Without this the rule would land in the host's firewall instead of the container's.
        // 'podman unshare' is needed as well: a rootless container's namespaces belong to the
        // operator's user namespace, and nsenter cannot join them from outside it.
        assertThat(runner.only("nft").describe())
                .as("the requested address reaches the container firewall")
                .startsWith("podman unshare /usr/sbin/nsenter --target 4711 --net ");
    }

    @Test
    void treatsAnAddressThatIsAlreadyThereAsAllowed() {

        // A watcher restarted against a container that kept running re-applies every decision it
        // recorded. nft calls that File exists; the operator asked for the address to be allowed,
        // and it is.
        runner.failing("nft", 1, "Error: Could not process rule: File exists");

        policy.allow(Destination.host("1.1.1.1"));
    }

    @Test
    void reportsAFailureRatherThanClaimingTheAddressIsAllowed() {

        runner.failing("nft", 1, "Error: Could not process rule: No such file or directory");

        assertThatThrownBy(() -> policy.allow(Destination.host("1.1.1.1")))
                .as("a failed firewall update must be reported")
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("No such file or directory");
    }
}
