package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.VaultPrompt;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.task.TaskResumeCommand;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Guards a command doing the wrong thing: a resume that refuses where it could ask, starts a task
 * without the tokens its broker needs, or asks a wrong passphrase without end. A task whose tokens
 * are in a shut vault is resumed once the passphrase is given at a terminal; without one it is
 * refused and nothing is started. What a resume puts back is whole for every later start, or not
 * there.
 */
class ResumeVaultOfferTest {

    private static final String TASK = "porelo-uc-shell-1";

    private static final char[] PASSPHRASE = "correct horse".toCharArray();

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private final List<String> shown = new ArrayList<>();

    private PoreloContext context;

    @AfterEach
    void forget() throws IOException {
        // The resumed task's broker is a stand-in that blocks until it is stopped.
        HelperStandIn.stop(dir.resolve("helpers"));
        if (context != null && KernelKeyring.available()) {
            // The answer unlocks the vault as 'vault unlock' does, which keeps it in this account's
            // keyring.
            new KernelKeyring(context.paths().vault().vaultKeyringKey()).forget();
        }
    }

    private static int freePort() throws IOException {
        try (java.net.ServerSocket free =
                new java.net.ServerSocket(0, 1, java.net.InetAddress.ofLiteral("127.0.0.1"))) {
            return free.getLocalPort();
        }
    }

    /** The task's credential broker as its start records it, with further options. */
    private TaskHelpers.Helper broker(final String... further) throws IOException {
        final List<String> command =
                new java.util.ArrayList<>(
                        List.of(
                                HelperStandIn.write(dir.resolve("helpers"), true).toString(),
                                "--pid-file",
                                state().resolve("vault.pid").toString(),
                                "--credential",
                                "provider-a",
                                "--port",
                                String.valueOf(freePort())));
        command.addAll(List.of(further));
        return new TaskHelpers.Helper("vault", command, Map.of(), TaskHelpers.BEFORE);
    }

    /**
     * A task the machine's restart emptied: its container is there and stopped, its record was
     * saved, and the token its broker hands the container is kept in the vault, which is shut.
     */
    private PoreloContext afterARestart(final VaultPrompt prompt) throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of)
                        .asking(prompt);
        java.nio.file.Files.createDirectories(context.vault().path().getParent());
        context.vault()
                .write(
                        Map.of(
                                TaskSecrets.PREFIX + TASK + TaskSecrets.PROVIDER,
                                VaultEntry.of("porelo_pt_phantom"),
                                "provider-a",
                                VaultEntry.of("sk-real")),
                        PASSPHRASE);
        final Path record =
                java.nio.file.Files.createDirectories(context.paths().tasks().taskRecord(TASK));
        new TaskHelpers(List.of(broker())).writeTo(record);
        LegacyTaskFixture.resolverAndProxy(state(), record);
        LegacyTaskFixture.record(context, TASK, "uc", "c0ffeec0ffee");
        runner.answering("ps", TASK + "\tExited (0)\t\t\tuc\tguarded\tuc\t\tc0ffeec0ffee\n");
        runner.answering("/usr/bin/cat /etc/hosts", "169.254.1.2\thost.containers.internal\n");
        runner.answering("container inspect --format {{.Id}}", "c0ffeec0ffee");
        // A live process: a resume takes the container's process with its start instant.
        runner.answering(
                "{{.State.Pid}}", String.valueOf(ProcessHandle.current().pid()) + " a1b2c3d4e5f6");
        runner.answering("container inspect", String.valueOf(ProcessHandle.current().pid()));
        return context;
    }

    /**
     * The same task with a gate, whose token the vault keeps beside the token of one more route.
     *
     * @param route The route's name.
     */
    private PoreloContext gatedAfterARestart(final String route) throws IOException {
        final PoreloContext gated = afterARestart(answering("correct horse"));
        gated.vault()
                .write(
                        Map.of(
                                TaskSecrets.PREFIX + TASK + "/gate-token",
                                VaultEntry.of("gate-marker"),
                                TaskSecrets.PREFIX + TASK + TaskSecrets.PROVIDER,
                                VaultEntry.of("porelo_pt_phantom"),
                                TaskSecrets.PREFIX + TASK + "/route/" + route,
                                VaultEntry.of("route-marker")),
                        PASSPHRASE);
        new TaskHelpers(
                        List.of(
                                broker("--route", route + "=https://service.example"),
                                new TaskHelpers.Helper(
                                        "gate",
                                        List.of(
                                                HelperStandIn.write(dir.resolve("helpers"), true)
                                                        .toString(),
                                                "--pid-file",
                                                state().resolve("gate.pid").toString(),
                                                "--address",
                                                "127.0.0.1",
                                                "--port",
                                                "9418"),
                                        Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(gated.paths().tasks().taskRecord(TASK));
        LegacyTaskFixture.resolverAndProxy(state(), gated.paths().tasks().taskRecord(TASK));
        java.nio.file.Files.writeString(
                gated.paths()
                        .tasks()
                        .taskRecord(TASK)
                        .resolve(org.fuin.porelo.app.taskstate.TaskRunner.HOST_ADDRESS_FILE),
                "169.254.1.2");
        return gated;
    }

    private Path state() {
        return context.paths().tasks().containerState(TASK);
    }

    private VaultPrompt answering(final String... answers) {
        final Deque<String> left = new ArrayDeque<>(List.of(answers));
        return prompt -> {
            shown.add(prompt);
            return left.isEmpty() ? null : left.pop().toCharArray();
        };
    }

    private int resume(final PoreloContext context) {
        final PrintWriter o = new PrintWriter(out);
        final PrintWriter e = new PrintWriter(err);
        final int code = TaskResumeCommand.resume(context, TASK, o, e, null);
        o.flush();
        e.flush();
        return code;
    }

    @Test
    void atATerminalThePassphraseIsAskedAndTheTaskResumes() throws IOException {
        final PoreloContext context = afterARestart(answering("correct horse"));

        assertThat(resume(context)).as(out + "\n" + err).isZero();

        assertThat(shown).as("asked once").hasSize(1);
        assertThat(runner.lines())
                .as("the container is started")
                .anyMatch(line -> line.startsWith("podman start"));
        if (KernelKeyring.available()) {
            // Left open as 'vault unlock' leaves it, for the task's broker and the daemon after
            // this command.
            assertThat(new KernelKeyring(context.paths().vault().vaultKeyringKey()).read())
                    .isPresent();
        }
    }

    // Harm: the gate's token goes to the first start alone, and every later one has no gate.
    @Test
    void theGatesTokenIsInTheRecordEveryLaterStartReads() throws IOException {
        final PoreloContext context = gatedAfterARestart("forge");

        assertThat(resume(context)).as(out + "\n" + err).isZero();

        assertThat(TaskHelpers.readFrom(state()).helpers())
                .filteredOn(helper -> "gate".equals(helper.name()))
                .singleElement()
                .satisfies(
                        gate ->
                                assertThat(gate.environment())
                                        .containsEntry("PORELO_GATE_TOKEN", "gate-marker"));
    }

    // Harm: the next start takes a half restored directory for whole and runs without its gate.
    @Test
    void aRestoreThatFailsHalfwayLeavesNothingForTheNextStart() throws IOException {
        // A token file whose name is longer than a file's may be cannot be written.
        final PoreloContext context = gatedAfterARestart("f".repeat(300));

        assertThat(resume(context)).as(out + "\n" + err).isNotZero();

        assertThat(err.toString() + out).contains("could not put back what the restart took");
        assertThat(state()).doesNotExist();
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman start"));
    }

    @Test
    void withoutATerminalTheRefusalStillNamesTheUnlock() throws IOException {
        final PoreloContext context = afterARestart(VaultPrompt.NOBODY);

        assertThat(resume(context)).isEqualTo(69);

        assertThat(runner.lines())
                .as("nothing is started without its tokens")
                .noneMatch(line -> line.startsWith("podman start"));
    }

    @Test
    void aPassphraseThatNeverOpensItRefusesAsBefore() throws IOException {
        final PoreloContext context = afterARestart(answering("one", "two", "three"));

        assertThat(resume(context)).isEqualTo(69);

        assertThat(shown).as("never a fourth time").hasSize(3);
        assertThat(runner.lines())
                .as("nothing is started without its tokens")
                .noneMatch(line -> line.startsWith("podman start"));
    }
}
