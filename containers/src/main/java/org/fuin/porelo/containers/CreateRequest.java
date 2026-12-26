package org.fuin.porelo.containers;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * What a build asks of a new container, read from Docker's create call by an allowlist: only what
 * stands in this record reaches podman, and a member that is neither read here nor listed as one
 * that changes nothing is refused by its name.
 *
 * @param image The image, one the project names.
 * @param entrypoint The entrypoint asked for, empty to have none, or {@code null} for the image's.
 * @param command The command asked for, or {@code null} for the image's.
 * @param variables The variables, by name; a name given twice has its last value.
 * @param labels The build's own labels, which podman never gets.
 * @param user The user asked for, or {@code null} for the image's.
 * @param workingDir The working folder asked for, or {@code null} for the image's.
 * @param exposed The ports the build only exposes.
 * @param publishAll Whether every exposed port is wanted at the task, the image's too.
 * @param ports The ports wanted at the task, each with the task's own port, 0 for a free one.
 */
record CreateRequest(
        ContainerPolicy.Image image,
        @Nullable List<String> entrypoint,
        @Nullable List<String> command,
        Map<String, String> variables,
        Map<String, String> labels,
        @Nullable String user,
        @Nullable String workingDir,
        Set<Integer> exposed,
        boolean publishAll,
        Map<Integer, Integer> ports) {

    /** The longest single argument Linux hands a program, its end included. */
    private static final int LONGEST_ARGUMENT = 128 * 1024 - 1;

    private static final int HIGHEST_PORT = 65535;

    /** The most ports of one container that are opened at the task. */
    static final int MOST_PORTS = 64;

    private static final Pattern VARIABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]*");

    private static final Pattern PORT = Pattern.compile("([0-9]{1,5})(?:/([a-z]+))?");

    private static final Pattern USER =
            Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}(:[A-Za-z0-9_][A-Za-z0-9_.-]{0,63})?");

    private static final Pattern FOLDER = Pattern.compile("/[^\\p{Cntrl}]{0,1023}");

    private static final String NAMESPACE = "a container has namespaces of its own";

    private static final String FOLDERS = "a task's containers get no folder, volume or mount";

    private static final String HEALTH =
            "Porelo runs no healthcheck, so nothing here ever becomes healthy";

    private static final Map<String, String> WHY =
            Map.of("Healthcheck", HEALTH, "Volumes", FOLDERS);

    private static final Map<String, String> HOST_WHY =
            Map.ofEntries(
                    Map.entry("Privileged", "a task's containers are never privileged"),
                    Map.entry("CapAdd", "a task's containers get no further capability"),
                    Map.entry("Binds", FOLDERS),
                    Map.entry("Mounts", FOLDERS),
                    Map.entry("Tmpfs", FOLDERS),
                    Map.entry("VolumesFrom", FOLDERS),
                    Map.entry("Devices", "a task's containers get no device"),
                    Map.entry("DeviceRequests", "a task's containers get no device"),
                    Map.entry("DeviceCgroupRules", "a task's containers get no device"),
                    Map.entry("SecurityOpt", "Porelo alone sets the security options"),
                    Map.entry("PidMode", NAMESPACE),
                    Map.entry("IpcMode", NAMESPACE),
                    Map.entry("UTSMode", NAMESPACE),
                    Map.entry("UsernsMode", NAMESPACE),
                    Map.entry("CgroupnsMode", NAMESPACE),
                    Map.entry("Links", "containers are not linked"));

    /** Docker's usual network, in whose place Porelo gives none, and none itself. */
    private static final Set<String> USUAL = Set.of("default", "bridge", "none");

    /** Constructor that keeps its own copies. */
    CreateRequest {
        variables = Map.copyOf(variables);
        labels = Map.copyOf(labels);
        exposed = Set.copyOf(exposed);
        ports = Map.copyOf(ports);
    }

    /**
     * Reads a create call's body.
     *
     * @param body The body.
     * @param policy What the project lets a build start.
     * @return What it asks for.
     * @throws Refused When it asks for something else, or cannot be read in one way.
     */
    static CreateRequest read(final StrictObject body, final ContainerPolicy policy) {
        // They describe a terminal, an attached client or a name no other container can reach.
        body.text("Hostname");
        body.text("Domainname");
        body.flag("AttachStdin");
        body.flag("AttachStdout");
        body.flag("AttachStderr");
        body.flag("Tty");
        body.flag("OpenStdin");
        body.flag("StdinOnce");
        body.flag("NetworkDisabled");
        final StrictObject host = body.object("HostConfig");
        final Map<Integer, Integer> ports = ports(host.object("PortBindings"));
        final boolean publishAll = host.flag("PublishAllPorts");
        host(host);
        network(body.object("NetworkingConfig"));
        final Set<Integer> exposed = new TreeSet<>();
        final StrictObject named = body.object("ExposedPorts");
        for (final String each : named.names()) {
            named.object(each).end(Map.of());
            exposed.add(port(each));
        }
        final CreateRequest read =
                new CreateRequest(
                        policy.named(body.required("Image")),
                        entrypoint(body.texts("Entrypoint")),
                        arguments("Cmd", body.texts("Cmd")),
                        variables(body.texts("Env")),
                        body.textMap("Labels"),
                        matching("User", body.text("User"), USER),
                        matching("WorkingDir", body.text("WorkingDir"), FOLDER),
                        exposed,
                        publishAll,
                        ports);
        body.end(WHY);
        return read;
    }

    private static void host(final StrictObject host) {
        final String network = host.text("NetworkMode");
        if (network != null && !USUAL.contains(network)) {
            throw new Refused(
                    403,
                    "HostConfig.NetworkMode is refused: a task's containers have no network, and"
                            + " their ports are reached at the task's localhost");
        }
        // The task's own limits hold its containers too, and Porelo removes them with the task.
        host.flag("AutoRemove");
        host.number("ShmSize");
        host.number("Memory");
        host.number("MemorySwap");
        host.number("NanoCpus");
        host.number("CpuShares");
        host.flag("Init");
        host.object("LogConfig");
        host.object("RestartPolicy");
        if (host.given("ConsoleSize")) {
            host.numbers("ConsoleSize");
        }
        host.end(HOST_WHY);
    }

    private static void network(final StrictObject config) {
        final StrictObject endpoints = config.object("EndpointsConfig");
        for (final String each : endpoints.names()) {
            final StrictObject endpoint = endpoints.object(each);
            if (USUAL.contains(each)) {
                endpoint.texts("Aliases");
                endpoint.text("NetworkID");
                endpoint.end(Map.of());
            }
        }
        // What is left is another network, refused by its name, unless nothing is said of it.
        endpoints.endBut(USUAL, "a task's containers have no network");
        config.end(Map.of());
    }

    private static Map<Integer, Integer> ports(final StrictObject bindings) {
        final Map<Integer, Integer> ports = new TreeMap<>();
        for (final String each : bindings.names()) {
            final List<StrictObject> places = bindings.objects(each);
            if (places.size() > 1) {
                throw new Refused(403, "HostConfig.PortBindings names two places for one port");
            }
            int wanted = 0;
            for (final StrictObject place : places) {
                // Porelo listens on the task's localhost alone, whatever address is asked for.
                place.text("HostIp");
                final String number = place.text("HostPort");
                place.end(Map.of());
                wanted = number == null || "0".equals(number) ? 0 : port(number);
            }
            if (ports.put(port(each), wanted) != null) {
                throw new Refused(400, "HostConfig.PortBindings names one port twice");
            }
        }
        if (ports.size() > MOST_PORTS) {
            // Each is opened by a call into the task, which the task's end waits for.
            throw new Refused(
                    400, "HostConfig.PortBindings names more than " + MOST_PORTS + " ports");
        }
        return ports;
    }

    /** Reads {@code 5432} or {@code 5432/tcp}. */
    static int port(final String text) {
        final Matcher port = PORT.matcher(text);
        if (!port.matches()) {
            throw new Refused(400, "'" + StrictObject.shown(text) + "' is no port");
        }
        if (port.group(2) != null && !"tcp".equals(port.group(2))) {
            throw new Refused(
                    403,
                    "the port " + text + " is refused: only TCP ports reach a task's container");
        }
        final int number = Integer.parseInt(port.group(1));
        if (number < 1 || number > HIGHEST_PORT) {
            throw new Refused(400, "'" + text + "' is no port");
        }
        return number;
    }

    private static @Nullable List<String> entrypoint(final @Nullable List<String> asked) {
        // Docker's own way to ask for none.
        return List.of("").equals(asked) ? List.of() : arguments("Entrypoint", asked);
    }

    /** Refuses an argument no program could be handed. */
    static @Nullable List<String> arguments(
            final String member, final @Nullable List<String> asked) {
        if (asked != null
                && asked.stream()
                        .anyMatch(
                                each ->
                                        each.getBytes(java.nio.charset.StandardCharsets.UTF_8)
                                                        .length
                                                >= LONGEST_ARGUMENT)) {
            throw new Refused(400, member + " holds an argument longer than Linux takes");
        }
        return asked;
    }

    private static Map<String, String> variables(final @Nullable List<String> asked) {
        final Map<String, String> variables = new LinkedHashMap<>();
        if (asked == null) {
            return variables;
        }
        for (int i = 0; i < asked.size(); i++) {
            final String each = asked.get(i);
            final int equals = each.indexOf('=');
            if (equals < 0) {
                // The text may be a value whose name was forgotten, so it is not repeated.
                throw new Refused(400, "Env entry " + (i + 1) + " is no NAME=value");
            }
            final String name = each.substring(0, equals);
            if (!VARIABLE.matcher(name).matches()) {
                throw new Refused(
                        400,
                        "Env entry "
                                + (i + 1)
                                + " is refused: a variable's name holds letters, digits, _, . and -");
            }
            variables.put(name, each.substring(equals + 1));
        }
        return variables;
    }

    private static @Nullable String matching(
            final String member, final @Nullable String value, final Pattern form) {
        if (value != null && !form.matcher(value).matches()) {
            throw new Refused(400, member + " is not of the form Porelo takes");
        }
        return value;
    }

    /** Without the values of the variables, which may be secrets. */
    @Override
    public String toString() {
        return "CreateRequest[image="
                + image.reference()
                + ", variables="
                + new TreeSet<>(variables.keySet())
                + "]";
    }
}
