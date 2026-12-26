package org.fuin.porelo.containers;

import java.io.InputStream;
import java.nio.channels.SocketChannel;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One direction of a connection, as the task's side announces it: {@code
 * down.<key>.<target>:<port>} for the answer and {@code up.<key>.<target>:<port>} for the client's
 * bytes.
 *
 * @param up Whether it carries the client's bytes.
 * @param key What both halves of one connection have in common, and no other.
 * @param target A container's full id and port, or {@link #API}.
 * @param channel The socket.
 * @param in The reader its head was read through, which may hold what follows.
 */
record Half(boolean up, String key, String target, SocketChannel channel, InputStream in) {

    /** The target of a Docker call, whose port says nothing. */
    static final String API = "api";

    private static final Pattern FORM =
            Pattern.compile(
                    "(up|down)\\.([0-9]{1,10}\\.[0-9]{1,5})\\.(api|[0-9a-f]{64}):([0-9]{1,5})");

    /**
     * Reads what a {@code CONNECT} names.
     *
     * @throws Refused When it is no half of a connection.
     */
    static Half read(final String named, final SocketChannel channel, final InputStream in) {
        final Matcher half = FORM.matcher(named);
        if (!half.matches()) {
            throw new Refused(400, "a CONNECT names one direction, a key and a target");
        }
        final String target = half.group(3);
        return new Half(
                "up".equals(half.group(1)),
                half.group(2),
                target.equals(API) ? API : target + ":" + half.group(4),
                channel,
                in);
    }
}
