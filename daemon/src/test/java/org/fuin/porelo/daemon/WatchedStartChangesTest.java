package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.StartEntry;
import org.fuin.porelo.app.task.StartUnderWay;
import org.fuin.porelo.app.task.StartsUnderWay;
import org.fuin.porelo.contracts.daemon.taskcontrol.WatchAnswer;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What an open window is sent of the starts while no task comes or goes. */
class WatchedStartChangesTest {

    @TempDir Path dir;

    // Harm: the window keeps an attempt's refusal and shows no step of the one that runs.
    @Test
    void everyChangeOfOneStartIsSentThoughNoTaskChanged() throws Exception {
        final PoreloContext context = context();
        final StartsUnderWay starts = StartsUnderWay.of(context);
        final StartEntry.Described described =
                new StartEntry.Described("p", "", "", "", "AGENT", "k");
        try (StartUnderWay first = starts.begin(described)) {
            first.refused("NoCertifiedKey", java.util.Map.of(), "no key");
        }
        final Instant end = Instant.now().plus(Duration.ofSeconds(20));
        final ContractCalls.Sent<WatchAnswer> watching =
                new ContractCalls.Sent<>(true) {
                    private StartUnderWay again;

                    @Override
                    public boolean open() {
                        return records().size() < 3 && Instant.now().isBefore(end);
                    }

                    @Override
                    public void more(final WatchAnswer answer) {
                        super.more(answer);
                        if (records().size() == 1) {
                            again = starts.begin(described);
                        } else if (records().size() == 2) {
                            again.step(
                                    new StartStep(
                                            StartStep.Step.IMAGE,
                                            StartStep.State.STARTED,
                                            "Building the image",
                                            "",
                                            "",
                                            "",
                                            ""));
                        }
                    }
                };

        TaskLifecycleMethods.watch(
                context, new TaskInventory(TaskInventory.Parts.of(context)), watching);

        assertThat(watching.records())
                .extracting(answer -> answer.starts().getFirst().state())
                .containsExactly("FAILED", "STARTING", "STARTING");
        assertThat(watching.records().getLast().starts().getFirst().step().text())
                .isEqualTo("Building the image");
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
