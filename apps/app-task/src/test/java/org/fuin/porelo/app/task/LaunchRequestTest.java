package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.wire.TaskMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Tests the one way a {@code LaunchRequest} is built. */
class LaunchRequestTest {

    private static final RecordComponent[] COMPONENTS = LaunchRequest.class.getRecordComponents();

    /** A record with every component set to a value its default is not. */
    private static LaunchRequest full() {
        return LaunchRequest.builder()
                .task("t1")
                .projectFile(Path.of("p.yml"))
                .agentName("a")
                .providerName("pr")
                .credentialType("ct")
                .tokenHours(5)
                .upstream("u")
                .noGate(true)
                .dryRun(true)
                .clearance("deny")
                .keep(true)
                .mode(TaskMode.UNATTENDED)
                .prompt("do")
                .model("m")
                .maxTurns(3)
                .minutes(7)
                .repository("r")
                .credentials(Map.of("k", "v"))
                .parameters(Map.of("x", new Parameters.Given("1", "cli")))
                .branch("b")
                .subagents(2)
                .base(new TaskBase("main", "caller", null))
                .parent("par")
                .named("n")
                .shortName("s")
                .allRepositories(true)
                .screenGiven(false)
                .result("res.txt")
                .readOnly(true)
                .given(Map.of("f", "text"))
                .effort("high")
                .stopOnExit(true)
                .endWithAgent(true)
                .endWhenSettled(true)
                .sources(List.of(new ChosenSource("s", "main", "dir")))
                .checkout(new NewCheckout("/f", "c"))
                .conversation("plan-7")
                .fromLanded(new LandedBase("a", "main", null))
                .goesOnIn("https://forge.example/a/b/pull/7")
                .online(true)
                .hostDirectory(new LaunchRequest.HostDirectoryAsked("/srv/shared", true))
                .build();
    }

    /** A builder given every required component and nothing else, but without the one named. */
    private static LaunchRequest.Builder requiredBut(final String left) {
        final LaunchRequest.Builder builder = LaunchRequest.builder();
        final java.util.Map<String, Consumer<LaunchRequest.Builder>> each =
                new java.util.LinkedHashMap<>();
        each.put("task", b -> b.task("t1"));
        each.put("projectFile", b -> b.projectFile(Path.of("p.yml")));
        each.put("agentName", b -> b.agentName("a"));
        each.put("providerName", b -> b.providerName("pr"));
        each.put("credentialType", b -> b.credentialType("ct"));
        each.put("tokenHours", b -> b.tokenHours(5));
        each.put("upstream", b -> b.upstream("u"));
        each.put("noGate", b -> b.noGate(true));
        each.put("dryRun", b -> b.dryRun(true));
        each.put("clearance", b -> b.clearance("deny"));
        each.put("keep", b -> b.keep(true));
        each.forEach(
                (name, set) -> {
                    if (!name.equals(left)) {
                        set.accept(builder);
                    }
                });
        return builder;
    }

    static List<String> required() {
        return LaunchRequest.Builder.REQUIRED;
    }

    @Test
    void everyComponentHasASetterOfItsOwnNameAndType() throws NoSuchMethodException {
        for (final RecordComponent component : COMPONENTS) {
            assertThat(
                            LaunchRequest.Builder.class
                                    .getMethod(component.getName(), component.getType())
                                    .getReturnType())
                    .as(component.getName())
                    .isEqualTo(LaunchRequest.Builder.class);
        }
    }

    @Test
    void theRequiredComponentsAreTheOnesTheShortestFormDemanded() {
        assertThat(Arrays.stream(COMPONENTS).map(RecordComponent::getName).toList())
                .containsAll(LaunchRequest.Builder.REQUIRED);
    }

    @Test
    void onlyTheRequiredComponentsGiveEveryOtherItsDefault() {
        assertThat(requiredBut("").build())
                .isEqualTo(
                        new LaunchRequest(
                                "t1",
                                Path.of("p.yml"),
                                "a",
                                "pr",
                                "ct",
                                5,
                                "u",
                                true,
                                true,
                                "deny",
                                true,
                                org.fuin.porelo.wire.TaskMode.SHELL,
                                null,
                                null,
                                null,
                                TaskLaunch.DEFAULT_MINUTES,
                                null,
                                java.util.Map.of(),
                                java.util.Map.of(),
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                false,
                                true,
                                null,
                                false,
                                java.util.Map.of(),
                                null,
                                false,
                                false,
                                false,
                                List.of(),
                                null,
                                null,
                                null,
                                null,
                                false,
                                null));
    }

    @ParameterizedTest
    @MethodSource("required")
    void aRequiredComponentLeftOutFailsAtBuildNamingIt(final String left) {
        assertThatThrownBy(() -> requiredBut(left).build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("LaunchRequest is missing: " + left);
    }

    @Test
    void nullForANonNullComponentFailsAtItsSetter() {
        assertThatThrownBy(() -> LaunchRequest.builder().task(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("task");
        assertThatThrownBy(() -> LaunchRequest.builder().projectFile(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("projectFile");
        assertThatThrownBy(() -> LaunchRequest.builder().clearance(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("clearance");
        assertThatThrownBy(() -> LaunchRequest.builder().mode(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("mode");
        assertThatThrownBy(() -> LaunchRequest.builder().credentials(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("credentials");
        assertThatThrownBy(() -> LaunchRequest.builder().parameters(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("parameters");
        assertThatThrownBy(() -> LaunchRequest.builder().given(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("given");
    }

    @Test
    void theFullRecordSetsEveryComponentApartFromItsDefault() throws ReflectiveOperationException {
        final LaunchRequest full = full();
        final LaunchRequest minimal = requiredBut("").build();
        for (final RecordComponent component : COMPONENTS) {
            if (LaunchRequest.Builder.REQUIRED.contains(component.getName())) {
                continue;
            }
            assertThat(component.getAccessor().invoke(full))
                    .as(component.getName())
                    .isNotEqualTo(component.getAccessor().invoke(minimal));
        }
    }

    @Test
    void everyComponentHoldsTheValueGivenToItsSetter() {
        final LaunchRequest full = full();
        assertThat(full.task()).as("task").isEqualTo("t1");
        assertThat(full.projectFile()).as("projectFile").isEqualTo(Path.of("p.yml"));
        assertThat(full.agentName()).as("agentName").isEqualTo("a");
        assertThat(full.providerName()).as("providerName").isEqualTo("pr");
        assertThat(full.credentialType()).as("credentialType").isEqualTo("ct");
        assertThat(full.tokenHours()).as("tokenHours").isEqualTo(5);
        assertThat(full.upstream()).as("upstream").isEqualTo("u");
        assertThat(full.noGate()).as("noGate").isEqualTo(true);
        assertThat(full.dryRun()).as("dryRun").isEqualTo(true);
        assertThat(full.clearance()).as("clearance").isEqualTo("deny");
        assertThat(full.keep()).as("keep").isEqualTo(true);
        assertThat(full.mode()).as("mode").isEqualTo(TaskMode.UNATTENDED);
        assertThat(full.prompt()).as("prompt").isEqualTo("do");
        assertThat(full.model()).as("model").isEqualTo("m");
        assertThat(full.maxTurns()).as("maxTurns").isEqualTo(3);
        assertThat(full.minutes()).as("minutes").isEqualTo(7);
        assertThat(full.repository()).as("repository").isEqualTo("r");
        assertThat(full.credentials()).as("credentials").isEqualTo(Map.of("k", "v"));
        assertThat(full.parameters())
                .as("parameters")
                .isEqualTo(Map.of("x", new Parameters.Given("1", "cli")));
        assertThat(full.branch()).as("branch").isEqualTo("b");
        assertThat(full.subagents()).as("subagents").isEqualTo(2);
        assertThat(full.base()).as("base").isEqualTo(new TaskBase("main", "caller", null));
        assertThat(full.parent()).as("parent").isEqualTo("par");
        assertThat(full.named()).as("named").isEqualTo("n");
        assertThat(full.shortName()).as("shortName").isEqualTo("s");
        assertThat(full.allRepositories()).as("allRepositories").isEqualTo(true);
        assertThat(full.screenGiven()).as("screenGiven").isFalse();
        assertThat(full.result()).as("result").isEqualTo("res.txt");
        assertThat(full.readOnly()).as("readOnly").isEqualTo(true);
        assertThat(full.given()).as("given").isEqualTo(Map.of("f", "text"));
        assertThat(full.effort()).as("effort").isEqualTo("high");
        assertThat(full.stopOnExit()).as("stopOnExit").isEqualTo(true);
        assertThat(full.endWithAgent()).as("endWithAgent").isEqualTo(true);
        assertThat(full.endWhenSettled()).as("endWhenSettled").isEqualTo(true);
        assertThat(full.conversation()).as("conversation").isEqualTo("plan-7");
        assertThat(full.fromLanded()).as("fromLanded").isEqualTo(new LandedBase("a", "main", null));
        assertThat(full.goesOnIn()).as("goesOnIn").isEqualTo("https://forge.example/a/b/pull/7");
        assertThat(full.online()).as("online").isTrue();
        assertThat(full.hostDirectory())
                .as("hostDirectory")
                .isEqualTo(new LaunchRequest.HostDirectoryAsked("/srv/shared", true));
    }

    @Test
    void toBuilderBuildsAnEqualCopy() {
        final LaunchRequest full = full();
        assertThat(full.toBuilder().build()).isEqualTo(full);
        assertThat(requiredBut("").build().toBuilder().build()).isEqualTo(requiredBut("").build());
    }

    @Test
    void toBuilderCountsEveryRequiredComponentAsGivenAnExplicitNullIncluded() {
        final LaunchRequest built =
                requiredBut("")
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .upstream(null)
                        .build();
        assertThat(built.toBuilder().build()).isEqualTo(built);
    }

    @Test
    void theSetterOrderDoesNotMatter() {
        final LaunchRequest.Builder reversed = LaunchRequest.builder();
        reversed.goesOnIn("https://forge.example/a/b/pull/7");
        reversed.hostDirectory(new LaunchRequest.HostDirectoryAsked("/srv/shared", true));
        reversed.online(true);
        reversed.fromLanded(new LandedBase("a", "main", null));
        reversed.conversation("plan-7");
        reversed.checkout(new NewCheckout("/f", "c"));
        reversed.sources(List.of(new ChosenSource("s", "main", "dir")));
        reversed.endWhenSettled(true);
        reversed.endWithAgent(true);
        reversed.stopOnExit(true);
        reversed.effort("high");
        reversed.given(Map.of("f", "text"));
        reversed.readOnly(true);
        reversed.result("res.txt");
        reversed.screenGiven(false);
        reversed.allRepositories(true);
        reversed.shortName("s");
        reversed.named("n");
        reversed.parent("par");
        reversed.base(new TaskBase("main", "caller", null));
        reversed.subagents(2);
        reversed.branch("b");
        reversed.parameters(Map.of("x", new Parameters.Given("1", "cli")));
        reversed.credentials(Map.of("k", "v"));
        reversed.repository("r");
        reversed.minutes(7);
        reversed.maxTurns(3);
        reversed.model("m");
        reversed.prompt("do");
        reversed.mode(TaskMode.UNATTENDED);
        reversed.keep(true);
        reversed.clearance("deny");
        reversed.dryRun(true);
        reversed.noGate(true);
        reversed.upstream("u");
        reversed.tokenHours(5);
        reversed.credentialType("ct");
        reversed.providerName("pr");
        reversed.agentName("a");
        reversed.projectFile(Path.of("p.yml"));
        reversed.task("t1");

        assertThat(reversed.build()).isEqualTo(full());
    }

    @Test
    void anotherTaskNameKeepsANamedTaskNamedAndAnUnnamedOneUnnamed() {
        assertThat(full().withTask("other").named()).isEqualTo("other");
        assertThat(full().withTask("other").task()).isEqualTo("other");
        assertThat(full().toBuilder().named(null).build().withTask("other").named()).isNull();
        assertThat(full().withTask("other"))
                .isEqualTo(full().toBuilder().task("other").named("other").build());
    }

    @Test
    void aTaskThatEndsWhenSettledIsStoppedOrRemovedAsItIsKept() {
        final LaunchRequest.Builder asked = requiredBut("").endWhenSettled(true);
        assertThat(asked.keep(true).build().whenSettled())
                .isEqualTo(org.fuin.porelo.wire.WhenSettled.STOP);
        assertThat(asked.keep(false).build().whenSettled())
                .isEqualTo(org.fuin.porelo.wire.WhenSettled.REMOVE);
        assertThat(asked.endWhenSettled(false).build().whenSettled()).isNull();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "AGENT, true",
        "AGENT, false",
        "UNATTENDED, true",
        "UNATTENDED, false"
    })
    void aTaskWithAnAgentMayEndWhenSettledKeptOrNot(final TaskMode mode, final boolean keep) {
        assertThat(
                        requiredBut("")
                                .endWhenSettled(true)
                                .mode(mode)
                                .keep(keep)
                                .build()
                                .sessionEndRefusal())
                .isNull();
    }

    @Test
    void aShellHasNoAgentWhoseEndCouldSettleTheTask() {
        assertThat(
                        requiredBut("")
                                .endWhenSettled(true)
                                .mode(TaskMode.SHELL)
                                .build()
                                .sessionEndRefusal())
                .contains("--end-when-settled", "--attach agent");
    }

    // Harm: the session's end stops the task while a comment of it still waits.
    @Test
    void aSessionEndThatStopsTheTaskDoesNotGoWithEndingWhenSettled() {
        assertThat(
                        requiredBut("")
                                .endWhenSettled(true)
                                .mode(TaskMode.AGENT)
                                .stopOnExit(true)
                                .build()
                                .sessionEndRefusal())
                .contains("--end-when-settled", "--stop-on-exit");
        assertThat(
                        requiredBut("")
                                .endWhenSettled(true)
                                .mode(TaskMode.AGENT)
                                .endWithAgent(true)
                                .build()
                                .sessionEndRefusal())
                .contains("--end-when-settled", "--end-with-agent");
    }

    @Test
    void anAgentEndingTheSessionStillStopsOnExit() {
        assertThat(requiredBut("").endWithAgent(true).build().stopOnExit()).isTrue();
    }

    @Test
    void theGivenFilesAreCopiedAndUnchangeable() {
        final java.util.Map<String, String> files =
                new java.util.LinkedHashMap<>(Map.of("f", "text"));
        final LaunchRequest built = requiredBut("").given(files).build();
        files.put("g", "more");
        assertThat(built.given()).containsOnlyKeys("f");
        assertThatThrownBy(() -> built.given().put("h", "x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // Harm: the upstream goes into the mirror's settings and git's words, its password with it.
    @Test
    void theUpstreamIsHeldWithoutTheCredentialInItsAddress() {
        assertThat(
                        requiredBut("")
                                .upstream("https://user:marker-secret@forge.example/a/b.git")
                                .build()
                                .upstream())
                .isEqualTo("https://forge.example/a/b.git");
    }
}
