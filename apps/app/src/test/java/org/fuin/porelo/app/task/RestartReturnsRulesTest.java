package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Pins which refusals of a task's start return it to waiting, and what the command line's own start
 * of a task is made of.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class RestartReturnsRulesTest {

    private static final String UNATTENDED = RestartReturnsTest.UNATTENDED;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void aRefusalThatMayClearReturnsTheTaskToWaitingWithItsReasonAndItComesBackLater(
            @TempDir Path dir) throws Exception {
        final PoreloContext context = RestartReturnsTest.restarted(runner, dir);
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        final List<String> started = new ArrayList<>();
        final RestartReturns.Starter refusing =
                task -> {
                    started.add(task.name());
                    return RestartReturns.Outcome.later("the vault is locked at the start");
                };

        new RestartReturns(context).bringBack(refusing);

        assertThat(started).containsExactly(UNATTENDED);
        final RestartReturns.Standing waiting =
                new RestartReturns(context)
                        .standings(new TaskInventory(TaskInventory.Parts.of(context)).tasks())
                        .get(UNATTENDED);
        assertThat(waiting.state()).isEqualTo(RestartReturns.State.WAITING);
        assertThat(waiting.why()).isEqualTo("the vault is locked at the start");
        assertThat(new RestartReturns(context).waiting()).isTrue();
        assertThat(new TaskRunRecords(context).current(UNATTENDED))
                .containsEntry("afterRestart", "WAITING")
                .containsEntry("afterRestartWhy", "the vault is locked at the start");

        new RestartReturns(context)
                .bringBack(
                        task -> {
                            started.add(task.name());
                            return new RestartReturns.Outcome(true, "");
                        });

        assertThat(started).as("it was tried again once the refusal cleared").hasSize(2);
        assertThat(
                        new RestartReturns(context)
                                .standings(
                                        new TaskInventory(TaskInventory.Parts.of(context)).tasks())
                                .get(UNATTENDED)
                                .state())
                .isEqualTo(RestartReturns.State.BACK);
    }

    @Test
    void theCommandsStartTellsWhichRefusalsMayClear() {
        final String vault =
                "porelo: the machine restarted since porelo-p-night last ran, and bringing it back\n"
                        + "       needs its two tokens from the vault, which is locked.\n";

        assertThat(LiftCommand.Restart.ended(75, "porelo: held after a restart").later())
                .as("another hold")
                .isTrue();
        assertThat(LiftCommand.Restart.ended(69, vault).later()).as("a locked vault").isTrue();
        assertThat(LiftCommand.Restart.ended(69, "porelo: its place was not reached\n").later())
                .as("the same code for another cause")
                .isFalse();
        assertThat(LiftCommand.Restart.ended(70, "porelo: its image is gone\n"))
                .isEqualTo(new RestartReturns.Outcome(false, "its image is gone"));
        assertThat(LiftCommand.Restart.ended(0, "").back())
                .as("a start that ran no agent brought nothing back")
                .isFalse();
    }

    @Test
    void theCommandsStartCarriesTheCheckOfItsPartsAndPlaceTheRootsStartHas(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = RestartReturnsTest.restarted(runner, dir);
        final CommandLine root = PoreloCli.commandLine(context);
        assertThat(TaskRunCommand.placesOf(root)).as("the binary wires it").isNotNull();

        final CommandLine start = TaskRunCommand.startThrough(root, context, () -> {});

        assertThat(TaskRunCommand.placesOf(start))
                .as("a start made of the root class alone has it too")
                .isNotNull();
        assertThat(TaskRunCommand.movedSourcesOf(root)).as("the binary wires it").isNotNull();
        assertThat(TaskRunCommand.movedSourcesOf(start))
                .as("and what pulls the sources that moved")
                .isNotNull();
    }
}
