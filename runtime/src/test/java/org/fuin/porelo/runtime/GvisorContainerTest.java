package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.project.Limits;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Makes, starts and removes a container under gVisor. Harm where it is wrong: a task without its
 * bounds, one that loses its files at a stop, or one that comes back on the machine's kernel.
 */
class GvisorContainerTest {

    private static final String ID = "ab".repeat(32);

    private static final String OPTIONS =
            "--runtime /usr/lib/porelo-gvisor/current/runsc --runtime-flag ignore-cgroups"
                    + " --runtime-flag overlay2=none";

    private static final String RECORDED =
            "/usr/lib/porelo-gvisor/current/runsc\n"
                    + ID
                    + "\n1073741824\n1500000000\n100\nfalse\n";

    @TempDir Path session;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @BeforeEach
    void aUserManager() throws Exception {
        Files.createDirectories(session.resolve("systemd"));
        Files.writeString(session.resolve("systemd/private"), "");
    }

    private PodmanSettings settings(final String profile) {
        return settings(runner, profile);
    }

    private PodmanSettings settings(final FakeCommandRunner asked, final String profile) {
        return new PodmanSettings(
                asked,
                "podman",
                null,
                Map.of("XDG_RUNTIME_DIR", session.toString())::get,
                null,
                profile,
                () -> LimitFactors.DEFAULT,
                pid -> Optional.empty());
    }

    private Podman podman() {
        return podman(runner);
    }

    private Podman podman(final FakeCommandRunner asked) {
        return new Podman(settings(asked, null));
    }

    private static ContainerDescription description() {
        return new ContainerDescription("porelo-uc-1", "image")
                .limits(new Limits("1g", "1.5", 100, 1024));
    }

    @Test
    void aGvisorContainerIsMadeWithTheFixedProgramItsFlagsAndTheLimitItMeets() {
        runner.answering("inspect", RECORDED);

        podman().create(description().runtime(TaskRuntime.GVISOR));

        assertThat(runner.lines()).noneMatch(line -> line.contains(" rm "));
        assertThat(runner.only("create").describe())
                .startsWith("podman " + OPTIONS + " create ")
                .contains("--ulimit nproc=100:100")
                .contains("--security-opt label=disable")
                .contains("--label org.fuin.porelo.runtime=gvisor");
    }

    // Harm: the task runs on the machine's own kernel while its label says gVisor.
    @Test
    void aContainerPodmanMadeForAnotherRuntimeIsTakenAwayAndRefused() {
        runner.answering("create", ID + "\n");
        runner.answering("inspect", RECORDED.replaceFirst(".*", "crun"));

        assertThatThrownBy(() -> podman().create(description().runtime(TaskRuntime.GVISOR)))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("platform_to_oci_runtime");

        assertThat(runner.lines().getLast()).isEqualTo("podman rm --force " + ID);
    }

    @Test
    void aStandardContainerIsMadeAndStartedWithoutAnyOfIt() {
        podman().create(description());
        podman().start(ID);

        assertThat(runner.only("create").describe())
                .startsWith("podman create ")
                .contains("--label org.fuin.porelo.runtime=standard")
                .doesNotContain("--runtime", "ulimit", "label=disable");
        assertThat(runner.only("start").describe())
                .endsWith("podman start " + ID)
                .doesNotContain("--runtime", "TasksMax");
        assertThat(runner.lines()).noneMatch(line -> line.contains("systemctl"));
    }

    @Test
    void aStartStandsInTheBoundsRecordedWithTheContainer() {
        runner.answering("inspect", RECORDED);

        podman().start(ID);

        final List<String> lines = runner.lines();
        final int bound =
                lines.indexOf(
                        "/usr/bin/systemctl --user set-property --runtime porelo-"
                                + ID
                                + ".slice MemoryMax=1073741824 MemorySwapMax=0"
                                + " TasksMax=500 CPUQuota=150%");
        final String start = lines.getLast();
        assertThat(bound)
                .as("the limits it shares with its builds' containers stand first")
                .isBetween(0, lines.size() - 2);
        assertThat(start)
                .contains(
                        "--slice=porelo-" + ID + ".slice",
                        "--unit=porelo-" + ID + ".scope",
                        "--property=TasksMax=500",
                        "--property=CPUQuota=150%")
                .endsWith("podman " + OPTIONS + " start " + ID);
    }

    @Test
    void whatAnEarlierRunLeftIsEndedBeforeAStartAndNeverARunningTask() {
        final String stop = "/usr/bin/systemctl --user stop porelo-" + ID + ".slice";
        runner.answering("inspect", RECORDED);
        podman().start(ID);
        assertThat(runner.lines()).contains(stop);

        final FakeCommandRunner stuck =
                new FakeCommandRunner()
                        .answering("inspect", RECORDED)
                        .failing("systemctl --user stop", 1, "no");
        assertThatThrownBy(() -> podman(stuck).start(ID))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("may be left");
        assertThat(stuck.lines()).noneMatch(line -> line.contains(" start "));

        final FakeCommandRunner up =
                new FakeCommandRunner().answering("inspect", RECORDED.replace("false", "true"));
        podman(up).start(ID);
        assertThat(up.lines()).doesNotContain(stop);
    }

    @Test
    void aRemovalThatLeavesProcessesBehindSaysSo() {
        runner.answering("inspect", RECORDED).failing("systemctl --user stop", 1, "no");

        assertThat(podman().containers().forceRemove(ID)).contains("may be left", ID);
        assertThat(runner.lines())
                .as("what is left keeps its memory bound")
                .noneMatch(line -> line.contains("revert"));
    }

    @Test
    void aStartThatFailsEndsWhatItLeftAndSaysWhyItFailed() {
        runner.answering("inspect", RECORDED).failing(" start " + ID, 126, "hook failed");

        assertThatThrownBy(() -> podman().start(ID)).isInstanceOf(CommandException.class);

        assertThat(runner.lines().getLast())
                .isEqualTo("/usr/bin/systemctl --user stop porelo-" + ID + ".slice");
    }

    @Test
    void nothingStartsWithoutItsMemoryLimit() {
        runner.answering("inspect", RECORDED).failing("set-property", 1, "refused");

        assertThatThrownBy(() -> podman().start(ID)).isInstanceOf(ContainerException.class);

        assertThat(runner.lines()).noneMatch(line -> line.contains(" start "));
    }

    @Test
    void nothingStartsUnboundedWithoutAUserManager() throws Exception {
        runner.answering("inspect", RECORDED);
        Files.delete(session.resolve("systemd/private"));

        assertThatThrownBy(() -> podman().start(ID))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("user manager");

        assertThat(runner.lines()).noneMatch(line -> line.contains(" start "));
    }

    @Test
    void aContainerWhoseRuntimeOrLimitsCannotBeToldIsNotStarted() {
        runner.answering("inspect", RECORDED.replace("\n100\n", "\nmany\n"));
        assertThatThrownBy(() -> podman().start(ID)).isInstanceOf(ContainerException.class);

        final FakeCommandRunner silent = new FakeCommandRunner().failing("inspect", 125, "no");
        assertThatThrownBy(() -> new Podman(silent).start(ID)).isInstanceOf(CommandException.class);

        assertThat(runner.lines()).noneMatch(line -> line.contains(" start "));
        assertThat(silent.lines()).noneMatch(line -> line.contains(" start "));
    }

    @Test
    void aRemovalTakesTheSliceAwayOnlyOnceTheContainerIsGone() {
        runner.answering("inspect", RECORDED);
        podman().containers().forceRemove(ID);
        assertThat(runner.lines())
                .endsWith(
                        "podman rm --force " + ID,
                        "/usr/bin/systemctl --user stop porelo-" + ID + ".slice",
                        "/usr/bin/systemctl --user revert porelo-" + ID + ".slice");

        final FakeCommandRunner refusing =
                new FakeCommandRunner()
                        .answering("inspect", RECORDED)
                        .failing("rm --force", 125, "is in use");
        new Podman(refusing).containers().forceRemove(ID);
        assertThat(refusing.lines()).noneMatch(line -> line.contains("systemctl"));
    }

    @Test
    void anAgentUnderGvisorEntersNoAppArmorProfile() {
        final Podman confined = new Podman(settings("porelo-task"));
        assertThat(confined.entering(ID, List.of("agent"))).contains("porelo-task");

        runner.answering("inspect", RECORDED);
        assertThat(confined.entering(ID, List.of("agent"))).containsExactly("agent");
    }

    @Test
    void anImagesLabelNeverTakesAStandardTaskOutOfItsProfile() {
        runner.answering("inspect", "crun\n" + ID + "\n0\n0\n5\nfalse\n");

        assertThat(new Podman(settings("porelo-task")).entering(ID, List.of("agent")))
                .contains("porelo-task");
        assertThat(runner.only("inspect").describe()).doesNotContain("Labels");
    }

    @Test
    void aProcessListWithoutARowIsUnknownNeverEmpty() {
        runner.answering("top", "COMMAND\n");

        assertThat(podman().processes(ID)).isEmpty();
    }

    @Test
    void theProcessesOfAGvisorContainerAreReadInsideIt() {
        runner.answering("top", "COMMAND\n").answering("inspect", RECORDED);
        runner.answering("/proc/", "\nsleep\0infinity\0\n\nnode\0/opt/agent-a.js\0");

        assertThat(podman().processes(ID))
                .hasValue(
                        List.of(List.of("sleep", "infinity"), List.of("node", "/opt/agent-a.js")));

        runner.failing("/proc/", 1, "no shell");
        assertThat(podman().processes(ID)).isEmpty();
    }
}
