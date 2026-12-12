package org.fuin.porelo.packagecheck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ImagesTest {

    /**
     * A registry by its host, a repository and a digest: what names the same bytes on every
     * machine.
     */
    private static final String PINNED = "^[a-z0-9.]+(:[0-9]+)?/.+@sha256:[0-9a-f]{64}$";

    @Test
    void installsInImagesPinnedByDigestAndNamedWithTheirRegistry() {
        // A tag is rebuilt in place, and a short name is resolved by whatever registries a
        // machine's podman is configured to ask - so either would check the packages against
        // something nobody reviewed.
        assertThat(Main.UBUNTU).matches(PINNED).startsWith("docker.io/library/ubuntu@");
        assertThat(Main.FEDORA).matches(PINNED).startsWith("registry.fedoraproject.org/fedora@");
    }

    @Test
    void installsInTheOldestSystemsSupportedToo() {
        // The packages declare the C library their binaries need; only an install where it is
        // oldest shows the declaration holds, so Debian 13 (glibc 2.41) and Fedora 43 are checked
        // beside the newest.
        assertThat(Main.DEBIAN).matches(PINNED).startsWith("docker.io/library/debian@");
        assertThat(Main.FEDORA_OLDEST)
                .matches(PINNED)
                .startsWith("registry.fedoraproject.org/fedora@");
    }

    @Test
    void imagesAreGivenToPodmanByDigestAloneSinceTheLoaderKeepsThemThere() {
        assertThat(Main.UBUNTU)
                .as("a tag before the digest is only a second way to miss the loaded image")
                .doesNotContain(":26.04")
                .startsWith("docker.io/library/ubuntu@sha256:");
        assertThat(Images.withoutTag("localhost:5000/a/b:1@sha256:" + "0".repeat(64)))
                .as("a port is no tag")
                .isEqualTo("localhost:5000/a/b@sha256:" + "0".repeat(64));
    }

    @Test
    void theFedoraRunNeverPulls() {
        assertThat(Main.fedoraCommand(java.nio.file.Path.of("/r/x.rpm"), "rpm"))
                .startsWith("podman", "run", "--rm", "--pull=never");
    }

    @Test
    void theChecksPodmanIsRootsWhereTheRunSaysSo() {
        // Harm: under a rootless podman the image's files are not root's, porelo refuses setpriv
        // there, and setup and agent discovery are never checked from the packages.
        assertThat(Images.podmanFor("true", "image", "exists", "x"))
                .containsExactly("sudo", "-n", "podman", "image", "exists", "x");
        assertThat(Images.podmanFor(null, "rm", "-f", "x"))
                .containsExactly("podman", "rm", "-f", "x");
        assertThat(Images.podmanFor("false", "rm")).containsExactly("podman", "rm");
    }

    @Test
    void aRootfulSettingThatIsNeitherTrueNorFalseStopsTheCheck() {
        // Harm: a typo such as "yes" would run the check rootless in silence and check less.
        assertThatThrownBy(() -> Images.podmanFor("yes", "rm"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(Images.ROOTFUL_VARIABLE);
    }
}
