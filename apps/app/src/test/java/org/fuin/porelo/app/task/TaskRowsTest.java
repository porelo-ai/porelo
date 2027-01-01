package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.model.AgentWaiting;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link TaskRows}, which reads a task back from the row the daemon sends. Harm: a
 * watching view that renders a task differently from the listing because a field was dropped or
 * misread on the way back - a project lost puts a task under no project, a waiting state lost hides
 * the task that needs somebody.
 */
class TaskRowsTest {

    private static TaskInventory.Task everythingSet() {
        return TaskInventory.Task.builder()
                .name("porelo-uc_build")
                .project("uc")
                .securityClass("guarded")
                .state("Up 4 minutes")
                .running(true)
                .helpers(3)
                .agent("an-agent")
                .mode("AGENT")
                .prompt("do the work")
                .branch("porelo/build")
                .since("2026-11-12T09:58:00Z")
                .activity(TaskInventory.Activity.WAITING)
                .waitingFor("an answer")
                .clearance("ask")
                .label("the build")
                .readable("Analysis · #728")
                .certificateMeantToEnd(true)
                .waiting(1)
                .startAction("RUNNING")
                .startDetail("")
                .repository("api")
                .runtime("gvisor")
                .lacks(List.of("security_label"))
                .weaker(false)
                .commit("0123456789abcdef")
                .derived(
                        new AgentWaiting.Derived(
                                AgentWaiting.Screen.WAITING,
                                "trust",
                                true,
                                "Trust this folder?",
                                AgentWaiting.Asked.ASKED,
                                "declared",
                                "session-1",
                                true,
                                AgentWaiting.Turn.CANNOT_SAY))
                .credentials(Map.of("forge", "example.org"))
                .grants(
                        Map.of(
                                "forge",
                                Map.of(
                                        "grantedBy",
                                        "someone",
                                        "grantedAt",
                                        "2026-11-12T09:00:00Z")))
                .provider("provider-a")
                .parameters(
                        Map.of("depth", new TaskInventory.ParameterGiven(List.of("2"), "start")))
                .phase("Starting the agent")
                .lastWrote("2026-11-12T09:59:00Z")
                .inboxWaiting(2)
                .forgeBranch("feature/build")
                .certified(true)
                .certifiedUntil("2026-11-13T09:00:00Z")
                .model("a-model")
                .modelLabel("A Model")
                .modelFrom("start")
                .named("named-build")
                .logicalTask("build")
                .ended(
                        new TaskInventory.Ended(
                                TaskInventory.EndOutcome.BLOCKED,
                                "needs a key",
                                "2026-11-12T10:00:00Z"))
                .build();
    }

    @Test
    void aTaskReadBackFromItsRowIsSentAsTheSameRow() {
        final TaskInventory.Task sent = everythingSet();
        // Through the wire's own encoding, so numbers arrive as the client receives them.
        final Object received = Json.parse(Json.write(List.of(sent.asMap())));

        final List<TaskInventory.Task> read = TaskRows.read((List<?>) received);

        assertThat(read).hasSize(1);
        assertThat(read.getFirst().asMap())
                .as("every field the row carries comes back as it went")
                .isEqualTo(sent.asMap());
        assertThat(TaskListing.row(read.getFirst(), Instant.parse("2026-11-12T10:00:30Z")))
                .as("and renders as the listing renders the task it came from")
                .isEqualTo(TaskListing.row(sent, Instant.parse("2026-11-12T10:00:30Z")));
    }

    @Test
    void aValueThisClientDoesNotKnowReadsAsTheOneThatSaysNothing() {
        final Map<String, Object> row = new java.util.HashMap<>(everythingSet().asMap());
        row.put("activity", "SOMETHING_LATER");
        row.put("screen", "SOMETHING_LATER");

        final TaskInventory.Task read = TaskRows.read(row);

        assertThat(read.activity()).isEqualTo(TaskInventory.Activity.UNKNOWN);
        assertThat(read.derived().screen()).isEqualTo(AgentWaiting.Screen.UNSEEN);
    }

    @Test
    void aTaskThatOnlyReadsIsSaidSoOnItsRowAndReadBackSo() {
        // The row names the workspace its start recorded; the daemon writes it beside the row.
        final Map<String, Object> row = new java.util.HashMap<>(everythingSet().asMap());
        row.put("workspace", "own");
        assertThat(TaskRows.read(row).readOnly())
                .as("a task that works on its repository")
                .isFalse();

        row.put("workspace", "readOnly");
        assertThat(TaskRows.read(row).readOnly()).as("read only on its repository").isTrue();

        row.put("workspace", "allRepositories");
        assertThat(TaskRows.read(row).readOnly()).as("reading every repository").isTrue();

        row.remove("workspace");
        assertThat(TaskRows.read(row).readOnly()).as("an older daemon's row").isFalse();
    }

    // Harm: a client reads that a task lacks no protection where nobody recorded any.
    @Test
    void aRowCarriesRuntimeAndLacksEachWhenKnownAndOneWithoutTheWordIsWeaker() {
        final Map<String, Object> row = everythingSet().asMap();
        assertThat(row)
                .containsEntry("runtime", "gvisor")
                .containsEntry("lacks", List.of("security_label"))
                .containsEntry("weaker", false);

        row.remove("lacks");
        assertThat(TaskRows.read(row).asMap())
                .containsEntry("runtime", "gvisor")
                .doesNotContainKey("lacks");

        row.remove("weaker");
        assertThat(TaskRows.read(row).protection().weaker())
                .as("a row that does not say it")
                .isTrue();
    }
}
