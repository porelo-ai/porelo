package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.UsageLimits;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code task list --json} answers the usage limits and the deputy as the daemon's List does. */
class TaskListJsonTest {

    @TempDir Path dir;

    private Map<?, ?> listed(final PoreloContext context) {
        final StringWriter out = new StringWriter();
        assertThat(
                        TaskListCommand.json(
                                context,
                                null,
                                new PrintWriter(out),
                                new PrintWriter(new StringWriter())))
                .isZero();
        return (Map<?, ?>) Json.parse(out.toString());
    }

    @Test
    void aFreshAccountAnswersNoLimitAndNoDeputyWithoutTheDaemon() {
        final Map<?, ?> listed = listed(context());

        assertThat(listed.get("usageReached")).isEqualTo(List.of());
        assertThat(listed.get("deputy")).isEqualTo(Map.of("state", "NONE"));
    }

    @Test
    void aRecordedLimitIsNamed() throws Exception {
        final PoreloContext context = context();
        new UsageLimits(context.paths().tasks().usageLimits())
                .reached(
                        new UsageLimits.Key("agent", "provider", "key"), null, Instant.now(), null);

        assertThat(listed(context).get("usageReached"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .singleElement()
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("agent", "agent")
                .containsEntry("provider", "provider")
                .doesNotContainKey("until");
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
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        args -> 0)
                .withRuntimes(settings -> new RecordingRuntime());
    }
}
