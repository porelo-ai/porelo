package org.fuin.porelo.shield;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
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
                    List.of("forge.test"),
                    List.of("192.168.1.1"),
                    List.of("example.test"),
                    List.of("refused.test"));

    /**
     * What {@code nft list table inet porelo} showed after loading {@link #RULES}' ruleset, in a
     * namespace of its own ({@code unshare -rn}), with one address the resolver added since.
     */
    private static final String LISTED =
            """
            table inet porelo {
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

            \tchain output {
            \t\ttype filter hook output priority filter; policy drop;
            \t\tct state established,related accept
            \t\toif "lo" accept
            \t\tip daddr 127.0.0.0/8 accept
            \t\tip daddr 169.254.1.2 tcp dport 3000 accept
            \t\tip daddr 169.254.1.2 tcp dport 443 accept
            \t\tip daddr 192.168.1.1 meta skuid 0 udp dport 53 accept
            \t\tip daddr 192.168.1.1 meta skuid 0 tcp dport 53 accept
            \t\tip daddr @allowed_v4 tcp dport @allowed_ports accept
            \t\tip6 daddr @allowed_v6 tcp dport @allowed_ports accept
            \t\tlog prefix "porelo-drop " group 1 queue-threshold 1
            \t}
            }
            """;

    @TempDir Path states;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private NftEgressEnforcement enforcement;

    @BeforeEach
    void running() {
        final RecordingRuntime.Task task = new RecordingRuntime.Task(CONTAINER, "c0ffee");
        task.running = true;
        task.pid = 4711;
        runtime.state().tasks.put(CONTAINER, task);
        enforcement =
                new NftEgressEnforcement(
                        runner, () -> runtime, states::resolve, name -> Path.of("/usr/sbin", name));
    }

    @Test
    void theBlockRequiresNftAndItsResolverSetsAndAChangeRequiresNsenter() {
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
        assertThat(required)
                .filteredOn(EgressEnforcement.Requirement.ResolverSets.class::isInstance)
                .extracting(EgressEnforcement.Requirement::need)
                .containsExactly(EgressEnforcement.Requirement.Need.BLOCK);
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
                                name -> Path.of("/usr/sbin", name))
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
                        runner, () -> lacking, states::resolve, name -> Path.of("/usr/sbin", name));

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
                                + " /usr/sbin/nft add element inet porelo allowed_v4 { 1.1.1.1 }");
    }

    @Test
    void aWithdrawalIsTheSameCommandLineAsBeforeTheInterface() {
        handle().withdraw(Destination.host("2606:50c0::1"));

        assertThat(runner.only("nft").describe())
                .isEqualTo(
                        "podman unshare /usr/sbin/nsenter --target 4711 --net"
                                + " /usr/sbin/nft delete element inet porelo allowed_v6"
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
        runtime.state().tasks.get(CONTAINER).started = Instant.parse("2026-06-01T00:00:00Z");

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
        runtime.state().tasks.get(CONTAINER).started = Instant.parse("2026-06-01T00:00:00Z");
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
                        task.started = Instant.parse("2026-06-01T00:00:00Z");
                        return result;
                    }
                };
        final Enforced handle =
                new NftEgressEnforcement(
                                restarting,
                                () -> runtime,
                                states::resolve,
                                name -> Path.of("/usr/sbin", name))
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
                .as("an address the resolver added since is no difference")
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
                                "\t\tip daddr 127.0.0.0/8 accept\n",
                                "\t\tip daddr 127.0.0.0/8 accept\n\t\tip daddr 0.0.0.0/0 accept\n")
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
                .containsExactly("no table of Porelo's is loaded in c0ffee");
    }

    @Test
    void theLoadedRulesAreComparedWithTheRulesTheStartRecorded() throws Exception {
        // A resume decides no rules: it compares with the file its start wrote, and an address
        // the resolver added since is no difference.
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
            strings = {"", "table inet porelo {\n\tchain output {\n", "table inet other {\n}\n"})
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
        runtime.state().tasks.get(CONTAINER).started = Instant.parse("2026-06-01T00:00:00Z");

        assertThatThrownBy(() -> handle.verify(recorded))
                .isInstanceOf(EnforcementException.class)
                .hasMessageContaining("this handle was made for has ended");
        assertThat(runner.invocations()).as("nothing entered the task").isEmpty();
    }

    @Test
    void preparingWritesTheRulesAndTheResolverTheHooksLoad() throws Exception {
        final Path state = Files.createDirectories(states.resolve(CONTAINER));

        final EgressEnforcement.Prepared prepared = enforcement.prepare(state, RULES);

        assertThat(Files.readString(prepared.rules())).isEqualTo(RULES.ruleset());
        assertThat(prepared.decided()).as("what the start compares with").isEqualTo(RULES);
        assertThat(prepared.resolver()).isEqualTo(state.resolve("dns.conf")).isRegularFile();
        assertThat(runner.invocations()).as("nothing runs before the container exists").isEmpty();
    }

    @Test
    void theProbeAndWhatWasRefusedAreTheRuntimesAndTheReadersOwn() {
        runtime.state().probe = new ProbeResult.Open("192.0.2.1:443");

        assertThat(
                        enforcement.probe(
                                CONTAINER,
                                new TaskNetwork.Target(
                                        null, null, 0, List.of("example.com"), List.of()),
                                (listeners, canary) -> {}))
                .isEqualTo(new ProbeResult.Open("192.0.2.1:443"));
        assertThat(enforcement.blocked(CONTAINER))
                .isEqualTo(states.resolve(CONTAINER).resolve("events.jsonl"));
    }

    private Enforced handle() {
        return enforcement.enforced(CONTAINER).orElseThrow();
    }
}
