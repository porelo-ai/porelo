package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.app.taskstate.HelperEndings;
import org.fuin.porelo.app.taskstate.HostDirectories;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Tests the one way a {@code TaskInventory.Task} is built. */
class TaskInventoryTaskTest {

    private static final TaskSources SOURCES =
            new TaskSources(
                    "c".repeat(40),
                    List.of(
                            new TaskSources.Source(
                                    "lib",
                                    "/srv/lib.git",
                                    "porelo/t1",
                                    false,
                                    "a".repeat(40),
                                    "b".repeat(40))));

    private static final List<HelperEndings.Ended> HELPERS_ENDED =
            List.of(new HelperEndings.Ended("gate", HelperEndings.Bound.HELPER));

    private static final HostDirectories.Known DIRECTORY =
            new HostDirectories.Known.Mounted(
                    "/srv/shared", java.time.Instant.parse("2026-01-01T00:00:03Z"));

    private static final RecordComponent[] COMPONENTS =
            TaskInventory.Task.class.getRecordComponents();

    /** A record with every component set to a value its default is not. */
    private static TaskInventory.Task full() {
        return TaskInventory.Task.builder()
                .name("porelo-uc-t1")
                .project("uc")
                .securityClass("guarded")
                .state("running")
                .running(true)
                .helpers(2L)
                .agent("some-agent")
                .mode("agent")
                .prompt("echo marker")
                .branch("porelo/t1")
                .since("2026-01-01T00:00:00Z")
                .activity(TaskInventory.Activity.WORKING)
                .waitingFor("review")
                .clearance("deny")
                .label("lbl")
                .waiting(1)
                .startAction("start")
                .startDetail("why")
                .repository("backend")
                .commit("abc123")
                .derived(
                        new AgentWaiting.Derived(
                                AgentWaiting.Screen.WAITING,
                                "input",
                                true,
                                "last",
                                AgentWaiting.Asked.CANNOT_SAY,
                                "from",
                                "s1",
                                true,
                                AgentWaiting.Turn.CANNOT_SAY))
                .credentials(Map.of("k", "forge.example"))
                .grants(Map.of("g", Map.of("a", "b")))
                .provider("prov")
                .agentEnded(
                        new AgentEnding.Ended(
                                "2026-01-01T00:00:00Z",
                                true,
                                "",
                                "agent",
                                0,
                                0,
                                "done",
                                false,
                                false))
                .handIns(new HandIns.Summary("r1", 5L, List.of()))
                .takeOutLimit(6L)
                .builds(new TaskBuilds.View("reader", "", List.of()))
                .sources(SOURCES)
                .parameters(Map.of("x", new TaskInventory.ParameterGiven(List.of("1"), "cli")))
                .phase("build")
                .lastWrote("2026-01-01T00:00:01Z")
                .inboxWaiting(3)
                .forgeBranch("feature/x")
                .certified(true)
                .certifiedUntil("2026-02-01T00:00:00Z")
                .model("m1")
                .modelLabel("M1")
                .modelFrom("project")
                .named("t1")
                .logicalTask("t1-logical")
                .ended(
                        new TaskInventory.Ended(
                                TaskInventory.EndOutcome.DONE, "why", "2026-01-01T00:00:02Z"))
                .result(new TaskResult.Taken("out.txt", TaskResult.State.HANDED, 4L))
                .readOnly(true)
                .runtime("gvisor")
                .lacks(List.of("security_label"))
                .weaker(false)
                .effort("high")
                .conversation("plan-1")
                .viewOpen(true)
                .helpersEnded(HELPERS_ENDED)
                .readable("Analysis · #728")
                .certificateMeantToEnd(true)
                .hostDirectory(DIRECTORY)
                .build();
    }

    /** A builder given every required component and nothing else, but without the one named. */
    private static TaskInventory.Task.Builder requiredBut(final String left) {
        final TaskInventory.Task.Builder builder = TaskInventory.Task.builder();
        final java.util.Map<String, Consumer<TaskInventory.Task.Builder>> each =
                new java.util.LinkedHashMap<>();
        each.put("name", b -> b.name("porelo-uc-t1"));
        each.put("project", b -> b.project("uc"));
        each.put("securityClass", b -> b.securityClass("guarded"));
        each.put("state", b -> b.state("running"));
        each.put("running", b -> b.running(true));
        each.put("helpers", b -> b.helpers(2L));
        each.put("agent", b -> b.agent("some-agent"));
        each.put("mode", b -> b.mode("agent"));
        each.put("prompt", b -> b.prompt("echo marker"));
        each.put("branch", b -> b.branch("porelo/t1"));
        each.put("since", b -> b.since("2026-01-01T00:00:00Z"));
        each.put("activity", b -> b.activity(TaskInventory.Activity.WORKING));
        each.put("waitingFor", b -> b.waitingFor("review"));
        each.put("clearance", b -> b.clearance("deny"));
        each.put("label", b -> b.label("lbl"));
        each.put("waiting", b -> b.waiting(1));
        each.put("startAction", b -> b.startAction("start"));
        each.put("startDetail", b -> b.startDetail("why"));
        each.forEach(
                (name, set) -> {
                    if (!name.equals(left)) {
                        set.accept(builder);
                    }
                });
        return builder;
    }

    static List<String> required() {
        return TaskInventory.Task.Builder.REQUIRED;
    }

    @Test
    void everyComponentHasASetterOfItsOwnNameAndType() throws NoSuchMethodException {
        for (final RecordComponent component : COMPONENTS) {
            assertThat(
                            TaskInventory.Task.Builder.class
                                    .getMethod(component.getName(), component.getType())
                                    .getReturnType())
                    .as(component.getName())
                    .isEqualTo(TaskInventory.Task.Builder.class);
        }
    }

    @Test
    void theRequiredComponentsAreTheOnesTheShortestFormDemanded() {
        assertThat(Arrays.stream(COMPONENTS).map(RecordComponent::getName).toList())
                .containsAll(TaskInventory.Task.Builder.REQUIRED);
    }

    @Test
    void onlyTheRequiredComponentsGiveEveryOtherItsDefault() {
        assertThat(requiredBut("").build())
                .isEqualTo(
                        new TaskInventory.Task(
                                "porelo-uc-t1",
                                "uc",
                                "guarded",
                                "running",
                                true,
                                2L,
                                "some-agent",
                                "agent",
                                "echo marker",
                                "porelo/t1",
                                "2026-01-01T00:00:00Z",
                                TaskInventory.Activity.WORKING,
                                "review",
                                "deny",
                                "lbl",
                                1,
                                "start",
                                "why",
                                null,
                                null,
                                AgentWaiting.Derived.NOTHING,
                                Map.of(),
                                Map.of(),
                                null,
                                null,
                                HandIns.Summary.none(),
                                64L * 1024 * 1024,
                                TaskBuilds.View.none(),
                                TaskSources.NONE,
                                Map.of(),
                                "",
                                "",
                                0,
                                null,
                                false,
                                "",
                                "",
                                "",
                                "",
                                null,
                                null,
                                null,
                                null,
                                false,
                                null,
                                null,
                                true,
                                null,
                                null,
                                null,
                                List.of(),
                                null,
                                false,
                                new HostDirectories.Known.Unknown()));
    }

    @Test
    void aDirectoryThatCannotBeToldIsNeverSaidToBeNone() {
        // Harm: a client that recreates the task would leave the person's directory out unasked.
        assertThat(requiredBut("").build().asMap())
                .as("nothing is said where it cannot be told")
                .doesNotContainKey("hostDirectory");
        assertThat(
                        requiredBut("")
                                .hostDirectory(new HostDirectories.Known.None())
                                .build()
                                .asMap()
                                .get("hostDirectory"))
                .as("a task without one says so")
                .isEqualTo(Map.of("path", ""));
        assertThat(full().asMap().get("hostDirectory"))
                .as("a task with one says which, where and since when it was accepted")
                .isEqualTo(
                        Map.of(
                                "path", "/srv/shared",
                                "place", "/porelo/exchange",
                                "accepted", "2026-01-01T00:00:03Z"));
    }

    @ParameterizedTest
    @MethodSource("required")
    void aRequiredComponentLeftOutFailsAtBuildNamingIt(final String left) {
        assertThatThrownBy(() -> requiredBut(left).build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("TaskInventory.Task is missing: " + left);
    }

    @Test
    void nullForANonNullComponentFailsAtItsSetter() {
        assertThatThrownBy(() -> TaskInventory.Task.builder().name(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("name");
        assertThatThrownBy(() -> TaskInventory.Task.builder().state(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("state");
        assertThatThrownBy(() -> TaskInventory.Task.builder().since(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("since");
        assertThatThrownBy(() -> TaskInventory.Task.builder().activity(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("activity");
        assertThatThrownBy(() -> TaskInventory.Task.builder().startAction(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("startAction");
        assertThatThrownBy(() -> TaskInventory.Task.builder().startDetail(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("startDetail");
        assertThatThrownBy(() -> TaskInventory.Task.builder().derived(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("derived");
        assertThatThrownBy(() -> TaskInventory.Task.builder().credentials(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("credentials");
        assertThatThrownBy(() -> TaskInventory.Task.builder().grants(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("grants");
        assertThatThrownBy(() -> TaskInventory.Task.builder().handIns(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("handIns");
        assertThatThrownBy(() -> TaskInventory.Task.builder().builds(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("builds");
        assertThatThrownBy(() -> TaskInventory.Task.builder().parameters(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("parameters");
        assertThatThrownBy(() -> TaskInventory.Task.builder().phase(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("phase");
        assertThatThrownBy(() -> TaskInventory.Task.builder().lastWrote(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("lastWrote");
        assertThatThrownBy(() -> TaskInventory.Task.builder().certifiedUntil(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("certifiedUntil");
        assertThatThrownBy(() -> TaskInventory.Task.builder().model(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("model");
        assertThatThrownBy(() -> TaskInventory.Task.builder().modelLabel(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("modelLabel");
        assertThatThrownBy(() -> TaskInventory.Task.builder().modelFrom(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("modelFrom");
        assertThatThrownBy(() -> TaskInventory.Task.builder().helpersEnded(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("helpersEnded");
    }

    @Test
    void theFullRecordSetsEveryComponentApartFromItsDefault() throws ReflectiveOperationException {
        final TaskInventory.Task full = full();
        final TaskInventory.Task minimal = requiredBut("").build();
        for (final RecordComponent component : COMPONENTS) {
            if (TaskInventory.Task.Builder.REQUIRED.contains(component.getName())) {
                continue;
            }
            assertThat(component.getAccessor().invoke(full))
                    .as(component.getName())
                    .isNotEqualTo(component.getAccessor().invoke(minimal));
        }
    }

    @Test
    void everyComponentHoldsTheValueGivenToItsSetter() {
        final TaskInventory.Task full = full();
        assertThat(full.name()).as("name").isEqualTo("porelo-uc-t1");
        assertThat(full.project()).as("project").isEqualTo("uc");
        assertThat(full.securityClass()).as("securityClass").isEqualTo("guarded");
        assertThat(full.state()).as("state").isEqualTo("running");
        assertThat(full.running()).as("running").isEqualTo(true);
        assertThat(full.helpers()).as("helpers").isEqualTo(2L);
        assertThat(full.agent()).as("agent").isEqualTo("some-agent");
        assertThat(full.mode()).as("mode").isEqualTo("agent");
        assertThat(full.prompt()).as("prompt").isEqualTo("echo marker");
        assertThat(full.branch()).as("branch").isEqualTo("porelo/t1");
        assertThat(full.since()).as("since").isEqualTo("2026-01-01T00:00:00Z");
        assertThat(full.activity()).as("activity").isEqualTo(TaskInventory.Activity.WORKING);
        assertThat(full.waitingFor()).as("waitingFor").isEqualTo("review");
        assertThat(full.clearance()).as("clearance").isEqualTo("deny");
        assertThat(full.label()).as("label").isEqualTo("lbl");
        assertThat(full.waiting()).as("waiting").isEqualTo(1);
        assertThat(full.startAction()).as("startAction").isEqualTo("start");
        assertThat(full.startDetail()).as("startDetail").isEqualTo("why");
        assertThat(full.repository()).as("repository").isEqualTo("backend");
        assertThat(full.commit()).as("commit").isEqualTo("abc123");
        assertThat(full.derived())
                .as("derived")
                .isEqualTo(
                        new AgentWaiting.Derived(
                                AgentWaiting.Screen.WAITING,
                                "input",
                                true,
                                "last",
                                AgentWaiting.Asked.CANNOT_SAY,
                                "from",
                                "s1",
                                true,
                                AgentWaiting.Turn.CANNOT_SAY));
        assertThat(full.credentials()).as("credentials").isEqualTo(Map.of("k", "forge.example"));
        assertThat(full.grants()).as("grants").isEqualTo(Map.of("g", Map.of("a", "b")));
        assertThat(full.provider()).as("provider").isEqualTo("prov");
        assertThat(full.agentEnded())
                .as("agentEnded")
                .isEqualTo(
                        new AgentEnding.Ended(
                                "2026-01-01T00:00:00Z",
                                true,
                                "",
                                "agent",
                                0,
                                0,
                                "done",
                                false,
                                false));
        assertThat(full.handIns())
                .as("handIns")
                .isEqualTo(new HandIns.Summary("r1", 5L, List.of()));
        assertThat(full.takeOutLimit()).as("takeOutLimit").isEqualTo(6L);
        assertThat(full.builds())
                .as("builds")
                .isEqualTo(new TaskBuilds.View("reader", "", List.of()));
        assertThat(full.sources()).as("sources").isEqualTo(SOURCES);
        assertThat(full.parameters())
                .as("parameters")
                .isEqualTo(Map.of("x", new TaskInventory.ParameterGiven(List.of("1"), "cli")));
        assertThat(full.phase()).as("phase").isEqualTo("build");
        assertThat(full.lastWrote()).as("lastWrote").isEqualTo("2026-01-01T00:00:01Z");
        assertThat(full.inboxWaiting()).as("inboxWaiting").isEqualTo(3);
        assertThat(full.forgeBranch()).as("forgeBranch").isEqualTo("feature/x");
        assertThat(full.certified()).as("certified").isEqualTo(true);
        assertThat(full.certifiedUntil()).as("certifiedUntil").isEqualTo("2026-02-01T00:00:00Z");
        assertThat(full.model()).as("model").isEqualTo("m1");
        assertThat(full.modelLabel()).as("modelLabel").isEqualTo("M1");
        assertThat(full.modelFrom()).as("modelFrom").isEqualTo("project");
        assertThat(full.named()).as("named").isEqualTo("t1");
        assertThat(full.logicalTask()).as("logicalTask").isEqualTo("t1-logical");
        assertThat(full.ended())
                .as("ended")
                .isEqualTo(
                        new TaskInventory.Ended(
                                TaskInventory.EndOutcome.DONE, "why", "2026-01-01T00:00:02Z"));
        assertThat(full.result())
                .as("result")
                .isEqualTo(new TaskResult.Taken("out.txt", TaskResult.State.HANDED, 4L));
        assertThat(full.readOnly()).as("readOnly").isEqualTo(true);
        assertThat(full.runtime()).as("runtime").isEqualTo("gvisor");
        assertThat(full.lacks()).as("lacks").isEqualTo(List.of("security_label"));
        assertThat(full.weaker()).as("weaker").isEqualTo(false);
        assertThat(full.effort()).as("effort").isEqualTo("high");
        assertThat(full.helpersEnded()).as("helpersEnded").isEqualTo(HELPERS_ENDED);
    }

    @Test
    void toBuilderBuildsAnEqualCopy() {
        final TaskInventory.Task full = full();
        assertThat(full.toBuilder().build()).isEqualTo(full);
        assertThat(requiredBut("").build().toBuilder().build()).isEqualTo(requiredBut("").build());
    }

    @Test
    void toBuilderCountsEveryRequiredComponentAsGivenAnExplicitNullIncluded() {
        final TaskInventory.Task built =
                requiredBut("")
                        .project(null)
                        .securityClass(null)
                        .agent(null)
                        .mode(null)
                        .prompt(null)
                        .branch(null)
                        .waitingFor(null)
                        .clearance(null)
                        .label(null)
                        .build();
        assertThat(built.toBuilder().build()).isEqualTo(built);
    }

    @Test
    void theSetterOrderDoesNotMatter() {
        final TaskInventory.Task.Builder reversed = TaskInventory.Task.builder();
        reversed.hostDirectory(DIRECTORY);
        reversed.certificateMeantToEnd(true);
        reversed.readable("Analysis · #728");
        reversed.helpersEnded(HELPERS_ENDED);
        reversed.effort("high");
        reversed.weaker(false);
        reversed.lacks(List.of("security_label"));
        reversed.runtime("gvisor");
        reversed.readOnly(true);
        reversed.conversation("plan-1");
        reversed.viewOpen(true);
        reversed.result(new TaskResult.Taken("out.txt", TaskResult.State.HANDED, 4L));
        reversed.ended(
                new TaskInventory.Ended(
                        TaskInventory.EndOutcome.DONE, "why", "2026-01-01T00:00:02Z"));
        reversed.logicalTask("t1-logical");
        reversed.named("t1");
        reversed.modelFrom("project");
        reversed.modelLabel("M1");
        reversed.model("m1");
        reversed.certifiedUntil("2026-02-01T00:00:00Z");
        reversed.certified(true);
        reversed.forgeBranch("feature/x");
        reversed.inboxWaiting(3);
        reversed.lastWrote("2026-01-01T00:00:01Z");
        reversed.phase("build");
        reversed.parameters(Map.of("x", new TaskInventory.ParameterGiven(List.of("1"), "cli")));
        reversed.sources(SOURCES);
        reversed.builds(new TaskBuilds.View("reader", "", List.of()));
        reversed.takeOutLimit(6L);
        reversed.handIns(new HandIns.Summary("r1", 5L, List.of()));
        reversed.agentEnded(
                new AgentEnding.Ended(
                        "2026-01-01T00:00:00Z", true, "", "agent", 0, 0, "done", false, false));
        reversed.provider("prov");
        reversed.grants(Map.of("g", Map.of("a", "b")));
        reversed.credentials(Map.of("k", "forge.example"));
        reversed.derived(
                new AgentWaiting.Derived(
                        AgentWaiting.Screen.WAITING,
                        "input",
                        true,
                        "last",
                        AgentWaiting.Asked.CANNOT_SAY,
                        "from",
                        "s1",
                        true,
                        AgentWaiting.Turn.CANNOT_SAY));
        reversed.commit("abc123");
        reversed.repository("backend");
        reversed.startDetail("why");
        reversed.startAction("start");
        reversed.waiting(1);
        reversed.label("lbl");
        reversed.clearance("deny");
        reversed.waitingFor("review");
        reversed.activity(TaskInventory.Activity.WORKING);
        reversed.since("2026-01-01T00:00:00Z");
        reversed.branch("porelo/t1");
        reversed.prompt("echo marker");
        reversed.mode("agent");
        reversed.agent("some-agent");
        reversed.helpers(2L);
        reversed.running(true);
        reversed.state("running");
        reversed.securityClass("guarded");
        reversed.project("uc");
        reversed.name("porelo-uc-t1");

        assertThat(reversed.build()).isEqualTo(full());
    }
}
