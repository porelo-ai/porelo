package org.fuin.porelo.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.fuin.porelo.core.project.Limits;
import org.fuin.porelo.core.project.TaskRuntime;

/**
 * Turns a {@link ContainerDescription} into podman's arguments: the one place the flags of a task
 * container are made.
 *
 * <p><strong>The arguments and the environment are inseparable.</strong> The arguments name each
 * variable of {@link ContainerDescription#environment()} and do not carry its value; podman copies
 * each value from its own environment. Running these arguments without that map does not fail -
 * measured: podman passes nothing at all for a name it cannot resolve - so the container comes up
 * missing a variable, which for an agent means quietly falling back to its own compiled-in
 * endpoint. The caller therefore hands podman both halves from the same description.
 */
public final class PodmanArguments {

    private PodmanArguments() {}

    /**
     * Returns {@code --env NAME} for each variable, without any value.
     *
     * <p>A value in an argument is world-readable: {@code /proc/<pid>/cmdline} is mode 444 and
     * {@code /proc} carries no {@code hidepid} on either supported distribution, measured. Named on
     * the command line and carried in the environment, the value is only ever readable by its
     * owner. Podman copies it from its own environment, byte for byte - measured with a value
     * holding spaces, a colon and trailing padding, which is what the git gate's header is.
     *
     * @param names Variable names.
     * @return Arguments naming them.
     */
    public static List<String> passedThrough(Collection<String> names) {
        final List<String> arguments = new ArrayList<>();
        names.forEach(
                name -> {
                    arguments.add("--env");
                    arguments.add(name);
                });
        return List.copyOf(arguments);
    }

    /**
     * Renders the podman arguments that create the described container, without the {@code create}
     * verb.
     *
     * @param description What to create.
     * @return Arguments.
     */
    public static List<String> create(ContainerDescription description) {

        final List<String> arguments = new ArrayList<>();

        arguments.add("--name");
        arguments.add(description.name());

        // Nothing in a task container ever needs to gain privileges. Set here rather than left to
        // the image, because an image is user-supplied and this is not negotiable.
        arguments.add("--security-opt");
        arguments.add("no-new-privileges");

        // Every capability goes, but three. Porelo's tmux server runs as the container's root and
        // drops each pane to the agent with setpriv, which needs SETUID and SETGID; after the drop
        // the agent holds no capability at all, and no-new-privileges keeps it from gaining one.
        // Its forwarder binds the task's ports 53, 80 and 443 with NET_BIND_SERVICE. Nothing else
        // is added back: the root these belong to has no capability to read, write or signal what
        // is not its own.
        arguments.add("--cap-drop");
        arguments.add("ALL");
        arguments.add("--cap-add");
        arguments.add("SETUID,SETGID,NET_BIND_SERVICE");

        // The container's own user is root, and every exec names its user. Measured with podman
        // 5.7: in a container whose user is not root, podman puts every added capability into the
        // ambient set of every exec, and the agent could setuid(0). Created as root, an exec with
        // '--user agent' holds none.
        arguments.add("--user");
        arguments.add("root");

        // PID 1 is 'sleep infinity' and never reaps, so without this every process the agent
        // orphans stays a zombie holding a PID until the container dies.
        arguments.add("--init");

        // When the person's bound is hit a task goes before porelod, whatever started it.
        arguments.add("--oom-score-adj=" + Podman.TASK_OOM_SCORE);

        final String memory = description.memory();
        if (memory != null) {
            arguments.add("--memory");
            arguments.add(memory);
        }
        final String cpus = description.cpus();
        if (cpus != null) {
            arguments.add("--cpus");
            arguments.add(cpus);
            if (!description.environment().containsKey("OMP_NUM_THREADS")) {
                final String threads = Limits.threadHint(cpus);
                // Merge against the image's environment; --env would overwrite its own setting.
                arguments.add("--env-merge");
                arguments.add("OMP_NUM_THREADS=${OMP_NUM_THREADS:-" + threads + "}");
            }
        }
        arguments.add("--pids-limit");
        arguments.add(String.valueOf(description.pids()));

        if (description.sharingLimits() && description.runtime() != TaskRuntime.GVISOR) {
            // Under gVisor it has a slice already, named by its id.
            arguments.add("--cgroup-parent");
            arguments.add(SharedSlice.named());
        }
        if (description.runtime() == TaskRuntime.GVISOR) {
            // gVisor leaves control groups alone, so this is the limit the task meets.
            arguments.add("--ulimit");
            arguments.add("nproc=" + description.pids() + ":" + description.pids());
            // It refuses a container with an SELinux label.
            arguments.add("--security-opt");
            arguments.add("label=disable");
        }
        // On every container: podman copies the image's labels, and one that named another runtime
        // would be told of this container.
        arguments.add("--label");
        arguments.add(GvisorContainer.LABEL + "=" + description.runtime().word());

        // A private network namespace is what makes a per-container firewall possible at all: the
        // nft hook installs the ruleset inside this namespace. Do NOT spell this as
        // 'pasta:<options>': that replaces podman's own pasta defaults instead of adding to them,
        // and the measured result was open egress with the ruleset still loaded.
        arguments.add("--network");
        arguments.add("private");

        // podman copies http_proxy and its kin of its own environment into a container by default.
        arguments.add("--http-proxy=false");

        arguments.addAll(passedThrough(description.environmentNames()));

        final List<String> resolvers = description.resolvers();
        resolvers.forEach(
                address -> {
                    // Without this the agent uses the host's resolver, the firewall sees only
                    // addresses, and a name the operator would have recognized reaches the prompt
                    // as a bare IP.
                    arguments.add("--dns");
                    arguments.add(address);
                });
        if (!resolvers.isEmpty()) {
            // '.' is podman's "no search domain". Without it the host's search line was copied in:
            // the task learned the internal domains of the place it ran in, and every name it asked
            // was asked once per domain too (found on 2026-10-13).
            arguments.add("--dns-search=.");
        }

        description
                .annotations()
                .forEach(
                        (key, value) -> {
                            arguments.add("--annotation");
                            arguments.add(key + "=" + value);
                        });

        description
                .labels()
                .forEach(
                        (key, value) -> {
                            arguments.add("--label");
                            arguments.add(key + "=" + value);
                        });

        description
                .volumes()
                .forEach(
                        (host, volume) -> {
                            arguments.add("--volume");
                            // 'Z' relabels for SELinux. Without it the mount is unreadable on an
                            // enforcing host, which is the platform the hooks were verified on.
                            arguments.add(
                                    host
                                            + ":"
                                            + volume.mountPoint()
                                            + (volume.readOnly() ? ":ro," : ":")
                                            // Shared for the person's own directory alone: a
                                            // private label would shut it to every other task.
                                            + (volume.purpose()
                                                            == ContainerDescription.Volume.Purpose
                                                                    .EXCHANGE
                                                    ? "z"
                                                    : "Z"));
                        });

        arguments.add(description.image());
        arguments.addAll(description.command());

        return List.copyOf(arguments);
    }
}
