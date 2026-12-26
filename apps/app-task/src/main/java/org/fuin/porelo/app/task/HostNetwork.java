package org.fuin.porelo.app.task;

import java.util.Optional;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.runtime.ContainerDescription;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.LoopbackMapping;
import org.fuin.porelo.runtime.MadeForAnotherProcessor;
import org.fuin.porelo.runtime.container.RuntimeHost;
import org.jspecify.annotations.Nullable;

/**
 * Says why a task could not reach what serves it on this host, before anything of it is made or
 * started: its git gate listens on this host's loopback alone, and only pasta maps that into a
 * container, at one address.
 */
public final class HostNetwork {

    /** What brings pasta to a machine where podman does not use it. */
    public static final String INSTALL = "install the package passt and let podman use pasta";

    /** Why a start is refused where podman names no network command. */
    public static final String UNSAID =
            "podman did not say how it connects a container to the network, and a task needs pasta,"
                    + " of the package passt";

    /** What to look at where podman names no network command. */
    public static final String ASK = "see that 'podman info' works";

    /** What brings the mapped address back; the setting wins over what pasta offers. */
    public static final String CURRENT =
            "install the distribution's current package passt, and take"
                    + " host_containers_internal_ip out of containers.conf where it is set";

    private HostNetwork() {}

    /**
     * Asks how podman connects a container, and where one reaches this host.
     *
     * @param host The runtime's host.
     * @param image An image to ask with, or {@code null} when none could be named; asked last,
     *     since it runs a container.
     * @return The refusal, or empty where a task reaches this host at the mapped address.
     */
    public static Optional<String> refusal(final RuntimeHost host, final @Nullable String image) {
        return refusal(host, image, () -> {});
    }

    /**
     * As {@link #refusal(RuntimeHost, String)}, for a start, whose image is asked about first: one
     * made for another processor must not run here, not even in an emulation.
     *
     * @param host The runtime's host.
     * @param image An image to ask with, or {@code null} when none could be named.
     * @param before Loads the image and refuses it, right before a container of it runs.
     * @return The refusal, or empty where a task reaches this host at the mapped address.
     */
    static Optional<String> refusal(
            final RuntimeHost host, final @Nullable String image, final Runnable before) {
        final String command;
        final String address;
        try {
            command = host.rootlessNetwork().orElse(null);
            if (command == null) {
                return Optional.of(UNSAID + "; " + ASK);
            }
            if (!LoopbackMapping.PASTA.equals(command)) {
                return Optional.of(unmapped(command) + "; " + INSTALL);
            }
            before.run();
            address = image == null ? null : host.hostAddress(image).orElse(null);
        } catch (final MadeForAnotherProcessor ex) {
            // No question of the network: the sentence is whole, and no package brings it right.
            return Optional.of(String.valueOf(ex.getMessage()));
        } catch (final ContainerException | CommandException ex) {
            if (ex instanceof CommandException stopped && stopped.cancelled()) {
                throw ex;
            }
            return Optional.of(unasked(ex.getMessage()));
        }
        if (address == null) {
            return Optional.of(
                    unasked(
                            image == null
                                    ? "no image to ask with was named"
                                    : "a container of the image "
                                            + image
                                            + " did not run or did not name it"));
        }
        return elsewhere(address).map(said -> said + "; " + CURRENT);
    }

    /**
     * Says that podman connects a container with something else than pasta.
     *
     * @param command What podman uses.
     * @return The sentence.
     */
    public static String unmapped(final String command) {
        return "podman connects a container with "
                + command
                + ", and only pasta maps this host's loopback into one, so every start is refused";
    }

    /**
     * Says that a container reaches this host somewhere else than pasta maps its loopback to.
     *
     * @param address Where it reaches this host.
     * @return The sentence, or empty for the mapped address.
     */
    public static Optional<String> elsewhere(final String address) {
        return ContainerDescription.HOST_LOOPBACK.equals(address)
                ? Optional.empty()
                : Optional.of(
                        "a container reaches this host at "
                                + address
                                + ", not at "
                                + ContainerDescription.HOST_LOOPBACK
                                + ", where pasta maps this host's loopback, so every start is"
                                + " refused");
    }

    private static String unasked(final @Nullable String said) {
        return "podman could not be asked where a container reaches this host: "
                + said
                + "; see that 'podman run' works and that the package passt is installed";
    }
}
