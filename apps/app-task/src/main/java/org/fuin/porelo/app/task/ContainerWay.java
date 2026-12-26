package org.fuin.porelo.app.task;

import java.time.Duration;
import org.fuin.porelo.runtime.ContainerDescription;
import org.fuin.porelo.runtime.Containerfile;
import org.fuin.porelo.wire.LimitFactors;

/**
 * The way of a connection from a port of the task to the container server on this host: two
 * connections, one for each direction. pasta, which carries them, can keep the rest of an answer
 * once the client has closed its half of a connection; on its own connection nobody closes a half
 * of the one that carries the answer.
 */
final class ContainerWay {

    /** What stands for the server's own calls where a container's id stands for its ports. */
    static final String CALLS = "api";

    /** Not longer than this after one side ended: a build may read a long answer slowly. */
    private static final Duration HALF = Duration.ofMinutes(10);

    private ContainerWay() {}

    /**
     * Returns the command that listens at a port of the task and carries what connects there.
     *
     * @param taskPort The port, at {@link ContainerService#TASK_ADDRESS}.
     * @param target {@link #CALLS} or a container's full id.
     * @param port The container's port; any for the calls.
     * @param hostPort The server's port on this host.
     * @param limits The machine's factors.
     * @return One line for the task's shell, without anything that puts it into the background.
     */
    static String listener(
            final int taskPort,
            final String target,
            final int port,
            final int hostPort,
            final LimitFactors limits) {
        if (!CALLS.equals(target) && !target.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("a container is named by its full id");
        }
        final String socat = Containerfile.SOCAT + " -t " + limits.services(HALF).toSeconds();
        final String to = target + ":" + port + ",proxyport=" + hostPort;
        final String half = "PROXY:" + ContainerDescription.HOST_LOOPBACK + ":";
        // The listener's child and the client's port name a pair, which no other open one has. The
        // way lies in the environment: socat reads colons and commas in an address as its own. The
        // target stands in both command lines, so that all of them are found when it ends.
        return "PORELO_WAY='k=$SOCAT_PID.$SOCAT_PEERPORT; exec "
                + socat
                // Not "-": it would pass the end of an answer on only once the client has ended its
                // own half, and one that reads an answer to its end waits for that end.
                + " FD:0,shut-down "
                + half
                + "down.$k."
                + to
                + "!!"
                + half
                + "up.$k."
                + to
                + "' "
                + socat
                + " TCP4-LISTEN:"
                + taskPort
                + ",bind="
                + ContainerService.TASK_ADDRESS
                + ",backlog=256,fork SYSTEM:'eval $PORELO_WAY #"
                + target
                + "'";
    }
}
