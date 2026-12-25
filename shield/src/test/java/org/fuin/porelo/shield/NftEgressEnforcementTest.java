package org.fuin.porelo.shield;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link NftEgressEnforcement}: the interface's calls reach the firewall as the same
 * command lines as before it existed, only through a handle rebuilt from the runtime's answer, and
 * only while the task's process is the one that handle was made for.
 */
class NftEgressEnforcementTest {

    private static final String CONTAINER = "porelo-uc-shell";

    /** A guarded task's rules with a gate, a host service and one upstream. */
    private static final EgressRules RULES =
            new EgressRules(
                    SecurityClass.GUARDED,
                    List.of(
                            new HostEndpoint(
                                    "gate", "169.254.1.2", 3000, Destination.Protocol.TCP)),
                    "169.254.1.2",
                    List.of("forge.test"));

    /**
     * What {@code nft list table netdev porelo} showed after loading {@link #RULES}' ruleset, in a
     * namespace of its own ({@code unshare -rn}), with one address a person allowed since.
     */
    private static final String LISTED =
            """
            table netdev porelo {
            \tset allowed_v4 {
            \t\ttype ipv4_addr
            \t\tflags interval
            \t\telements = { 203.0.113.9 }
            \t}

            \tset allowed_v6 {
            \t\ttype ipv6_addr
            \t\tflags interval
            \t}

            \tset allowed_ports {
            \t\ttype inet_service
            \t\telements = { 80, 443 }
            \t}

            \tset asked_udp {
            \t\ttype ipv4_addr
            \t\tcounter
            \t\telements = { 10.0.0.53 counter packets 3 bytes 186,
            \t\t\t     10.0.0.54 counter packets 0 bytes 0 }
            \t}

            \tset asked_tcp {
            \t\ttype ipv4_addr
            \t\tcounter
            \t}

            \tchain egress {
            \t\ttype filter hook egress device "eth0" priority filter; policy drop;
            \t\tether type arp accept
            \t\ticmpv6 type { nd-neighbor-solicit, nd-neighbor-advert } accept
            \t\tip daddr 169.254.1.2 tcp dport 3000 accept
            \t\tip daddr 169.254.1.2 tcp dport 443 accept
            \t\tip daddr @allowed_v4 tcp dport @allowed_ports accept
            \t\tip6 daddr @allowed_v6 tcp dport @allowed_ports accept
            \t\ticmpv6 type { mld-listener-report, mld-listener-done, nd-router-solicit, mld2-listener-report } drop
            \t\tudp dport 53 ip daddr @asked_udp continue
            \t\ttcp dport 53 ip daddr @asked_tcp continue
            \t\tlog prefix "porelo-drop " group 1 queue-threshold 1
            \t}
            }
            """;

    @TempDir Path states;

    /** Stands in for the kernel's {@code /proc}. */
    @TempDir Path proc;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private NftEgressEnforcement enforcement;

    @BeforeEach
    void running() throws java.io.IOException {
        // As the hook recorded them when the container started.
        interfaces("eth0\n");
        present("eth0");
        final RecordingRuntime.Task task = new RecordingRuntime.Task(CONTAINER, "c0ffee");
        task.running = true;
        task.pid = 4711;
        runtime.state().tasks.put(CONTAINER, task);
        enforcement =
                new NftEgressEnforcement(
                        runner,
                        () -> runtime,
                        states::resolve,
                        name -> Path.of("/usr/sbin", name),
                        proc);
    }

    @Test
    void theBlockRequiresNftAndAChangeRequiresNsenter() {
        // A machine check renders only what is listed here: a program left out is a program the
        // check stops asking for, and a machine without it would read as ready.
        final List<EgressEnforcement.Requirement> required = enforcement.requirements();

        assertThat(required)
                .filteredOn(EgressEnforcement.Requirement.Program.class::isInstance)
                .map(EgressEnforcement.Requirement.Program.class::cast)
                .extracting(
                        EgressEnforcement.Requirement.Program::need,
                        EgressEnforcement.Requirement.Program::program)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                EgressEnforcement.Requirement.Need.BLOCK, "nft"),
                        org.assertj.core.groups.Tuple.tuple(
                                EgressEnforcement.Requirement.Need.CHANGE, "nsenter"));
    }

    @Test
    void oneRuntimeAnswersForAHandleFromItsMakingToItsLastCheck() {
        // Each read of the supplier may build a runtime anew: the handle keeps the one it was made
        // with, so its process is checked by the runtime that found it.
        final int[] reads = {0};
        final Enforced handle =
                new NftEgressEnforcement(
                                runner,
                                () -> reads[0]++ == 0 ? runtime : new RecordingRuntime(),
                                states::resolve,
                                name -> Path.of("/usr/sbin", name),
                                proc)
                        .enforced(CONTAINER)
                        .orElseThrow();

        handle.allow(Destination.host("1.1.1.1"));

        assertThat(reads[0]).isEqualTo(1);
        assertThat(runner.only("nft").describe()).contains("add element");
    }

    @Test
    void anUnreachableRuntimeIsAnEnforcementFailureBeforeAnyBlockChange() {
        runtime.state().refusing.put("idOf", "runtime is offline");

        assertThatThrownBy(() -> enforcement.enforced(CONTAINER))
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining("runtime is offline")
                .hasCauseInstanceOf(org.fuin.porelo.runtime.RuntimeUnreachable.class);
        assertThat(runtime.state().asked).containsExactly("idOf " + CONTAINER);
        assertThat(runner.invocations()).isEmpty();
    }

    @Test
    void aRuntimeWithoutTheProcessRoleIsAnEnforcementFailureNotAMissingBlock() {
        // "No block" for a task that runs, but whose process the runtime tells nobody, would let a
        // withdrawal take a name out of the records while its firewall still lets the task reach
        // it.
        final org.fuin.porelo.runtime.recording.LackingRuntime lacking =
                org.fuin.porelo.runtime.recording.LackingRuntime.withoutProcesses();
        final RecordingRuntime.Task task = new RecordingRuntime.Task(CONTAINER, "c0ffee");
        task.running = true;
        task.pid = 4711;
        lacking.state().tasks.put(CONTAINER, task);
        final org.fuin.porelo.runtime.container.RunMark run =
                lacking.containers().markOf(CONTAINER).orElseThrow();
        lacking.state().asked.clear();
        final NftEgressEnforcement over =
                new NftEgressEnforcement(
                        runner,
                        () -> lacking,
                        states::resolve,
                        name -> Path.of("/usr/sbin", name),
                        proc);

        assertThatThrownBy(() -> over.enforced(CONTAINER))
                .isInstanceOf(EnforcementException.class)
                .hasMessage(
                        "the block of porelo-uc-shell cannot be changed: this machine's container"
                                + " runtime has no process role, so no task's network can be"
                                + " entered");
        assertThatThrownBy(() -> over.enforced(CONTAINER, run))
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining("no process role");
        assertThat(lacking.state().asked).as("nothing asked of the runtime").isEmpty();
        assertThat(runner.invocations()).as("nothing reached the firewall").isEmpty();
    }

    @Test
    void anAllowIsTheSameCommandLineAsBeforeTheInterface() {
        handle().allow(Destination.host("1.1.1.1"));

        assertThat(runner.only("nft").describe())
                .isEqualTo(
                        "podman unshare /usr/sbin/nsenter --target 4711 --net"
                                + " /usr/sbin/nft add element netdev porelo allowed_v4 { 1.1.1.1 }");
    }

    @Test
    void aWithdrawalIsTheSameCommandLineAsBeforeTheInterface() {
        handle().withdraw(Destination.host("2606:50c0::1"));

        assertThat(runner.only("nft").describe())
                .isEqualTo(
                        "podman unshare /usr/sbin/nsenter --target 4711 --net"
                                + " /usr/sbin/nft delete element netdev porelo allowed_v6"
                                + " { 2606:50c0::1 }");
    }

    @Test
    void theHandleIsRebuiltFromTheRuntimesAnswerAboutTheContainer() {
        assertThat(handle().container()).isEqualTo("c0ffee");
        assertThat(runtime.state().asked).contains("markOf c0ffee");
    }

    @Test
    void aRestartedContainerIsNotChangedThroughTheOldHandle() {
        final Enforced handle = handle();
        // The same container, started again: its process has another start instant, and may well
        // have another process's id.
        runtime.state().tasks.get(CONTAINER).started = 200;

        assertThatThrownBy(() -> handle.allow(Destination.host("1.1.1.1")))
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining("this handle was made for has ended");
        assertThat(runner.invocations()).as("nothing reached the firewall").isEmpty();
    }

    @Test
    void aTaskTheRuntimeCannotSayHasEndedIsAnEnforcementFailureNotAMissingBlock() {
        // "No block" would let a withdrawal take a name out of the records while the firewall of
        // a task that still runs lets it reach that name.
        runtime.state().tasks.get(CONTAINER).running = false;
        runtime.state().refusing.put("markOf", "runtime is offline");

        assertThatThrownBy(() -> enforcement.enforced(CONTAINER))
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining("could not be asked");
        assertThat(runner.invocations()).isEmpty();
    }

    @Test
    void anAnswerForARunThatEndedAppliesToNothingInTheRunAfterIt() {
        final org.fuin.porelo.runtime.container.RunMark earlier =
                runtime.containers().markOf(CONTAINER).orElseThrow();
        // Stopped and started again under the same name: another run, with another process.
        runtime.containers().stop(CONTAINER);
        runtime.state().tasks.get(CONTAINER).pid = 4712;
        runtime.state().tasks.get(CONTAINER).started = 200;
        runtime.containers().start(CONTAINER);

        assertThat(enforcement.enforced(CONTAINER, earlier))
                .as("the earlier run's handle")
                .isEmpty();
        assertThat(runner.invocations()).as("nothing reached the firewall").isEmpty();
        assertThat(enforcement.enforced(CONTAINER, runtime.containers().markOf(CONTAINER).get()))
                .as("the run that goes on has its handle")
                .isPresent();
    }

    @Test
    void aRunTheRuntimeCannotAnswerForIsAnEnforcementFailureNotAnEndedRun() {
        final org.fuin.porelo.runtime.container.RunMark run =
                runtime.containers().markOf(CONTAINER).orElseThrow();
        runtime.state().refusing.put("ask", "runtime is offline");

        assertThatThrownBy(() -> enforcement.enforced(CONTAINER, run))
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining("could not be asked");
        assertThat(runner.invocations()).isEmpty();
    }

    @Test
    void aContainerTheRuntimeSaysIsGoneIsNotLookedUpAgainByItsName() {
        runtime.state().tasks.remove(CONTAINER);

        assertThat(enforcement.enforced(CONTAINER)).isEmpty();
        assertThat(runtime.state().asked)
                .as("asked once, for its id, and never again by the name")
                .containsExactly("idOf " + CONTAINER);
        assertThat(runner.invocations()).isEmpty();
    }

    @Test
    void aContainerThatDoesNotRunHasNoHandleAndNothingToChange() {
        runtime.state().tasks.get(CONTAINER).running = false;

        assertThat(enforcement.enforced(CONTAINER)).isEmpty();
        assertThat(runner.invocations()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.0.0.0/0", "::/0", "1.2.3.4 }; echo marker", "example.org", ""})
    void anythingButOneAddressIsRefusedBeforeTheFirewallSeesIt(final String address) {
        // The sets take intervals, so a range opened everything, and nft reads ';' in its arguments
        // as a next command.
        final Enforced handle = handle();

        assertThatThrownBy(() -> handle.allow(Destination.host(address)))
                .as("an allow must not reach the firewall with more than one address")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> handle.withdraw(Destination.host(address)))
                .as("a withdrawal must not reach the firewall with more than one address")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(runner.invocations()).as("invalid addresses reach no process").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"UDP 0", "TCP 443", "UDP 443"})
    void aDestinationTheSetsCannotExpressIsRefusedAndNothingRuns(final String form) {
        // The sets hold addresses, opened over TCP on each port the rules open: a protocol or a
        // port of its own would be widened to that.
        final String[] parts = form.split(" ");
        final Destination destination =
                new Destination(
                        Destination.Protocol.valueOf(parts[0]),
                        "198.51.100.7",
                        Integer.parseInt(parts[1]));
        final Enforced handle = handle();

        assertThatThrownBy(() -> handle.allow(destination))
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining(form.startsWith("UDP") ? "UDP" : "port 443");
        assertThatThrownBy(() -> handle.withdraw(destination))
                .isInstanceOf(EnforcementException.class);
        assertThat(runner.invocations()).as("no nft ran").isEmpty();
    }

    @Test
    void aProcessReplacedWhileTheFirewallChangedIsAFailedAllow() {
        final RecordingRuntime.Task task = runtime.state().tasks.get(CONTAINER);
        // The container is started again just as nft returns: the change may have reached the
        // namespace of a process the handle was not made for.
        final FakeCommandRunner restarting =
                new FakeCommandRunner() {
                    @Override
                    public org.fuin.porelo.core.process.CommandResult run(
                            final org.fuin.porelo.core.process.Command command) {
                        final org.fuin.porelo.core.process.CommandResult result =
                                super.run(command);
                        task.started = 200;
                        return result;
                    }
                };
        final Enforced handle =
                new NftEgressEnforcement(
                                restarting,
                                () -> runtime,
                                states::resolve,
                                name -> Path.of("/usr/sbin", name),
                                proc)
                        .enforced(CONTAINER)
                        .orElseThrow();

        assertThatThrownBy(() -> handle.allow(Destination.host("198.51.100.7")))
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining("this handle was made for has ended");
        assertThat(restarting.only("nft").describe()).contains("add element");
    }

    @Test
    void theLoadedRulesAsNftShowsThemAreTheDecidedOnes() {
        runner.answering("nft", LISTED);

        assertThat(handle().verify(RULES))
                .as("an address a person allowed since is no difference")
                .isEmpty();
        assertThat(runner.only("nft").describe())
                .isEqualTo(
                        "podman unshare /usr/sbin/nsenter --target 4711 --net"
                                + " /usr/sbin/nft list ruleset");
    }

    @Test
    void aRuleTheStartDidNotDecideOrOneMissingIsADifference() {
        runner.answering(
                "nft",
                LISTED.replace(
                                "\t\tether type arp accept\n",
                                "\t\tether type arp accept\n\t\tip daddr 0.0.0.0/0 accept\n")
                        .replace("\t\tip daddr 169.254.1.2 tcp dport 443 accept\n", ""));

        assertThat(handle().verify(RULES))
                .containsExactly(
                        "missing: ip daddr 169.254.1.2 tcp dport 443 accept",
                        "not decided: ip daddr 0.0.0.0/0 accept");
    }

    @Test
    void noTableOfPorelosLoadedIsADifference() {
        runner.answering("nft", "table inet other {\n}\n");

        assertThat(handle().verify(RULES))
                .containsExactly("no table of Porelo's with its chain is loaded in c0ffee");
    }

    @Test
    void theLoadedRulesAreComparedWithTheRulesTheStartRecorded() throws Exception {
        // A resume decides no rules: it compares with the file its start wrote, and an address
        // a person allowed since is no difference.
        final Path recorded =
                enforcement
                        .prepare(Files.createDirectories(states.resolve(CONTAINER)), RULES)
                        .rules();
        runner.answering("nft", LISTED);

        assertThat(handle().verify(recorded)).isEmpty();
        assertThat(runner.only("nft").describe())
                .isEqualTo(
                        "podman unshare /usr/sbin/nsenter --target 4711 --net"
                                + " /usr/sbin/nft list ruleset");
    }

    @Test
    void aRuleMissingFromTheRecordedOnesIsADifference() throws Exception {
        final Path recorded =
                enforcement
                        .prepare(Files.createDirectories(states.resolve(CONTAINER)), RULES)
                        .rules();
        runner.answering(
                "nft", LISTED.replace("\t\tip daddr 169.254.1.2 tcp dport 443 accept\n", ""));

        assertThat(handle().verify(recorded))
                .containsExactly("missing: ip daddr 169.254.1.2 tcp dport 443 accept");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "table netdev porelo {\n\tchain egress {\n",
                "table inet porelo {\n}\n",
                "table netdev porelo {\n\tset allowed_ports {\n\t\telements = { 80, 443 }\n\t}\n}\n"
            })
    void aRecordThatHoldsNoTableOfPorelosIsRefusedBeforeAnythingEntersTheTask(final String record)
            throws Exception {
        // Compared with it, an empty listing would pass a namespace with no rules at all.
        final Path recorded =
                Files.writeString(
                        Files.createDirectories(states.resolve(CONTAINER))
                                .resolve(NftEgressEnforcement.RULES_FILE),
                        record);
        runner.answering("nft", "");

        assertThatThrownBy(() -> handle().verify(recorded))
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining("no table of Porelo's");
        assertThat(runner.invocations()).as("nothing entered the task").isEmpty();
    }

    @Test
    void aMissingRecordIsRefusedBeforeAnythingEntersTheTask() {
        final Path recorded = states.resolve(CONTAINER).resolve(NftEgressEnforcement.RULES_FILE);

        assertThatThrownBy(() -> handle().verify(recorded))
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining("cannot be read");
        assertThat(runner.invocations()).as("nothing entered the task").isEmpty();
    }

    @Test
    void aProcessReplacedBeforeTheListingIsAFailedVerifyAndNothingEntersIt() throws Exception {
        final Path recorded =
                enforcement
                        .prepare(Files.createDirectories(states.resolve(CONTAINER)), RULES)
                        .rules();
        final Enforced handle = handle();
        runtime.state().tasks.get(CONTAINER).started = 200;

        assertThatThrownBy(() -> handle.verify(recorded))
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining("this handle was made for has ended");
        assertThat(runner.invocations()).as("nothing entered the task").isEmpty();
    }

    @Test
    void preparingWritesTheRulesTheHooksLoad() throws Exception {
        final Path state = Files.createDirectories(states.resolve(CONTAINER));

        final EgressEnforcement.Prepared prepared = enforcement.prepare(state, RULES);

        assertThat(Files.readString(prepared.rules())).isEqualTo(RULES.ruleset());
        assertThat(prepared.decided()).as("what the start compares with").isEqualTo(RULES);
        assertThat(runner.invocations()).as("nothing runs before the container exists").isEmpty();
    }

    @Test
    void theProbeAndWhatWasRefusedAreTheRuntimesAndTheReadersOwn() {
        runtime.state().probe = new ProbeResult.Open("192.0.2.1:443");

        assertThat(
                        enforcement.probe(
                                CONTAINER,
                                new TaskNetwork.Target(
                                        "169.254.1.2",
                                        "127.0.0.1",
                                        5301,
                                        "its resolver",
                                        false,
                                        List.of("example.com"),
                                        List.of()),
                                (listeners, canary) -> {}))
                .isEqualTo(new ProbeResult.Open("192.0.2.1:443"));
        assertThat(enforcement.blocked(CONTAINER))
                .isEqualTo(states.resolve(CONTAINER).resolve("events.jsonl"));
    }

    private static final String BEFORE = counts("10.0.0.53 counter packets 3 bytes 186", "");

    /** A listing of the table with these elements in the two counting sets. */
    private static String counts(final String udp, final String tcp) {
        return "table netdev porelo {\n"
                + set("asked_udp", udp)
                + set("asked_tcp", tcp)
                + "\tchain egress {\n\t}\n}\n";
    }

    private static String set(final String name, final String elements) {
        return "\tset "
                + name
                + " {\n\t\ttype ipv4_addr\n\t\tcounter\n"
                + (elements.isEmpty() ? "" : "\t\telements = { " + elements + " }\n")
                + "\t}\n";
    }

    /**
     * Probes with these upstreams; the listing is the first before the probe and the last after.
     */
    private ProbeResult probed(final String before, final String after, final String... upstreams) {
        runner.answering("list table netdev porelo", before);
        final ProbeResult shown = runtime.state().probe;
        runtime.state().probing =
                () -> {
                    runner.answering("list table netdev porelo", after);
                    return shown;
                };
        return enforcement.probe(
                CONTAINER,
                new TaskNetwork.Target(
                        "169.254.1.2",
                        "127.0.0.1",
                        5301,
                        "its resolver",
                        false,
                        List.of("example.com"),
                        List.of(upstreams)),
                (listeners, canary) -> {});
    }

    private static String element(final String address, final int packets) {
        return address + " counter packets " + packets + " bytes " + packets * 62;
    }

    @Test
    void aResolverIsClosedOnlyWhenARefusedQueryWasCountedForEachProtocol() {
        final String before = counts(element("10.0.0.53", 3), element("10.0.0.53", 0));

        assertThat(
                        probed(
                                before,
                                counts(element("10.0.0.53", 4), element("10.0.0.53", 1)),
                                "10.0.0.53"))
                .isEqualTo(new ProbeResult.Holds());
        assertThat(
                        probed(
                                before,
                                counts(element("10.0.0.53", 3), element("10.0.0.53", 1)),
                                "10.0.0.53"))
                .as("an old count that did not rise, and one of the other protocol")
                .isEqualTo(
                        new ProbeResult.Unreadable(
                                "the firewall counted no refused query to 10.0.0.53:53 over udp, so"
                                        + " it is not shown to be closed; run 'porelo doctor', and"
                                        + " start again"));
        assertThat(
                        probed(
                                before,
                                counts(element("10.0.0.53", 4), element("10.0.0.53", 0)),
                                "10.0.0.53"))
                .extracting(Object::toString)
                .asString()
                .contains("10.0.0.53:53 over tcp")
                .doesNotContain("over udp");
    }

    @Test
    void everyAskedResolverNeedsACountOfItsOwn() {
        final String before =
                counts(
                        element("10.0.0.53", 0) + ",\n\t\t\t     " + element("110.0.0.53", 0),
                        element("10.0.0.53", 0) + ", " + element("110.0.0.53", 0));
        final String after =
                counts(
                        element("10.0.0.53", 0) + ",\n\t\t\t     " + element("110.0.0.53", 1),
                        element("10.0.0.53", 1) + ", " + element("110.0.0.53", 1));

        assertThat(probed(before, after, "10.0.0.53", "110.0.0.53"))
                .extracting(Object::toString)
                .asString()
                .contains(" 10.0.0.53:53 over udp")
                .doesNotContain("110.0.0.53:53");
        assertThat(probed(before, after, "110.0.0.53")).isEqualTo(new ProbeResult.Holds());
        assertThat(probed(before, after, "10.0.0.5"))
                .as("one the listing does not name")
                .isInstanceOf(ProbeResult.Unreadable.class);
    }

    @Test
    void theElementsAreReadHoweverNftBreaksThem() {
        final String broken = "\n\t\t\t10.0.0.53 counter\n\t\t\tpackets %d bytes 62,\n\t\t";

        assertThat(
                        probed(
                                counts(broken.formatted(0), broken.formatted(0)),
                                counts(broken.formatted(1), broken.formatted(1)),
                                "10.0.0.53"))
                .isEqualTo(new ProbeResult.Holds());
    }

    @Test
    void theResolversAreCountedInBothSetsOfTheRunsOwnNetwork() {
        probed(BEFORE, BEFORE, "10.0.0.53", "10.0.0.54", "10.0.0.53");

        assertThat(runner.invocations().get(0).describe())
                .isEqualTo(
                        "podman unshare /usr/sbin/nsenter --target 4711 --net /usr/sbin/nft"
                                + " add element netdev porelo asked_udp { 10.0.0.53, 10.0.0.54 };"
                                + " add element netdev porelo asked_tcp { 10.0.0.53, 10.0.0.54 }");
    }

    @Test
    void whatTheTaskReachedIsSaidWhateverTheCounts() {
        final ProbeResult open = new ProbeResult.Open("the upstream resolver 10.0.0.53:53");
        runtime.state().probe = open;
        final String risen = counts(element("10.0.0.53", 9), element("10.0.0.53", 9));

        assertThat(probed(BEFORE, risen, "10.0.0.53")).as("counted").isEqualTo(open);
        runner.failing("add element", 1, "Error: No such file or directory");
        assertThat(probed(BEFORE, risen, "10.0.0.53")).as("not countable").isEqualTo(open);
    }

    @Test
    void whatCannotBeCountedIsNotShownClosed() {
        final String risen = counts(element("10.0.0.53", 9), element("10.0.0.53", 9));
        final String none = counts(element("10.0.0.53", 0), element("10.0.0.53", 0));
        final String older = "table netdev porelo {\n\tchain egress {\n\t}\n}\n";

        assertThat(probed(older, risen, "10.0.0.53"))
                .extracting(Object::toString)
                .asString()
                .contains("no set asked_udp");
        assertThat(probed(none, "", "10.0.0.53"))
                .as("a listing that shows nothing")
                .isInstanceOf(ProbeResult.Unreadable.class);
        assertThat(probed(none, risen, "resolver.test } ; flush ruleset"))
                .as("no address")
                .isInstanceOf(ProbeResult.Unreadable.class);
        assertThat(runner.invocations()).noneMatch(command -> command.describe().contains("flush"));

        runner.failing("add element", 1, "Error: No such file or directory");
        assertThat(probed(none, risen, "10.0.0.53"))
                .as("sets that could not be filled")
                .isInstanceOf(ProbeResult.Unreadable.class);
    }

    @Test
    void aRunReplacedDuringTheProbeIsNotShownClosed() {
        final String none = counts(element("10.0.0.53", 0), element("10.0.0.53", 0));
        runner.answering("list table netdev porelo", none);
        runtime.state().probing =
                () -> {
                    runtime.state().tasks.get(CONTAINER).started = 200;
                    runner.answering(
                            "list table netdev porelo",
                            counts(element("10.0.0.53", 1), element("10.0.0.53", 1)));
                    return new ProbeResult.Holds();
                };

        assertThat(
                        enforcement.probe(
                                CONTAINER,
                                new TaskNetwork.Target(
                                        "169.254.1.2",
                                        "127.0.0.1",
                                        5301,
                                        "its resolver",
                                        false,
                                        List.of("example.com"),
                                        List.of("10.0.0.53")),
                                (listeners, canary) -> {}))
                .isInstanceOf(ProbeResult.Unreadable.class);
    }

    @Test
    void aRunReplacedDuringTheProbeOfItsOwnAddressesIsNotShownClosed() throws Exception {
        Files.writeString(
                Files.createDirectories(states.resolve(CONTAINER))
                        .resolve(org.fuin.porelo.wire.OwnAddresses.FILE),
                "10.0.0.53\n");
        runtime.state().probing =
                () -> {
                    runtime.state().tasks.get(CONTAINER).started = 200;
                    return new ProbeResult.Holds();
                };

        assertThat(
                        enforcement.probe(
                                CONTAINER,
                                new TaskNetwork.Target(
                                        "169.254.1.2",
                                        "127.0.0.1",
                                        5301,
                                        "its resolver",
                                        false,
                                        List.of("example.com"),
                                        List.of("10.0.0.53")),
                                (listeners, canary) -> {}))
                .isInstanceOf(ProbeResult.Unreadable.class);
    }

    @Test
    void anAddressOfTheTasksOwnNeedsNoCountAndOneLikeItDoes() throws Exception {
        final String none = counts(element("10.0.0.53", 0), element("10.0.0.53", 0));
        assertThat(probed(none, none, "10.0.0.53"))
                .as("with no record, nothing is the task's own")
                .isInstanceOf(ProbeResult.Unreadable.class);

        Files.writeString(
                states.resolve(CONTAINER).resolve(org.fuin.porelo.wire.OwnAddresses.FILE),
                "10.0.0.53\n127.0.0.1\n");

        assertThat(probed(none, none, "10.0.0.53")).isEqualTo(new ProbeResult.Holds());
        assertThat(probed(none, none, "10.0.0.5")).isInstanceOf(ProbeResult.Unreadable.class);
    }

    private void interfaces(final String recorded) throws java.io.IOException {
        Files.writeString(
                Files.createDirectories(states.resolve(CONTAINER))
                        .resolve(org.fuin.porelo.wire.EgressInterfaces.FILE),
                recorded);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\n", "eth0\neth0; flush ruleset\n", "eth0\neth0\n"})
    void aRecordOfTheInterfacesThatIsMissingOrNoneRefusesBeforeAnythingEntersTheTask(
            final String recorded) throws Exception {
        runner.answering("nft", LISTED);
        final Path rules =
                enforcement
                        .prepare(Files.createDirectories(states.resolve(CONTAINER)), RULES)
                        .rules();
        interfaces(recorded);

        assertThatThrownBy(() -> handle().verify(RULES))
                .as("a start")
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining("interfaces");
        assertThatThrownBy(() -> handle().verify(rules))
                .as("a resume")
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining("interfaces");
        Files.delete(states.resolve(CONTAINER).resolve("interfaces"));
        assertThatThrownBy(() -> handle().verify(RULES))
                .as("a start with none recorded")
                .isInstanceOf(EnforcementException.class);
        assertThatThrownBy(() -> handle().verify(rules))
                .as("a resume with none recorded")
                .isInstanceOf(EnforcementException.class);
        assertThat(runner.invocations()).as("nothing entered the task").isEmpty();
    }

    @Test
    void rulesThatStandOnOtherInterfacesThanTheRecordedOnesAreADifference() throws Exception {
        // One interface without the rules is a way out past all of them.
        interfaces("eth0\nwg0\n");
        present("eth0", "wg0");
        runner.answering("nft", LISTED);

        assertThat(handle().verify(RULES))
                .containsExactly(
                        "missing: type filter hook egress devices = { \"eth0\", \"wg0\" }"
                                + " priority filter; policy drop;",
                        "not decided: type filter hook egress devices = { \"eth0\" } priority"
                                + " filter; policy drop;");
    }

    @Test
    void severalInterfacesAreTheSameInWhateverOrderNftShowsThem() throws Exception {
        interfaces("eth0\nwg0\n");
        present("eth0", "wg0");
        runner.answering(
                "nft",
                LISTED.replace(
                        "device \"eth0\" priority", "devices = { \"wg0\", \"eth0\" } priority"));

        assertThat(handle().verify(RULES)).isEmpty();
    }

    @Test
    void aPolicyThatAcceptsIsADifference() {
        runner.answering("nft", LISTED.replace("policy drop;", "policy accept;"));

        assertThat(handle().verify(RULES)).isNotEmpty();
    }

    @Test
    void theBlockNamesTheFirstKernelWithItsHook() {
        assertThat(enforcement.requirements())
                .filteredOn(
                        requirement ->
                                requirement.need() == EgressEnforcement.Requirement.Need.BLOCK)
                .map(EgressEnforcement.Requirement.Program.class::cast)
                .extracting(EgressEnforcement.Requirement.Program::kernel)
                .containsExactly("5.16");
    }

    private Enforced handle() {
        return enforcement.enforced(CONTAINER).orElseThrow();
    }

    @Test
    void anInterfaceThatCameAfterTheRulesOrWentIsADifference() throws Exception {
        runner.answering("nft", LISTED);
        present("eth0", "wg0");

        assertThat(handle().verify(RULES))
                .as("no rule stands on the new one")
                .containsExactly(
                        "the task's network interfaces are eth0, wg0, not eth0 as its rules were"
                                + " loaded");
        final Path recorded = enforcement.prepare(states.resolve(CONTAINER), RULES).rules();
        assertThat(handle().verify(recorded)).as("a resume").hasSize(1);
        present("eth1");
        assertThat(handle().verify(RULES)).as("another in its place").hasSize(1);
    }

    @Test
    void interfacesThatCannotBeReadRefuse() throws Exception {
        runner.answering("nft", LISTED);
        for (final String odd : List.of("eth0:1", "lo:1", "lo")) {
            present(odd);
            assertThatThrownBy(() -> handle().verify(RULES))
                    .as(odd)
                    .isInstanceOf(EnforcementException.class)
                    .hasMessageContaining("network interfaces c0ffee has cannot be read");
        }
        Files.delete(proc.resolve("4711/net/dev"));

        assertThatThrownBy(() -> handle().verify(RULES))
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining("network interfaces c0ffee has cannot be read");
    }

    @Test
    void aRunThatEndsOnceItsInterfacesWereReadIsAFailedVerify() {
        runner.answering("nft", LISTED);
        final Enforced handle = handle();
        final int[] asked = {0};
        // Confirmed before the listing and before the interfaces, and no more after them.
        runtime.state().asking = () -> ++asked[0] <= 2;

        assertThatThrownBy(() -> handle.verify(RULES))
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining("this handle was made for has ended");
        assertThat(asked[0]).isEqualTo(3);
    }

    @Test
    void aListingWithoutTheChainHoldsNoRules() {
        // The ports are there, and nothing that drops.
        runner.answering("nft", LISTED.replaceAll("(?s)\\tchain egress \\{.*?\\n\\t\\}\\n", ""));

        assertThat(handle().verify(RULES))
                .containsExactly("no table of Porelo's with its chain is loaded in c0ffee");
    }

    @Test
    void interfacesAreTheSameWithAndWithoutQuotes() throws Exception {
        runner.answering("nft", LISTED.replace("device \"eth0\" ", "device eth0 "));
        assertThat(handle().verify(RULES)).as("one").isEmpty();

        interfaces("eth0\nwg0\n");
        present("eth0", "wg0");
        runner.answering("nft", LISTED.replace("device \"eth0\" ", "devices = { eth0, wg0 } "));
        assertThat(handle().verify(RULES)).as("several").isEmpty();
    }

    /** The interfaces the task's namespace has now, beside its loopback. */
    private void present(final String... names) throws java.io.IOException {
        final StringBuilder table = new StringBuilder("Inter-|\n face |\n    lo: 0 0\n");
        for (final String name : names) {
            table.append("  ").append(name).append(": 0 0\n");
        }
        Files.writeString(
                Files.createDirectories(proc.resolve("4711/net")).resolve("dev"), table.toString());
    }
}
