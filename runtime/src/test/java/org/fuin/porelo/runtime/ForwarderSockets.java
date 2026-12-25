package org.fuin.porelo.runtime;

import java.util.List;

/** What a task's kernel says of its sockets once its forwarder listens, for a test's runtime. */
public final class ForwarderSockets {

    /** The command a start asks it with. */
    private static final List<String> ASKED = List.of("cat", "/proc/net/tcp", "/proc/net/udp");

    private static final String HEADING =
            "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid\n";

    /** The resolver over TCP and UDP, and both ports of the proxy, each the root's. */
    public static final String LISTENING =
            HEADING
                    + socket("0200007F:0035", "0A")
                    + socket("0200007F:0050", "0A")
                    + socket("0200007F:01BB", "0A")
                    + HEADING
                    + socket("0200007F:0035", "07");

    private ForwarderSockets() {
        throw new UnsupportedOperationException("Utility class");
    }

    private static String socket(final String local, final String state) {
        return "   0: "
                + local
                + " 00000000:0000 "
                + state
                + " 00000000:00000000 00:00000000 00000000     0        0 4711 1\n";
    }

    /**
     * Tells whether a command looks for a task's forwarder in its image, or starts it.
     *
     * @param command The command.
     * @return Whether it does.
     */
    static boolean started(final List<String> command) {
        return command.stream().anyMatch(word -> word.contains(Containerfile.SOCAT));
    }

    /**
     * Returns a command without the environment it is given: what follows {@code env -i} and its
     * variables.
     *
     * @param command The command.
     * @return Its program and that one's arguments.
     */
    public static List<String> program(final List<String> command) {
        if (command.size() < 2 || !"/usr/bin/env".equals(command.getFirst())) {
            return command;
        }
        return command.stream().skip(2).dropWhile(word -> word.matches("[A-Z_]+=.*")).toList();
    }

    /**
     * Tells whether a command asks a task's kernel for its sockets.
     *
     * @param command The command.
     * @return Whether it does.
     */
    public static boolean asked(final List<String> command) {
        return ASKED.equals(program(command));
    }
}
