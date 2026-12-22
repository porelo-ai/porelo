package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.contracts.daemon.taskcontrol.WatchAnswer;
import org.fuin.porelo.core.UsageLimits;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** List names the agents whose usage limit stands, and the account's deputy. */
class UsageReachedMethodsTest {

    @TempDir Path dir;

    @Test
    void aFreshAccountAnswersNoLimitAndNoDeputy() throws Exception {
        final PoreloContext context = context();

        final Map<String, Object> listed =
                ContractCalls.document(
                        TaskLifecycleMethods.list(
                                context, new TaskInventory(TaskInventory.Parts.of(context))));

        assertThat(listed.get("usageReached"))
                .as("empty, not absent, where no record was ever written")
                .isEqualTo(List.of());
        assertThat(listed.get("deputy")).isEqualTo(Map.of("state", "NONE"));
    }

    @Test
    void aLimitAnAnswerRecordedIsListedByAgentAndProvider() throws Exception {
        final PoreloContext context = context();
        final Instant now = Instant.now();
        new UsageLimits(context.paths().tasks().usageLimits())
                .reached(
                        new UsageLimits.Key("agent", "provider", "key"),
                        "model",
                        now,
                        now.plusSeconds(600).toString());

        final Map<String, Object> listed =
                ContractCalls.document(
                        TaskLifecycleMethods.list(
                                context, new TaskInventory(TaskInventory.Parts.of(context))));

        assertThat(listed.get("usageReached"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .singleElement()
                .isEqualTo(
                        Map.of(
                                "agent",
                                "agent",
                                "provider",
                                "provider",
                                "since",
                                now.toString(),
                                "until",
                                now.plusSeconds(600).toString()));
    }

    @Test
    void recordsThatCannotBeReadLeaveTheMemberAbsent() throws Exception {
        final PoreloContext context = context();
        final Path limits = context.paths().tasks().usageLimits();
        Files.createDirectories(limits.getParent());
        Files.writeString(limits, "not a directory");

        final Map<String, Object> listed =
                ContractCalls.document(
                        TaskLifecycleMethods.list(
                                context, new TaskInventory(TaskInventory.Parts.of(context))));

        assertThat(listed).doesNotContainKey("usageReached").containsKey("deputy");
    }

    @Test
    void watchSendsAgainWhenALimitIsRecorded() throws Exception {
        final PoreloContext context = context();
        final Instant now = Instant.now();
        final ContractCalls.Sent<WatchAnswer> watching =
                new ContractCalls.Sent<>(true) {
                    @Override
                    public void more(final WatchAnswer answer) {
                        super.more(answer);
                        open = records().size() < 2;
                        if (open) {
                            try {
                                new UsageLimits(context.paths().tasks().usageLimits())
                                        .reached(
                                                new UsageLimits.Key("agent", "provider", "key"),
                                                null,
                                                now,
                                                null);
                            } catch (java.io.IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        }
                    }
                };

        TaskLifecycleMethods.watch(
                context, new TaskInventory(TaskInventory.Parts.of(context)), watching);

        final List<Map<String, Object>> sent = watching.documents();
        assertThat(sent).hasSize(2);
        assertThat(sent.get(0).get("usageReached")).isEqualTo(List.of());
        assertThat(sent.get(1).get("usageReached"))
                .as("a limit recorded is a change, though no task changed")
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .hasSize(1);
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
