package org.fuin.porelo.runtime.container;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.runtime.ContainerDescription;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.runtime.NotATaskException;
import org.fuin.porelo.runtime.RuntimeUnreachable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * What every {@link TaskContainers} answers for the same machine: written against the interface
 * alone, so each implementation runs it over its own way of holding containers.
 */
public abstract class TaskContainersContract {

    /**
     * One container on the machine.
     *
     * @param name Its name.
     * @param id Its live id.
     * @param running Whether it runs; a stopped one has exited.
     * @param project Its project label, or {@code null}.
     * @param recorded Whether Porelo recorded this id for the name when it made it.
     */
    public record Row(
            String name, String id, boolean running, @Nullable String project, boolean recorded) {}

    /**
     * Returns the task containers of a machine holding these containers, recognizing tasks by the
     * ids recorded for them.
     *
     * @param rows The containers, in the order they were created.
     * @param logins The login containers, each with the value of the label asked for.
     * @return The task containers.
     */
    protected abstract TaskContainers given(List<Row> rows, Map<String, String> logins);

    /**
     * Returns a machine with a recorded task whose runtime cannot be asked for its id.
     *
     * @param row The recorded task.
     * @param problem What the runtime says.
     * @return The task containers.
     */
    protected abstract TaskContainers givenRuntimeUnreachable(Row row, String problem);

    @Test
    void anUnreachableRuntimeDoesNotConfirmAMissingContainer() {
        final TaskContainers containers = givenRuntimeUnreachable(REAL, "runtime is offline");

        assertThatThrownBy(() -> containers.idOf(REAL.name()))
                .isInstanceOf(RuntimeUnreachable.class)
                .hasMessageContaining("runtime is offline");
        assertThat(containers.idOf(NAMED_LIKE_ONE.name()))
                .as("a task name without a record needs no runtime query")
                .isEmpty();
    }

    /** The label the login listing is asked for. */
    protected static final String LOGIN_LABEL = "porelo.agent";

    private static final Row REAL = new Row("porelo-p-real", "a1b2c3", true, "p", true);

    private static final Row STOPPED = new Row("porelo-p-stopped", "d4e5f6", false, "p", true);

    private static final Row NAMED_LIKE_ONE = new Row("porelo-p-fake", "ffff00", true, "p", false);

    private static final Row FOREIGN = new Row("postgres", "0a0b0c", true, null, false);

    private TaskContainers machine() {
        return given(
                List.of(REAL, STOPPED, NAMED_LIKE_ONE, FOREIGN),
                Map.of("porelo-login-1700000000000", "an-agent"));
    }

    @Test
    void listsATaskOnlyWhenItsLiveIdIsTheOnePoreloRecorded() {
        assertThat(machine().poreloTasks())
                .extracting(ContainerSummary::name)
                .containsExactly("porelo-p-real", "porelo-p-stopped");
    }

    @Test
    void listsEveryContainerShapedLikeATaskAsACandidate() {
        assertThat(machine().taskCandidates())
                .extracting(ContainerSummary::name)
                .containsExactly("porelo-p-real", "porelo-p-stopped", "porelo-p-fake");
    }

    @Test
    void readsTheProjectTheIdAndWhetherItRunsOffTheContainer() {
        assertThat(machine().poreloTasks())
                .first()
                .satisfies(
                        task -> {
                            assertThat(task.project()).isEqualTo("p");
                            assertThat(task.id()).isEqualTo("a1b2c3");
                            assertThat(task.running()).isTrue();
                        });
        assertThat(machine().poreloTasks()).last().matches(task -> !task.running());
    }

    @Test
    void namesEveryContainerPoreloMadeAndNoOther() {
        assertThat(machine().poreloContainers())
                .contains("porelo-p-real", "porelo-p-stopped", "porelo-p-fake")
                .doesNotContain("postgres");
    }

    @Test
    void givesTheRecordedIdOfATaskAndNoneForATaskNameWithoutARecord() {
        assertThat(machine().idOf("porelo-p-real")).contains("a1b2c3");
        assertThat(machine().idOf("porelo-p-fake")).isEmpty();
        assertThat(machine().idOf("porelo-p-gone")).isEmpty();
    }

    @Test
    void confirmsAStoppedContainerAndAMissingOneAndLeavesARunningOneOpen() {
        final TaskContainers machine = machine();

        assertThat(machine.stateOf("a1b2c3")).isEqualTo(ContainerState.UNCONFIRMED);
        assertThat(machine.stateOf("d4e5f6")).isEqualTo(ContainerState.TERMINAL);
        assertThat(machine.stateOf("999999")).isEqualTo(ContainerState.ABSENT);
    }

    @Test
    void listsEveryIdentityWithItsStateInTheRuntimesOrderTheLoginContainersToo() {
        assertThat(machine().containerStates())
                .as("every container, as podman ps --all lists them, the login container too")
                .hasSize(5)
                .containsSubsequence(
                        new IdentityState("a1b2c3", ContainerState.UNCONFIRMED),
                        new IdentityState("d4e5f6", ContainerState.TERMINAL),
                        new IdentityState("ffff00", ContainerState.UNCONFIRMED),
                        new IdentityState("0a0b0c", ContainerState.UNCONFIRMED));
    }

    @Test
    void listsContainerStatesInCreationOrder() {
        final TaskContainers containers = given(List.of(STOPPED, FOREIGN, REAL), Map.of());

        assertThat(containers.containerStates())
                .as(
                        "the runtime's listing order, which is creation order, is kept, running or stopped")
                .containsExactly(
                        new IdentityState("d4e5f6", ContainerState.TERMINAL),
                        new IdentityState("0a0b0c", ContainerState.UNCONFIRMED),
                        new IdentityState("a1b2c3", ContainerState.UNCONFIRMED));
    }

    @Test
    void listsTheLoginContainersWithTheLabelAskedFor() {
        assertThat(machine().loginContainers(LOGIN_LABEL))
                .containsExactly(Map.entry("porelo-login-1700000000000", "an-agent"));
    }

    @Test
    void tellsARunningTaskFromAStoppedOneAndFromANameWithoutARecord() {
        final TaskContainers machine = machine();

        assertThat(machine.running("porelo-p-real")).isTrue();
        assertThat(machine.running("porelo-p-stopped")).as("a stopped one runs nothing").isFalse();
        assertThat(machine.running("porelo-p-fake")).as("not Porelo's to ask about").isFalse();
    }

    @Test
    void createsAContainerAndGivesItsId() {
        assertThat(machine().create(new ContainerDescription("porelo-p-new", "porelo/p")))
                .isNotBlank();
    }

    @Test
    void stopsARunningTask() {
        assertThat(machine().stop("porelo-p-real")).isTrue();
    }

    @Test
    void aTaskNameNoContainerHasIsNotATaskToStartStopOrRemove() {
        final TaskContainers machine = machine();

        assertThatThrownBy(() -> machine.start("porelo-p-gone"))
                .isInstanceOf(NotATaskException.class);
        assertThatThrownBy(() -> machine.stop("porelo-p-gone"))
                .isInstanceOf(NotATaskException.class);
        assertThatThrownBy(() -> machine.remove("porelo-p-gone"))
                .isInstanceOf(NotATaskException.class);
        assertThatThrownBy(() -> machine.forceRemove("porelo-p-gone"))
                .isInstanceOf(NotATaskException.class);
    }

    @Test
    void removingAContainerThatIsNotThereIsTheOutcomeAskedFor() {
        final TaskContainers machine = machine();

        assertThat(machine.forceRemove("999999")).isNull();
        assertThat(machine.remove("999999")).isNull();
    }
}
