package org.fuin.porelo.wire.varlink;

import java.io.IOException;
import java.nio.channels.SocketChannel;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Establishes who makes a call on a server's connection.
 *
 * <p>A source bound to the connection is asked once, when the connection is accepted and before any
 * call of it is read; one that {@linkplain #readsTheCall() reads the call} is asked again for every
 * call, before the call is answered. A source that throws, or answers {@link Caller.Unknown}, makes
 * the server close the connection without an answer.
 */
@FunctionalInterface
public interface CallerSource {

    /**
     * Establishes the caller.
     *
     * @param channel The connection, as accepted.
     * @param call The call as received, or {@code null} when the source is asked for the connection
     *     before any call of it.
     * @return The caller; {@link Caller.Unknown} if it cannot be established.
     * @throws IOException If what the caller is established from cannot be read.
     */
    Caller of(SocketChannel channel, @Nullable Map<String, Object> call) throws IOException;

    /**
     * Tells whether this source needs each call to establish its caller.
     *
     * @return {@code true} if the server asks it for every call; {@code false}, the default, if it
     *     is asked once per connection.
     */
    default boolean readsTheCall() {
        return false;
    }
}
