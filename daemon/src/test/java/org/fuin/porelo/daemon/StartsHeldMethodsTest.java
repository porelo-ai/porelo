package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.StartsHolds;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The daemon names the account's held starts in List and lifts them for the person alone. */
class StartsHeldMethodsTest {

    @TempDir Path dir;

    private final List<Map<String, Object>> sent = new ArrayList<>();

    private final VarlinkServer.Replies replies =
            new VarlinkServer.Replies() {
                /** {@inheritDoc} */
                @Override
                public void more(final Map<String, Object> reply) {
                    sent.add(reply);
                }

                /** {@inheritDoc} */
                @Override
                public void last(final Map<String, Object> reply) {
                    sent.add(reply);
                }

                /** {@inheritDoc} */
                @Override
                public boolean streaming() {
                    return false;
                }

                /** {@inheritDoc} */
                @Override
                public boolean open() {
                    return true;
                }
            };

    @Test
    void listNamesTheHoldAndTheHostsStartAndALiftEndsIt() throws Exception {
        final PoreloContext context = context();
        final Path kept = context.paths().tasks().startsLetGo();
        Files.createDirectories(kept.getParent());
        Files.writeString(
                kept, "{\"boot\": \"66666666-7777-8888-9999-000000000000\", \"initStart\": 1}");

        final Map<String, Object> held =
                TaskLifecycleMethods.list(context, new TaskInventory(context));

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

        assertThatThrownBy(
                        () ->
                                TaskLifecycleMethods.handleLiftStartsHold(
                                        context,
                                        Map.of("kind", "restart", "id", "old"),
                                        replies,
                                        Callers.PERSON))
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        ex -> assertThat(ex.getMessage()).contains("NotHeld"));
        assertThatThrownBy(
                        () ->
                                TaskLifecycleMethods.handleLiftStartsHold(
                                        context,
                                        Map.of("kind", "other", "id", id),
                                        replies,
                                        Callers.PERSON))
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        ex -> assertThat(ex.getMessage()).contains("NotLiftable"));

        TaskLifecycleMethods.handleLiftStartsHold(
                context, Map.of("kind", "restart", "id", id), replies, Callers.PERSON);

        assertThat(sent).containsExactly(Map.of("listed", List.of()));
        assertThat(TaskLifecycleMethods.list(context, new TaskInventory(context)).get("startsHeld"))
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

        TaskLifecycleMethods.handleLiftStartsHold(
                context,
                Map.of("kind", StartsHolds.EMERGENCY, "id", hold.id()),
                replies,
                Callers.PERSON,
                () -> broughtBack.set(true));

        assertThat(sent).containsExactly(Map.of("listed", List.of()));
        assertThat(broughtBack).as("nothing the stop stopped is started again").isFalse();
        assertThat(new StartsHolds(context).emergency()).isNull();
    }

    @Test
    void aTasksOwnCallIsRefusedEvenWhereItReachesTheLift() {
        final PoreloContext context = context();

        assertThatThrownBy(
                        () ->
                                TaskLifecycleMethods.handleLiftStartsHold(
                                        context,
                                        Map.of("kind", "restart", "id", "any"),
                                        replies,
                                        Callers.task("porelo-uc-work")))
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        ex -> assertThat(ex.getMessage()).contains("NotAllowed"));
        assertThat(sent).isEmpty();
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
