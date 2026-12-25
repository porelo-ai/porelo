package org.fuin.porelo.app.egress;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import org.fuin.porelo.supervisor.HeldPorts;
import org.fuin.porelo.wire.HelperPid;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Holds one task's ports on this host's loopback until it is stopped, and does nothing else: while
 * what serves one of them is gone, no other account's program can answer there ({@link HeldPorts}).
 */
@Command(
        name = "hold",
        hidden = true,
        mixinStandardHelpOptions = true,
        description = "Helper: holds a task's ports on this host for the task's own helpers.")
public class ShieldHoldCommand implements Callable<Integer> {

    @Option(
            names = "--pid-file",
            paramLabel = "<file>",
            required = true,
            description = "Where to write this process's id, so it is reaped with the task.")
    private Path pidFile;

    @Option(
            names = "--tcp",
            paramLabel = "<port>",
            required = true,
            split = ",",
            description = "Ports on loopback to hold for connections.")
    private List<Integer> tcp;

    @Option(
            names = "--udp",
            paramLabel = "<port>",
            required = true,
            split = ",",
            description = "Ports on loopback to hold for datagrams.")
    private List<Integer> udp;

    @Spec private CommandSpec spec;

    @Override
    public Integer call() throws Exception {
        try (HeldPorts held = new HeldPorts()) {
            final List<String> missing = held.take(tcp, udp);
            if (!missing.isEmpty()) {
                final var err = spec.commandLine().getErr();
                err.println("porelo: cannot hold " + String.join(", ", missing));
                err.flush();
                return 73;
            }
            HelperPid.record(pidFile);
            // Until it is stopped.
            new CountDownLatch(1).await();
            return 0;
        }
    }
}
