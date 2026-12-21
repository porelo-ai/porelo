package org.fuin.porelo.runtime.recording;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.runtime.ContainerDescription;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.runtime.NotATaskException;
import org.fuin.porelo.runtime.container.ContainerState;
import org.fuin.porelo.runtime.container.IdentityState;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.fuin.porelo.runtime.container.TaskContainersContract;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;

/**
 * Runs the {@link TaskContainers} contract against the runtime in memory, and pins that it makes,
 * starts, lists and stops a task and records each call without any runtime's flags.
 */
class RecordingContainersTest extends TaskContainersContract {

    /** The runtime of the machine given last. */
    private RecordingRuntime last = new RecordingRuntime();

    @Override
    protected void stopped(final Row row) {
        last.state().tasks.get(row.name()).running = false;
    }

    @Override
    protected void startedAgain(final Row row) {
        last.restarts().orElseThrow().startAgain(row.name());
    }

    @Override
    protected void removed(final Row row) {
        last.state().tasks.remove(row.name());
    }

    @Override
    protected void madeAgain(final Row row, final String id) {
        final RecordingRuntime.Task again = new RecordingRuntime.Task(row.name(), id);
        again.running = true;
        again.recorded = row.recorded();
        last.state().tasks.put(row.name(), again);
    }

    @Override
    protected void unanswering(final String problem) {
        last.state().refusing.put("markOf", problem);
        last.state().refusing.put("ask", problem);
    }

    @Override
    protected void timingOut() {
        unanswering("timed out");
    }

    @Override
    protected TaskContainers givenMadeFrom(
            final String container, final String image, final String imageId) {
        final RecordingRuntime runtime = new RecordingRuntime();
        final RecordingRuntime.Task task = new RecordingRuntime.Task(container, "c-" + container);
        task.image = image;
        task.imageId = imageId;
        runtime.state().tasks.put(container, task);
        return runtime.containers();
    }

    @Override
    protected TaskContainers givenRuntimeUnreachable(final Row row, final String problem) {
        final RecordingRuntime runtime = new RecordingRuntime();
        runtime.state().tasks.put(row.name(), new RecordingRuntime.Task(row.name(), row.id()));
        runtime.state().refusing.put("idOf", problem);
        return runtime.containers();
    }

    @Override
    protected TaskContainers given(final List<Row> rows, final Map<String, String> logins) {
        final RecordingRuntime runtime = new RecordingRuntime();
        last = runtime;
        final RecordingRuntime.State state = runtime.state();
        for (final Row row : rows) {
            final RecordingRuntime.Task task = new RecordingRuntime.Task(row.name(), row.id());
            task.running = row.running();
            task.recorded = row.recorded();
            final String project = row.project();
            if (project != null) {
                task.labels.put(Sidecar.PROJECT_LABEL, project);
            }
            state.tasks.put(row.name(), task);
        }
        logins.forEach(
                (name, value) -> {
                    final RecordingRuntime.Task login =
                            new RecordingRuntime.Task(name, "login-" + name.hashCode());
                    login.labels.put(LOGIN_LABEL, value);
                    state.logins.put(name, login);
                });
        return runtime.containers();
    }

    @Test
    void startsListsAndStopsATaskItMadeAndRecordsEachCall() {
        final RecordingRuntime runtime = new RecordingRuntime();
        final TaskContainers containers = runtime.containers();

        final String id =
                containers.create(
                        new ContainerDescription("porelo-p-one", "porelo/p")
                                .label(Sidecar.PROJECT_LABEL, "p"));
        containers.start("porelo-p-one");
        final List<ContainerSummary> listed = containers.poreloTasks();
        final boolean stopped = containers.stop("porelo-p-one");

        assertThat(listed)
                .singleElement()
                .satisfies(
                        task -> {
                            assertThat(task.name()).isEqualTo("porelo-p-one");
                            assertThat(task.id()).isEqualTo(id);
                            assertThat(task.project()).isEqualTo("p");
                            assertThat(task.running()).isTrue();
                        });
        assertThat(stopped).isTrue();
        assertThat(containers.markOf("porelo-p-one")).isEmpty();
        assertThat(runtime.state().tasks.get("porelo-p-one").image).isEqualTo("porelo/p");
        assertThat(runtime.state().asked)
                .containsExactly(
                        "create porelo-p-one",
                        "start porelo-p-one",
                        "poreloTasks",
                        "stop porelo-p-one",
                        "markOf porelo-p-one");
    }

    @Test
    void givesEachContainerItMakesAnIdOfItsOwn() {
        final TaskContainers containers = new RecordingRuntime().containers();

        final String first = containers.create(new ContainerDescription("porelo-p-a", "porelo/p"));
        containers.forceRemove("porelo-p-a");
        final String second = containers.create(new ContainerDescription("porelo-p-a", "porelo/p"));

        assertThat(second).isNotEqualTo(first);
    }

    @Test
    void removesAContainerAndForgetsIt() {
        final RecordingRuntime runtime = new RecordingRuntime();
        final TaskContainers containers = runtime.containers();
        containers.create(new ContainerDescription("porelo-p-gone", "porelo/p"));
        containers.start("porelo-p-gone");

        assertThat(containers.remove("porelo-p-gone")).isNull();
        assertThat(runtime.state().tasks).doesNotContainKey("porelo-p-gone");
        assertThat(containers.idOf("porelo-p-gone")).isEmpty();
    }

    @Test
    void refusesToMakeASecondContainerOfTheSameName() {
        final TaskContainers containers = new RecordingRuntime().containers();
        containers.create(new ContainerDescription("porelo-p-twice", "porelo/p"));

        assertThatThrownBy(
                        () ->
                                containers.create(
                                        new ContainerDescription("porelo-p-twice", "porelo/p")))
                .hasMessageContaining("porelo-p-twice");
    }

    @Test
    void actsOnNoTaskNamePoreloHoldsNoRecordOf() {
        final TaskContainers containers =
                given(List.of(new Row("porelo-p-fake", "ffff00", true, "p", false)), Map.of());

        assertThatThrownBy(() -> containers.stop("porelo-p-fake"))
                .isInstanceOf(NotATaskException.class);
        assertThatThrownBy(() -> containers.start("porelo-p-fake"))
                .isInstanceOf(NotATaskException.class);
        assertThatThrownBy(() -> containers.forceRemove("porelo-p-fake"))
                .isInstanceOf(NotATaskException.class);
    }

    @Test
    void makesALoginContainerApartFromTheTasks() {
        final RecordingRuntime runtime = new RecordingRuntime();
        final TaskContainers containers = runtime.containers();

        final String id =
                containers.create(
                        new ContainerDescription(
                                        "porelo-login-1700000000001", "porelo/porelo-login")
                                .label(LOGIN_LABEL, "an-agent"));

        assertThat(containers.loginContainers(LOGIN_LABEL))
                .containsExactly(Map.entry("porelo-login-1700000000001", "an-agent"));
        assertThat(runtime.state().tasks).as("held apart from the tasks").isEmpty();
        assertThat(containers.poreloTasks()).isEmpty();
        assertThat(containers.containerStates())
                .as("listed among the identities, as podman ps --all lists it")
                .containsExactly(new IdentityState(id, ContainerState.TERMINAL));
        assertThat(containers.poreloContainers()).containsExactly("porelo-login-1700000000001");
    }
}
