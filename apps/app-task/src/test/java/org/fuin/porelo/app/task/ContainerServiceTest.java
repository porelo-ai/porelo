package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.containers.ContainerPolicy;
import org.fuin.porelo.containers.Engine;
import org.fuin.porelo.containers.EngineException;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.container.BuildContainers;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What a task's start settles for the containers of its builds, and what its end takes away. */
class ContainerServiceTest {

    private static final String TASK = StepWorld.CONTAINER;

    private static final String ID = "a".repeat(64);

    private static final String TASK_IMAGE = "b".repeat(64);

    private static final String POSTGRES = "c".repeat(64);

    private static final String DIGEST = "sha256:" + POSTGRES;

    private static final String SLICE = "porelo-" + "e".repeat(64) + ".slice";

    @TempDir private Path dir;

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final LeftEngine engine = new LeftEngine();

    private PoreloContext context;

    private Path state;

    @BeforeEach
    void aTaskIsMade() throws IOException {
        context = new StepWorld(dir).context.withRuntimes(settings -> runtime);
        state = context.paths().tasks().containerState(TASK);
        Files.createDirectories(state);
        Files.writeString(state.resolve(Sidecar.RECORDED_ID), ID);
        runtime.state().place = new BuildContainers.Place(TASK_IMAGE, SLICE, false);
        final String name = "docker.io/library/postgres:16";
        runtime.state().images.put(name, new RecordingRuntime.Image(name, POSTGRES));
    }

    private String clean() {
        return ContainerService.clean(context, TASK, (machine, role, folder) -> engine.proxy());
    }

    private static Project project(final String... images) {
        return Project.builder()
                .name("uc")
                .description("")
                .baseImage("ubuntu:24.04")
                .imageSnippet("")
                .securityClass(SecurityClass.GUARDED)
                .containerImages(List.of(images))
                .build();
    }

    @Test
    void theImagesAreSettledToTheirIdAndDigestAndSaid() throws IOException {
        // Harm: a tag that moves meanwhile gives a running task another image than its start said.
        final List<String> said = ContainerService.settle(context, TASK, project("postgres:16"));

        assertThat(said).containsExactly("postgres:16 " + DIGEST);
        final ContainerPolicy policy =
                ContainerPolicy.read(state.resolve(TaskRunner.CONTAINERS_FILE));
        assertThat(policy.images())
                .singleElement()
                .satisfies(image -> assertThat(image.id()).isEqualTo(POSTGRES));
        assertThat(policy.cgroupParent()).isEqualTo(SLICE);
        assertThat(policy.taskImage()).isEqualTo(TASK_IMAGE);
        assertThat(policy.gvisor()).isFalse();
    }

    @Test
    void aTaskWithoutASliceOfItsOwnGetsNoContainers() {
        // Harm: a build's containers run beside the task's limits.
        runtime.state().place = new BuildContainers.Place(TASK_IMAGE, null, false);

        assertThatThrownBy(() -> ContainerService.settle(context, TASK, project("postgres:16")))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("without limits");
        assertThat(state.resolve(TaskRunner.CONTAINERS_FILE)).doesNotExist();
    }

    @Test
    void aTaskUnderGvisorGivesItsContainersGvisorToo() throws IOException {
        // Harm: a build's containers share this host's kernel, which the task was kept from.
        runtime.state().place = new BuildContainers.Place(TASK_IMAGE, SLICE, true);

        ContainerService.settle(context, TASK, project("postgres:16"));

        final ContainerPolicy policy =
                ContainerPolicy.read(state.resolve(TaskRunner.CONTAINERS_FILE));
        assertThat(policy.gvisor()).isTrue();
        assertThat(policy.cgroupParent()).isEqualTo(SLICE);
    }

    @Test
    void anImageNamedInTwoWaysIsSettledOnce() throws IOException {
        // Harm: a repository's file that spells the project's image out keeps the task from
        // starting.
        assertThat(
                        ContainerService.settle(
                                context,
                                TASK,
                                project("postgres:16", "docker.io/library/postgres:16")))
                .containsExactly("postgres:16 " + DIGEST);
    }

    @Test
    void anImageThatIsGoneFailsTheStartByItsName() {
        assertThatThrownBy(() -> ContainerService.settle(context, TASK, project("redis:7")))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("redis:7");
    }

    @Test
    void theEndAsksForNothingWhereTheTaskHadNoContainers() {
        assertThat(clean()).isNull();
        assertThat(engine.asked).isEmpty();
    }

    @Test
    void theEndRemovesWhatAKilledHelperLeftAndSaysWhatStays() throws IOException {
        ContainerService.settle(context, TASK, project("postgres:16"));
        final String left = "f".repeat(64);
        engine.containers.add(left);

        assertThat(clean())
                .isEqualTo("what a build of " + TASK + " started is left: containers " + left);
        assertThat(engine.asked).contains("remove " + left);
    }

    @Test
    void theEndNamesANetworkThatStays() throws IOException {
        ContainerService.settle(context, TASK, project("postgres:16"));
        final String network = "beside-0123456789ab-0123456789abcdef";
        engine.networks.add(
                new Engine.Network("f".repeat(64), network, "por0123456789ab", List.of()));

        // Named before any reason, which podman may give without the name.
        assertThat(clean())
                .startsWith(
                        "what a build of " + TASK + " started is left: networks " + network + ";");
    }

    @Test
    void theEndRemovesTheVariablesAKilledHelperLeftAndNothingElse() throws IOException {
        // Harm: a build's password stays readable in the folder of a stopped task.
        ContainerService.settle(context, TASK, project("postgres:16"));
        final Path left = Files.writeString(state.resolve("variables-1"), "PASSWORD=x");

        assertThat(clean()).isNull();
        assertThat(left).doesNotExist();
        assertThat(state.resolve(TaskRunner.CONTAINERS_FILE)).exists();
    }

    @Test
    void aRuntimeThatDoesNotAnswerIsNotTakenForNothingLeft() throws IOException {
        ContainerService.settle(context, TASK, project("postgres:16"));
        engine.silent = true;

        assertThat(clean()).contains("could not be told");
    }

    /** Podman as a task's end asks it: what was left is there, and stays whatever is asked. */
    private static final class LeftEngine {

        final List<String> containers = new ArrayList<>();

        final List<Engine.Network> networks = new ArrayList<>();

        /** What was asked, each as the method and what it names. */
        final List<String> asked = new ArrayList<>();

        boolean silent;

        Engine proxy() {
            return (Engine)
                    Proxy.newProxyInstance(
                            Engine.class.getClassLoader(),
                            new Class<?>[] {Engine.class},
                            (proxy, method, given) -> answer(method.getName(), given[0]));
        }

        private Object answer(final String method, final Object named) {
            asked.add(method + " " + named);
            if (silent) {
                throw new EngineException("no");
            }
            return switch (method) {
                case "labelled" ->
                        containers.stream().map(each -> new Engine.Labelled(each, false)).toList();
                case "secrets" -> List.of();
                case "networks" -> List.copyOf(networks);
                case "remove", "removeNetwork" -> null;
                default -> throw new AssertionError(method);
            };
        }
    }
}
