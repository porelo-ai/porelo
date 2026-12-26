package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests which images a build may start. Harm: a stranger's program runs on the machine. */
class ContainerPolicyTest {

    private static final String PINNED = "sha256:" + "9".repeat(64);

    @TempDir private Path directory;

    @ParameterizedTest
    @CsvSource({
        "postgres:16, docker.io/library/postgres:16",
        "docker.io/library/postgres:16, docker.io/library/postgres:16",
        "index.docker.io/postgres:16, docker.io/library/postgres:16",
        "postgres, docker.io/library/postgres:latest",
        "corp/tool:1, docker.io/corp/tool:1",
        "Quay.io/corp/tool:1, quay.io/corp/tool:1",
        "localhost:5000/tool, localhost:5000/tool:latest",
        "localhost/tool:1, localhost/tool:1"
    })
    void aNameHasOneFullForm(final String written, final String full) {
        assertThat(ImageName.parse(written).normalized()).isEqualTo(full);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "docker://postgres:16",
                "docker-archive:/home/person/image.tar",
                "containers-storage:postgres:16",
                "oci:/srv/image",
                "sha256:cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                "postgres:16 --privileged",
                "--privileged",
                "postgres:16@sha256:12",
                "Postgres:16",
                "postgres:"
            })
    void whatIsNoNameAtARegistryIsRefused(final String written) {
        assertThatThrownBy(() -> ImageName.parse(written))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "postgres:16",
                "docker.io/postgres:16",
                "docker.io/library/postgres:16",
                "postgres:16@sha256:dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd",
                "postgres@sha256:dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd"
            })
    void theNamedImageIsFoundByEachOfItsNames(final String asked) {
        assertThat(TestServer.POLICY.named(asked).id()).isEqualTo(TestServer.POSTGRES);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "postgres",
                "postgres:17",
                "postgres:16-alpine",
                "quay.io/library/postgres:16",
                "localhost/postgres:16",
                "corp/postgres:16",
                "corp/redis:7",
                "postgres:16@sha256:1111111111111111111111111111111111111111111111111111111111111111",
                "postgres:17@sha256:dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd",
                "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                "sha256:cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
            })
    void anImageThatDiffersInTagRegistryOrDigestIsRefused(final String asked) {
        assertThatThrownBy(() -> TestServer.POLICY.named(asked)).isInstanceOf(Refused.class);
    }

    @Test
    void aPinnedTagIsFoundByTheTagTheBuildWrites() {
        final ContainerPolicy pinned =
                new ContainerPolicy(
                        List.of(
                                ContainerPolicy.Image.of(
                                        "postgres:16@" + PINNED,
                                        TestServer.POSTGRES,
                                        TestServer.DIGEST)),
                        1,
                        null,
                        false,
                        TestServer.TASK_IMAGE,
                        TestServer.NO_CARRIER);

        assertThat(pinned.named("postgres:16").id()).isEqualTo(TestServer.POSTGRES);
        assertThat(pinned.named("postgres:16@" + PINNED).id()).isEqualTo(TestServer.POSTGRES);
        assertThatThrownBy(() -> pinned.named("postgres")).isInstanceOf(Refused.class);
    }

    @Test
    void theFileIsThisAccountsAloneAndReadsAsItWasWritten() throws Exception {
        final Path file = directory.resolve("images.json");
        for (final boolean gvisor : List.of(true, false)) {
            final ContainerPolicy policy = TestServer.policy(gvisor, TestServer.NO_CARRIER);

            policy.write(file);

            assertThat(ContainerPolicy.read(file)).isEqualTo(policy);
        }
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
                .isEqualTo("rw-------");
    }

    // Harm: a file nobody can vouch for decides, or its lack is taken as leave.
    @Test
    void aFileThatIsMissingOpenOrAnotherIsNeverRead() throws Exception {
        final Path file = directory.resolve("images.json");
        assertThatThrownBy(() -> ContainerPolicy.read(file)).isInstanceOf(IOException.class);

        TestServer.POLICY.write(file);
        final String good = Files.readString(file);
        for (final String bad :
                List.of(
                        "",
                        "{}",
                        good.replace("\"version\":1", "\"version\":2"),
                        good.replace("\"processors\":3", "\"processors\":3,\"more\":1"),
                        good.replace("\"processors\":3", "\"processors\":3,\"processors\":3"),
                        good.replace("docker.io/library/postgres:16", "docker.io/library/x:16"),
                        good.replace("c".repeat(64), "c".repeat(12)),
                        good.replace("\"runtime\":\"standard\",", ""),
                        good.replace("\"standard\"", "\"other\""),
                        good.replace("7".repeat(64), "7".repeat(12)),
                        good.replace("/nowhere/carrier", "/nowhere:/carrier"),
                        good.replace("/nowhere/carrier", "/nowhere/../carrier"),
                        good.replace("ld-linux.so.2", "../ld-linux.so.2"))) {
            assertThat(bad).isNotEqualTo(good);
            Files.writeString(file, bad);
            assertThatThrownBy(() -> ContainerPolicy.read(file))
                    .as(bad)
                    .isInstanceOf(IOException.class);
        }

        Files.writeString(file, good);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-rw-rw-"));
        assertThatThrownBy(() -> ContainerPolicy.read(file))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("open to other accounts");
    }

    // Harm: podman's own limits bound nothing under gVisor, so its containers had none at all.
    @Test
    void aTaskUnderGvisorHasASlice() {
        assertThatThrownBy(
                        () ->
                                new ContainerPolicy(
                                        List.of(),
                                        1,
                                        null,
                                        true,
                                        TestServer.TASK_IMAGE,
                                        TestServer.NO_CARRIER))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
