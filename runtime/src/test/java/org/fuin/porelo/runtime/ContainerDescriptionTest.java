package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Arrays;
import org.fuin.porelo.core.project.Limits;
import org.fuin.porelo.runtime.ContainerDescription.Volume.Purpose;
import org.junit.jupiter.api.Test;

/** Tests for {@link ContainerDescription}: a task container described by values, no flag named. */
class ContainerDescriptionTest {

    @Test
    void carriesEveryValueItWasGiven() {
        final Path workspace = Path.of("/state/task/workspace");
        final Path authority = Path.of("/state/task/authority.pem");
        final ContainerDescription description =
                new ContainerDescription("box", "ubuntu:24.04")
                        .command("sleep", "infinity")
                        .annotation("org.fuin.porelo", "task")
                        .label("porelo.project", "uc")
                        .volume(workspace, "/workspace", Purpose.HAND_IN)
                        .volumeReadOnly(authority, "/porelo/host-ca.pem", Purpose.HAND_IN)
                        .environment("ONE", "first")
                        .environment("TWO", "second")
                        .resolver("10.88.0.53")
                        .limits(new Limits("2g", "1.5", 512, Limits.DEFAULT_HAND_IN));

        assertThat(description.name()).isEqualTo("box");
        assertThat(description.image()).isEqualTo("ubuntu:24.04");
        assertThat(description.command()).containsExactly("sleep", "infinity");
        assertThat(description.annotations()).containsExactly(entry("org.fuin.porelo", "task"));
        assertThat(description.labels()).containsExactly(entry("porelo.project", "uc"));
        assertThat(description.volumes())
                .containsExactly(
                        java.util.Map.entry(
                                workspace,
                                new ContainerDescription.Volume(
                                        "/workspace", false, Purpose.HAND_IN)),
                        java.util.Map.entry(
                                authority,
                                new ContainerDescription.Volume(
                                        "/porelo/host-ca.pem", true, Purpose.HAND_IN)));
        assertThat(description.environment())
                .containsOnly(entry("ONE", "first"), entry("TWO", "second"));
        assertThat(description.environmentNames())
                .as("the names keep the order they were set in")
                .containsExactly("ONE", "TWO");
        assertThat(description.resolvers()).containsExactly("10.88.0.53");
        assertThat(description.memory()).isEqualTo("2g");
        assertThat(description.cpus()).isEqualTo("1.5");
        assertThat(description.pids()).isEqualTo(512);
    }

    @Test
    void startsWithTheDefaultLimitsAndTheImagesOwnCommand() {
        final ContainerDescription description = new ContainerDescription("box", "ubuntu:24.04");

        assertThat(description.command()).isEmpty();
        assertThat(description.resolvers()).isEmpty();
        assertThat(description.memory()).isEqualTo(Limits.DEFAULT_MEMORY);
        assertThat(description.cpus()).isEqualTo(Limits.DEFAULT_CPUS);
        assertThat(description.pids()).isEqualTo(Limits.DEFAULT_PIDS);
    }

    @Test
    void namesNoRuntimeFlag() {
        assertThat(
                        Arrays.stream(ContainerDescription.class.getMethods())
                                .filter(method -> method.getDeclaringClass() != Object.class)
                                .filter(method -> java.util.List.class == method.getReturnType())
                                .map(java.lang.reflect.Method::getName))
                .as("a list of arguments is made by PodmanArguments, never by the description")
                .doesNotContain("toArguments")
                .containsOnly("command", "environmentNames", "resolvers");
    }

    private static java.util.Map.Entry<String, String> entry(String key, String value) {
        return java.util.Map.entry(key, value);
    }
}
