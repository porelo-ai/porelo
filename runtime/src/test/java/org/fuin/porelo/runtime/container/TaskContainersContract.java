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

    /**
     * Returns a machine with one container made from an image.
     *
     * @param container The container's name.
     * @param image The image's name.
     * @param imageId The image's id when the container was made.
     * @return The task containers.
     */
    protected abstract TaskContainers givenMadeFrom(String container, String image, String imageId);

    @Test
    void givesTheImageAContainerWasMadeFromByNameAndId() {
        final TaskContainers containers = givenMadeFrom("porelo-uc-shell-1", "porelo/uc", "a1b2c3");

        assertThat(containers.imageOf("porelo-uc-shell-1"))
                .hasValueSatisfying(
                        image -> assertThat(image).containsExactly("porelo/uc", "a1b2c3"));
        assertThat(containers.imageOf("porelo-uc-shell-9")).isEmpty();
    }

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

    /** The running task the run questions ask about. */
    protected static final Row REAL = new Row("porelo-p-real", "a1b2c3", true, "p", true);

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

    /**
     * Stops a container of the machine {@link #given} made last, as its runtime would.
     *
     * @param row The container.
     */
    protected abstract void stopped(Row row);

    /**
     * Starts a stopped container of the machine {@link #given} made last again: the same container,
     * another run of it.
     *
     * @param row The container.
     */
    protected abstract void startedAgain(Row row);

    /**
     * Takes a container of the machine {@link #given} made last away, as its runtime would.
     *
     * @param row The container.
     */
    protected abstract void removed(Row row);

    /**
     * Takes a container of the machine {@link #given} made last away and makes another under the
     * same name, running with the same process id and start instant, with another id; a recorded
     * task's record names the new id, as a start records it.
     *
     * @param row The container taken away.
     * @param id The new container's id.
     */
    protected abstract void madeAgain(Row row, String id);

    /**
     * Has the runtime of the machine {@link #given} made last answer no question about a run.
     *
     * @param problem What the runtime says.
     */
    protected abstract void unanswering(String problem);

    /**
     * Has the runtime of the machine {@link #given} made last never finish a question about a run.
     */
    protected abstract void timingOut();

    @Test
    void aRunningTaskHasAMarkThatAnswersItRunsAndNothingElseHasOne() {
        final TaskContainers machine = machine();

        final RunMark mark = machine.markOf("porelo-p-real").orElseThrow();

        assertThat(machine.ask(mark)).isEqualTo(RunAnswer.RUNS);
        assertThat(machine.runs("porelo-p-real")).isEqualTo(RunAnswer.RUNS);
        assertThat(machine.markOf("porelo-p-stopped")).as("a stopped one runs nothing").isEmpty();
        assertThat(machine.markOf("porelo-p-fake")).as("not Porelo's to ask about").isEmpty();
        assertThat(machine.runs("porelo-p-stopped")).isEqualTo(RunAnswer.ENDED);
    }

    @Test
    void aRunThatStoppedHasEndedAndTheAnswerIsNeverKept() {
        final TaskContainers machine = machine();
        final RunMark mark = machine.markOf("porelo-p-real").orElseThrow();
        assertThat(machine.ask(mark)).isEqualTo(RunAnswer.RUNS);

        stopped(REAL);

        assertThat(machine.ask(mark)).isEqualTo(RunAnswer.ENDED);
    }

    @Test
    void aTaskStoppedAndStartedAgainIsANewRun() {
        final TaskContainers machine = machine();
        final RunMark earlier = machine.markOf("porelo-p-real").orElseThrow();
        stopped(REAL);

        startedAgain(REAL);

        final RunMark later = machine.markOf("porelo-p-real").orElseThrow();
        assertThat(later).isNotEqualTo(earlier);
        assertThat(machine.ask(earlier))
                .as("the earlier run is over, though the same container runs again")
                .isEqualTo(RunAnswer.ENDED);
        assertThat(machine.ask(later)).isEqualTo(RunAnswer.RUNS);
    }

    @Test
    void aContainerThatDoesNotExistHasEnded() {
        final TaskContainers machine = machine();
        final RunMark mark = machine.markOf("porelo-p-real").orElseThrow();

        removed(REAL);

        assertThat(machine.ask(mark)).isEqualTo(RunAnswer.ENDED);
        assertThat(machine.markOf("porelo-p-real")).isEmpty();
        assertThat(machine.runs("porelo-p-real")).isEqualTo(RunAnswer.ENDED);
    }

    @Test
    void aContainerRemovedAndMadeAgainUnderTheSameNameIsANewRun() {
        final TaskContainers machine = machine();
        final RunMark task = machine.markOf(REAL.name()).orElseThrow();
        final RunMark other = machine.markOf(FOREIGN.name()).orElseThrow();

        madeAgain(REAL, "b9b9b9");
        madeAgain(FOREIGN, "c8c8c8");

        assertThat(machine.ask(task))
                .as("the recorded task's earlier container is gone, whatever runs under its name")
                .isEqualTo(RunAnswer.ENDED);
        assertThat(machine.ask(other))
                .as("a container with no record, as a login container, is bound by its id too")
                .isEqualTo(RunAnswer.ENDED);
        assertThat(machine.ask(machine.markOf(FOREIGN.name()).orElseThrow()))
                .isEqualTo(RunAnswer.RUNS);
    }

    @Test
    void aRuntimeThatCannotBeAskedLeavesTheRunUnanswered() {
        final TaskContainers machine = machine();
        final RunMark mark = machine.markOf("porelo-p-real").orElseThrow();

        unanswering("runtime is offline");

        assertThat(machine.ask(mark)).isEqualTo(RunAnswer.UNANSWERED);
        assertThat(machine.runs("porelo-p-real")).isEqualTo(RunAnswer.UNANSWERED);
        assertThatThrownBy(() -> machine.markOf("porelo-p-real"))
                .isInstanceOf(RuntimeUnreachable.class)
                .hasMessageContaining("runtime is offline");
        assertThat(machine.markOf("porelo-p-fake"))
                .as("a task name without a record needs no runtime question")
                .isEmpty();
    }

    @Test
    void aQuestionThatTakesTooLongIsUnanswered() {
        final TaskContainers machine = machine();
        final RunMark mark = machine.markOf("porelo-p-real").orElseThrow();

        timingOut();

        assertThat(machine.ask(mark)).isEqualTo(RunAnswer.UNANSWERED);
        assertThat(machine.runs("porelo-p-real")).isEqualTo(RunAnswer.UNANSWERED);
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
