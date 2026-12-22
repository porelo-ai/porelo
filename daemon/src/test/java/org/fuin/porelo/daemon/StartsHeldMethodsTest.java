package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.StartsHolds;
import org.fuin.porelo.contracts.daemon.taskcare.LiftStartsHoldRequest;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The daemon names the account's held starts in List and lifts them for the person alone. */
class StartsHeldMethodsTest {

    @TempDir Path dir;

    /** Lifts a hold and does what the lift left to do after its answer. */
    private static Map<String, Object> lift(
            final PoreloContext context,
            final String kind,
            final String id,
            final Caller caller,
            final Runnable afterLift) {
        final Call<LiftStartsHoldRequest> call =
                ContractCalls.call(
                        caller, LiftStartsHoldRequest::read, Map.of("kind", kind, "id", id));
        final Map<String, Object> answer =
                ContractCalls.document(
                        new TaskCareMethods(
                                        context,
                                        new org.fuin.porelo.app.task.TaskControl(context),
                                        afterLift)
                                .liftStartsHold(call));
        ContractCalls.answered(call);
        return answer;
    }

    @Test
    void listNamesTheHoldAndTheHostsStartAndALiftEndsIt() throws Exception {
        final PoreloContext context = context();
        final Path kept = context.paths().tasks().startsLetGo();
        Files.createDirectories(kept.getParent());
        Files.writeString(
                kept, "{\"boot\": \"66666666-7777-8888-9999-000000000000\", \"initStart\": 1}");

        final Map<String, Object> held =
                ContractCalls.document(
                        TaskLifecycleMethods.list(
                                context, new TaskInventory(TaskInventory.Parts.of(context))));

        assertThat(held).containsKey("restartedAt");
        assertThat(held.get("startsHeld"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .singleElement()
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("kind", StartsHolds.RESTART)
                .containsKeys("id", "since")
                .doesNotContainKey("by");
        final String id =
                String.valueOf(
                        ((Map<?, ?>) ((List<?>) held.get("startsHeld")).getFirst()).get("id"));

        assertThatThrownBy(() -> lift(context, "restart", "old", Callers.PERSON, () -> {}))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> assertThat(ex.getMessage()).contains("NotHeld"));
        assertThatThrownBy(() -> lift(context, "other", id, Callers.PERSON, () -> {}))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> assertThat(ex.getMessage()).contains("NotLiftable"));

        final Map<String, Object> lifted = lift(context, "restart", id, Callers.PERSON, () -> {});

        assertThat(lifted).isEqualTo(Map.of("listed", List.of()));
        assertThat(
                        ContractCalls.document(
                                        TaskLifecycleMethods.list(
                                                context,
                                                new TaskInventory(TaskInventory.Parts.of(context))))
                                .get("startsHeld"))
                .as("an empty list is none")
                .isEqualTo(List.of());
    }

    @Test
    void liftingTheEmergencyHoldBringsNothingBack() throws Exception {
        final PoreloContext context = context();
        final StartsHolds.Hold hold =
                java.util.Objects.requireNonNull(
                        new StartsHolds(context).holdEmergency("person:cli").hold());
        final java.util.concurrent.atomic.AtomicBoolean broughtBack =
                new java.util.concurrent.atomic.AtomicBoolean();

        final Map<String, Object> lifted =
                lift(
                        context,
                        StartsHolds.EMERGENCY,
                        hold.id(),
                        Callers.PERSON,
                        () -> broughtBack.set(true));

        assertThat(lifted).isEqualTo(Map.of("listed", List.of()));
        assertThat(broughtBack).as("nothing the stop stopped is started again").isFalse();
        assertThat(new StartsHolds(context).emergency()).isNull();
    }

    @Test
    void aTasksOwnCallIsRefusedEvenWhereItReachesTheLift() {
        final PoreloContext context = context();

        assertThatThrownBy(
                        () ->
                                lift(
                                        context,
                                        "restart",
                                        "any",
                                        Callers.task("porelo-uc-work"),
                                        () -> {}))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> assertThat(ex.getMessage()).contains("NotAllowed"));
    }

    @Test
    void neitherAnMcpClientNorATaskIsOfferedTheLift() {
        assertThat(McpMethods.NEVER).contains("LiftStartsHold");
    }

    private PoreloContext context() {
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
        return new PoreloContext(
                        new FakeCommandRunner().answering("ps", ""),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }
}
