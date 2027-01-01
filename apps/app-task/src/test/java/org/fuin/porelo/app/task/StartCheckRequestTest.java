package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.core.project.Parameters;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Tests the one way a {@code StartCheckRequest} is built. */
class StartCheckRequestTest {

    private static final RecordComponent[] COMPONENTS =
            StartCheckRequest.class.getRecordComponents();

    /** A record with every component set to a value its default is not. */
    private static final KeptAnswers KEPT = new KeptAnswers();

    private static StartCheckRequest full() {
        return StartCheckRequest.builder()
                .projectFile(Path.of("p.yml"))
                .taskName("t1")
                .agentName("a")
                .providerName("pr")
                .credentialType("ct")
                .repository("r")
                .needsRepository(false)
                .credentials(Map.of("k", "v"))
                .parameters(Map.of("x", new Parameters.Given("1", "cli")))
                .branch("b")
                .shortName("s")
                .allRepositories(true)
                .readOnly(true)
                .given(Map.of("f", "text"))
                .effort("high")
                .from("main")
                .upstream("u")
                .sources(List.of(new ChosenSource("s", "main", "dir")))
                .checkout(new NewCheckout("/f", "c"))
                .fromLanded(new LandedBase("a", "main", null))
                .goesOnIn("https://forge.example/a/b/pull/7")
                .online(true)
                .noAgent(true)
                .kept(KEPT)
                .build();
    }

    /** A builder given every required component and nothing else, but without the one named. */
    private static StartCheckRequest.Builder requiredBut(final String left) {
        final StartCheckRequest.Builder builder = StartCheckRequest.builder();
        final java.util.Map<String, Consumer<StartCheckRequest.Builder>> each =
                new java.util.LinkedHashMap<>();
        each.put("projectFile", b -> b.projectFile(Path.of("p.yml")));
        each.put("agentName", b -> b.agentName("a"));
        each.put("providerName", b -> b.providerName("pr"));
        each.put("credentialType", b -> b.credentialType("ct"));
        each.forEach(
                (name, set) -> {
                    if (!name.equals(left)) {
                        set.accept(builder);
                    }
                });
        return builder;
    }

    static List<String> required() {
        return StartCheckRequest.Builder.REQUIRED;
    }

    @Test
    void everyComponentHasASetterOfItsOwnNameAndType() throws NoSuchMethodException {
        for (final RecordComponent component : COMPONENTS) {
            assertThat(
                            StartCheckRequest.Builder.class
                                    .getMethod(component.getName(), component.getType())
                                    .getReturnType())
                    .as(component.getName())
                    .isEqualTo(StartCheckRequest.Builder.class);
        }
    }

    @Test
    void theRequiredComponentsAreTheOnesTheShortestFormDemanded() {
        assertThat(Arrays.stream(COMPONENTS).map(RecordComponent::getName).toList())
                .containsAll(StartCheckRequest.Builder.REQUIRED);
    }

    @Test
    void onlyTheRequiredComponentsGiveEveryOtherItsDefault() {
        assertThat(requiredBut("").build())
                .isEqualTo(
                        new StartCheckRequest(
                                Path.of("p.yml"),
                                null,
                                "a",
                                "pr",
                                "ct",
                                null,
                                true,
                                Map.of(),
                                Map.of(),
                                null,
                                null,
                                false,
                                false,
                                Map.of(),
                                null,
                                null,
                                null,
                                List.of(),
                                null,
                                null,
                                null,
                                null,
                                false,
                                false));
    }

    @ParameterizedTest
    @MethodSource("required")
    void aRequiredComponentLeftOutFailsAtBuildNamingIt(final String left) {
        assertThatThrownBy(() -> requiredBut(left).build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("StartCheckRequest is missing: " + left);
    }

    @Test
    void nullForANonNullComponentFailsAtItsSetter() {
        assertThatThrownBy(() -> StartCheckRequest.builder().credentials(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("credentials");
        assertThatThrownBy(() -> StartCheckRequest.builder().parameters(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("parameters");
        assertThatThrownBy(() -> StartCheckRequest.builder().given(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("given");
    }

    @Test
    void theFullRecordSetsEveryComponentApartFromItsDefault() throws ReflectiveOperationException {
        final StartCheckRequest full = full();
        final StartCheckRequest minimal = requiredBut("").build();
        for (final RecordComponent component : COMPONENTS) {
            if (StartCheckRequest.Builder.REQUIRED.contains(component.getName())) {
                continue;
            }
            assertThat(component.getAccessor().invoke(full))
                    .as(component.getName())
                    .isNotEqualTo(component.getAccessor().invoke(minimal));
        }
    }

    @Test
    void everyComponentHoldsTheValueGivenToItsSetter() {
        final StartCheckRequest full = full();
        assertThat(full.projectFile()).as("projectFile").isEqualTo(Path.of("p.yml"));
        assertThat(full.taskName()).as("taskName").isEqualTo("t1");
        assertThat(full.agentName()).as("agentName").isEqualTo("a");
        assertThat(full.providerName()).as("providerName").isEqualTo("pr");
        assertThat(full.credentialType()).as("credentialType").isEqualTo("ct");
        assertThat(full.repository()).as("repository").isEqualTo("r");
        assertThat(full.needsRepository()).as("needsRepository").isEqualTo(false);
        assertThat(full.credentials()).as("credentials").isEqualTo(Map.of("k", "v"));
        assertThat(full.parameters())
                .as("parameters")
                .isEqualTo(Map.of("x", new Parameters.Given("1", "cli")));
        assertThat(full.branch()).as("branch").isEqualTo("b");
        assertThat(full.shortName()).as("shortName").isEqualTo("s");
        assertThat(full.allRepositories()).as("allRepositories").isEqualTo(true);
        assertThat(full.readOnly()).as("readOnly").isEqualTo(true);
        assertThat(full.given()).as("given").isEqualTo(Map.of("f", "text"));
        assertThat(full.effort()).as("effort").isEqualTo("high");
        assertThat(full.from()).as("from").isEqualTo("main");
        assertThat(full.upstream()).as("upstream").isEqualTo("u");
        assertThat(full.fromLanded()).as("fromLanded").isEqualTo(new LandedBase("a", "main", null));
        assertThat(full.goesOnIn()).as("goesOnIn").isEqualTo("https://forge.example/a/b/pull/7");
        assertThat(full.online()).as("online").isTrue();
        assertThat(full.noAgent()).as("noAgent").isTrue();
        assertThat(full.kept()).as("kept").isSameAs(KEPT);
    }

    @Test
    void toBuilderBuildsAnEqualCopy() {
        final StartCheckRequest full = full();
        assertThat(full.toBuilder().build()).isEqualTo(full);
        assertThat(requiredBut("").build().toBuilder().build()).isEqualTo(requiredBut("").build());
    }

    @Test
    void toBuilderCountsEveryRequiredComponentAsGivenAnExplicitNullIncluded() {
        final StartCheckRequest built =
                requiredBut("")
                        .projectFile(null)
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .build();
        assertThat(built.toBuilder().build()).isEqualTo(built);
    }

    @Test
    void theSetterOrderDoesNotMatter() {
        final StartCheckRequest.Builder reversed = StartCheckRequest.builder();
        reversed.kept(KEPT);
        reversed.goesOnIn("https://forge.example/a/b/pull/7");
        reversed.online(true);
        reversed.noAgent(true);
        reversed.fromLanded(new LandedBase("a", "main", null));
        reversed.checkout(new NewCheckout("/f", "c"));
        reversed.sources(List.of(new ChosenSource("s", "main", "dir")));
        reversed.upstream("u");
        reversed.from("main");
        reversed.effort("high");
        reversed.given(Map.of("f", "text"));
        reversed.readOnly(true);
        reversed.allRepositories(true);
        reversed.shortName("s");
        reversed.branch("b");
        reversed.parameters(Map.of("x", new Parameters.Given("1", "cli")));
        reversed.credentials(Map.of("k", "v"));
        reversed.needsRepository(false);
        reversed.repository("r");
        reversed.credentialType("ct");
        reversed.providerName("pr");
        reversed.agentName("a");
        reversed.taskName("t1");
        reversed.projectFile(Path.of("p.yml"));

        assertThat(reversed.build()).isEqualTo(full());
    }

    @Test
    void aStartThatSaysNothingOfItsGateIsCheckedAsOneWithAGate() {
        assertThat(requiredBut("").build().needsRepository()).isTrue();
    }
}
