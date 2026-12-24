package org.fuin.porelo.agent.impl.stub;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.fuin.porelo.agent.api.Agent;
import org.fuin.porelo.agent.api.AgentContracts;
import org.fuin.porelo.wire.adapter.AdapterDescription.Service;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledInNativeImage;

/** A stub must not advertise a function that still uses the unsupported default. */
@DisabledInNativeImage
class DescribeContractTest {
    @Test
    void statedFunctionsMatchTheMethodsTheStubOverrides() {
        final StubAgent agent = new StubAgent();
        assertThat(agent.describe().service("agent").orElseThrow())
                .extracting(Service::version, Service::minor)
                .containsExactly(AgentContracts.AGENT.major(), AgentContracts.AGENT.minor());
        final Map<String, String> methods =
                Map.ofEntries(
                        Map.entry("definition", "definition"),
                        Map.entry("build-command", "headlessCommand"),
                        Map.entry("extract-credential", "credentialExtractor"),
                        Map.entry("find", "finder"),
                        Map.entry("container-setup", "containerSetup"),
                        Map.entry("format-log", "logFormatter"),
                        Map.entry("ended", "ended"),
                        Map.entry("tool-events", "toolEvents"),
                        Map.entry("image-layer", "imageLayer"),
                        Map.entry("headless", "headless"),
                        Map.entry("read-usage", "readUsage"));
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
