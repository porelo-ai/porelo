package org.fuin.porelo.containers;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.Scope;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.SystemProgram;
import org.jspecify.annotations.Nullable;

/**
 * Asks podman, always with a list of arguments and with an environment of Porelo's own, so nothing
 * a build names or sets reaches podman as an option or a variable of its own.
 */
public final class PodmanEngine implements Engine {

    /** The label that names the task's own container on everything made for it. */
    public static final String LABEL = "org.fuin.porelo.beside";

    /**
     * The label that tells a holder from the other containers. Each is made with it, since podman
     * takes over a label of the image that no option sets.
     */
    static final String HOLDER = "org.fuin.porelo.holder";

    private static final String YES = "yes";

    /** Podman reads a container's variables from its input, so no file of Porelo's holds them. */
    private static final String INPUT = "/dev/stdin";

    /** The variables podman gets, each from Porelo's own environment. */
    private static final List<String> ENVIRONMENT =
            List.of("HOME", "PATH", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS");

    private static final Pattern ID = Pattern.compile("[0-9a-f]{64}");

    /** Set for every container; none of it follows from what a build asks. */
    private static final List<String> FIXED =
            List.of(
                    "--pull=never",
                    "--cap-drop=ALL",
                    // To leave root, copy files in, hand files over, give rights up, and chroot.
                    "--cap-add=SETUID,SETGID,DAC_OVERRIDE,CHOWN,SETPCAP,SYS_CHROOT",
                    "--security-opt=no-new-privileges",
                    "--read-only=false",
                    "--image-volume=ignore",
                    "--no-healthcheck",
                    "--restart=no",
                    "--pids-limit=2048",
                    "--log-driver=k8s-file",
                    "--log-opt=max-size=10mb",
                    // Podman would copy this host's own proxy settings into the container.
                    "--http-proxy=false",
                    "--env-host=false");

    /**
     * What an image or a build may have set for the programs in a container, and that would have
     * the loader of Porelo's own programs load a library of theirs.
     */
    private static final List<String> UNLOADED =
            List.of("--env=LD_PRELOAD=", "--env=LD_AUDIT=", "--env=LD_LIBRARY_PATH=");

    /**
     * Any user of a container may open a port below 1024 there. It holds for one network namespace,
     * so it is set where that is made and never where another's is joined.
     */
    private static final String LOW_PORTS = "--sysctl=net.ipv4.ip_unprivileged_port_start=0";

    /** Where a container has the program that carries connections into it. */
    private static final String CARRIER = CarriedTools.MOUNT;

    /**
     * How long, in seconds, the port may stay silent once the client has ended its side: a day,
     * since that end must never cut an answer. A client that has gone away ends the way itself.
     */
    private static final int HALF = 86_400;

    /**
     * The most host tasks of a container under gVisor: 3 for each of its programs, and 200 for
     * gVisor's own, as for a task.
     */
    private static final List<String> BOUNDS = List.of("TasksMax=6344");

    private static final String SEEN = "{\"State\":{{json .State}},\"Created\":{{json .Created}}}";

    private static final String IMAGE =
            "{\"Entrypoint\":{{json .Config.Entrypoint}},\"Cmd\":{{json .Config.Cmd}},"
                    + "\"User\":{{json .Config.User}},\"WorkingDir\":{{json .Config.WorkingDir}},"
                    + "\"ExposedPorts\":{{json .Config.ExposedPorts}},"
                    + "\"Architecture\":{{json .Architecture}},\"Os\":{{json .Os}},"
                    + "\"Created\":{{json .Created}},\"Size\":{{json .Size}},"
                    + "\"Env\":{{json .Config.Env}}}";

    private static final String NETWORK =
            "{\"id\":{{json .ID}},\"name\":{{json .Name}},"
                    + "\"network_interface\":{{json .NetworkInterface}},"
                    + "\"internal\":{{json .Internal}},\"subnets\":{{json .Subnets}}}";

    private static final String SECRET =
            "{\"Name\":{{json .Spec.Name}},\"Labels\":{{json .Spec.Labels}}}";

    /** How long podman may take for one answer, before the factor for machines. */
    private static final Duration LIMIT = Duration.ofMinutes(2);

    /** How long a removal lets the program end by itself. */
    private static final int REMOVAL_GRACE = 2;

    private static final int LONGEST_SAID = 400;

    private final SecureRandom random = new SecureRandom();

    private final CommandRunner runner;

    private final String executable;

    private final Path folder;

    private final Map<String, String> environment;

    private final LimitFactors limits;

    private final List<String> gvisor;

    private final Function<String, @Nullable String> own;

    private final Function<String, Path> programs;

    /**
     * Constructor.
     *
     * @param runner Runs podman where its whole answer is read at once.
     * @param executable Podman's name or path.
     * @param folder A folder of the task's that this account alone may enter.
     * @param own Reads a variable of Porelo's own environment.
     * @param limits The factors the time limits follow.
     * @param gvisor The options podman makes and starts a container under gVisor with, as the
     *     task's own container has them. A standard container never gets them.
     * @throws IOException When the folder is missing or open to others.
     */
    public PodmanEngine(
            final CommandRunner runner,
            final String executable,
            final Path folder,
            final Function<String, @Nullable String> own,
            final LimitFactors limits,
            final List<String> gvisor)
            throws IOException {
        this(runner, executable, folder, own, limits, gvisor, SystemProgram::find);
    }

    /** Constructor for a test with a program of its own in nft's place. */
    PodmanEngine(
            final CommandRunner runner,
            final String executable,
            final Path folder,
            final Function<String, @Nullable String> own,
            final LimitFactors limits,
            final List<String> gvisor,
            final Function<String, Path> programs)
            throws IOException {
        OwnFiles.requireFolder(folder);
        this.programs = programs;
        this.runner = runner;
        this.executable = executable;
        this.folder = folder;
        this.limits = limits;
        this.gvisor = List.copyOf(gvisor);
        this.own = own;
        final Map<String, String> chosen = new LinkedHashMap<>();
        for (final String name : ENVIRONMENT) {
            final String value = own.apply(name);
            if (value != null) {
                chosen.put(name, value);
            }
        }
        this.environment = Map.copyOf(chosen);
    }

    @Override
    public Image image(final String id) {
        final Map<?, ?> read =
                object(asked("image", "inspect", "--format=" + IMAGE, id(id)), "an image");
        return new Image(
                texts(read.get("Entrypoint")),
                texts(read.get("Cmd")),
                text(read.get("User")),
                text(read.get("WorkingDir")),
                read.get("ExposedPorts") instanceof Map<?, ?> ports
                        ? ports.keySet().stream().map(String::valueOf).sorted().toList()
                        : List.of(),
                text(read.get("Architecture")),
                text(read.get("Os")),
                text(read.get("Created")),
                read.get("Size") instanceof Number size ? size.longValue() : 0,
                variables(texts(read.get("Env"))));
    }

    private static Map<String, String> variables(final List<String> set) {
        final Map<String, String> variables = new LinkedHashMap<>();
        for (final String each : set) {
            final String[] parts = each.split("=", 2);
            variables.put(parts[0], parts.length == 2 ? parts[1] : "");
        }
        return variables;
    }

    @Override
    public String create(final Creation creation) {
        final StringBuilder lines = new StringBuilder();
        new TreeMap<>(creation.variables())
                .forEach(
                        (name, value) -> lines.append(name).append('=').append(value).append('\n'));
        final Command command =
                command(podman(creating(creation).toArray(String[]::new)))
                        .withBinaryInput(lines.toString().getBytes(StandardCharsets.UTF_8));
        return made(without(creation.variables().values(), run(command)));
    }

    /** A result whose errors hold none of the values the command was handed. */
    private static CommandResult without(
            final Collection<String> values, final CommandResult result) {
        if (result.successful()) {
            return result;
        }
        if (values.stream().anyMatch(PodmanEngine::unprintable)) {
            return new CommandResult(
                    result.command(),
                    result.exitCode(),
                    result.standardOutput(),
                    "its message is left out, since it may name a variable's value",
                    result.standardOutputCut());
        }
        String errors = result.standardError();
        final List<String> parts =
                values.stream()
                        .flatMap(each -> Stream.concat(Stream.of(each), each.lines()))
                        // Podman quotes some of what it names.
                        .flatMap(each -> Stream.of(each, quoted(each)))
                        .filter(each -> !each.isEmpty())
                        .distinct()
                        // The longest first, or a part of one would be left where another is in it.
                        .sorted(Comparator.comparingInt(String::length).reversed())
                        .toList();
        if (!parts.isEmpty()) {
            // In one pass, so that no value is found in what stands for another.
            errors =
                    Pattern.compile(
                                    parts.stream()
                                            .map(Pattern::quote)
                                            .collect(Collectors.joining("|")))
                            .matcher(errors)
                            .replaceAll("***");
        }
        return new CommandResult(
                result.command(),
                result.exitCode(),
                result.standardOutput(),
                errors,
                result.standardOutputCut());
    }

    /**
     * Whether podman may write a character of the value in a form {@link #quoted} does not know.
     */
    private static boolean unprintable(final String value) {
        return value.codePoints()
                .filter(each -> each != ' ' && each != '\n' && each != '\r' && each != '\t')
                .anyMatch(
                        each ->
                                switch (Character.getType(each)) {
                                    case Character.CONTROL,
                                            Character.FORMAT,
                                            Character.SURROGATE,
                                            Character.PRIVATE_USE,
                                            Character.UNASSIGNED,
                                            Character.SPACE_SEPARATOR,
                                            Character.LINE_SEPARATOR,
                                            Character.PARAGRAPH_SEPARATOR ->
                                            true;
                                    default -> false;
                                });
    }

    private static String quoted(final String value) {
        return value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private String made(final CommandResult result) {
        final String id = succeeded(result, "create").strip();
        if (!ID.matcher(id).matches()) {
            throw new EngineException("podman made a container and named no id");
        }
        return id;
    }

    @Override
    public String createHolder(
            final String task,
            final String image,
            final @Nullable String cgroupParent,
            final @Nullable Place place) {
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                noHooks(),
                                "create",
                                "--pull=never",
                                "--network=" + (place == null ? "none" : in(place)),
                                LOW_PORTS,
                                "--cap-drop=ALL",
                                "--security-opt=no-new-privileges",
                                "--read-only=true",
                                "--image-volume=ignore",
                                "--no-healthcheck",
                                "--restart=no",
                                "--pids-limit=16",
                                "--log-driver=none",
                                "--http-proxy=false",
                                "--env-host=false",
                                "--name=" + name(id(task)),
                                "--label=" + LABEL + "=" + task,
                                "--label=" + HOLDER + "=" + YES));
        if (cgroupParent != null) {
            arguments.add("--cgroup-parent=" + cgroupParent);
        }
        arguments.add("--entrypoint=" + Json.write(List.of("sleep")));
        arguments.add(id(image));
        arguments.add("infinity");
        return made(run(command(podman(arguments.toArray(String[]::new)))));
    }

    /** Podman's own way to name a network and what a container is called there. */
    private static String in(final Place place) {
        final List<String> names = new ArrayList<>();
        for (final String each : place.names()) {
            if (!NetworkRequest.alias(each)) {
                throw new IllegalArgumentException("not a name a container is reached by");
            }
            names.add("alias=" + each);
        }
        return place.network().name() + (names.isEmpty() ? "" : ":" + String.join(",", names));
    }

    /** What stands before podman's own word for a container under gVisor. */
    private List<String> underGvisor() {
        if (gvisor.isEmpty()) {
            throw new EngineException("a container under gVisor is not made without its options");
        }
        return gvisor;
    }

    private List<String> creating(final Creation creation) {
        final String task = id(creation.task());
        final List<String> arguments = new ArrayList<>();
        final String holder = creation.holder();
        if (creation.gvisor()) {
            arguments.addAll(underGvisor());
        }
        arguments.add(noHooks());
        arguments.add("create");
        if (creation.gvisor()) {
            // gVisor refuses a container with an SELinux label.
            arguments.add("--security-opt=label=disable");
        }
        if (holder == null) {
            arguments.add("--network=none");
            arguments.add(LOW_PORTS);
        } else {
            arguments.add("--network=container:" + id(holder));
        }
        arguments.add("--volume=" + creation.carrier().folder() + ":" + CARRIER + ":ro,z");
        if (creation.waiting() != null) {
            arguments.add("--volume=" + creation.waiting() + ":" + FirstProgram.MOUNT + ":ro,z");
        }
        arguments.addAll(FIXED);
        arguments.add("--name=" + name(task));
        arguments.add("--label=" + LABEL + "=" + task);
        arguments.add("--label=" + HOLDER + "=no");
        if (creation.cgroupParent() != null) {
            arguments.add("--cgroup-parent=" + creation.cgroupParent());
        }
        arguments.add("--env-file=" + INPUT);
        new TreeMap<>(creation.secrets())
                .forEach(
                        (name, secret) ->
                                arguments.add("--secret=" + secret + ",type=env,target=" + name));
        if (creation.user() != null) {
            arguments.add("--user=" + creation.user());
        }
        if (creation.workingDir() != null) {
            arguments.add("--workdir=" + creation.workingDir());
        }
        final List<String> entrypoint = creation.entrypoint();
        if (entrypoint != null) {
            // An empty text is podman's word for none; an empty list would mean the image's.
            arguments.add(
                    "--entrypoint=" + Json.write(entrypoint.isEmpty() ? List.of("") : entrypoint));
        }
        // Podman reads no option after the image, so a command may begin with a dash.
        arguments.add(id(creation.image()));
        arguments.addAll(creation.command());
        return arguments;
    }

    /** Hooks are for a task's own container; a folder that is not there holds none. */
    private String noHooks() {
        return "--hooks-dir=" + folder.resolve("no-hooks");
    }

    private String name(final String task) {
        return "beside-" + task.substring(0, 12) + "-" + unique();
    }

    private String unique() {
        final byte[] bytes = new byte[8];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    @Override
    public void startHolder(final String id) {
        outliving(id, "start", null);
    }

    @Override
    public void prepare(final String id, final @Nullable String slice) {
        outliving(id, "init", slice);
    }

    @Override
    public void start(final String id, final @Nullable String slice) {
        outliving(id, "start", slice);
    }

    /** In a scope of its own: podman leaves the container's monitor in its caller's. */
    private void outliving(final String id, final String verb, final @Nullable String slice) {
        final String description = "porelo container " + id(id);
        final List<String> plain = podman(noHooks(), verb, id);
        if (slice == null) {
            succeeded(run(command(Scope.around(description, plain))), verb);
            return;
        }
        // gVisor makes no control group, so the scope itself has to stand in the slice.
        plain.addAll(1, underGvisor());
        final List<String> bounded;
        try {
            bounded =
                    Scope.required(
                            description,
                            "porelo-" + id + "-" + verb + ".scope",
                            slice,
                            plain,
                            BOUNDS,
                            own);
        } catch (IllegalStateException | IllegalArgumentException ex) {
            throw new EngineException(
                    "a container under gVisor is started only within the task's bounds, and this"
                            + " account has no systemd user manager to hold them",
                    ex);
        }
        succeeded(run(command(bounded)), verb);
    }

    @Override
    public Optional<Seen> inspect(final String id) {
        final CommandResult result =
                run(command(podman("container", "inspect", "--format=" + SEEN, id(id))));
        if (!result.successful() && missing(result, "no such container")) {
            return Optional.empty();
        }
        final Map<?, ?> read = object(succeeded(result, "container inspect"), "a container");
        if (!(read.get("State") instanceof Map<?, ?> state)) {
            throw new EngineException("podman does not say how a container is");
        }
        return Optional.of(
                new Seen(
                        text(state.get("Status")),
                        Boolean.TRUE.equals(state.get("Running")),
                        state.get("ExitCode") instanceof Number code ? code.intValue() : 0,
                        Boolean.TRUE.equals(state.get("OOMKilled")),
                        text(read.get("Created")),
                        text(state.get("StartedAt")),
                        text(state.get("FinishedAt"))));
    }

    @Override
    public void stop(final String id, final Duration grace) {
        final CommandResult result =
                run(command(podman("stop", "--time=" + grace.toSeconds(), id(id))));
        // Podman may end the program and fail at the network after it.
        if (!result.successful() && inspect(id).map(Seen::running).orElse(true)) {
            succeeded(result, "stop");
        }
    }

    @Override
    public void remove(final String id) {
        final CommandResult result =
                run(
                        command(
                                podman(
                                        "rm",
                                        "--force",
                                        "--ignore",
                                        "--volumes",
                                        "--time=" + REMOVAL_GRACE,
                                        id(id))));
        // Podman may remove the container and fail at the network after it.
        if (!result.successful()
                && !missing(result, "no such container")
                && inspect(id).isPresent()) {
            succeeded(result, "rm");
        }
    }

    @Override
    public Running logs(final String id, final LogRequest wanted) {
        final List<String> arguments = new ArrayList<>();
        arguments.add("logs");
        if (wanted.follow()) {
            arguments.add("--follow");
        }
        if (wanted.timestamps()) {
            arguments.add("--timestamps");
        }
        if (wanted.since() != null) {
            arguments.add("--since=" + wanted.since());
        }
        if (wanted.tail() >= 0) {
            arguments.add("--tail=" + wanted.tail());
        }
        arguments.add(id(id));
        return running(arguments);
    }

    @Override
    public Running exec(final String id, final List<String> command) {
        final List<String> arguments = new ArrayList<>(List.of("exec", id(id)));
        arguments.addAll(command);
        return running(arguments);
    }

    @Override
    public int run(final String id, final List<String> command) {
        final List<String> arguments = podman("exec");
        arguments.addAll(UNLOADED);
        arguments.add(id(id));
        arguments.addAll(command);
        return run(command(arguments)).exitCode();
    }

    @Override
    public Transfer transfer(final String id, final List<String> command) {
        final List<String> arguments = podman("exec", "--interactive", "--user=0");
        arguments.addAll(UNLOADED);
        // More options for tar, such as one that has it follow links.
        arguments.add("--env=TAR_OPTIONS=");
        arguments.add(id(id));
        arguments.addAll(command);
        return new Started(started(new ProcessBuilder(arguments)));
    }

    @Override
    public List<Labelled> labelled(final String task) {
        final String said =
                asked("ps", "--all", "--filter=label=" + LABEL + "=" + id(task), "--format=json");
        final List<Labelled> found = new ArrayList<>();
        for (final Object each : list(said)) {
            if (each instanceof Map<?, ?> container
                    && container.get("Labels") instanceof Map<?, ?> labels
                    && task.equals(labels.get(LABEL))) {
                found.add(
                        new Labelled(
                                id(text(container.get("Id"))), YES.equals(labels.get(HOLDER))));
            }
        }
        return List.copyOf(found);
    }

    @Override
    public Network createNetwork(final String task) {
        final String name = name(id(task));
        final String bridge = "por" + unique().substring(0, 12);
        try {
            asked(
                    "network",
                    "create",
                    "--driver=bridge",
                    "--internal",
                    "--interface-name=" + bridge,
                    "--label=" + LABEL + "=" + task,
                    name);
            final Map<?, ?> seen =
                    object(
                            asked("network", "inspect", "--format=" + NETWORK, name),
                            "a new network");
            final Network made = network(seen);
            if (!made.name().equals(name)
                    || !made.bridge().equals(bridge)
                    || !Boolean.TRUE.equals(seen.get("internal"))
                    || made.gateways().isEmpty()) {
                throw new EngineException("podman made another network than it was asked for");
            }
            return made;
        } catch (EngineException ex) {
            // One that failed half way, as at podman's time limit, may have left it all the same.
            throw undone(ex, name, () -> withoutNetwork(name));
        }
    }

    /**
     * Takes back a network that could not be made, and names it where it stays.
     *
     * @param why Why it was not made.
     * @param name The name podman knows it by.
     * @param removal Removes it.
     * @return What to throw.
     */
    static EngineException undone(
            final EngineException why, final String name, final Runnable removal) {
        try {
            removal.run();
            return why;
        } catch (EngineException ex) {
            return new EngineException(
                    why.getMessage()
                            + "; the network "
                            + name
                            + " may be left until the task ends: "
                            + ex.getMessage(),
                    why);
        }
    }

    private static Network network(final Map<?, ?> read) {
        try {
            return new Network(
                    text(read.get("id")),
                    text(read.get("name")),
                    text(read.get("network_interface")),
                    gateways(read.get("subnets")));
        } catch (IllegalArgumentException ex) {
            throw new EngineException("podman names a network that Porelo did not make", ex);
        }
    }

    private static List<String> gateways(final @Nullable Object subnets) {
        final List<String> found = new ArrayList<>();
        if (subnets instanceof List<?> all) {
            for (final Object each : all) {
                if (each instanceof Map<?, ?> subnet
                        && subnet.get("gateway") instanceof String at) {
                    found.add(at);
                }
            }
        }
        return found;
    }

    @Override
    public void guard(final Network network) {
        final String bridge = network.bridge();
        // The holder runs, so the namespace stays: a rule put before its first user goes with it.
        succeeded(load(NetworkRule.put(network)), "unshare for nft");
        // Read back, since a load that did nothing can end as one that did all.
        final CommandResult listed =
                run(command(shared("--json", "list", "table", "inet", bridge)));
        if (!listed.successful() || !NetworkRule.stands(network, listed.standardOutput())) {
            throw new EngineException(
                    "the rule that keeps a network's containers from this host does not stand, so"
                            + " none is started in it");
        }
    }

    private CommandResult load(final String rules) {
        return run(
                command(shared("-f", "-")).withBinaryInput(rules.getBytes(StandardCharsets.UTF_8)));
    }

    /** Runs nft in the namespace podman's networks share. */
    private List<String> shared(final String... arguments) {
        final Path nft;
        try {
            nft = programs.apply("nft");
        } catch (UncheckedIOException ex) {
            throw new EngineException("a build's network needs nft: " + ex.getMessage(), ex);
        }
        final List<String> all = podman("unshare", "--rootless-netns", nft.toString());
        all.addAll(List.of(arguments));
        return all;
    }

    @Override
    public String address(final String holder, final Network network) {
        final Map<?, ?> networks =
                object(
                        asked(
                                "container",
                                "inspect",
                                "--format={{json .NetworkSettings.Networks}}",
                                id(holder)),
                        "a container's networks");
        final String address =
                networks.get(network.name()) instanceof Map<?, ?> own
                        ? text(own.get("IPAddress"))
                        : "";
        if (address.isEmpty()) {
            throw new EngineException("podman names no address of a container in its network");
        }
        return address;
    }

    @Override
    public void removeNetwork(final Network network) {
        // The rule first: a network that stays is found by its label and removed again.
        withoutRule(network.bridge());
        withoutNetwork(network.name());
    }

    /**
     * Takes a rule away, or finds that it is gone. With its last user the namespace goes, and each
     * rule in it. Podman may fail at that after nft did its work, and then says nothing of nft's
     * own end, so what is there now is asked for.
     */
    private void withoutRule(final String bridge) {
        final CommandResult result = load(NetworkRule.taken(bridge));
        if (!result.successful()
                && !NetworkRule.gone(
                        bridge,
                        run(command(shared("--json", "list", "tables"))).standardOutput())) {
            succeeded(result, "unshare for nft");
        }
    }

    private void withoutNetwork(final String name) {
        final CommandResult result = run(command(podman("network", "rm", name)));
        if (!missing(result, "network not found")) {
            succeeded(result, "network rm");
        }
    }

    @Override
    public List<Network> networks(final String task) {
        final String said =
                asked("network", "ls", "--filter=label=" + LABEL + "=" + id(task), "--format=json");
        final List<Network> found = new ArrayList<>();
        for (final Object each : list(said)) {
            if (each instanceof Map<?, ?> network
                    && network.get("labels") instanceof Map<?, ?> labels
                    && task.equals(labels.get(LABEL))) {
                found.add(network(network));
            }
        }
        return List.copyOf(found);
    }

    @Override
    public String createSecret(final String task, final byte[] value) {
        final String name = name(id(task));
        final Command command =
                command(podman("secret", "create", "--label=" + LABEL + "=" + task, name, "-"))
                        .withBinaryInput(value);
        succeeded(
                without(List.of(new String(value, StandardCharsets.UTF_8)), run(command)),
                "secret create");
        return name;
    }

    @Override
    public void removeSecret(final String name) {
        asked("secret", "rm", "--ignore", name);
    }

    @Override
    public List<String> secrets(final String task) {
        id(task);
        final List<String> found = new ArrayList<>();
        for (final String each : asked("secret", "ls", "--quiet").lines().toList()) {
            final CommandResult result =
                    run(command(podman("secret", "inspect", "--format=" + SECRET, each.strip())));
            if (!result.successful() && missing(result, "no such secret")) {
                // Another program removed one of its own meanwhile.
                continue;
            }
            final Map<?, ?> secret = object(succeeded(result, "secret inspect"), "a secret");
            if (secret.get("Labels") instanceof Map<?, ?> labels
                    && task.equals(labels.get(LABEL))) {
                found.add(text(secret.get("Name")));
            }
        }
        return List.copyOf(found);
    }

    private List<String> podman(final String... arguments) {
        final List<String> all = new ArrayList<>();
        all.add(executable);
        all.addAll(List.of(arguments));
        return all;
    }

    private Command command(final List<String> arguments) {
        return new Command(arguments, null, environment, null, false)
                .withLimitInstead(limits.machines(LIMIT));
    }

    private CommandResult run(final Command command) {
        try {
            return runner.run(command);
        } catch (CommandException ex) {
            // Its own words repeat every argument, a build's command among them.
            throw new EngineException(
                    ex.timedOut() ? "podman did not answer in time" : "podman could not be run",
                    ex);
        }
    }

    private String asked(final String... arguments) {
        return succeeded(run(command(podman(arguments))), verb(arguments));
    }

    private static String verb(final String... arguments) {
        for (final String each : arguments) {
            if (!each.startsWith("-")) {
                return each;
            }
        }
        return "";
    }

    private String succeeded(final CommandResult result, final String verb) {
        if (!result.successful()) {
            throw new EngineException(
                    "podman " + verb + " failed: " + said(result.standardError()));
        }
        return result.standardOutput();
    }

    /** The end of podman's own words, without where this account's files lie. */
    private String said(final String errors) {
        String said = errors.strip().replaceAll("\\p{Cntrl}+", " ");
        for (final String name : List.of("XDG_RUNTIME_DIR", "HOME")) {
            final String path = environment.get(name);
            if (path != null && path.length() > 1) {
                said = said.replace(path, "...");
            }
        }
        return said.length() > LONGEST_SAID ? said.substring(said.length() - LONGEST_SAID) : said;
    }

    private static boolean missing(final CommandResult result, final String words) {
        return result.standardError().toLowerCase(Locale.ROOT).contains(words);
    }

    @Override
    public Way connect(final String id, final int port, final ContainerPolicy.Carrier carrier) {
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("a port lies between 1 and 65535");
        }
        final List<String> arguments = podman("exec", "--interactive");
        arguments.addAll(UNLOADED);
        arguments.addAll(
                List.of(
                        id(id),
                        CARRIER + "/" + carrier.loader(),
                        "--library-path",
                        CARRIER,
                        CARRIER + "/" + ContainerPolicy.Carrier.PROGRAM,
                        // Its notices tell when the port has ended its side.
                        "-d",
                        "-d",
                        "-t",
                        String.valueOf(HALF),
                        "-",
                        "TCP4:127.0.0.1:" + port));
        final Carried carried = new Carried(started(new ProcessBuilder(arguments)));
        Thread.ofPlatform()
                .name("porelo-containers-notices")
                .daemon(true)
                .start(carried::endWithThePort);
        return carried;
    }

    private Running running(final List<String> arguments) {
        return new Started(
                started(
                        new ProcessBuilder(podman(arguments.toArray(String[]::new)))
                                .redirectInput(new File("/dev/null"))));
    }

    private Process started(final ProcessBuilder builder) {
        builder.environment().clear();
        builder.environment().putAll(environment);
        try {
            return builder.start();
        } catch (IOException ex) {
            throw new EngineException("podman could not be run", ex);
        }
    }

    private static void ended(final OutputStream input) {
        try {
            input.close();
        } catch (IOException ex) {
            // The program has ended, and read no more.
        }
    }

    /** A podman whose output is read while it runs. */
    private record Started(Process process) implements Transfer {

        @Override
        public OutputStream input() {
            return process.getOutputStream();
        }

        @Override
        public void endInput() {
            ended(process.getOutputStream());
        }

        @Override
        public InputStream output() {
            return process.getInputStream();
        }

        @Override
        public InputStream errors() {
            return process.getErrorStream();
        }

        @Override
        public int exitCode() throws InterruptedException {
            return process.waitFor();
        }

        @Override
        public void close() {
            process.destroyForcibly();
        }
    }

    /** A podman that carries what it is sent into a container, and back. */
    private record Carried(Process process) implements Way {

        /** Socat's words for the end of its second address, which is the port. */
        private static final Pattern PORT_ENDED =
                Pattern.compile(" N socket 2 \\(fd \\d+\\) is at EOF$");

        /**
         * Ends the input once the port has ended its side. Podman passes the output's end on only
         * when the program ends, and the program waits for the input's end: a client that reads an
         * answer to its end would wait for ever.
         */
        void endWithThePort() {
            try (BufferedReader notices = process.errorReader(StandardCharsets.UTF_8)) {
                String line;
                while ((line = notices.readLine()) != null) {
                    if (PORT_ENDED.matcher(line).find()) {
                        endInput();
                    }
                }
            } catch (IOException ex) {
                // The way was closed.
            }
        }

        @Override
        public InputStream output() {
            return process.getInputStream();
        }

        @Override
        public OutputStream input() {
            return process.getOutputStream();
        }

        @Override
        public void endInput() {
            ended(process.getOutputStream());
        }

        @Override
        public void close() {
            process.destroyForcibly();
        }
    }

    /** Lets nothing but a full id become an argument. */
    private static String id(final String id) {
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("a full id is 64 digits");
        }
        return id;
    }

    private static Map<?, ?> object(final String said, final String what) {
        try {
            if (Json.parse(said) instanceof Map<?, ?> read) {
                return read;
            }
        } catch (JsonException ex) {
            throw new EngineException("podman's answer on " + what + " cannot be read", ex);
        }
        throw new EngineException("podman's answer on " + what + " cannot be read");
    }

    private static List<?> list(final String said) {
        try {
            final Object read = Json.parse(said);
            if (read instanceof List<?> list) {
                return list;
            }
        } catch (JsonException ex) {
            throw new EngineException("podman's list cannot be read", ex);
        }
        throw new EngineException("podman's list cannot be read");
    }

    private static List<String> texts(final @Nullable Object value) {
        return value instanceof List<?> list
                ? list.stream().map(String::valueOf).toList()
                : List.of();
    }

    private static String text(final @Nullable Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
