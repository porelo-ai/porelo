package org.fuin.porelo.shield;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.wire.SystemProgram;
import org.junit.jupiter.api.Test;

class NamespaceRunnerTest {

    @Test
    void namespaceBootstrapRetainsItsPrivilegesAndOnlyThePayloadIsHardened() {
        assertThat(
                        NamespaceRunner.inNamespace(
                                42, List.of("echo", "marker"), name -> Path.of("/usr/bin", name)))
                .containsExactly(
                        "podman",
                        "unshare",
                        "/usr/bin/nsenter",
                        "--target",
                        "42",
                        "--net",
                        SystemProgram.find("setpriv").toString(),
                        "--no-new-privs",
                        "--",
                        "echo",
                        "marker");
    }

    @Test
    void aRecordedNamespaceCommandGetsHardeningAfterItsBootstrap() {
        final String nsenter = SystemProgram.find("nsenter").toString();
        final List<String> recorded =
                List.of("podman", "unshare", nsenter, "--target", "42", "--net", "echo", "marker");
        assertThat(NamespaceRunner.harden(recorded))
                .startsWith("podman", "unshare", nsenter, "--target", "42", "--net")
                .endsWith(
                        SystemProgram.find("setpriv").toString(),
                        "--no-new-privs",
                        "--",
                        "echo",
                        "marker");
    }

    @Test
    void anUnknownPodmanBootstrapFailsBeforeAnyCommandRuns() {
        assertThatThrownBy(
                        () ->
                                NamespaceRunner.harden(
                                        List.of("podman", "unshare", "echo", "marker")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("namespace");
        assertThatThrownBy(
                        () ->
                                NamespaceRunner.harden(
                                        List.of(
                                                "/tmp/podman",
                                                "unshare",
                                                SystemProgram.find("nsenter").toString(),
                                                "--target",
                                                "42",
                                                "--net",
                                                "echo",
                                                "marker")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("namespace");
    }
}
