package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.StalePause;
import org.fuin.porelo.runtime.container.RuntimeHost;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link HostNetwork}. Harm: a task is started that cannot reach its gate, or whose gate
 * would have to listen on this machine's network.
 */
class HostNetworkTest {

    private final RecordingRuntime runtime = new RecordingRuntime();

    private String refused() {
        return HostNetwork.refusal(runtime.host().orElseThrow(), "ubuntu:24.04").orElse("");
    }

    @Test
    void pastaAtTheMappedAddressRefusesNothing() {
        assertThat(refused()).isEmpty();
    }

    @Test
    void anotherNetworkCommandIsNamedWithThePackageAndNoContainerIsRunToAsk() {
        runtime.state().rootlessNetwork = "slirp4netns";

        assertThat(refused()).contains("slirp4netns", "pasta", "package passt");
        assertThat(runtime.state().asked).noneMatch(line -> line.startsWith("hostAddress"));
    }

    @Test
    void aPodmanThatDoesNotSayHowItConnectsIsARefusal() {
        runtime.state().rootlessNetwork = null;

        assertThat(refused()).contains("did not say", "package passt");
    }

    @Test
    void anotherAddressIsNamedBesideTheMappedOne() {
        runtime.state().hostAddress = "10.1.0.194";

        assertThat(refused()).contains("10.1.0.194", "169.254.1.2", "package passt");
    }

    @Test
    void anAddressThatCannotBeAskedIsARefusal() {
        runtime.state().hostAddress = null;

        assertThat(refused()).contains("could not", "package passt");
    }

    @Test
    void aTaskWhoseImageCannotBeNamedIsARefusal() {
        assertThat(HostNetwork.refusal(runtime.host().orElseThrow(), null).orElse(""))
                .contains("no image", "package passt");
    }

    @Test
    void anImageThatCannotBeLoadedIsARefusalWithWhatWasSaid() {
        final RuntimeHost failing =
                new RuntimeHost() {
                    @Override
                    public void startNamespace() {}

                    @Override
                    public java.util.Optional<StalePause> stalePause() {
                        return java.util.Optional.empty();
                    }

                    @Override
                    public java.util.Optional<String> hostAddress(final String image) {
                        throw new ContainerException("the image could not be loaded: marker");
                    }

                    @Override
                    public java.util.Optional<String> rootlessNetwork() {
                        return java.util.Optional.of("pasta");
                    }

                    @Override
                    public java.util.Optional<java.nio.file.Path> layers() {
                        return java.util.Optional.empty();
                    }

                    @Override
                    public java.util.Optional<java.nio.file.Path> running() {
                        return java.util.Optional.empty();
                    }

                    @Override
                    public java.util.List<String> commandLine(
                            final java.util.List<String> arguments) {
                        return arguments;
                    }
                };

        assertThat(HostNetwork.refusal(failing, "ubuntu:24.04").orElse(""))
                .contains("the image could not be loaded: marker");
    }
}
