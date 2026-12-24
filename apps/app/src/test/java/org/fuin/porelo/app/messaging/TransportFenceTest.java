package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** A transport's mistake must not inherit the account's network access. */
class TransportFenceTest {

    @TempDir Path dir;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void pastaWithoutTheOptionRefusesBothLaunchPathsBeforeTheTransportRuns(
            final boolean streaming) {
        final FakeCommandRunner runner =
                new FakeCommandRunner()
                        .answering(
                                "/usr/bin/pasta --help",
                                "",
                                "pasta: unrecognized option '--map-host-loopback'\n"
                                        + "Usage: pasta [OPTION]... [COMMAND] [ARG]...\n"
                                        + "  --config-net  Configure networking in namespace\n");
        final TransportFence fenced = fence(runner, List.of(), false);
        final Command verb = verb("/transport", "members");

        assertThatThrownBy(
                        () -> {
                            if (streaming) fenced.run(verb, line -> {});
                            else fenced.run(verb);
                        })
                .isInstanceOfSatisfying(
                        CommandException.class,
                        ex -> {
                            assertThat(TransportFence.refusal(ex))
                                    .isEqualTo(
                                            "pasta lacks --map-host-loopback; install the"
                                                    + " distribution's current passt package");
                            assertThat(TransportFence.reachRefusal(ex)).isNull();
                        });
        assertThat(runner.invocations())
                .singleElement()
                .satisfies(
                        command ->
                                assertThat(command.arguments())
                                        .containsExactly("/usr/bin/pasta", "--help"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Usage: pasta\n  --map-host-loopback ADDR\n", ""})
    void supportedOrUnreadablePastaHelpAllowsTheFencedLaunch(final String help) {
        final FakeCommandRunner runner =
                new FakeCommandRunner().answering("/usr/bin/pasta --help", help);

        fence(runner, List.of(), false).run(verb("/transport", "members"));

        assertThat(runner.invocations()).hasSize(2);
        assertThat(runner.invocations().getFirst().arguments())
                .containsExactly("/usr/bin/pasta", "--help");
        assertThat(runner.invocations().getLast().arguments())
                .contains("--map-host-loopback", "none")
                .endsWith("/transport", "members");
    }

    @Test
    void aSavedNameAllowsExactlyItsResolvedAddresses() throws IOException {
        // Harm: resolving a declared name opens destinations beyond its own answers.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final List<String> asked = new ArrayList<>();
        final TransportFence fenced =
                fence(
                        runner,
                        List.of("server.example.org:443", "server.example.org:8448"),
                        false,
                        name -> {
                            asked.add(name);
                            return new InetAddress[] {
                                InetAddress.getByAddress(
                                        "ignored.example.org",
                                        InetAddress.ofLiteral("192.0.2.10").getAddress()),
                                InetAddress.ofLiteral("2001:db8::10"),
                                InetAddress.ofLiteral("192.0.2.10")
                            };
                        },
                        resolvConf("nameserver 192.0.2.53\n"));

        fenced.run(verb("/transport", "members"));

        assertThat(asked)
                .as("each distinct host is resolved once, without its port")
                .containsExactly("server.example.org");
        assertThat(accepts(launches(runner).getFirst()))
                .as(
                        "only answer addresses, bounded discovery, loopback and the exact DNS"
                                + " endpoint pass")
                .containsExactly(
                        "oifname \"lo\" accept",
                        "ip6 hoplimit 255 ip6 saddr fe80::/10 icmpv6 type { 133, 134, 135, 136 }"
                                + " accept",
                        "ip6 hoplimit 255 ip6 daddr fe80::/10 icmpv6 type { 133, 134, 135, 136 }"
                                + " accept",
                        "ip daddr 192.0.2.10 accept",
                        "ip6 daddr 2001:db8:0:0:0:0:0:10 accept",
                        "ip daddr 192.0.2.53 udp dport 53 accept",
                        "ip daddr 192.0.2.53 tcp dport 53 accept");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anUnresolvedNameRefusesTheVerbBeforeAnyProcessStarts(final boolean lookupFails)
            throws IOException {
        // Harm: an unavailable name silently falls back to an unfenced transport.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final TransportFence fenced =
                fence(
                        runner,
                        List.of("192.0.2.10", "missing.example.org"),
                        false,
                        name -> {
                            if (lookupFails) throw new UnknownHostException(name);
                            return new InetAddress[0];
                        },
                        resolvConf("nameserver 192.0.2.53\n"));

        assertThatThrownBy(() -> fenced.run(verb("/transport", "members")))
                .as("an empty answer and a failed lookup both refuse the launch")
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("missing.example.org")
                .hasMessageContaining("no addresses");
        assertThat(runner.invocations()).as("no namespace or unfenced fallback starts").isEmpty();
    }

    @Test
    void eachVerbResolvesAgainWithoutKeepingThePreviousRunsAddresses() throws IOException {
        // Harm: a reused fence permanently retains a destination after its name moves away.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final List<String> answers = new ArrayList<>(List.of("192.0.2.10", "192.0.2.20"));
        final TransportFence fenced =
                fence(
                        runner,
                        List.of("server.example.org"),
                        false,
                        name -> new InetAddress[] {InetAddress.ofLiteral(answers.removeFirst())},
                        resolvConf("nameserver 127.0.0.53\n"));

        fenced.run(verb("/transport", "poll"));
        fenced.run(verb("/transport", "send"), line -> {});

        assertThat(scriptOf(launches(runner).getFirst()))
                .as("the first run permits its own answer only")
                .contains("ip daddr 192.0.2.10 accept")
                .doesNotContain("192.0.2.20");
        assertThat(scriptOf(launches(runner).getLast()))
                .as("the second run replaces the first run's allowance")
                .contains("ip daddr 192.0.2.20 accept")
                .doesNotContain("192.0.2.10");
        assertThat(answers).as("both launch paths resolve at their start").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.53", "::1", "127.0.0.53\nnameserver ::1"})
    void loopbackResolversMapOnlyDnsBesideTheSavedHomeserverPorts(final String resolvers)
            throws IOException {
        // Harm: DNS forwarding replaces the homeserver mapping or exposes unrelated host ports.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(
                        runner,
                        List.of("127.0.0.1:8008", "server.example.org"),
                        false,
                        name -> new InetAddress[] {InetAddress.ofLiteral("192.0.2.10")},
                        resolvConf("# resolver fixture\n  nameserver " + resolvers + " # DNS\n"))
                .run(verb("/transport", "poll"));

        final Command command = launches(runner).getFirst();
        assertThat(forwardedPorts(command))
                .as("DNS is added once and none is never mixed with a specific port")
                .containsExactly("8008", "53");
        assertThat(command.arguments())
                .as("only DNS gets a UDP loopback mapping")
                .containsSubsequence("-U", "53")
                .doesNotContainSequence("-U", "none");
        assertThat(accepts(command))
                .as("loopback DNS needs no external allowance")
                .containsExactly("oifname \"lo\" accept", "ip daddr 192.0.2.10 accept");
    }

    @Test
    void aSavedDnsPortIsMappedOnlyOnce() throws IOException {
        // Harm: duplicate or conflicting forwarding options prevent the fenced verb from starting.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(
                        runner,
                        List.of("127.0.0.1:53", "server.example.org"),
                        false,
                        name -> new InetAddress[] {InetAddress.ofLiteral("192.0.2.10")},
                        resolvConf("nameserver 127.0.0.53\n"))
                .run(verb("/transport", "poll"));

        assertThat(forwardedPorts(launches(runner).getFirst()))
                .as("the saved and DNS forwarding requirements share one TCP mapping")
                .containsExactly("53");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "nameserver 127.0.0.53\n"})
    void externalResolversGetOnlyDnsPortsAndNoDnsLoopbackMapping(final String localResolver)
            throws IOException {
        // Harm: a DNS exception allows every destination or every port on the resolver.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(
                        runner,
                        List.of("127.0.0.1:8008", "server.example.org"),
                        false,
                        name -> new InetAddress[] {InetAddress.ofLiteral("192.0.2.10")},
                        resolvConf(
                                localResolver
                                        + "nameserver 192.0.2.53\n"
                                        + "nameserver 2001:db8::53\n"
                                        + "nameserver 192.0.2.53\n"))
                .run(verb("/transport", "poll"));

        final Command command = launches(runner).getFirst();
        assertThat(forwardedPorts(command))
                .as("external DNS adds no host port mapping, including in mixed configurations")
                .containsExactly("8008");
        assertThat(command.arguments())
                .as("UDP host forwarding remains disabled")
                .containsSubsequence("-U", "none");
        assertThat(accepts(command))
                .as("IPv6 DNS alone needs bounded discovery; each resolver has only UDP/TCP 53")
                .containsExactly(
                        "oifname \"lo\" accept",
                        "ip6 hoplimit 255 ip6 saddr fe80::/10 icmpv6 type { 133, 134, 135, 136 }"
                                + " accept",
                        "ip6 hoplimit 255 ip6 daddr fe80::/10 icmpv6 type { 133, 134, 135, 136 }"
                                + " accept",
                        "ip daddr 192.0.2.10 accept",
                        "ip daddr 192.0.2.53 udp dport 53 accept",
                        "ip daddr 192.0.2.53 tcp dport 53 accept",
                        "ip6 daddr 2001:db8:0:0:0:0:0:53 udp dport 53 accept",
                        "ip6 daddr 2001:db8:0:0:0:0:0:53 tcp dport 53 accept");
    }

    @ParameterizedTest
    @ValueSource(strings = {"nameserver 127.0.0.53\n", "nameserver 192.0.2.53\n"})
    void aFenceThatResolvesNoNameGivesTheNamespaceNoDnsAtAll(final String configuration)
            throws IOException {
        // Harm: pasta reads the host's resolv.conf for its own DNS setup and dies with "Couldn't
        // get any nameserver address" on a host whose only resolver is loopback, so a transport
        // that reaches no name never starts and its message is held instead of deferred.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(runner, List.of(), false, name -> new InetAddress[0], resolvConf(configuration))
                .run(verb("/transport", "send"));

        final Command command = launches(runner).getFirst();
        assertThat(command.arguments())
                .as("no DNS is offered and none is read from the host")
                .containsSubsequence("-D", "none", "--");
        assertThat(forwardedPorts(command))
                .as("loopback DNS is not mapped when no name is looked up")
                .containsExactly("none");
    }

    @Test
    void pastasOwnNoticesStayOutOfWhatTheTransportSays() {
        // On a host without an IPv6 route, pasta's notice reached the verb's standard error, and
        // every poll that succeeded was journaled as if the transport had said something wrong.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(runner, List.of("127.0.0.1:8008"), true).run(verb("/transport", "poll"));

        final List<String> arguments = launches(runner).getFirst().arguments();
        assertThat(arguments.subList(0, arguments.indexOf("--")))
                .as("pasta says only its errors, which still fail the start")
                .contains("--quiet");
    }

    @Test
    void anOfflineVerbNeitherResolvesNamesNorReadsOrMapsDns() {
        // Harm: a stale online reach or resolver setting opens an offline project's network.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(runner, List.of("127.0.0.1:8008", "server.example.org"), true)
                .run(verb("/transport", "poll"));

        final Command command = launches(runner).getFirst();
        assertThat(forwardedPorts(command))
                .as("only the saved homeserver is mapped")
                .containsExactly("8008");
        assertThat(command.arguments())
                .as("no UDP DNS forwarding")
                .containsSubsequence("-U", "none");
        assertThat(accepts(command))
                .as("only namespace loopback passes")
                .containsExactly("oifname \"lo\" accept");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "search example.org\n",
                "nameserver server.example.org\n",
                "nameserver 192.0.2.53; accept\n",
                "nameserver fe80::53%lo\n"
            })
    void missingOrInvalidNameserversCannotStartANameUsingVerb(final String configuration)
            throws IOException {
        // Harm: an unusable resolver file is mistaken for permission to open arbitrary DNS.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final TransportFence fenced =
                fence(
                        runner,
                        List.of("server.example.org"),
                        false,
                        name -> new InetAddress[] {InetAddress.ofLiteral("192.0.2.10")},
                        resolvConf(configuration));

        assertThatThrownBy(() -> fenced.run(verb("/transport", "members")))
                .as("DNS configuration must provide usable literal nameserver addresses")
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("nameserver");
        assertThat(runner.invocations()).as("the verb never starts").isEmpty();
    }

    @Test
    void anUnreadableResolverFileRefusesANameUsingVerb() {
        // Harm: failure to inspect the DNS allowance is silently ignored on the launch path.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final TransportFence fenced =
                fence(
                        runner,
                        List.of("server.example.org"),
                        false,
                        name -> new InetAddress[] {InetAddress.ofLiteral("192.0.2.10")},
                        dir.resolve("absent-resolv.conf"));

        assertThatThrownBy(() -> fenced.run(verb("/transport", "members")))
                .as("a resolver file read failure refuses before launching")
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("resolver");
        assertThat(runner.invocations()).as("no fallback starts").isEmpty();
    }

    @Test
    void everyReachIsValidatedBeforeAnyNameIsResolved() throws IOException {
        // Harm: a malformed request can cause host-side DNS queries before being refused.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final TransportFence fenced =
                fence(
                        runner,
                        List.of("server.example.org", "192.0.2.10; accept"),
                        false,
                        name -> {
                            throw new AssertionError("Invalid reaches must be refused before DNS");
                        },
                        resolvConf("nameserver 192.0.2.53\n"));

        assertThatThrownBy(() -> fenced.run(verb("/transport", "members")))
                .as("all reach syntax is checked before any lookup")
                .isInstanceOf(CommandException.class);
        assertThat(runner.invocations()).as("invalid reaches start nothing").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "0.0.0.0",
                "[::]:443",
                "224.0.0.251",
                "[ff02::1]",
                "255.255.255.255",
                "169.254.169.254:80"
            })
    void aReachCannotNameAnUnspecifiedMulticastBroadcastOrLinkLocalAddress(final String reach) {
        // Harm: a reach opens a multicast group, every host's listener, or a link's metadata
        // service.
        final FakeCommandRunner runner = new FakeCommandRunner();

        assertThatThrownBy(
                        () ->
                                fence(runner, List.of(reach), false)
                                        .run(verb("/transport", "members")))
                .as("such a reach refuses before any process starts")
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("cannot be reached");
        assertThat(runner.invocations()).as("nothing starts").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "::1", "0.0.0.0", "224.0.0.251", "169.254.169.254"})
    void aNamesAnswerCannotBeLoopbackOrAnAddressNoReachMayName(final String answer)
            throws IOException {
        // Harm: a name the transport controls resolves to loopback and maps a host port, or to an
        // address a literal reach is refused.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final TransportFence fenced =
                fence(
                        runner,
                        List.of("server.example.org:8008"),
                        false,
                        name ->
                                new InetAddress[] {
                                    InetAddress.ofLiteral("192.0.2.10"),
                                    InetAddress.ofLiteral(answer)
                                },
                        resolvConf("nameserver 192.0.2.53\n"));

        assertThatThrownBy(() -> fenced.run(verb("/transport", "members")))
                .as("the answer is refused before a port is mapped or a rule rendered")
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("server.example.org")
                .hasMessageContaining("cannot be reached");
        assertThat(runner.invocations()).as("nothing starts").isEmpty();
    }

    @Test
    void aScopedResolverAnswerCannotReachTheRuleset() throws IOException {
        // Harm: a scoped address is interpreted as nft syntax or unexpectedly reaches a host
        // interface.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final TransportFence fenced =
                fence(
                        runner,
                        List.of("server.example.org"),
                        false,
                        name ->
                                new InetAddress[] {
                                    Inet6Address.getByAddress(
                                            null, InetAddress.ofLiteral("fe80::10").getAddress(), 7)
                                },
                        resolvConf("nameserver 192.0.2.53\n"));

        assertThatThrownBy(() -> fenced.run(verb("/transport", "members")))
                .as("scoped answers are refused before being rendered")
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("scoped");
        assertThat(runner.invocations()).as("no launch follows an unusable answer").isEmpty();
    }

    @Test
    void aVerbCannotStartBeforeItsNamespaceRulesAreLoaded() {
        // Harm: a transport reaches another host before its fence exists.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final Command verb = verb("/transport", "members", "--project", "p");

        fence(runner, List.of("192.0.2.10:443", "[2001:db8::10]:8448"), false).run(verb);

        final Command started = launches(runner).getFirst();
        assertThat(started.arguments())
                .as("pasta creates the namespace and configures its network before the wrapper")
                .startsWith(
                        "/usr/bin/pasta",
                        "--quiet",
                        "--config-net",
                        "-t",
                        "none",
                        "-u",
                        "none",
                        "-T",
                        "none",
                        "-D",
                        "none",
                        "-U",
                        "none",
                        "--map-host-loopback",
                        "none",
                        "--map-guest-addr",
                        "none",
                        "--",
                        "/usr/bin/sh",
                        "-c")
                .endsWith(
                        "porelo-transport-fence",
                        "/usr/bin/nft",
                        "/usr/bin/setpriv",
                        "--bounding-set=-all",
                        "--inh-caps=-all",
                        "--ambient-caps=-all",
                        "--no-new-privs",
                        "--",
                        "/transport",
                        "members",
                        "--project",
                        "p");
        assertThat(scriptOf(started))
                .as("nft must succeed before exec, and consumes its own input")
                .contains("\"$1\" -f /dev/stdin <<'PORELO_TRANSPORT_RULES'", "&&", "exec \"$@\"")
                .contains(
                        "policy drop;",
                        "oifname \"lo\" accept",
                        "ip daddr 192.0.2.10 accept",
                        "ip6 daddr 2001:db8:0:0:0:0:0:10 accept")
                .doesNotContain("ct state", "dport 53", "policy accept");
    }

    @Test
    void onlyLoopbackPortsReportedBySetupReachTheHostsListeners() {
        // Harm: automatic forwarding exposes unrelated services of the account.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(
                        runner,
                        List.of(
                                "127.0.0.1:8008",
                                "[::1]:8009",
                                "localhost:8008",
                                "192.0.2.10:8448"),
                        false)
                .run(verb("/transport", "send"));

        assertThat(forwardedPorts(launches(runner).getFirst()))
                .as("each saved loopback port is mapped once, with no automatic forwarding")
                .containsExactly("8008", "8009");
    }

    @Test
    void anOfflineConversationCanReachItsOwnHomeserverButNoExternalAddress() {
        // Harm: denying host loopback breaks offline messaging; allowing external reaches leaks it.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(runner, List.of("127.0.0.1:8008", "192.0.2.10:443", "server.example.org"), true)
                .run(verb("/transport", "poll"));

        final Command command = launches(runner).getFirst();
        assertThat(forwardedPorts(command))
                .as("offline still needs the host's one homeserver listener")
                .containsExactly("8008");
        assertThat(
                        scriptOf(command)
                                .lines()
                                .map(String::strip)
                                .filter(line -> line.endsWith(" accept")))
                .as("only loopback passes, even with stale external reaches")
                .containsExactly("oifname \"lo\" accept");
    }

    @Test
    void anOfflineConversationWithoutALoopbackPortMapsNothing() {
        // Harm: an unspecified port is mistaken for permission to forward every host listener.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(runner, List.of("127.0.0.1", "[::1]", "localhost", "192.0.2.10:8008"), true)
                .run(verb("/transport", "receipt"));

        assertThat(forwardedPorts(launches(runner).getFirst()))
                .as("no explicit loopback port means no host mapping")
                .containsExactly("none");
    }

    /** A verb with telemetry off, so that only what the case opens is open. */
    private static Command verb(final String... arguments) {
        return Command.of(arguments).withEnvironment(Map.of("OTEL_SDK_DISABLED", "true"));
    }

    private static Command sending(final Map<String, String> settings, final String... arguments) {
        return Command.of(arguments).withChosenEnvironment(settings);
    }

    @Test
    void theCollectorOnThisMachineIsReachedAtItsOnePort() {
        // Harm: nothing a transport records arrives, or its fence opens more of this machine.
        final FakeCommandRunner runner = new FakeCommandRunner();

        for (final Map<String, String> settings :
                List.of(
                        Map.<String, String>of(),
                        Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", "http://localhost:14318/"),
                        Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", "http://[::1]:14319"))) {
            fence(runner, List.of(), false).run(sending(settings, "/transport", "poll"));
        }

        assertThat(launches(runner))
                .as("the collector's port and no other, with no address outside opened")
                .extracting(command -> forwardedPorts(command) + " " + accepts(command))
                .containsExactly(
                        "[4318] [oifname \"lo\" accept]",
                        "[14318] [oifname \"lo\" accept]",
                        "[14319] [oifname \"lo\" accept]");
    }

    @Test
    void anotherPortOfTheCollectorsHostStaysRefused() {
        // Harm: a collector's setting opens every service of the machine it runs on.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(runner, List.of(), false)
                .run(
                        sending(
                                Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", "http://192.0.2.40:4318"),
                                "/transport",
                                "poll"));
        fence(
                        runner,
                        List.of(),
                        false,
                        name ->
                                new InetAddress[] {
                                    InetAddress.ofLiteral("192.0.2.41"),
                                    InetAddress.ofLiteral("192.0.2.42")
                                },
                        dir.resolve("absent-resolv.conf"))
                .run(
                        sending(
                                Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", "https://otel.example.org"),
                                "/transport",
                                "poll"));

        assertThat(launches(runner))
                .as("one address with its one port, and no port of this machine")
                .extracting(command -> forwardedPorts(command) + " " + accepts(command))
                .containsExactly(
                        "[none] [oifname \"lo\" accept, ip daddr 192.0.2.40 tcp dport 4318 accept]",
                        "[none] [oifname \"lo\" accept, ip daddr 192.0.2.41 tcp dport 443 accept]");
    }

    @Test
    void withTelemetryOffTheCollectorIsRefusedToo() {
        // Harm: switched off, telemetry still leaves an opening in every transport's fence.
        final FakeCommandRunner runner = new FakeCommandRunner();

        for (final String endpoint : List.of("", "http://192.0.2.40:4318")) {
            fence(runner, List.of(), false)
                    .run(
                            sending(
                                    Map.of(
                                            "OTEL_SDK_DISABLED",
                                            " TRUE",
                                            "OTEL_EXPORTER_OTLP_ENDPOINT",
                                            endpoint),
                                    "/transport",
                                    "poll"));
        }

        assertThat(launches(runner)).hasSize(2).allSatisfy(TransportFenceTest::opensNothing);
    }

    @ParameterizedTest
    @ValueSource(strings = {"settings", "describe"})
    void aRunThatSendsNoTelemetryGetsNoCollector(final String verb) {
        // Harm: a check of settings, which reaches nobody, can talk to a listener of this machine.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(runner, List.of(), true).run(sending(Map.of(), "/transport", verb));
        fence(runner, List.of(), true)
                .run(sending(Map.of(), "/transport", "--limits", "services=1.0", verb));

        assertThat(launches(runner)).hasSize(2).allSatisfy(TransportFenceTest::opensNothing);
    }

    @Test
    void anOfflineProjectReachesACollectorOnThisMachineOnly() {
        // Harm: a collector elsewhere gives an offline project a way out.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(runner, List.of(), true).run(sending(Map.of(), "/transport", "poll"));
        fence(runner, List.of(), true)
                .run(
                        sending(
                                Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", "http://192.0.2.40:4318"),
                                "/transport",
                                "poll"));

        assertThat(forwardedPorts(launches(runner).getFirst())).containsExactly("4318");
        assertThat(launches(runner).getLast()).satisfies(TransportFenceTest::opensNothing);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://user@192.0.2.40:4318",
                "ftp://192.0.2.40:4318",
                "http://192.0.2.40:0",
                "http://169.254.169.254",
                "http://missing.example.org:4318",
                "192.0.2.40; accept"
            })
    void aCollectorOfNoUseOpensNothingAndStopsNoVerb(final String endpoint) {
        // Harm: a mistyped collector ends every message, or widens the fence.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(
                        runner,
                        List.of(),
                        false,
                        name -> {
                            throw new UnknownHostException(name);
                        },
                        dir.resolve("absent-resolv.conf"))
                .run(
                        sending(
                                Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", endpoint),
                                "/transport",
                                "poll"));

        assertThat(launches(runner)).singleElement().satisfies(TransportFenceTest::opensNothing);
    }

    @Test
    void anOfflineProjectAsksNoResolverForTheCollector() {
        // Harm: each verb of an offline project sends the collector's name out of the machine.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();

        fence(
                        runner,
                        List.of(),
                        true,
                        name -> {
                            asked.add(name);
                            return new InetAddress[] {InetAddress.ofLiteral("192.0.2.41")};
                        },
                        dir.resolve("absent-resolv.conf"))
                .run(
                        sending(
                                Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", "http://otel.example.org"),
                                "/transport",
                                "poll"));

        assertThat(asked).as("names asked for").isEmpty();
        assertThat(launches(runner)).singleElement().satisfies(TransportFenceTest::opensNothing);
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "127.0.0.2", "::1"})
    void aCollectorsNameThatAnswersLoopbackMapsNoPort(final String answer) {
        // Harm: whoever answers for the name opens a port of this machine.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(
                        runner,
                        List.of(),
                        false,
                        name -> new InetAddress[] {InetAddress.ofLiteral(answer)},
                        dir.resolve("absent-resolv.conf"))
                .run(
                        sending(
                                Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", "http://otel.example.org"),
                                "/transport",
                                "poll"));

        assertThat(launches(runner)).singleElement().satisfies(TransportFenceTest::opensNothing);
    }

    private static void opensNothing(final Command command) {
        assertThat(forwardedPorts(command)).as("ports of this machine").containsExactly("none");
        assertThat(accepts(command)).as("addresses").containsExactly("oifname \"lo\" accept");
    }

    private static List<String> forwardedPorts(final Command command) {
        final List<String> ports = new ArrayList<>();
        final List<String> arguments = command.arguments();
        for (int index = 0; index < arguments.indexOf("--"); index++) {
            if ("-T".equals(arguments.get(index))) ports.add(arguments.get(index + 1));
        }
        return ports;
    }

    @Test
    void aDeclaredGatewayCannotBeTranslatedIntoTheHostsLoopback() {
        // Harm: allowing a gateway literal accidentally grants the account's local services.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(runner, List.of("192.0.2.1"), false).run(verb("/transport", "members"));

        assertThat(launches(runner).getFirst().arguments())
                .as("a declared address must keep its destination on the host side of pasta")
                .containsSubsequence("--map-host-loopback", "none", "--map-guest-addr", "none");
    }

    @Test
    void anOfflineProjectCannotOpenAnExternalReachEvenWhenTheTransportNamesIt() {
        // Harm: a stale or mistaken reach opens an offline project's network.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(runner, List.of("192.0.2.10", "2001:db8::10", "server.example.org"), true)
                .run(verb("/transport", "members"));

        assertThat(scriptOf(launches(runner).getFirst()))
                .as("offline rules have one accept, for namespace loopback alone")
                .contains("policy drop;", "oifname \"lo\" accept")
                .doesNotContain(
                        "ip daddr",
                        "ip6 daddr",
                        "icmpv6",
                        "192.0.2.10",
                        "2001:db8",
                        "server.example.org");
    }

    @Test
    void neighborDiscoveryCannotOpenOtherIcmpv6TypesOrGlobalTraffic() {
        // Harm: an IPv6 discovery exception opens arbitrary control traffic beyond declared
        // reaches.
        final FakeCommandRunner runner = new FakeCommandRunner();

        fence(runner, List.of("2001:db8::10"), false).run(verb("/transport", "members"));

        final String script = scriptOf(launches(runner).getFirst());
        assertThat(script.lines().map(String::strip).filter(line -> line.endsWith(" accept")))
                .as("only loopback, the declared reach and bounded discovery traffic pass")
                .containsExactly(
                        "oifname \"lo\" accept",
                        "ip6 hoplimit 255 ip6 saddr fe80::/10 icmpv6 type { 133, 134, 135, 136 }"
                                + " accept",
                        "ip6 hoplimit 255 ip6 daddr fe80::/10 icmpv6 type { 133, 134, 135, 136 }"
                                + " accept",
                        "ip6 daddr 2001:db8:0:0:0:0:0:10 accept");
        assertThat(script)
                .as("other IPv6 traffic beyond the declared reach falls through to the drop policy")
                .contains("type filter hook output priority filter; policy drop;")
                .doesNotContain("policy accept", "ct state");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "[server.example.org]:443",
                "192.0.2.999",
                "",
                "192.0.2.0/24",
                "192.0.2.1; accept",
                "192.0.2.1\naccept",
                "fe80::1%lo",
                "[::1].example.org",
                "192.0.2.10:0",
                "192.0.2.10:65536"
            })
    void anUnsupportedReachCannotInjectRulesOrSilentlyRunUnfenced(final String reach) {
        // Harm: interpreting an invalid reach as nft syntax widens the allow-list.
        final FakeCommandRunner runner = new FakeCommandRunner();

        assertThatThrownBy(
                        () ->
                                fence(runner, List.of(reach), false)
                                        .run(verb("/transport", "members")))
                .as("unsupported reaches refuse before any process starts")
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("literal");
        assertThat(runner.invocations()).as("no fallback starts the verb").isEmpty();
    }

    @Test
    void missingPastaRefusesWithoutStartingTheVerb() {
        // Harm: a machine lacking the namespace helper runs a transport on the host network.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final TransportFence fenced =
                new TransportFence(
                        runner,
                        List.of(),
                        false,
                        name -> {
                            if ("pasta".equals(name))
                                throw new UncheckedIOException(new IOException("pasta is missing"));
                            return Path.of("/usr/bin", name);
                        });

        assertThatThrownBy(() -> fenced.run(verb("/transport", "members")))
                .as("the refusal names the missing dependency")
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("pasta");
        assertThat(runner.invocations()).as("no unfenced fallback").isEmpty();
    }

    @Test
    void missingSetprivRefusesRatherThanRunningTheVerbWithTheNamespacesCapabilities() {
        // Harm: a verb keeps CAP_NET_ADMIN in pasta's namespace and flushes its own fence.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final TransportFence fenced =
                new TransportFence(
                        runner,
                        List.of(),
                        false,
                        name -> {
                            if ("setpriv".equals(name))
                                throw new UncheckedIOException(
                                        new IOException("setpriv is missing"));
                            return Path.of("/usr/bin", name);
                        });

        assertThatThrownBy(() -> fenced.run(verb("/transport", "members")))
                .as("the refusal names the missing dependency")
                .isInstanceOf(CommandException.class)
                .hasMessageContaining("setpriv");
        assertThat(runner.invocations()).as("no verb runs with its capabilities").isEmpty();
    }

    @Test
    void failingPastaCannotFallBackToTheHostNetwork() {
        // Harm: a namespace creation failure is mistaken for permission to run without one.
        final FakeCommandRunner runner =
                new FakeCommandRunner().failing("/usr/bin/pasta", 1, "namespace refused");

        final CommandResult result =
                fence(runner, List.of(), false).run(verb("/transport", "members"));

        assertThat(result.exitCode()).as("the namespace failure is returned").isEqualTo(1);
        assertThat(launches(runner)).as("only the fenced launch was attempted").hasSize(1);
    }

    @Test
    void wrappingCannotLoseCredentialsInputLimitsOrLiveDiagnostics() {
        // Harm: the wrapper leaks credentials into arguments or drops a timeout or stderr stream.
        final List<String> lines = new ArrayList<>();
        final List<Command> seen = new ArrayList<>();
        final CommandRunner runner =
                new CommandRunner() {
                    @Override
                    public CommandResult run(final Command command) {
                        assertThat(command.arguments())
                                .as("only the help probe uses the non-streaming overload")
                                .containsExactly("/usr/bin/pasta", "--help");
                        assertThat(command.input()).isNull();
                        assertThat(command.binaryInput()).isNull();
                        assertThat(command.environment()).doesNotContainKey("TRANSPORT_CREDENTIAL");
                        return new CommandResult(command, 0, "  --map-host-loopback ADDR\n", "");
                    }

                    @Override
                    public CommandResult run(
                            final Command command,
                            final java.util.function.Consumer<String> output) {
                        seen.add(command);
                        output.accept("arriving now");
                        return new CommandResult(command, 75, "answer", "arriving now");
                    }
                };
        final byte[] input = "fixture input".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        final Command verb =
                verb("/transport", "members", "a 'quoted' $(argument)")
                        .withChosenEnvironment(Map.of("LANG", "C.UTF-8"))
                        .withEnvironment(Map.of("TRANSPORT_CREDENTIAL", "fixture value"))
                        .withBinaryInput(input)
                        .in(dir)
                        .withTimeout(Duration.ofSeconds(7));

        final CommandResult result = fence(runner, List.of(), false).run(verb, lines::add);

        final Command wrapped = seen.getFirst();
        assertThat(wrapped.binaryInput()).as("stdin remains the verb's, not nft's").isSameAs(input);
        assertThat(wrapped.environment())
                .as("the chosen environment is retained")
                .isEqualTo(verb.environment());
        assertThat(wrapped.inheritsEnvironment()).as("caller environment stays excluded").isFalse();
        assertThat(wrapped.workingDirectory())
                .as("relative paths retain their meaning")
                .isEqualTo(dir);
        assertThat(wrapped.timeout())
                .as("the verb cannot outlive its limit")
                .isEqualTo(verb.timeout());
        assertThat(wrapped.arguments())
                .as("arguments remain data")
                .endsWith("/transport", "members", "a 'quoted' $(argument)");
        assertThat(wrapped.describe())
                .as("credentials never become arguments")
                .doesNotContain("fixture value", "fixture input");
        assertThat(lines)
                .as("diagnostics arrive through the streaming overload")
                .containsExactly("arriving now");
        assertThat(result.exitCode()).as("temporary failures retain their meaning").isEqualTo(75);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "fixture text")
    void absentBinaryInputCannotReplaceTextOrBecomeAnEmptyByteInput(final @Nullable String input) {
        // Harm: wrapping loses stdin credentials or turns absent input into a different input mode.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final Command verb = verb("/transport", "members");
        final Command given = input == null ? verb : verb.withInput(input);

        fence(runner, List.of(), false).run(given);

        final Command wrapped = launches(runner).getFirst();
        assertThat(wrapped.input())
                .as("text input, including empty or absent text, is preserved")
                .isEqualTo(input);
        assertThat(wrapped.binaryInput()).as("null remains no binary input").isNull();
        assertThat(wrapped.timeout()).as("an absent per-command limit stays absent").isNull();
    }

    @Test
    void aFailedRulesetLoadCannotExecuteTheTransport() throws IOException {
        // Harm: a missing or broken nft leaves the namespace unrestricted when the verb starts.
        final Path nft = script("nft", "exit 42\n");
        final Path ran = dir.resolve("verb-ran");
        final Command wrapped =
                new TransportFence(
                                new FakeCommandRunner(),
                                List.of(),
                                false,
                                name ->
                                        "nft".equals(name)
                                                ? nft
                                                : "setpriv".equals(name)
                                                        ? setpriv()
                                                        : Path.of("/bin/sh"))
                        .command(
                                Command.of(
                                        "/bin/sh", "-c", "touch \"$1\"", "verb", ran.toString()));

        final CommandResult result = new ProcessCommandRunner().run(withoutPasta(wrapped));

        assertThat(result.exitCode()).as("nft's failure stops the wrapper").isEqualTo(42);
        assertThat(ran).as("the verb never ran").doesNotExist();
    }

    @Test
    void theRulesetCannotConsumeTheVerbsInputOrInterpretItsArguments() throws IOException {
        // Harm: stdin credentials are lost or an argument is executed by the shell wrapper.
        final Path rules = dir.resolve("loaded-rules");
        final Path nft = script("nft", "cat > '" + rules + "'\n");
        final String argument = "$(touch " + dir.resolve("injected") + ") ' ; false";
        final Command wrapped =
                new TransportFence(
                                new FakeCommandRunner(),
                                List.of("192.0.2.10"),
                                false,
                                name ->
                                        "nft".equals(name)
                                                ? nft
                                                : "setpriv".equals(name)
                                                        ? setpriv()
                                                        : Path.of("/bin/sh"))
                        .command(
                                Command.of(
                                                "/bin/sh",
                                                "-c",
                                                "cat; printf '%s' \"$1\"; exit 75",
                                                "verb",
                                                argument)
                                        .withInput("fixture stdin\n"));

        final CommandResult result = new ProcessCommandRunner().run(withoutPasta(wrapped));

        assertThat(result.exitCode()).as("the verb's status survives exec").isEqualTo(75);
        assertThat(result.standardOutput())
                .as("nft consumes only its rules, not the verb's stdin")
                .isEqualTo("fixture stdin\n" + argument);
        assertThat(Files.readString(rules))
                .as("nft received the actual ruleset")
                .contains("ip daddr 192.0.2.10 accept")
                .doesNotContain("fixture stdin");
        assertThat(dir.resolve("injected")).as("arguments cannot become shell code").doesNotExist();
    }

    private TransportFence fence(
            final CommandRunner runner, final List<String> reaches, final boolean offline) {
        return fence(
                runner,
                reaches,
                offline,
                name -> {
                    throw new AssertionError("Unexpected DNS lookup: " + name);
                },
                dir.resolve("absent-resolv.conf"));
    }

    private static TransportFence fence(
            final CommandRunner runner,
            final List<String> reaches,
            final boolean offline,
            final TransportFence.Resolver resolver,
            final Path resolvConf) {
        final CollectorNames names = new CollectorNames(System::nanoTime);
        return new TransportFence(
                runner,
                reaches,
                offline,
                name -> Path.of("/usr/bin", name),
                resolver,
                resolvConf,
                host -> names.address(host, resolver, java.time.Duration.ofSeconds(10)));
    }

    private Path resolvConf(final String configuration) throws IOException {
        return Files.writeString(dir.resolve("resolv.conf"), configuration);
    }

    /** Help probes do not start a namespace or a transport. */
    private static List<Command> launches(final FakeCommandRunner runner) {
        return runner.invocations().stream()
                .filter(command -> !command.arguments().equals(List.of("/usr/bin/pasta", "--help")))
                .toList();
    }

    private static List<String> accepts(final Command command) {
        return scriptOf(command)
                .lines()
                .map(String::strip)
                .filter(line -> line.endsWith(" accept"))
                .toList();
    }

    private static String scriptOf(final Command command) {
        return command.arguments().get(command.arguments().indexOf("-c") + 1);
    }

    private static Command withoutPasta(final Command command) {
        final Command unwrapped =
                new Command(
                        command.arguments()
                                .subList(
                                        command.arguments().indexOf("--") + 1,
                                        command.arguments().size()),
                        command.workingDirectory(),
                        command.environment(),
                        command.input(),
                        command.inheritsEnvironment());
        final byte @Nullable [] binaryInput = command.binaryInput();
        final Command withInput =
                binaryInput == null ? unwrapped : unwrapped.withBinaryInput(binaryInput);
        final @Nullable Duration timeout = command.timeout();
        return timeout == null ? withInput : withInput.withTimeout(timeout);
    }

    /** Stands in for setpriv: drops its own options up to {@code --} and runs the rest. */
    private Path setpriv() {
        try {
            return script(
                    "setpriv", "while [ \"$1\" != -- ]; do shift; done\nshift\nexec \"$@\"\n");
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private Path script(final String name, final String body) throws IOException {
        final Path file = Files.writeString(dir.resolve(name), "#!/bin/sh\n" + body);
        assertThat(file.toFile().setExecutable(true))
                .as("the fixture executable is usable")
                .isTrue();
        return file;
    }
}
