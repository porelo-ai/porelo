package org.fuin.porelo.shield;

import static org.assertj.core.api.Assertions.assertThat;

import org.fuin.porelo.core.project.SecurityClass;
import org.junit.jupiter.api.Test;

/** Tests for {@link DnsPolicy}. */
class DnsPolicyTest {

    /** Where the per-domain lines go, as the launcher writes it beside the configuration. */
    private static final String SERVERS = "/run/user/1000/porelo/box/" + DnsPolicy.SERVERS_FILE;

    @Test
    void answersAHostServiceWithTheHostsAddressAndAsksNoUpstream() {
        for (final SecurityClass securityClass : SecurityClass.values()) {
            for (final String address : java.util.List.of("169.254.1.2", "192.0.2.5")) {
                final DnsPolicy policy =
                        new DnsPolicy(securityClass)
                                .upstream("8.8.8.8")
                                .autoAllow("forge.example")
                                .hostService("forge.example", address)
                                .hostService("registry.example", address);
                assertThat(policy.render(SERVERS).lines().filter(line -> !line.startsWith("#")))
                        .as("local answers in %s at the gate address %s", securityClass, address)
                        .contains(
                                "host-record=forge.example," + address,
                                "host-record=registry.example," + address)
                        .noneMatch(
                                line ->
                                        line.startsWith("nftset=/forge.example/")
                                                || line.startsWith("nftset=/registry.example/"));
                assertThat(policy.renderServers())
                        .as("host services must never be forwarded upstream")
                        .doesNotContain("forge.example", "registry.example");
            }
        }
    }

    @Test
    void aProjectWithoutHostServicesGetsNoHostRecords() {
        assertThat(
                        new DnsPolicy(SecurityClass.GUARDED)
                                .upstream("8.8.8.8")
                                .autoAllow("forge.example")
                                .render(SERVERS))
                .as("an ordinary domain does not map to the host")
                .doesNotContain("host-record=");
    }

    @Test
    void refusesAHostServiceByNameOrByItsParentInEveryClass() {
        for (final SecurityClass securityClass : SecurityClass.values()) {
            for (final String refusal : java.util.List.of("forge.corp.example", "corp.example")) {
                final String rendered =
                        new DnsPolicy(securityClass)
                                .hostService("forge.corp.example", "169.254.1.2")
                                .refuse(refusal)
                                .render(SERVERS);
                assertThat(rendered)
                        .as("a refusal of %s holds in %s", refusal, securityClass)
                        .doesNotContain("host-record=forge.corp.example,");
            }
        }
    }

    @Test
    void answersNothingByDefault() {

        // Same shape as the packet filter: deny by default, widen deliberately.
        for (final SecurityClass securityClass : SecurityClass.values()) {
            assertThat(new DnsPolicy(securityClass).render(SERVERS))
                    .as("security class %s", securityClass)
                    .contains("address=/#/");
        }
    }

    @Test
    void resolvesOnlyTheDomainsAProjectAllows() {

        final DnsPolicy policy =
                new DnsPolicy(SecurityClass.GUARDED)
                        .upstream("8.8.8.8")
                        .allow("forge.example")
                        .allow("pypi.org");

        // The names live in the servers file, which is the only part dnsmasq re-reads.
        assertThat(policy.renderServers())
                .contains("server=/forge.example/8.8.8.8")
                .contains("server=/pypi.org/8.8.8.8")
                .doesNotContain("server=/forge-b.example/");
        assertThat(policy.render(SERVERS))
                .contains("address=/#/")
                .contains("servers-file=" + SERVERS);
    }

    @Test
    void anOfflineProjectResolvesNothingEvenWithDomainsListed() {

        // The class decides, not the list. Adding a domain to an offline project must not open it.
        final DnsPolicy policy =
                new DnsPolicy(SecurityClass.OFFLINE).upstream("8.8.8.8").allow("forge.example");

        assertThat(policy.renderServers()).doesNotContain("server=/forge.example/");
        assertThat(policy.render(SERVERS)).contains("address=/#/");
    }

    @Test
    void resolvesNothingWithoutAnUpstream() {

        // A forwarder with nowhere to forward to must fail closed, not fall back to the host's
        // resolvers - which is exactly what dnsmasq would do without 'no-resolv'.
        final DnsPolicy policy = new DnsPolicy(SecurityClass.ONLINE).allow("forge.example");

        assertThat(policy.renderServers()).doesNotContain("server=/forge.example/");
        assertThat(policy.render(SERVERS)).contains("no-resolv");
    }

    @Test
    void doesNotCacheAnswers() {

        // A cached answer keeps a name resolving after the operator revoked it, for as long as the
        // TTL says.
        assertThat(new DnsPolicy(SecurityClass.GUARDED).render(SERVERS)).contains("cache-size=0");
    }

    @Test
    void logsEveryQuery() {

        assertThat(new DnsPolicy(SecurityClass.GUARDED).render(SERVERS))
                .contains("log-queries=extra");
    }

    @Test
    void survivesRunningInsideAUserNamespace() {

        // dnsmasq writes /var/run/dnsmasq.pid and drops privileges to 'nobody' by default. Under
        // 'podman unshare' the process is root only within the namespace: /var/run belongs to the
        // real root and there is no mapped 'nobody'. Both defaults fail, and dnsmasq exits before
        // answering a single query.
        final String rendered = new DnsPolicy(SecurityClass.GUARDED).render(SERVERS);

        assertThat(rendered).contains("pid-file=");
        assertThat(rendered).contains("user=root");
        assertThat(rendered).contains("log-facility=-");
    }

    @Test
    void listensOnlyOnLoopbackInsideTheContainer() {

        assertThat(new DnsPolicy(SecurityClass.GUARDED).render(SERVERS))
                .contains("listen-address=127.0.0.1")
                .contains("bind-interfaces");
    }

    @Test
    void keepsTheNamesWhereDnsmasqWillReadThemAgain(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws java.io.IOException {

        // The whole point of the split: a servers-file is re-read on SIGHUP and the configuration
        // is not, which is what lets a running task be widened by name. Measured against real
        // dnsmasq: NXDOMAIN before a line was appended here and signaled, real addresses after,
        // same process.
        final java.nio.file.Path config = dir.resolve("dnsmasq.conf");
        new DnsPolicy(SecurityClass.GUARDED)
                .upstream("8.8.8.8")
                .allow("forge.example")
                .writeTo(config);

        final java.nio.file.Path servers = dir.resolve(DnsPolicy.SERVERS_FILE);
        assertThat(java.nio.file.Files.readString(servers))
                .contains("server=/forge.example/8.8.8.8");
        assertThat(java.nio.file.Files.readString(config))
                .contains("servers-file=" + servers)
                .doesNotContain("server=/forge.example/");
    }

    @Test
    void writesBothFilesOrDnsmasqWillNotStart(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws java.io.IOException {

        // A configuration pointing at a servers file that is not there makes dnsmasq refuse to
        // start, which reaches an operator as a container with no resolver at all.
        new DnsPolicy(SecurityClass.GUARDED).writeTo(dir.resolve("dnsmasq.conf"));

        assertThat(java.nio.file.Files.exists(dir.resolve(DnsPolicy.SERVERS_FILE))).isTrue();
    }

    @Test
    void runsInsideTheContainersNamespace() {

        assertThat(
                        String.join(
                                " ",
                                DnsPolicy.command(
                                        4711L,
                                        "/tmp/dns.conf",
                                        name -> java.nio.file.Path.of("/usr/sbin", name))))
                .as("the resolver must join the container namespace, and run, as checked programs")
                .isEqualTo(
                        "podman unshare /usr/sbin/nsenter --target 4711 --net"
                                + " "
                                + org.fuin.porelo.wire.SystemProgram.find("setpriv")
                                + " --no-new-privs -- /usr/sbin/dnsmasq --keep-in-foreground"
                                + " --conf-file=/tmp/dns.conf");
    }

    @Test
    void allowsBothAddressFamiliesForADeclaredDomain() {

        // Found in the wild: a declared name answered AAAA, only the v4 set was populated, and the
        // operator got a clearance prompt for a bare IPv6 address they had no way to place. The
        // ruleset has always had an allowed_v6 set; nothing filled it.
        final String rendered =
                new DnsPolicy(SecurityClass.GUARDED)
                        .upstream("1.1.1.1")
                        .autoAllow("example.test")
                        .render(SERVERS);

        assertThat(rendered).contains("inet#porelo#allowed_v4");
        assertThat(rendered).contains("inet#porelo#allowed_v6");
    }

    @Test
    void refusesANameUnderAnAllowedParentInTheConfigurationNotTheServersFile() {
        final DnsPolicy policy =
                new DnsPolicy(SecurityClass.GUARDED)
                        .upstream("8.8.8.8")
                        .autoAllow("provider-a.example")
                        .refuse("downloads.provider-a.example");

        // In the configuration, which a widening never rewrites: a refusal a running task cannot
        // lose.
        assertThat(policy.render(SERVERS)).contains("address=/downloads.provider-a.example/");
        assertThat(policy.renderServers())
                .contains("server=/provider-a.example/8.8.8.8")
                .doesNotContain("downloads.provider-a.example");
    }

    @Test
    void anOfflineProjectNeedsNoRefusalWrittenOut() {
        // Everything is NXDOMAIN there already; a line per refusal would say nothing.
        assertThat(new DnsPolicy(SecurityClass.OFFLINE).refuse("telemetry.example").render(SERVERS))
                .doesNotContain("address=/telemetry.example/");
    }
}
