package org.fuin.porelo.wire.machines;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * One entry of the machine list.
 *
 * <p>An entry without a kind is a socket: {@code socket} alone when somebody else forwards it or it
 * is this computer's, with {@code host} and {@code remoteSocket} when the window raises the tunnel
 * itself. An entry of kind {@link #HOST} is a server reached over ssh through its {@code host}, an
 * entry of kind {@link #WSL} a WSL distribution named by {@code distribution}. A kind a reader does
 * not know is kept and shown as one it does not reach, never opened.
 *
 * @param name What the person calls the machine.
 * @param kind {@link #HOST}, {@link #WSL}, another kind a later version adds, or null for a socket.
 * @param socket The local socket's path, or null.
 * @param host The ssh destination, or null.
 * @param remoteSocket The daemon's socket on that host, or null.
 * @param distribution The WSL distribution's name, or null.
 */
public record Machine(
        String name,
        @Nullable String kind,
        @Nullable String socket,
        @Nullable String host,
        @Nullable String remoteSocket,
        @Nullable String distribution) {

    /** The kind of a server the window set up or took from a host card. */
    public static final String HOST = "host";

    /** The kind of a WSL distribution, reached on Windows only. */
    public static final String WSL = "wsl";

    /**
     * Checks the name.
     *
     * @param name The name.
     * @param kind The kind.
     * @param socket The socket.
     * @param host The host.
     * @param remoteSocket The remote socket.
     * @param distribution The distribution.
     */
    public Machine {
        Objects.requireNonNull(name, "name");
    }
}
