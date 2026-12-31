package org.fuin.porelo.runtime;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a task container is created with, as values.
 *
 * <p>It names no flag of any runtime: {@link PodmanArguments} turns it into podman's create
 * arguments, so the security-relevant flags are stated once, in one place, and are visible to a
 * test.
 */
public class ContainerDescription {

    /**
     * Address a container reaches the host at when podman uses pasta, which podman 5 does by
     * default, and the one address {@link LoopbackMapping} maps to the host's loopback. A start is
     * refused where a container reaches the host at any other.
     */
    public static final String HOST_LOOPBACK = "169.254.1.2";

    /**
     * The task's own loopback address its names and web connections go to: its forwarder listens
     * there, its {@code resolv.conf} points there and every allowed name resolves to it. Not {@code
     * 127.0.0.1}, whose ports belong to what the agent runs.
     */
    public static final String TASK_LOOPBACK = "127.0.0.2";

    /** Name podman writes into a container's {@code /etc/hosts} for the host it runs on. */
    public static final String HOST_FROM_CONTAINER = "host.containers.internal";

    private final String name;

    private final String image;

    private final List<String> command = new ArrayList<>();

    private final Map<String, String> annotations = new LinkedHashMap<>();

    private final Map<String, String> labels = new LinkedHashMap<>();

    private final Map<Path, Volume> volumes = new LinkedHashMap<>();

    /**
     * A host path mounted into the container.
     *
     * @param mountPoint Path inside the container.
     * @param readOnly Whether the container may only read it.
     * @param purpose What the mount is for, independently of whether it is writable.
     */
    public record Volume(String mountPoint, boolean readOnly, Purpose purpose) {

        /** What passes between the host and the task through a mount. */
        public enum Purpose {
            /**
             * Files handed in: what is there at each start, including when a task is brought back.
             */
            HAND_IN,

            /** A result written by the agent and taken out at the end of the task. */
            RESULT,

            /** A live channel between the host and the task, read and written all the time. */
            LIVE_CHANNEL,

            /** A directory of the person's own, which they and the task both work in. */
            EXCHANGE
        }
    }

    private final List<String> resolvers = new ArrayList<>();

    private final Map<String, String> environment = new LinkedHashMap<>();

    @org.jspecify.annotations.Nullable
    private String memory = org.fuin.porelo.core.project.Limits.DEFAULT_MEMORY;

    @org.jspecify.annotations.Nullable
    private String cpus = org.fuin.porelo.core.project.Limits.DEFAULT_CPUS;

    private boolean besideBuilds;

    private int pids = org.fuin.porelo.core.project.Limits.DEFAULT_PIDS;

    private org.fuin.porelo.core.project.TaskRuntime runtime =
            org.fuin.porelo.core.project.TaskRuntime.STANDARD;

    /**
     * Sets what runs the container, the machine's own runtime unless it is set.
     *
     * @param chosen The runtime.
     * @return This description.
     */
    public ContainerDescription runtime(final org.fuin.porelo.core.project.TaskRuntime chosen) {
        this.runtime = chosen;
        return this;
    }

    /**
     * Has the container share its limits with the containers its builds start.
     *
     * @param shared Whether its builds may start any.
     * @return This description.
     */
    public ContainerDescription sharingLimits(final boolean shared) {
        this.besideBuilds = shared;
        return this;
    }

    /**
     * Returns whether the container shares its limits with those its builds start.
     *
     * @return {@code true} when its builds may start any.
     */
    public boolean sharingLimits() {
        return besideBuilds;
    }

    /**
     * Returns what runs the container.
     *
     * @return The runtime.
     */
    public org.fuin.porelo.core.project.TaskRuntime runtime() {
        return runtime;
    }

    /**
     * Constructor with the required data.
     *
     * @param name Container name.
     * @param image Image to run.
     */
    public ContainerDescription(String name, String image) {
        this.name = name;
        this.image = image;
    }

    /**
     * Sets the command the container runs.
     *
     * @param arguments Command and arguments.
     * @return This instance.
     */
    public ContainerDescription command(String... arguments) {
        command.clear();
        command.addAll(List.of(arguments));
        return this;
    }

    /**
     * Adds an OCI annotation. The hooks are gated on one of these, so an unannotated container is
     * invisible to them.
     *
     * @param key Annotation key.
     * @param value Annotation value.
     * @return This instance.
     */
    public ContainerDescription annotation(String key, String value) {
        annotations.put(key, value);
        return this;
    }

    /**
     * Adds a label.
     *
     * <p><strong>A label rather than an annotation, for anything a listing needs.</strong> Both
     * outlive the session and both are the runtime's to keep, but only labels come back from {@code
     * podman ps}: an annotation costs one {@code inspect} per row, which is a call per line of a
     * list an interface redraws.
     *
     * @param key Label key.
     * @param value Label value.
     * @return This instance.
     */
    public ContainerDescription label(String key, String value) {
        labels.put(key, value);
        return this;
    }

    /**
     * Mounts a host directory into the container.
     *
     * @param host Directory on the host.
     * @param mountPoint Path inside the container.
     * @param purpose What the mount is for.
     * @return This instance.
     */
    public ContainerDescription volume(Path host, String mountPoint, Volume.Purpose purpose) {
        volumes.put(host, new Volume(mountPoint, false, purpose));
        return this;
    }

    /**
     * Mounts a file read-only with a private container label.
     *
     * @param host File on the host.
     * @param mountPoint Path inside the container.
     * @param purpose What the mount is for.
     * @return This instance.
     */
    public ContainerDescription volumeReadOnly(
            Path host, String mountPoint, Volume.Purpose purpose) {
        volumes.put(host, new Volume(mountPoint, true, purpose));
        return this;
    }

    /**
     * Sets an environment variable inside the container.
     *
     * <p><strong>Only ever a phantom token, never a real credential.</strong> What is set here is
     * readable from the container's own metadata for as long as it exists, which a real credential
     * must never be. The value never reaches podman's argument list - see {@link
     * PodmanArguments#passedThrough} - but that is the weaker of the two reasons, not a license.
     *
     * @param name Variable name.
     * @param value Variable value.
     * @return This instance.
     */
    public ContainerDescription environment(String name, String value) {
        environment.put(name, value);
        return this;
    }

    /**
     * Returns the variables the container is given, by name.
     *
     * @return Variables and their values.
     */
    public Map<String, String> environment() {
        return Map.copyOf(environment);
    }

    /**
     * Returns the names of the variables the container is given, in the order they were set.
     *
     * @return Variable names.
     */
    public List<String> environmentNames() {
        return List.copyOf(environment.keySet());
    }

    /**
     * Points the container's resolver at an address.
     *
     * @param address Resolver address, usually loopback inside the container.
     * @return This instance.
     */
    public ContainerDescription resolver(String address) {
        resolvers.add(address);
        return this;
    }

    /**
     * Returns the container name.
     *
     * @return Name.
     */
    public String name() {
        return name;
    }

    /**
     * Sets what the container may consume.
     *
     * @param limits The limits.
     * @return This instance.
     */
    public ContainerDescription limits(org.fuin.porelo.core.project.Limits limits) {
        this.memory = limits.memory();
        this.cpus = limits.cpus();
        this.pids = limits.pids();
        return this;
    }

    /**
     * Returns the image.
     *
     * @return Image to run.
     */
    public String image() {
        return image;
    }

    /**
     * Returns the command the container runs.
     *
     * @return Command and arguments, empty for the image's own.
     */
    public List<String> command() {
        return List.copyOf(command);
    }

    /**
     * Returns the annotations, in the order they were added.
     *
     * @return Annotations by key.
     */
    public Map<String, String> annotations() {
        return java.util.Collections.unmodifiableMap(new LinkedHashMap<>(annotations));
    }

    /**
     * Returns the labels, in the order they were added.
     *
     * @return Labels by key.
     */
    public Map<String, String> labels() {
        return java.util.Collections.unmodifiableMap(new LinkedHashMap<>(labels));
    }

    /**
     * Returns the mounts, in the order they were added.
     *
     * @return Mounts by host path.
     */
    public Map<Path, Volume> volumes() {
        return java.util.Collections.unmodifiableMap(new LinkedHashMap<>(volumes));
    }

    /**
     * Returns the resolvers the container asks, in order.
     *
     * @return Resolver addresses, empty for the host's own.
     */
    public List<String> resolvers() {
        return List.copyOf(resolvers);
    }

    /**
     * Returns the memory the container may use.
     *
     * @return The limit, or {@code null} when the project opted out.
     */
    public @org.jspecify.annotations.Nullable String memory() {
        return memory;
    }

    /**
     * Returns the processors the container may use.
     *
     * @return The quota, or {@code null} when the project opted out.
     */
    public @org.jspecify.annotations.Nullable String cpus() {
        return cpus;
    }

    /**
     * Returns how many processes the container may hold.
     *
     * @return The limit.
     */
    public int pids() {
        return pids;
    }
}
