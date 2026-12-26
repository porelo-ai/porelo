package org.fuin.porelo.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Puts this process's standard input and output onto the daemon's socket, and nothing else.
 *
 * <p>This is the other shape of remote access. With {@code ssh -L} a client forwards a local socket
 * file to the remote one and then opens it; with {@code ssh host porelo daemon connect} it speaks
 * HTTP straight down the ssh session. No socket file is created on the client, nothing has to be
 * torn down, and the connection lives exactly as long as the ssh command does.
 *
 * <p><strong>Bytes, not lines.</strong> A stream may be answered in many events over a long time;
 * anything that buffered would hold an event until the next one arrived.
 */
@Command(
        name = "connect",
        mixinStandardHelpOptions = true,
        description = "Bridges standard input and output to the daemon's socket, for ssh.")
public class DaemonConnectCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Option(
            names = "--socket",
            paramLabel = "<path>",
            description = "Daemon socket. Default: the one in this user's runtime directory.")
    private @Nullable Path socket;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {

        final PrintWriter err = spec.commandLine().getErr();
        final Path path = socket != null ? socket : context.paths().daemonSocket();

        if (!Files.exists(path)) {
            // Said on standard error, which ssh keeps separate from the stream: a client parsing
            // answers must not be handed prose on the channel it is decoding.
            err.println("porelo: no daemon socket at " + path + "; start porelod on this machine");
            err.flush();
            return 69;
        }
        try {
            bridge(path, System.in, System.out, err);
            return 0;
        } catch (IOException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }
    }

    /**
     * Joins the two ends until the daemon ends or nobody reads the replies any more.
     *
     * <p>No interpretation of what passes through: this end has no idea whether a call is
     * streaming, and a bridge that had to know would be a second implementation of the protocol
     * living in the least useful place.
     *
     * @param path The daemon socket.
     * @param in Where calls arrive.
     * @param out Where replies go.
     * @param err Where a person is told something.
     * @throws IOException If the socket cannot be reached or a way failed.
     */
    static void bridge(Path path, InputStream in, OutputStream out, PrintWriter err)
            throws IOException {

        try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {

            channel.connect(UnixDomainSocketAddress.of(path));

            Relay.carry(channel, in, out, err);
        }
    }
}
