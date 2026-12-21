package org.fuin.porelo.app.egress;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.shield.ProbeWindows;
import org.fuin.porelo.shield.recording.RecordingEnforcement;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * A clearance watcher allows through a handle the enforcement rebuilds for its container, never
 * through the process id it was started with, and the start's own probe never reaches an allow.
 */
class ShieldWatchEnforcementTest {

    private static final Instant FROM = Instant.parse("2026-01-01T10:00:00Z");

    private static final String CONTAINER = "porelo-uc-shell-1";

    @TempDir Path dir;

    private final RecordingEnforcement enforcement = new RecordingEnforcement(Path.of("states"));

    /** The runtime whose task the watcher follows: its first run goes on. */
    private final org.fuin.porelo.runtime.recording.RecordingRuntime runtime = running();

    /** The mark of the run the watcher follows, as the enforcement is asked for it. */
    private final org.fuin.porelo.runtime.container.RunMark followed =
            runtime.containers().markOf(CONTAINER).orElseThrow();

    private static org.fuin.porelo.runtime.recording.RecordingRuntime running() {
        final org.fuin.porelo.runtime.recording.RecordingRuntime held =
                new org.fuin.porelo.runtime.recording.RecordingRuntime();
        final org.fuin.porelo.runtime.recording.RecordingRuntime.Task task =
                new org.fuin.porelo.runtime.recording.RecordingRuntime.Task(CONTAINER, "c0ffee");
        task.running = true;
        held.state().tasks.put(CONTAINER, task);
        return held;
    }

    /** The run the watcher follows, as its options name it. */
    private org.fuin.porelo.shield.TaskEntry run() {
        return org.fuin.porelo.shield.TaskEntry.of(
                        runtime.containers(), runtime.processes().orElseThrow(), followed)
                .orElseThrow();
    }

    /** The enforcement's line for a handle of the followed run. */
    private String enforced() {
        return "enforced " + CONTAINER + " run " + followed;
    }

    @Test
    void anAllowanceAnsweredAfterTheTaskWasStartedAgainAppliesToNothing() throws Exception {
        enforcement.runs =
                mark ->
                        runtime.containers().ask(mark)
                                == org.fuin.porelo.runtime.container.RunAnswer.RUNS;
        final StringWriter err = new StringWriter();
        final ShieldWatchCommand command = allowanceCommand(dir, err);
        final long raised = command.grantSequence();
        // Stopped and started again under the same name while the question was open.
        runtime.containers().stop(CONTAINER);
        runtime.containers().start(CONTAINER);

        command.applyAllowance("198.51.100.7", "new.test", raised);

        assertThat(enforcement.calls)
                .as("asked for the earlier run's handle alone, and nothing allowed")
                .containsExactly(enforced());
        assertThat(org.fuin.porelo.wire.GrantedAddresses.forName(dir, "new.test"))
                .as("no pair the later run's withdrawals would be held back by")
                .isEmpty();
        assertThat(err.toString())
                .contains("DECIDED ALLOW BUT COULD NOT APPLY IT for 198.51.100.7");
    }

    @Test
    void anAllowanceAnsweredAfterARestartAppliesToNothingForAWatcherBoundByItsOptions()
            throws Exception {
        // Bound as a started watcher binds: by the process and the container its options name.
        final org.fuin.porelo.runtime.recording.RecordingRuntime.Task task =
                runtime.state().tasks.get(CONTAINER);
        task.pid = ProcessHandle.current().pid();
        task.started = ProcessHandle.current().info().startInstant().orElseThrow();
        enforcement.runs =
                mark ->
                        runtime.containers().ask(mark)
                                == org.fuin.porelo.runtime.container.RunAnswer.RUNS;
        final StringWriter err = new StringWriter();
        final ShieldWatchCommand command = new ShieldWatchCommand().enforcedBy(enforcement);
        command.setContext(
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(
                                                name ->
                                                        "XDG_RUNTIME_DIR".equals(name)
                                                                ? dir.resolve("run").toString()
                                                                : null,
                                                dir),
                                        dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(settings -> runtime));
        final CommandLine line = new CommandLine(command);
        line.setOut(new PrintWriter(new StringWriter()));
        line.setErr(new PrintWriter(err, true));
        line.parseArgs(
                "--project",
                "uc",
                "--pid",
                Long.toString(task.pid),
                "--pid-started",
                task.started.toString(),
                "--container",
                CONTAINER,
                "--socket",
                dir.resolve("clearance.sock").toString());
        // An answer while its run goes on binds the watcher to that run.
        command.applyAllowance("198.51.100.8", "first.test", command.grantSequence());
        assertThat(enforcement.calls).contains("allow 198.51.100.8");
        enforcement.calls.clear();
        final long raised = command.grantSequence();
        // Stopped and started again under the same name while the question was open.
        runtime.containers().stop(CONTAINER);
        runtime.containers().start(CONTAINER);

        command.applyAllowance("198.51.100.7", "new.test", raised);

        assertThat(enforcement.calls)
                .as("nothing allowed in the later run")
                .doesNotContain("allow 198.51.100.7");
        assertThat(org.fuin.porelo.wire.GrantedAddresses.forName(dir, "new.test")).isEmpty();
        assertThat(err.toString())
                .contains("DECIDED ALLOW BUT COULD NOT APPLY IT for 198.51.100.7");
    }

    @Test
    void anAllowWhoseCheckAfterwardsCannotBeAnsweredKeepsThePair() throws Exception {
        // The allow reached the firewall, and whether the run still goes on could not be asked:
        // the address may be open, so a withdrawal of the name must still find it.
        enforcement.allowing =
                () -> {
                    throw new org.fuin.porelo.shield.EnforcementException(
                            "whether the run still goes on could not be asked");
                };
        final StringWriter err = new StringWriter();
        final ShieldWatchCommand command = allowanceCommand(dir, err);

        command.applyAllowance("198.51.100.7", "new.test", command.grantSequence());

        assertThat(enforcement.calls).containsExactly(enforced(), "allow 198.51.100.7");
        assertThat(org.fuin.porelo.wire.GrantedAddresses.forName(dir, "new.test"))
                .containsExactly("198.51.100.7");
        assertThat(err.toString())
                .contains("DECIDED ALLOW BUT COULD NOT APPLY IT for 198.51.100.7")
                .contains("could not be asked");
    }

    @Test
    void aGrantedAllowWaitingOnWithdrawalAppliesNothing() throws Exception {
        org.fuin.porelo.wire.GrantedNames.add(dir, "example.test");
        final LiveEnforcement block = new LiveEnforcement(enforcement);
        final ShieldWatchCommand command = allowanceCommand().enforcedBy(block);
        try (HeldGrants held = new HeldGrants(dir)) {
            final java.util.concurrent.CountDownLatch started =
                    new java.util.concurrent.CountDownLatch(1);
            final CompletableFuture<org.fuin.porelo.clearance.ClearanceHub.AllowResult> answer =
                    CompletableFuture.supplyAsync(
                            () -> {
                                started.countDown();
                                return command.applyAllowance(
                                        "198.51.100.7",
                                        "api.example.test",
                                        org.fuin.porelo.clearance.ClearanceHub.GRANTED);
                            });
            assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> answer.get(200, TimeUnit.MILLISECONDS))
                    .isInstanceOf(java.util.concurrent.TimeoutException.class);
            held.change("withdraw");
            held.release();

            assertThat(answer.get(10, TimeUnit.SECONDS))
                    .isEqualTo(org.fuin.porelo.clearance.ClearanceHub.AllowResult.WITHDRAWN);
        }
        assertThat(enforcement.calls).isEmpty();
        assertThat(block.live()).isEmpty();
        assertThat(org.fuin.porelo.wire.GrantedAddresses.all(dir)).isEmpty();
    }

    @Test
    void anAnswerForANeverGrantedNameStillAppliesAndIsRecorded() throws Exception {
        final ShieldWatchCommand command = allowanceCommand();
        final long raised = command.grantSequence();

        assertThat(command.applyAllowance("198.51.100.7", "new.test", raised))
                .isEqualTo(org.fuin.porelo.clearance.ClearanceHub.AllowResult.APPLIED);
        assertThat(enforcement.calls).containsExactly(enforced(), "allow 198.51.100.7");
        assertThat(org.fuin.porelo.wire.GrantedAddresses.forName(dir, "new.test"))
                .containsExactly("198.51.100.7");
    }

    @Test
    void aWithdrawalAfterTheQuestionDropsTheAnswerAndWidenSupersedesIt() throws Exception {
        final ShieldWatchCommand command = allowanceCommand();
        org.fuin.porelo.wire.GrantedNames.add(dir, "example.test");
        final long raised = command.grantSequence();
        org.fuin.porelo.app.base.FileLocks.holdingInside(
                dir.resolve(org.fuin.porelo.wire.GrantedNames.LOCK),
                () -> {
                    org.fuin.porelo.wire.GrantedNames.withdraw(dir, "example.test");
                    org.fuin.porelo.wire.GrantedNames.remove(dir, "example.test");
                    return null;
                });

        assertThat(command.applyAllowance("198.51.100.7", "api.example.test", raised))
                .isEqualTo(org.fuin.porelo.clearance.ClearanceHub.AllowResult.WITHDRAWN);
        assertThat(enforcement.calls).isEmpty();
        assertThat(org.fuin.porelo.wire.GrantedAddresses.all(dir)).isEmpty();

        org.fuin.porelo.app.base.FileLocks.holdingInside(
                dir.resolve(org.fuin.porelo.wire.GrantedNames.LOCK),
                () -> {
                    org.fuin.porelo.wire.GrantedNames.add(dir, "example.test");
                    org.fuin.porelo.wire.GrantedNames.supersede(dir, "example.test");
                    return null;
                });
        assertThat(command.applyAllowance("198.51.100.7", "api.example.test", raised))
                .isEqualTo(org.fuin.porelo.clearance.ClearanceHub.AllowResult.APPLIED);
        assertThat(enforcement.calls).contains("allow 198.51.100.7");
    }

    @Test
    void anAnswerForASubdomainGrantedOnItsOwnIsAppliedAfterItsParentIsWithdrawn() throws Exception {
        final ShieldWatchCommand command = allowanceCommand();
        org.fuin.porelo.wire.GrantedNames.add(dir, "api.example.test");
        org.fuin.porelo.wire.GrantedNames.add(dir, "example.test");
        final long raised = command.grantSequence();
        org.fuin.porelo.app.base.FileLocks.holdingInside(
                dir.resolve(org.fuin.porelo.wire.GrantedNames.LOCK),
                () -> {
                    org.fuin.porelo.wire.GrantedNames.withdraw(dir, "example.test");
                    org.fuin.porelo.wire.GrantedNames.remove(dir, "example.test");
                    return null;
                });

        assertThat(command.applyAllowance("198.51.100.7", "api.example.test", raised))
                .as("the subdomain is still granted, so the person's answer stands")
                .isEqualTo(org.fuin.porelo.clearance.ClearanceHub.AllowResult.APPLIED);
        assertThat(enforcement.calls).contains("allow 198.51.100.7");
        assertThat(org.fuin.porelo.wire.GrantedAddresses.forName(dir, "api.example.test"))
                .containsExactly("198.51.100.7");
    }

    @Test
    void aWithdrawalRecordedBeforeGrantRemovalStillDropsAnOlderAnswer() throws Exception {
        final ShieldWatchCommand command = allowanceCommand();
        org.fuin.porelo.wire.GrantedNames.add(dir, "example.test");
        final long raised = command.grantSequence();
        org.fuin.porelo.app.base.FileLocks.holdingInside(
                dir.resolve(org.fuin.porelo.wire.GrantedNames.LOCK),
                () -> {
                    org.fuin.porelo.wire.GrantedNames.withdraw(dir, "example.test");
                    return null;
                });

        assertThat(org.fuin.porelo.wire.GrantedNames.covers(dir, "api.example.test")).isTrue();
        assertThat(command.applyAllowance("198.51.100.7", "api.example.test", raised))
                .isEqualTo(org.fuin.porelo.clearance.ClearanceHub.AllowResult.WITHDRAWN);
        assertThat(enforcement.calls).isEmpty();
        assertThat(org.fuin.porelo.wire.GrantedAddresses.all(dir)).isEmpty();
    }

    @Test
    void aResumeNeverOpensAgainAnAddressOfAGrantWithdrawnMeanwhile() throws Exception {
        org.fuin.porelo.wire.GrantedNames.add(dir, "example.test");
        org.fuin.porelo.wire.GrantedNames.add(dir, "kept.test");
        final org.fuin.porelo.clearance.ClearanceJournal journal =
                new org.fuin.porelo.clearance.ClearanceJournal(dir.resolve("journal.jsonl"));
        final org.fuin.porelo.clearance.Blocked withdrawn =
                new org.fuin.porelo.clearance.Blocked(
                        "198.51.100.7",
                        443,
                        "tcp",
                        "api.example.test:443 (198.51.100.7)",
                        "api.example.test");
        final org.fuin.porelo.clearance.Blocked kept =
                new org.fuin.porelo.clearance.Blocked(
                        "198.51.100.8", 443, "tcp", "kept.test:443 (198.51.100.8)", "kept.test");
        final org.fuin.porelo.clearance.ClearanceHub running =
                journaledHub(allowanceCommand(), journal);
        assertThat(running.handle(withdrawn)).isEqualTo(org.fuin.porelo.clearance.Verdict.ALLOW);
        assertThat(running.handle(kept)).isEqualTo(org.fuin.porelo.clearance.Verdict.ALLOW);
        // A person's own answer, for an address no grant names.
        assertThat(
                        running.decide(
                                "tcp/198.51.100.9/443",
                                "198.51.100.9",
                                org.fuin.porelo.clearance.Verdict.ALLOW,
                                null))
                .isEqualTo(org.fuin.porelo.clearance.Verdict.ALLOW);
        assertThat(enforcement.calls)
                .contains("allow 198.51.100.7", "allow 198.51.100.8", "allow 198.51.100.9");

        // Narrowed while the task is down, as the daemon's narrow records it.
        org.fuin.porelo.app.base.FileLocks.holdingInside(
                dir.resolve(org.fuin.porelo.wire.GrantedNames.LOCK),
                () -> {
                    org.fuin.porelo.wire.GrantedNames.withdraw(dir, "example.test");
                    org.fuin.porelo.wire.GrantedAddresses.removeCovered(
                            dir, "example.test", List.of("kept.test"));
                    org.fuin.porelo.wire.GrantedNames.remove(dir, "example.test");
                    return null;
                });
        enforcement.calls.clear();

        final org.fuin.porelo.clearance.ClearanceHub resumed =
                journaledHub(allowanceCommand(), journal);
        resumed.restore(journal.read());

        assertThat(enforcement.calls)
                .as("the withdrawn grant's address is not applied again")
                .doesNotContain("allow 198.51.100.7")
                .as("a grant still in force and a person's answer are, as before")
                .contains("allow 198.51.100.8", "allow 198.51.100.9");
        assertThat(resumed.decisions())
                .doesNotContainKey(withdrawn.key())
                .containsEntry(kept.key(), org.fuin.porelo.clearance.Verdict.ALLOW);
        assertThat(
                        org.fuin.porelo.wire.GrantedAddresses.all(dir).stream()
                                .map(pair -> pair[0] + " " + pair[1])
                                .toList())
                .as("nothing recorded for the withdrawn name, nothing twice for the kept one")
                .containsExactly("kept.test 198.51.100.8");
    }

    /** A hub as a watcher builds it: grants read live, every decision journaled. */
    private org.fuin.porelo.clearance.ClearanceHub journaledHub(
            final ShieldWatchCommand command,
            final org.fuin.porelo.clearance.ClearanceJournal journal) {
        final org.fuin.porelo.clearance.ClearanceHub hub =
                new org.fuin.porelo.clearance.ClearanceHub(
                        "uc",
                        "shell-1",
                        request -> org.fuin.porelo.clearance.Verdict.DENY,
                        command::applyAllowance);
        hub.questionSequence(command::grantSequence);
        hub.granted(name -> org.fuin.porelo.wire.GrantedNames.covers(dir, name));
        hub.onDecision(journal::record);
        return hub;
    }

    @Test
    void anAllowNeverRecreatesARemovedStateDirectory() throws Exception {
        final Path state = Files.createDirectories(dir.resolve("removed"));
        final ShieldWatchCommand command = allowanceCommand(state);
        Files.delete(state);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                command.applyAllowance(
                                        "198.51.100.7",
                                        "example.test",
                                        org.fuin.porelo.clearance.ClearanceHub.GRANTED))
                .isInstanceOf(java.io.UncheckedIOException.class);
        assertThat(state).doesNotExist();
        assertThat(enforcement.calls).isEmpty();
    }

    private ShieldWatchCommand allowanceCommand() {
        return allowanceCommand(dir);
    }

    /** A watcher whose task's state directory, where its socket lies, is the one given. */
    private ShieldWatchCommand allowanceCommand(Path state) {
        return allowanceCommand(state, new StringWriter());
    }

    /** A watcher of the followed run that says its failures into the writer given. */
    private ShieldWatchCommand allowanceCommand(Path state, StringWriter err) {
        final ShieldWatchCommand command =
                new ShieldWatchCommand().enforcedBy(enforcement).following(run());
        final CommandLine line = new CommandLine(command);
        line.setOut(new PrintWriter(new StringWriter()));
        line.setErr(new PrintWriter(err, true));
        line.parseArgs(
                "--project",
                "uc",
                "--pid",
                Long.toString(ProcessHandle.current().pid()),
                "--pid-started",
                ProcessHandle.current().info().startInstant().orElseThrow().toString(),
                "--container",
                CONTAINER,
                "--socket",
                state.resolve("clearance.sock").toString());
        return command;
    }

    /** Holds the actual process lock until the test releases it, with bounded pipe reads. */
    static final class HeldGrants implements AutoCloseable {
        private final Process process;
        private final java.io.BufferedReader output;
        private final java.io.PrintWriter input;
        private boolean released;

        HeldGrants(Path state) throws Exception {
            process =
                    new ProcessBuilder(
                                    Path.of(System.getProperty("java.home"), "bin", "java")
                                            .toString(),
                                    "-Xmx1g",
                                    "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
                                    "-cp",
                                    System.getProperty(
                                            "surefire.test.class.path",
                                            System.getProperty("java.class.path")),
                                    GrantWriter.class.getName(),
                                    state.toString())
                            .redirectError(state.resolve("grant-writer.log").toFile())
                            .start();
            output = process.inputReader();
            input = new java.io.PrintWriter(process.outputWriter(), true);
            try {
                expect("locked");
            } catch (Exception | AssertionError ex) {
                process.destroyForcibly();
                process.waitFor(10, TimeUnit.SECONDS);
                throw ex;
            }
        }

        void change(String action) throws Exception {
            input.println(action);
            expect("changed");
        }

        void release() {
            input.println("release");
            released = true;
        }

        private void expect(String line) throws Exception {
            final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!output.ready() && process.isAlive() && System.nanoTime() < until) {
                Thread.sleep(5);
            }
            assertThat(output.ready()).as("child sends " + line).isTrue();
            assertThat(output.readLine()).isEqualTo(line);
        }

        @Override
        public void close() throws Exception {
            try {
                if (!released) {
                    release();
                }
                assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
                assertThat(process.exitValue()).isZero();
            } finally {
                process.destroyForcibly();
                process.waitFor(10, TimeUnit.SECONDS);
                input.close();
                output.close();
            }
        }
    }

    /** Separate JVM writer, serialized with both watcher allows and daemon withdrawals. */
    public static final class GrantWriter {
        public static void main(String[] args) throws Exception {
            final Path state = Path.of(args[0]);
            final java.io.BufferedReader input =
                    new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
            org.fuin.porelo.app.base.FileLocks.holdingInside(
                    state.resolve(org.fuin.porelo.wire.GrantedNames.LOCK),
                    () -> {
                        System.out.println("locked");
                        System.out.flush();
                        final String action = input.readLine();
                        if ("withdraw".equals(action)) {
                            org.fuin.porelo.wire.GrantedNames.withdraw(state, "example.test");
                            org.fuin.porelo.wire.GrantedNames.remove(state, "example.test");
                        } else if ("record".equals(action)) {
                            org.fuin.porelo.wire.GrantedAddresses.add(
                                    state, "api.example.test", "203.0.113.8");
                        } else if ("release".equals(action)) {
                            return null;
                        } else {
                            throw new java.io.IOException("missing grant action");
                        }
                        System.out.println("changed");
                        System.out.flush();
                        if (!"release".equals(input.readLine())) {
                            throw new java.io.IOException("missing lock release");
                        }
                        return null;
                    });
        }
    }

    @Test
    void theProbesOwnConnectionIsNeverAllowedAndAnotherIsThroughTheHandle() throws Exception {
        ProbeWindows.add(
                dir,
                List.of(
                        new ProbeWindows.Window(
                                "tcp", "192.0.2.10", 443, FROM, FROM.plusSeconds(30))));
        final Path events = dir.resolve("events.jsonl");
        Files.writeString(
                events,
                event("192.0.2.10", FROM.plusSeconds(1))
                        + event("198.51.100.7", FROM.plusSeconds(2)),
                StandardCharsets.UTF_8);

        final String out = watch("--container", CONTAINER, events);

        assertThat(enforcement.calls)
                .as("the other connection is allowed through the rebuilt handle, the probe's never")
                .containsExactly(enforced(), "allow 198.51.100.7");
        assertThat(out).contains("allowed   198.51.100.7");
    }

    @Test
    void theAddressRecordedForANameIsTheOneAllowed() throws Exception {
        final Path events = dir.resolve("events.jsonl");
        Files.writeString(events, event("198.51.100.7", FROM), StandardCharsets.UTF_8);
        Files.writeString(
                dir.resolve("dnsmasq.log"),
                "Jan  1 10:00:00 dnsmasq[7]: reply example.test is 198.51.100.7\n",
                StandardCharsets.UTF_8);

        watch("--container", CONTAINER, events);

        assertThat(enforcement.calls).contains("allow 198.51.100.7");
        assertThat(org.fuin.porelo.wire.GrantedAddresses.forName(dir, "example.test"))
                .containsExactly("198.51.100.7");
    }

    @Test
    void aWatcherNotToldItsContainerDecidesButSaysItCouldNotApply() throws Exception {
        final Path events = dir.resolve("events.jsonl");
        Files.writeString(events, event("198.51.100.7", FROM), StandardCharsets.UTF_8);

        final StringWriter err = new StringWriter();
        watch(null, null, events, err);

        assertThat(enforcement.calls).as("no handle without a container").isEmpty();
        assertThat(err.toString())
                .contains("DECIDED ALLOW BUT COULD NOT APPLY IT for 198.51.100.7")
                .contains("not told its task's container");
    }

    private String watch(final String option, final String container, final Path events)
            throws Exception {
        return watch(option, container, events, new StringWriter());
    }

    private String watch(
            final String option, final String container, final Path events, final StringWriter err)
            throws Exception {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                "XDG_RUNTIME_DIR".equals(name)
                                        ? dir.resolve("run").toString()
                                        : null,
                        dir);
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final ShieldWatchCommand command = new ShieldWatchCommand().enforcedBy(enforcement);
        if (container != null) {
            command.following(run());
        }
        command.setContext(context);
        final StringWriter out = new StringWriter();
        final CommandLine line = new CommandLine(command);
        line.setOut(new PrintWriter(out, true));
        line.setErr(new PrintWriter(err, true));
        final List<String> arguments =
                new java.util.ArrayList<>(
                        List.of(
                                "--project",
                                "uc",
                                // This process: alive for the whole run, so only the count ends it.
                                "--pid",
                                String.valueOf(ProcessHandle.current().pid()),
                                "--pid-started",
                                ProcessHandle.current()
                                        .info()
                                        .startInstant()
                                        .orElseThrow()
                                        .toString(),
                                "--events",
                                events.toString(),
                                "--socket",
                                dir.resolve("clearance.sock").toString(),
                                "--journal",
                                dir.resolve("journal.jsonl").toString(),
                                "--allow-all",
                                "--count",
                                "1"));
        if (option != null) {
            arguments.add(option);
            arguments.add(container);
        }
        CompletableFuture.supplyAsync(() -> line.execute(arguments.toArray(String[]::new)))
                .get(30, TimeUnit.SECONDS);
        return out.toString();
    }

    private static String event(final String destination, final Instant at) {
        return "{\"destination\":\""
                + destination
                + "\",\"protocol\":\"tcp\",\"port\":443,\"at\":\""
                + at
                + "\",\"prefix\":\"porelo-drop \"}\n";
    }
}
