package org.fuin.porelo.app;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.StandardSocketOptions;
import java.nio.file.Path;

/**
 * Listens on a port of the loopback where a unit test's stand-in for a helper would, and serves
 * nothing. It ends with the helper that started it.
 */
public final class PortStandIn {

    private PortStandIn() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the shell lines that listen on the port after {@code --port}, beside the helper whose
     * lines they are among.
     *
     * @return The lines, which leave the arguments as they are.
     */
    public static String lines() {
        final Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        return """
               previous=
               for argument; do
                 if [ "$previous" = --port ]; then
                   '%s' -cp '%s' %s "$argument" > /dev/null 2>&1 &
                 fi
                 previous=$argument
               done
               """
                .formatted(
                        java, System.getProperty("java.class.path"), PortStandIn.class.getName());
    }

    /**
     * Listens until the process that started it ends.
     *
     * @param arguments The port.
     * @throws Exception When it cannot listen.
     */
    public static void main(final String[] arguments) throws Exception {
        final ProcessHandle helper = ProcessHandle.current().parent().orElseThrow();
        try (ServerSocket listener = new ServerSocket()) {
            // The port is held for the task meanwhile, by a program that sets this too.
            listener.setOption(StandardSocketOptions.SO_REUSEPORT, true);
            listener.bind(
                    new InetSocketAddress(
                            InetAddress.ofLiteral("127.0.0.1"), Integer.parseInt(arguments[0])));
            helper.onExit().join();
        }
    }
}
