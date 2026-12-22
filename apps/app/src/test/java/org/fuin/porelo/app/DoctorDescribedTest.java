package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests that {@code porelo doctor} prints what the running daemon says it offers and protects a
 * task with, as text and as JSON, and says in one line when no daemon answers.
 */
class DoctorDescribedTest {

    private static final MachineReadiness.Described ANSWERED =
            new MachineReadiness.Described(
                    List.of("TaskControl", "Gate"), List.of("no_new_privileges", "gate"));

    @TempDir Path dir;

    private PoreloContext context;

    private String doctor(
            final Function<Path, MachineReadiness.Described> describing,
            final String... arguments) {
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(name -> null, dir),
                                        dir.resolve("bin"),
                                        dir.resolve("libexec-hooks"),
                                        dir.resolve("agents")),
                                command -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final StringWriter out = new StringWriter();
        final DoctorCommand doctor = new DoctorCommand(describing);
        doctor.setContext(context);
        final CommandLine cmd = new CommandLine(doctor);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(new StringWriter()));
        cmd.execute(arguments);
        return out.toString();
    }

    @Test
    void theTextPrintsBothListsAsTheDaemonAnsweredThem() {
        final String text = doctor(socket -> ANSWERED, "--color", "never");

        assertThat(text)
                .contains("\nfunctions           TaskControl, Gate\n")
                .contains("\nprotections         no_new_privileges, gate\n");
    }

    @Test
    void aDaemonThatNamesNoProtectionIsSaidToNameNone() {
        final String text =
                doctor(
                        socket -> new MachineReadiness.Described(List.of("TaskControl"), List.of()),
                        "--color",
                        "never");

        assertThat(text).contains("\nprotections         none\n");
    }

    @Test
    void theJsonCarriesBothListsBesideItsOtherKeys() {
        final Map<?, ?> json = (Map<?, ?>) Json.parse(doctor(socket -> ANSWERED, "--json"));

        assertThat(json.keySet())
                .isEqualTo(
                        java.util.Set.of(
                                "version",
                                "findings",
                                "notes",
                                "paths",
                                "process",
                                "functions",
                                "protections"));
        assertThat(json.get("functions")).isEqualTo(List.of("TaskControl", "Gate"));
        assertThat(json.get("protections")).isEqualTo(List.of("no_new_privileges", "gate"));
    }

    @Test
    void whereNoDaemonAnswersTheTextSaysSoInOneLineAndTheJsonLeavesBothOut() {
        final Function<Path, MachineReadiness.Described> none =
                socket -> {
                    throw new IllegalStateException("not running");
                };
        final String text = doctor(none, "--color", "never");
        final Map<?, ?> json = (Map<?, ?>) Json.parse(doctor(none, "--json"));

        assertThat(text.lines().filter(line -> line.startsWith("functions")).toList())
                .containsExactly(
                        "functions           not known: no answer from the daemon at "
                                + context.paths().daemonSocket()
                                + " (not running)");
        assertThat(text).doesNotContain("\nprotections ");
        assertThat(json.containsKey("functions")).as("functions").isFalse();
        assertThat(json.containsKey("protections")).as("protections").isFalse();
    }

    @Test
    void theDaemonIsAskedForDescribeAtItsSocket() throws Exception {
        final Path socket = dir.resolve("d.sock");
        try (VarlinkServer server = new VarlinkServer(socket, "org.fuin.porelo.Tasks1")) {
            server.method(
                    "Describe",
                    Allowed.OWNER,
                    (caller, parameters, replies) ->
                            replies.last(
                                    Map.of(
                                            "functions",
                                            List.of("TaskControl"),
                                            "protections",
                                            List.of("gate"))));
            Thread.ofVirtual().start(server);

            assertThat(MachineReadiness.describedAt(socket))
                    .isEqualTo(
                            new MachineReadiness.Described(
                                    List.of("TaskControl"), List.of("gate")));
        }
    }

    @Test
    void aDaemonWithoutDescribeFailsLoudAsAnyOtherError() throws Exception {
        final Path socket = dir.resolve("d.sock");
        try (VarlinkServer server = new VarlinkServer(socket, "org.fuin.porelo.Tasks1")) {
            server.method(
                    "Process",
                    Allowed.OWNER,
                    (caller, parameters, replies) -> replies.last(Map.of()));
            Thread.ofVirtual().start(server);

            assertThatThrownBy(() -> MachineReadiness.describedAt(socket))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("org.varlink.service.MethodNotFound")
                    .hasMessageNotContaining("older");
        }
    }

    @Test
    void theDaemonsWordsAndErrorAreMadePrintableBeforeTheyArePrinted() {
        final String text =
                doctor(
                        socket ->
                                new MachineReadiness.Described(
                                        List.of("Task\u001b[2KControl"), List.of("gate\u202e")),
                        "--color",
                        "never");
        final String failed =
                doctor(
                        socket -> {
                            throw new IllegalStateException("broken\u001b[8m\nhidden");
                        },
                        "--color",
                        "never");

        assertThat(text)
                .doesNotContain("\u001b[2K", "\u202e")
                .contains("\nfunctions           Task\\x1b[2KControl\n")
                .contains("\nprotections         gate\\u202e\n");
        assertThat(failed).doesNotContain("\u001b[8m").contains("(broken\\x1b[8m\\x0ahidden)\n");
    }

    @Test
    void noSocketIsNoDaemonRunning() {
        assertThatThrownBy(() -> MachineReadiness.describedAt(dir.resolve("none.sock")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("not running");
    }
}
