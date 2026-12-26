package org.fuin.porelo.containers;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * What is asked of podman for a task's containers. Every container is named by its full id, and
 * each call that podman does not carry out throws an {@link EngineException}.
 */
public interface Engine {

    /**
     * What an image says of itself.
     *
     * @param entrypoint Its entrypoint, empty for none.
     * @param command Its command, empty for none.
     * @param user Its user, empty for root.
     * @param workingDir Its working folder, empty for the root folder.
     * @param ports The ports it exposes, as {@code 5432/tcp}.
     * @param architecture The architecture it is for.
     * @param os The system it is for.
     * @param created When it was made.
     * @param size Its size in bytes.
     * @param variables The variables it sets, by name.
     */
    record Image(
            List<String> entrypoint,
            List<String> command,
            String user,
            String workingDir,
            List<String> ports,
            String architecture,
            String os,
            String created,
            long size,
            Map<String, String> variables) {

        /** Without the values of the variables, which may be secrets. */
        @Override
        public String toString() {
            return "Image[entrypoint="
                    + entrypoint
                    + ", command="
                    + command
                    + ", variables="
                    + new TreeSet<>(variables.keySet())
                    + "]";
        }
    }

    /**
     * A container to make.
     *
     * @param task The full id of the task's own container, which its label names.
     * @param image The id of the image.
     * @param entrypoint The entrypoint, empty for none, or {@code null} for the image's.
     * @param command The command in effect.
     * @param user The user, or {@code null} for the image's.
     * @param workingDir The working folder, or {@code null} for the image's.
     * @param variables The variables whose values hold no line break, by name.
     * @param secrets The other variables, by name, each with the podman secret that holds it.
     * @param cgroupParent The slice it goes into, or {@code null} for podman's own choice.
     * @param gvisor Whether it runs under gVisor.
     * @param holder The full id of the holder whose network it joins, or {@code null} for none but
     *     a loopback of its own.
     * @param carrier The program that is mounted into it to carry connections.
     * @param waiting The folder that tells its first program when to go on, or {@code null} for a
     *     container that waits for nothing.
     */
    record Creation(
            String task,
            String image,
            @Nullable List<String> entrypoint,
            List<String> command,
            @Nullable String user,
            @Nullable String workingDir,
            Map<String, String> variables,
            Map<String, String> secrets,
            @Nullable String cgroupParent,
            boolean gvisor,
            @Nullable String holder,
            ContainerPolicy.Carrier carrier,
            @Nullable Path waiting) {

        /** Without the values of the variables, which may be secrets. */
        @Override
        public String toString() {
            return "Creation[image="
                    + image
                    + ", variables="
                    + new TreeSet<>(variables.keySet())
                    + ", secrets="
                    + secrets
                    + "]";
        }
    }

    /**
     * A network as podman has it. Its names are Porelo's own and never a build's.
     *
     * @param id The full id podman gave it.
     * @param name The name podman knows it by. A network is removed by it: podman takes one away
     *     from under its containers when it is named by its id.
     * @param bridge The interface it is on this host.
     * @param gateways The addresses podman's name server has in it.
     */
    record Network(String id, String name, String bridge, List<String> gateways) {

        private static final Pattern ID = Pattern.compile("[0-9a-f]{64}");

        private static final Pattern NAME = Pattern.compile("beside-[0-9a-f]{12}-[0-9a-f]{16}");

        private static final Pattern BRIDGE = Pattern.compile("por[0-9a-f]{12}");

        /** Constructor that lets nothing pass that could be an option of podman or nft. */
        public Network {
            if (!ID.matcher(id).matches()
                    || !NAME.matcher(name).matches()
                    || !BRIDGE.matcher(bridge).matches()) {
                throw new IllegalArgumentException("not a network Porelo made");
            }
            gateways = List.copyOf(gateways);
            for (final String each : gateways) {
                // It refuses all but an address written out, and asks no name server.
                InetAddress.ofLiteral(each);
                if (each.indexOf('%') >= 0) {
                    throw new IllegalArgumentException("not a network's gateway");
                }
            }
        }
    }

    /**
     * How a holder is in a network.
     *
     * @param network The network.
     * @param names The names it is reached by there.
     */
    record Place(Network network, List<String> names) {

        /** Constructor that keeps its own copy. */
        public Place {
            names = List.copyOf(names);
        }
    }

    /**
     * What a task's label finds.
     *
     * @param id The full id.
     * @param holder Whether it is a holder, which goes only after the container in its network.
     */
    record Labelled(String id, boolean holder) {}

    /**
     * How a container is now.
     *
     * @param status Podman's word for it.
     * @param running Whether its program runs.
     * @param exitCode What its program ended with.
     * @param outOfMemory Whether it was ended for want of memory.
     * @param created When it was made.
     * @param started When its program started, the year 1 for never.
     * @param finished When its program ended, the year 1 for never.
     */
    record Seen(
            String status,
            boolean running,
            int exitCode,
            boolean outOfMemory,
            String created,
            String started,
            String finished) {

        private static final String NEVER = "0001-01-01T00:00:00Z";

        /** What a build is told of one that runs and still waits for its start. */
        Seen notStarted() {
            return new Seen("created", false, 0, false, created, NEVER, NEVER);
        }
    }

    /**
     * Which of a container's log is wanted.
     *
     * @param follow Whether to go on until the container ends.
     * @param timestamps Whether each line begins with its time.
     * @param since The earliest time, or {@code null} for all.
     * @param tail How many lines from the end, or -1 for all.
     */
    record LogRequest(boolean follow, boolean timestamps, @Nullable String since, int tail) {}

    /** A program at work whose output is read as it comes. */
    interface Running extends AutoCloseable {

        /**
         * Returns what it prints.
         *
         * @return Its standard output.
         */
        InputStream output();

        /**
         * Returns what it prints as errors.
         *
         * @return Its standard error.
         */
        InputStream errors();

        /**
         * Waits for its end.
         *
         * @return Its exit code.
         * @throws InterruptedException When the wait is interrupted.
         */
        int exitCode() throws InterruptedException;

        /** Ends it if it still runs. */
        @Override
        void close();
    }

    /**
     * A way for bytes to a port in a container, carried by a program that runs there. It has ended
     * when what comes from the port ends.
     */
    interface Way extends AutoCloseable {

        /**
         * Returns what comes from the port.
         *
         * @return It.
         */
        InputStream output();

        /**
         * Returns what takes the bytes for the port.
         *
         * @return It.
         */
        OutputStream input();

        /** Tells the port that nothing more comes, and leaves the other direction open. */
        void endInput();

        /** Ends it in both directions. */
        @Override
        void close();
    }

    /**
     * Reads what an image says of itself.
     *
     * @param id The image's id.
     * @return It.
     */
    Image image(String id);

    /**
     * Makes a container and starts nothing.
     *
     * @param creation What to make.
     * @return Its full id.
     */
    String create(Creation creation);

    /**
     * Makes a holder and starts nothing: a standard container that only sleeps, for one other
     * container to join its network.
     *
     * @param task The full id of the task's own container, which its label names.
     * @param image The id of the image of the task's own container.
     * @param cgroupParent The slice it goes into, or {@code null} for podman's own choice.
     * @param place The network it is in, or {@code null} for nothing but a loopback.
     * @return Its full id.
     */
    String createHolder(
            String task, String image, @Nullable String cgroupParent, @Nullable Place place);

    /**
     * Starts a holder.
     *
     * @param id The holder.
     */
    void startHolder(String id);

    /**
     * Sets a container up, its namespaces and limits, and runs nothing of its image.
     *
     * @param id The container.
     * @param slice The slice that bounds a container under gVisor, which podman's own limits do
     *     not, or {@code null} for a standard one.
     */
    void prepare(String id, @Nullable String slice);

    /**
     * Starts the program of a container that is prepared.
     *
     * @param id The container.
     * @param slice As for {@link #prepare}.
     */
    void start(String id, @Nullable String slice);

    /**
     * Looks at a container.
     *
     * @param id The container.
     * @return How it is, or empty when podman has none of that id.
     */
    Optional<Seen> inspect(String id);

    /**
     * Ends a container's program.
     *
     * @param id The container.
     * @param grace How long it may take before it is killed.
     */
    void stop(String id, Duration grace);

    /**
     * Ends and removes a container; one that is gone already is no failure.
     *
     * @param id The container.
     */
    void remove(String id);

    /**
     * Reads a container's log.
     *
     * @param id The container.
     * @param wanted Which of it.
     * @return The program that prints it.
     */
    Running logs(String id, LogRequest wanted);

    /**
     * Runs a command in a running container, as the container's own user and without input.
     *
     * @param id The container.
     * @param command The command and its arguments.
     * @return The program at work, whose exit code is the command's.
     */
    Running exec(String id, List<String> command);

    /**
     * Runs a command of Porelo's own in a running container to its end, as the container's own user
     * and within podman's own time limit.
     *
     * @param id The container.
     * @param command The command and its arguments.
     * @return Its exit code.
     */
    int run(String id, List<String> command);

    /**
     * Runs a program from the carrier's folder in a running container, as its root and with no
     * right that the container does not have.
     *
     * @param id The container.
     * @param command The command, made by Porelo alone.
     * @return The program at work, whose exit code is the command's.
     */
    Transfer transfer(String id, List<String> command);

    /**
     * Opens a way to a port on a running container's loopback. Whether anything answers there shows
     * only in the way's end.
     *
     * @param id The container.
     * @param port The port.
     * @param carrier The program that was mounted into the container.
     * @return The way, which the caller closes.
     */
    Way connect(String id, int port, ContainerPolicy.Carrier carrier);

    /**
     * Finds what carries the label of a task's containers, the holders included. The label only
     * finds: whether one is this task's is said by its whole value, the id of the task's own
     * container.
     *
     * @param task The full id of the task's own container.
     * @return What was found.
     */
    List<Labelled> labelled(String task);

    /**
     * Makes a network that leads nowhere outside, and carries the label of a task's containers.
     *
     * @param task The full id of the task's own container.
     * @return It.
     */
    Network createNetwork(String task);

    /**
     * Has a network's containers reach nothing of this host but the name server, and makes sure of
     * it. It holds as long as a container of any network runs, so each start asks for it anew.
     *
     * @param network The network, which a started holder is in.
     * @throws EngineException When the rule does not stand as it was put.
     */
    void guard(Network network);

    /**
     * Reads the address of a started holder.
     *
     * @param holder The holder.
     * @param network The network it is in.
     * @return Its address there.
     */
    String address(String holder, Network network);

    /**
     * Removes a network and its rule; one that is gone already is no failure, one with a container
     * in it is.
     *
     * @param network The network, in which nothing runs.
     */
    void removeNetwork(Network network);

    /**
     * Finds the networks that carry the label of a task's containers.
     *
     * @param task The full id of the task's own container.
     * @return The networks.
     */
    List<Network> networks(String task);

    /**
     * Makes a secret that carries the label of a task's containers.
     *
     * @param task The full id of the task's own container.
     * @param value What it holds, handed over on standard input.
     * @return Its name.
     */
    String createSecret(String task, byte[] value);

    /**
     * Removes a secret; one that is gone already is no failure.
     *
     * @param name Its name.
     */
    void removeSecret(String name);

    /**
     * Finds the secrets that carry the label of a task's containers.
     *
     * @param task The full id of the task's own container.
     * @return Their names.
     */
    List<String> secrets(String task);
}
