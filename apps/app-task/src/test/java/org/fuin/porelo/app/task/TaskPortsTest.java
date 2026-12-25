package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.HelperPid;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The ports that are another task's. Harm guarded: two tasks of one account share a port without a
 * word, and one's agent reaches the other's gate or credential broker.
 */
class TaskPortsTest {

    private static final String OWN = "porelo-uc-own";

    @TempDir Path dir;

    private PoreloContext context;

    @BeforeEach
    void machine() {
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
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0);
    }

    private static void holding(final Path state, final String ports) throws Exception {
        Files.createDirectories(state);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        NetworkServices.KEEPER,
                                        List.of("porelo", "shield", "hold", "--tcp", ports),
                                        Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(state);
    }

    private Path state(final String container) {
        return context.paths().tasks().containerState(container);
    }

    @Test
    void theRecordedPortsAreThoseOfEveryOtherTaskWhetherItRunsOrNot() throws Exception {
        holding(state(OWN), "41001,41002");
        holding(state("porelo-uc-stopped"), "41003,41004");
        // A restart of the machine took this one's state; its record stays.
        holding(context.paths().tasks().taskRecord("porelo-uc-restarted"), "41005");

        assertThat(new TaskPorts(context).recorded(OWN))
                .containsExactlyInAnyOrder(41003, 41004, 41005);
    }

    @Test
    void theRunningTasksPortsAreThoseWhoseHolderLives() throws Exception {
        holding(state(OWN), "41001");
        holding(state("porelo-uc-stopped"), "41003");
        holding(state("porelo-uc-running"), "41004,41005");
        HelperPid.record(state(OWN).resolve(NetworkServices.KEEPER + ".pid"), here());
        HelperPid.record(
                state("porelo-uc-running").resolve(NetworkServices.KEEPER + ".pid"), here());

        assertThat(new TaskPorts(context).ofRunning(OWN))
                .isEqualTo(Map.of(41004, "porelo-uc-running", 41005, "porelo-uc-running"));
    }

    @Test
    void anAccountWithoutATaskHasNone() throws Exception {
        assertThat(new TaskPorts(context).recorded(OWN)).isEmpty();
        assertThat(new TaskPorts(context).ofRunning(OWN)).isEmpty();
    }

    @Test
    void aDirectoryThatIsNoTasksAndATaskWithoutHeldPortsAreLeftOut() throws Exception {
        Files.createDirectories(state("another-program"));
        Files.createDirectories(state("porelo-uc-old"));
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        List.of("porelo", "gate", "serve", "--port", "41009"),
                                        Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(state("porelo-uc-old"));

        assertThat(new TaskPorts(context).recorded(OWN)).isEmpty();
    }

    private static ProcessHandle here() {
        return ProcessHandle.current();
    }
}
