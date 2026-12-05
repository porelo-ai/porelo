package org.fuin.porelo.agent.impl.stub;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.fuin.porelo.agent.api.Agent;
import org.fuin.porelo.agent.api.AgentContracts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledInNativeImage;

/** A stub must not advertise a function that still uses the unsupported default. */
@DisabledInNativeImage
class DescribeContractTest {
    @Test
    void statedFunctionsMatchTheMethodsTheStubOverrides() {
        final StubAgent agent = new StubAgent();
        final Map<String, String> methods =
                Map.of(
                        "definition",
                        "definition",
                        "build-command",
                        "headlessCommand",
                        "extract-credential",
                        "credentialExtractor",
                        "find",
                        "finder",
                        "container-setup",
                        "containerSetup",
                        "format-log",
                        "logFormatter",
                        "ended",
                        "ended",
                        "tool-events",
                        "toolEvents",
                        "image-layer",
                        "imageLayer",
                        "headless",
                        "headless");
        final var overridden =
                java.util.Arrays.stream(StubAgent.class.getMethods())
                        .filter(method -> method.getDeclaringClass() != Agent.class)
                        .map(java.lang.reflect.Method::getName)
                        .collect(java.util.stream.Collectors.toSet());
        assertThat(
                        agent.describe()
                                .checked(AgentContracts.KNOWN)
                                .service("agent")
                                .orElseThrow()
                                .functions())
                .as("the stub's promises match its implementations, including optional functions")
                .containsExactlyInAnyOrderElementsOf(
                        methods.entrySet().stream()
                                .filter(entry -> overridden.contains(entry.getValue()))
                                .map(Map.Entry::getKey)
                                .toList());
    }
}
