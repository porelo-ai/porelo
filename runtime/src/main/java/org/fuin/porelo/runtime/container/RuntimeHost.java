package org.fuin.porelo.runtime.container;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.runtime.StalePause;

/** What the runtime needs of the machine it runs on, and what it tells about it. */
public interface RuntimeHost {

    /**
     * Makes the process's first call to the runtime in a scope of its own, where the machine can
     * give it one, before any other call of the process.
     */
    void startNamespace();

    /**
     * Tells whether the runtime fails because a process it needs is gone.
     *
     * @return The file that names it, or empty for any other answer.
     */
    Optional<StalePause> stalePause();

    /**
     * Returns the address a container reaches this host at.
     *
     * @param image An image the caller already needs, to ask with.
     * @return The address, or empty when it cannot be determined.
     */
    Optional<String> hostAddress(String image);

    /**
     * Returns how the runtime connects a rootless container to the network.
     *
     * @return For example {@code pasta}, or empty when it cannot be asked.
     */
    Optional<String> rootlessNetwork();

    /**
     * Returns the folder the runtime keeps the layers of its images and containers in, each in a
     * folder of its own.
     *
     * @return The folder, or empty when it cannot be asked.
     */
    Optional<Path> layers();

    /**
     * Returns the folder the runtime keeps what it knows of its running containers in.
     *
     * @return The folder, or empty when it cannot be asked.
     */
    Optional<Path> running();

    /**
     * Returns the whole command line that runs the runtime with these arguments, for a caller that
     * runs it on its own terminal.
     *
     * @param arguments The runtime's arguments.
     * @return The command line.
     */
    List<String> commandLine(List<String> arguments);
}
