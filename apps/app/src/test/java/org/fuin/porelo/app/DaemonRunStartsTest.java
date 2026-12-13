package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.task.DaemonRunStarts;
import org.fuin.porelo.app.task.TaskLaunch;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.varlink.TasksContract;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A start made outside the daemon begins its run in the daemon, or is refused. */
class DaemonRunStartsTest {

    private static final String TASK = "porelo-uc_shop-2";

    private static final String URL = "https://review.stub.invalid/uc/shop/pull/7";

    private static final RunPlace AT =
            RunPlace.atPullRequest(
                    org.fuin.porelo.gate.review.TaskParts.anothersWork(
                            java.util.List.of(
                                    org.fuin.porelo.gate.review.Right.REPLY,
                                    org.fuin.porelo.gate.review.Right.OPEN_THREADS)),
                    "shop-2",
                    URL);

    @TempDir Path dir;

    private final List<String> asked = new CopyOnWriteArrayList<>();

    private final List<Map<String, Object>> sent = new CopyOnWriteArrayList<>();

    private VarlinkServer daemon(final VarlinkServer.Method beginRun) {
        final VarlinkServer server =
                new VarlinkServer(dir.resolve("d.sock"), TasksContract.INTERFACE);
        server.method("BeginRun", org.fuin.porelo.wire.varlink.Allowed.OWNER, beginRun);
        Thread.ofVirtual().start(server);
        return server;
    }

    private DaemonRunStarts starts() {
        return new DaemonRunStarts(dir.resolve("d.sock"), LimitFactors.DEFAULT);
    }

    @Test
    void aRunAtAPullRequestIsBegunInTheDaemonForTheTasksContainer() throws Exception {
        try (VarlinkServer server =
                daemon(
                        (caller, parameters, replies) -> {
                            asked.add(String.valueOf(parameters.get("task")));
                            sent.add(Map.copyOf(parameters));
                            replies.last(Map.of("run", 1, "head", "a".repeat(40)));
                        })) {
            starts().begin(TASK, AT);
        }

        assertThat(asked).as("asked once, for the container").containsExactly(TASK);
        // The daemon reads a call strictly: its one field, the contract's string, and no other.
        assertThat(sent).containsExactly(Map.of("task", TASK));
    }

    @Test
    void aDaemonsTypedRefusalRefusesTheStartByItsName() throws Exception {
        try (VarlinkServer server =
                daemon(
                        (caller, parameters, replies) -> {
                            throw new VarlinkException(
                                    TasksContract.INTERFACE + ".NotTheTasksPush",
                                    Map.of("head", "a".repeat(40)));
                        })) {
            assertThatThrownBy(() -> starts().begin(TASK, AT))
                    .as("refused as the daemon refused it")
                    .isInstanceOf(TaskLaunch.RunStarts.Refused.class)
                    .hasMessageContaining("NotTheTasksPush");
        }
    }

    @Test
    void aTypedRefusalIsSaidAsItsNameAndFieldsNeverAsAJavaMap() throws Exception {
        try (VarlinkServer server =
                daemon(
                        (caller, parameters, replies) -> {
                            throw new VarlinkException(
                                    TasksContract.INTERFACE + ".NotTheTasksPush",
                                    Map.of("head", "a".repeat(40)));
                        })) {
            final Throwable refused = catchThrowable(() -> starts().begin(TASK, AT));
            assertThat(org.fuin.porelo.wire.Json.parse(String.valueOf(refused.getMessage())))
                    .as("the refusal as the CLI's other refusals say it")
                    .isEqualTo(Map.of("refused", "NotTheTasksPush", "head", "a".repeat(40)));
        }
    }

    @Test
    void noDaemonRefusesTheStartAndSaysWhere() {
        assertThatThrownBy(() -> starts().begin(TASK, AT))
                .as("no run without the daemon that keeps it")
                .isInstanceOf(TaskLaunch.RunStarts.Refused.class)
                .hasMessageContaining("porelod does not answer");
    }

    @Test
    void aGatePushBeginsNothingAndAsksNoDaemon() {
        starts().begin(TASK, RunPlace.ownPush("uc", null, "shop-2"));

        assertThat(asked).as("nothing asked").isEmpty();
    }
}
