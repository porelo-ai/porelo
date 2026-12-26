package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests what of Docker's create call is taken. Harm: a folder of the person's home, or a right on
 * this host, in a container the agent controls.
 */
class CreateRequestTest {

    /** What a build with a database asks for, with a place for more in both objects. */
    private static final String ORDINARY =
            "{\"Image\":\"postgres:16\",\"Env\":[\"A=1\"],\"Tty\":false,\"HostConfig\":"
                    + "{\"NetworkMode\":\"default\",\"Memory\":0,\"PortBindings\":"
                    + "{\"5432/tcp\":[{\"HostIp\":\"\",\"HostPort\":\"\"}]}%s}%s}";

    private static CreateRequest read(final String body) {
        return CreateRequest.read(
                StrictObject.parse(body.getBytes(StandardCharsets.UTF_8)), TestServer.POLICY);
    }

    private static String ordinary(final String inHost, final String beside) {
        return String.format(ORDINARY, inHost, beside);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "Binds | [\"/home/person:/x\"]",
                "Mounts | [{\"Type\":\"bind\",\"Source\":\"/\",\"Target\":\"/x\"}]",
                "VolumesFrom | [\"other\"]",
                "Tmpfs | {\"/x\":\"rw\"}",
                "Privileged | true",
                "CapAdd | [\"SYS_ADMIN\"]",
                "Devices | [{\"PathOnHost\":\"/dev/kvm\"}]",
                "DeviceRequests | [{\"Count\":-1}]",
                "SecurityOpt | [\"seccomp=unconfined\"]",
                "PidMode | \"host\"",
                "IpcMode | \"host\"",
                "UTSMode | \"host\"",
                "UsernsMode | \"host\"",
                "CgroupnsMode | \"host\"",
                "CgroupParent | \"/\"",
                "Runtime | \"runc\"",
                "Sysctls | {\"kernel.x\":\"1\"}",
                "ExtraHosts | [\"a:1.2.3.4\"]",
                "Links | [\"other:db\"]",
                "OomScoreAdj | -1000",
                "privileged | true",
                "SomethingNew | 1"
            })
    void aFieldThatIsNotTakenIsRefusedByItsName(final String name, final String value) {
        final String member = "\"" + name + "\":" + value;

        assertThatThrownBy(
                        () -> read("{\"Image\":\"postgres:16\",\"HostConfig\":{" + member + "}}"))
                .as("alone")
                .isInstanceOf(Refused.class)
                .hasMessageContaining("HostConfig." + name);
        assertThatThrownBy(() -> read(ordinary("," + member, "")))
                .as("hidden among others")
                .isInstanceOf(Refused.class)
                .hasMessageContaining("HostConfig." + name);
        assertThatThrownBy(() -> read(ordinary("", "," + member)))
                .as("at the wrong place")
                .isInstanceOf(Refused.class)
                .hasMessageContaining(name);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "\"Volumes\":{\"/x\":{\"a\":1}}",
                "\"Healthcheck\":{\"Test\":[\"CMD\",\"true\"]}",
                "\"hostConfig\":{\"Privileged\":true}",
                "\"NetworkingConfig\":{\"EndpointsConfig\":{\"other\":{\"Aliases\":[\"db\"]}}}",
                "\"NetworkingConfig\":{\"EndpointsConfig\":{\"bridge\":{\"Links\":[\"a:b\"]}}}",
                "\"NetworkingConfig\":{\"Other\":1}",
                "\"ExposedPorts\":{\"53/udp\":{}}",
                "\"ExposedPorts\":{\"1-9/tcp\":{}}",
                "\"ExposedPorts\":{\"1/tcp\":{\"x\":1}}",
                "\"User\":\"--privileged\"",
                "\"User\":\"0:0:0\"",
                "\"WorkingDir\":\"relative\"",
                "\"WorkingDir\":\"/x\\ny\"",
                "\"Cmd\":[1]",
                "\"Cmd\":[\"a\\u0000b\"]",
                "\"Cmd\":[\"\\ud800\"]",
                "\"Tty\":\"yes\"",
                "\"Labels\":{\"a\":1}"
            })
    void aNestedOrMistypedMemberIsRefused(final String member) {
        assertThatThrownBy(() -> read(ordinary("", "," + member))).isInstanceOf(Refused.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                ",\"NetworkMode\":\"host\"",
                ",\"PortBindings\":{}",
                ",\"Memory\":0",
            })
    void aMemberGivenTwiceIsRefused(final String second) {
        assertThatThrownBy(() -> read(ordinary(second, "")))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("each member once");
    }

    @ParameterizedTest
    @ValueSource(strings = {"host", "container:abc", "other"})
    void aNetworkIsRefused(final String mode) {
        assertThatThrownBy(
                        () ->
                                read(
                                        "{\"Image\":\"postgres:16\",\"HostConfig\":"
                                                + "{\"NetworkMode\":\""
                                                + mode
                                                + "\"}}"))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("HostConfig.NetworkMode");
    }

    @ParameterizedTest
    @ValueSource(strings = {"default", "bridge", "none"})
    void theUsualNetworkAndNoneAreTaken(final String mode) throws Refused {
        // Harm: a build that asks for no network is refused for what it gets anyway.
        assertThat(
                        read(
                                "{\"Image\":\"postgres:16\",\"HostConfig\":{\"NetworkMode\":\""
                                        + mode
                                        + "\"}}"))
                .isNotNull();
    }

    // Harm: every build is refused, since its tool sends all members it knows with no value.
    @Test
    void aMemberWithItsEmptyValueCountsAsNotGiven() {
        final CreateRequest read =
                read(
                        ordinary(
                                ",\"Binds\":null,\"Privileged\":false,\"CapAdd\":[],"
                                        + "\"PidMode\":\"\",\"OomScoreAdj\":0,\"Sysctls\":{},"
                                        + "\"New\":{\"Inner\":false}",
                                ",\"Healthcheck\":null,\"Volumes\":{}"));

        assertThat(read.ports()).isEqualTo(Map.of(5432, 0));
        assertThat(read.variables()).isEqualTo(Map.of("A", "1"));
    }

    @Test
    void aVariableWithoutAValueIsRefusedAndItsTextIsNotRepeated() {
        assertThatThrownBy(
                        () ->
                                read(
                                        "{\"Image\":\"postgres:16\",\"Env\":"
                                                + "[\"A=1\",\"hunter2\"]}"))
                .as("podman would copy this host's variable of that name")
                .isInstanceOf(Refused.class)
                .hasMessageContaining("Env entry 2")
                .hasMessageNotContaining("hunter2");
        for (final String name : List.of("", "A B", "A*", ".A", "1A", "A\\nB", "--env")) {
            assertThatThrownBy(
                            () ->
                                    read(
                                            "{\"Image\":\"postgres:16\",\"Env\":[\""
                                                    + name
                                                    + "=hunter2\"]}"))
                    .as(name)
                    .isInstanceOf(Refused.class)
                    .hasMessageNotContaining("hunter2");
        }
    }

    @Test
    void aCreateOfTooManyPortsIsRefused() {
        final StringBuilder ports = new StringBuilder();
        for (int i = 0; i <= CreateRequest.MOST_PORTS; i++) {
            ports.append(i == 0 ? "" : ",").append("\"").append(1000 + i).append("/tcp\":[]");
        }

        assertThatThrownBy(
                        () ->
                                read(
                                        "{\"Image\":\"postgres:16\",\"HostConfig\":"
                                                + "{\"PortBindings\":{"
                                                + ports
                                                + "}}}"))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("more than 64 ports");
    }

    @Test
    void aVariablesNameMayHoldDotsAndDashes() {
        assertThat(
                        read("{\"Image\":\"postgres:16\",\"Env\":[\"discovery.type=single-node\"]}")
                                .variables())
                .as("search engines are set up by such names")
                .isEqualTo(Map.of("discovery.type", "single-node"));
    }

    @Test
    void aRequestsTextHoldsNoValueOfAVariable() {
        final CreateRequest read =
                read("{\"Image\":\"postgres:16\",\"Env\":[\"PASSWORD=hunter2\"]}");

        assertThat(read.toString()).contains("PASSWORD").doesNotContain("hunter2");
    }

    @Test
    void anEntrypointOfOneEmptyTextMeansNone() {
        assertThat(read("{\"Image\":\"postgres:16\",\"Entrypoint\":[\"\"]}").entrypoint())
                .isEmpty();
        assertThat(read("{\"Image\":\"postgres:16\",\"Entrypoint\":[]}").entrypoint()).isNull();
        assertThat(read("{\"Image\":\"postgres:16\",\"Entrypoint\":\"sh\"}").entrypoint())
                .isEqualTo(List.of("sh"));
    }
}
