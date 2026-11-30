package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NoAgentModelTest {
    private static final String TASK = "porelo-p-t";
    private static final TaskParts PARTS =
            new TaskParts(
                    TaskParts.Workspace.FOREIGN,
                    List.of(),
                    true,
                    TaskParts.Account.AUTHOR,
                    Set.of(),
                    true);
    @TempDir Path dir;
    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void noAgentStillRefusesAddedCredentials() {
        assertThat(StartRules.broken(PARTS, true, "deny"))
                .contains(new TaskParts.Broken("foreignWorkLeadsOut", "credentials"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"allow", "off"})
    void noAgentStillRefusesClearanceThatLetsConnectionsThrough(String clearance) {
        assertThat(StartRules.broken(PARTS, false, clearance))
                .contains(new TaskParts.Broken("foreignWorkLeadsOut", "clearance " + clearance));
    }

    @Test
    void anAttachedAgentIsRefusedFromTheDurablePartsBeforeLookingForAnAgent() throws Exception {
        final PoreloContext context = context();
        RunPlace.recordParts(
                Files.createDirectories(context.paths().tasks().taskRecord(TASK)), PARTS);
        assertThatThrownBy(
                        () ->
                                new TaskSession(context)
                                        .attachedAgent(TASK, new PrintWriter(new StringWriter())))
                .as("a session cannot start an agent")
                .isInstanceOfSatisfying(
                        NoAgent.class, refusal -> assertThat(refusal.task()).isEqualTo(TASK))
                .hasMessage(
                        "NoAgent: task " + TASK + " was started without an agent; attach a shell");
        assertThat(runner.lines()).as("nothing ran in the container").isEmpty();
    }

    @Test
    void theStateAndDurablePartsBothKeepNoAgent() throws Exception {
        final PoreloContext context = context();
        RunPlace.recordParts(
                Files.createDirectories(context.paths().tasks().containerState(TASK)), PARTS);
        assertThat(RunPlace.recordedParts(context, TASK)).isEqualTo(PARTS);
        RunPlace.recordParts(
                Files.createDirectories(context.paths().tasks().taskRecord(TASK)), PARTS);
        Files.delete(context.paths().tasks().containerState(TASK).resolve(RunPlace.FILE));
        assertThat(RunPlace.recordedParts(context, TASK)).isEqualTo(PARTS);
    }

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
    }
}
