package org.fuin.porelo.app.egress;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.shield.DnsPolicy;
import org.fuin.porelo.shield.recording.RecordingEnforcement;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.GrantedAddresses;
import org.fuin.porelo.wire.GrantedNames;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A withdrawal narrows a running task's block through the enforcement's handle and nothing else: a
 * container that stopped leaves nothing to narrow, and a handle that cannot be rebuilt refuses the
 * withdrawal loudly, with the task's records as they were.
 */
class RunningEgressEnforcementTest {

    private static final String CONTAINER = "porelo-uc-shell-1";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private RecordingEnforcement enforcement;

    private PoreloContext context;

    private Path state;

    @BeforeEach
    void runningTaskWithAGrant() throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                        .withRuntimes(settings -> runtime);
        enforcement = new RecordingEnforcement(dir.resolve("run/porelo"));
        final RecordingRuntime.Task task = new RecordingRuntime.Task(CONTAINER, "c0ffee");
        task.running = true;
        runtime.state().tasks.put(CONTAINER, task);
        state = dir.resolve("run/porelo").resolve(CONTAINER);
        Files.createDirectories(state);
        new Sidecar(
                        Sidecar.VERSION,
                        "uc",
                        "guarded",
                        state.resolve("r.nft").toString(),
                        state.resolve("dns.conf").toString(),
                        "/usr/bin/porelo",
                        state.toString())
                .writeTo(state.resolve("sidecar.json"));
        Files.writeString(
                state.resolve(DnsPolicy.SERVERS_FILE),
                "server=/example.test/192.0.2.53\n",
                StandardCharsets.UTF_8);
        org.fuin.porelo.wire.HelperPid.record(state.resolve("dnsmasq.pid"));
        GrantedNames.add(state, "example.test");
        GrantedAddresses.add(state, "example.test", "203.0.113.7");
    }

    @Test
    void aWidenWaitingOnTheGrantLockSupersedesTheWithdrawal() throws Exception {
        try (ShieldWatchEnforcementTest.HeldGrants held =
                new ShieldWatchEnforcementTest.HeldGrants(state)) {
            final java.util.concurrent.CountDownLatch started =
                    new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.CompletableFuture<RunningEgress.Effect> widening =
                    java.util.concurrent.CompletableFuture.supplyAsync(
                            () -> {
                                started.countDown();
                                return new RunningEgress(context, enforcement)
                                        .widen(
                                                CONTAINER,
                                                List.of("example.test"),
                                                RunningEgress.Scope.RUN,
                                                false);
                            });
            assertThat(started.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> widening.get(200, java.util.concurrent.TimeUnit.MILLISECONDS))
                    .isInstanceOf(java.util.concurrent.TimeoutException.class);
            held.change("withdraw");
            held.release();

            assertThat(widening.get(10, java.util.concurrent.TimeUnit.SECONDS).outcome())
                    .isEqualTo(RunningEgress.Outcome.WIDENED);
        }
        assertThat(GrantedNames.covers(state, "example.test")).isTrue();
        assertThat(GrantedNames.withdrawnAfter(state, "example.test", 0)).isFalse();
    }

    @Test
    void aPartialFirewallRefusalRecordsNoWithdrawalAndKeepsAllAddressRecords() throws IOException {
        GrantedAddresses.add(state, "api.example.test", "203.0.113.8");
        final int[] withdrawn = {0};
        enforcement.withdrawing =
                () -> {
                    if (++withdrawn[0] == 2) {
                        throw new IllegalStateException("second address refused");
                    }
                };

        assertThat(narrow().outcome()).isEqualTo(RunningEgress.Outcome.FAILED);
        assertThat(GrantedNames.covers(state, "example.test")).isTrue();
        assertThat(GrantedNames.sequence(state)).isZero();
        assertThat(GrantedNames.withdrawnAfter(state, "api.example.test", 0)).isFalse();
        assertThat(GrantedAddresses.forCovered(state, "example.test", List.of()))
                .containsExactly("203.0.113.7", "203.0.113.8");
    }

    @Test
    void aNarrowWaitingOnTheGrantLockRemovesAnAddressRecordedMeanwhile() throws Exception {
        final LiveEnforcement block = new LiveEnforcement(enforcement);
        block.live().add("203.0.113.7");
        try (ShieldWatchEnforcementTest.HeldGrants held =
                new ShieldWatchEnforcementTest.HeldGrants(state)) {
            final java.util.concurrent.CountDownLatch started =
                    new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.CompletableFuture<RunningEgress.Withdrawal> withdrawal =
                    java.util.concurrent.CompletableFuture.supplyAsync(
                            () -> {
                                started.countDown();
                                return new RunningEgress(context, block)
                                        .narrow(
                                                CONTAINER,
                                                List.of("example.test"),
                                                RunningEgress.Scope.RUN,
                                                false);
                            });
            assertThat(started.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> withdrawal.get(200, java.util.concurrent.TimeUnit.MILLISECONDS))
                    .isInstanceOf(java.util.concurrent.TimeoutException.class);
            held.change("record");
            block.live().add("203.0.113.8");
            held.release();

            assertThat(withdrawal.get(10, java.util.concurrent.TimeUnit.SECONDS).outcome())
                    .isEqualTo(RunningEgress.Outcome.NARROWED);
        }
        assertThat(enforcement.calls).contains("withdraw 203.0.113.7", "withdraw 203.0.113.8");
        assertThat(block.live()).isEmpty();
        assertThat(GrantedAddresses.forCovered(state, "example.test", List.of())).isEmpty();
        assertThat(GrantedNames.all(state)).isEmpty();
    }

    @Test
    void withdrawingAParentRemovesItsSubdomainAddressesAndRecords() throws IOException {
        GrantedAddresses.add(state, "api.example.test", "203.0.113.8");
        GrantedAddresses.add(state, "other.test", "203.0.113.9");

        final RunningEgress.Withdrawal taken = narrow();

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(enforcement.calls)
                .contains("withdraw 203.0.113.7", "withdraw 203.0.113.8")
                .doesNotContain("withdraw 203.0.113.9");
        assertThat(GrantedAddresses.forCovered(state, "example.test", List.of())).isEmpty();
        assertThat(GrantedAddresses.forName(state, "other.test")).containsExactly("203.0.113.9");
        assertThat(GrantedNames.withdrawnAfter(state, "api.example.test", 0)).isTrue();
    }

    @Test
    void anAddressAnotherGrantStillCoversStaysOpenWhenAParentIsWithdrawn() throws IOException {
        GrantedNames.add(state, "other.test");
        GrantedAddresses.add(state, "other.test", "203.0.113.7");
        GrantedAddresses.add(state, "api.example.test", "203.0.113.8");

        final RunningEgress.Withdrawal taken = narrow();

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(enforcement.calls)
                .as("the shared address stays open under the grant that remains")
                .contains("withdraw 203.0.113.8")
                .doesNotContain("withdraw 203.0.113.7");
        assertThat(GrantedAddresses.forName(state, "example.test")).isEmpty();
        assertThat(GrantedAddresses.forName(state, "api.example.test")).isEmpty();
        assertThat(GrantedAddresses.forName(state, "other.test")).containsExactly("203.0.113.7");
        assertThat(GrantedNames.all(state)).containsExactly("other.test");
    }

    @Test
    void theAddressesGoToTheHandleTheEnforcementRebuilt() {
        final RunningEgress.Withdrawal taken = narrow();

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(enforcement.calls)
                .containsExactly("enforced " + CONTAINER, "withdraw 203.0.113.7");
        assertThat(runner.lines())
                .as("no process id is asked for and no firewall command runs outside the handle")
                .noneMatch(line -> line.contains("nsenter") || line.contains("{{.State.Pid}}"));
        assertThat(runtime.state().asked)
                .as("nor is the runtime asked for one")
                .noneMatch(asked -> asked.startsWith("pidOf") || asked.startsWith("processOf"));
    }

    @Test
    void aContainerThatStoppedMeanwhileHasNothingLeftToNarrow() {
        enforcement.running = false;

        final RunningEgress.Withdrawal taken = narrow();

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(enforcement.calls).containsExactly("enforced " + CONTAINER);
    }

    @Test
    void aHandleThatCannotBeRebuiltIsLoudAndNeverNarrowed() {
        enforcement.lost = "the process of " + CONTAINER + " cannot be found though it runs";

        final RunningEgress.Withdrawal taken = narrow();

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.FAILED);
        assertThat(taken.detail()).contains("cannot be found though it runs");
        assertThat(GrantedNames.all(state))
                .as("the grant is kept, so the withdrawal can be asked again")
                .containsExactly("example.test");
    }

    @Test
    void aWithdrawalThatFailsAsTheContainerStopsHasNarrowedIt() {
        enforcement.withdrawing =
                () -> {
                    // The container stopped under the withdrawal: its block went with it.
                    enforcement.running = false;
                    throw new org.fuin.porelo.shield.EnforcementException(
                            "nft ran into a gone task");
                };

        final RunningEgress.Withdrawal taken = narrow();

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(GrantedNames.all(state)).as("nothing is left to withdraw").isEmpty();
    }

    @Test
    void aWithdrawalTheFirewallRefusedKeepsTheGrantAndASecondOneTakesItOut() throws IOException {
        final int[] failures = {1};
        enforcement.withdrawing =
                () -> {
                    if (failures[0]-- > 0) {
                        throw new IllegalStateException("nft answered an error");
                    }
                };

        final RunningEgress.Withdrawal first = narrow();

        assertThat(first.outcome()).isEqualTo(RunningEgress.Outcome.FAILED);
        assertThat(GrantedNames.withdrawnAfter(state, "example.test", 0)).isFalse();
        assertThat(first.detail()).contains("nft answered an error");
        assertThat(GrantedNames.all(state))
                .as("the grant is kept while its address is still in the firewall")
                .containsExactly("example.test");
        assertThat(GrantedAddresses.forName(state, "example.test")).containsExactly("203.0.113.7");

        final RunningEgress.Withdrawal second = narrow();

        assertThat(second.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(enforcement.calls)
                .as("the second withdrawal takes the address out again")
                .containsExactly(
                        "enforced " + CONTAINER,
                        "withdraw 203.0.113.7",
                        "enforced " + CONTAINER,
                        "enforced " + CONTAINER,
                        "withdraw 203.0.113.7");
        assertThat(GrantedNames.all(state)).isEmpty();
    }

    private RunningEgress.Withdrawal narrow() {
        return new RunningEgress(context, enforcement)
                .narrow(CONTAINER, List.of("example.test"), RunningEgress.Scope.RUN, false);
    }
}
