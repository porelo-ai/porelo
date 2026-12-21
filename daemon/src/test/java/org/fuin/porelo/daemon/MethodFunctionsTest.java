package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.DaemonFunctions;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.TasksContract;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Holds each method the daemon registers to the function the contract gives it, method class by
 * method class: a class serves the methods of its own function and of no other, and every method of
 * the contract is served by exactly one class.
 *
 * <p>Three methods are the exceptions, each by its name and its class: {@code SignFor}, which only
 * a task's own socket carries and {@link McpTaskSockets} alone registers, and {@code Projects} and
 * {@code Agents}, which belong to the task core and stay in {@link ProjectMethods} and {@link
 * AgentMethods}.
 */
class MethodFunctionsTest {

    /** Each method class of the daemon, with the function it serves. */
    private static final Map<String, String> FUNCTIONS = DaemonFunctions.BY_CLASS;

    /**
     * The method classes not read here: the task socket's, and those another class registers
     * through, whose methods count as that class's.
     */
    private static final Set<String> NOT_READ =
            Set.of(
                    "McpTaskSockets",
                    "SourceListMethods",
                    "SubtreeMethods",
                    "AdapterMethods",
                    "CommitSignatureMethods",
                    "McpMethods");

    /** The methods another class than their function's serves, each with that class. */
    private static final Map<String, String> EXCEPTIONS =
            Map.of(
                    "SignFor", "McpTaskSockets",
                    "Projects", "ProjectMethods",
                    "Agents", "AgentMethods");

    @TempDir Path dir;

    @Test
    void eachClassRegistersTheMethodsOfItsOwnFunctionAndEveryMethodIsRegisteredOnce() {
        final Map<String, Set<String>> registered = registered();
        final Map<String, String> registeredBy = new TreeMap<>();
        final List<String> twice = new ArrayList<>();
        registered.forEach(
                (type, methods) ->
                        methods.forEach(
                                method -> {
                                    if (registeredBy.put(method, type) != null) {
                                        twice.add(method);
                                    }
                                }));

        final List<String> wrong = new ArrayList<>();
        final Map<String, List<String>> functions = TasksContract.functions();
        functions.forEach(
                (function, methods) -> {
                    for (final String method : methods) {
                        final String by = registeredBy.remove(method);
                        final String expected = EXCEPTIONS.get(method);
                        if (expected != null) {
                            // By its class, where that is one read here; SignFor by none of them.
                            final String among = registered.containsKey(expected) ? expected : null;
                            if (!java.util.Objects.equals(by, among)) {
                                wrong.add(method + " is registered by " + by + ", not " + expected);
                            }
                            continue;
                        }
                        if (by == null) {
                            wrong.add(method + " of " + function + " is registered by no class");
                        } else if (!function.equals(FUNCTIONS.get(by))) {
                            wrong.add(
                                    method
                                            + " of "
                                            + function
                                            + " is registered by "
                                            + by
                                            + ", which serves "
                                            + FUNCTIONS.get(by));
                        }
                    }
                });

        final Set<String> read = new TreeSet<>(FUNCTIONS.keySet());
        read.removeAll(NOT_READ);
        assertThat(registered.keySet())
                .as("every class is read")
                .containsExactlyInAnyOrderElementsOf(read);
        assertThat(registered.values())
                .as("every class registers a method")
                .noneMatch(Set::isEmpty);
        assertThat(twice).as("methods registered by two classes").isEmpty();
        assertThat(registeredBy).as("methods the contract does not name").isEmpty();
        assertThat(wrong).as("methods held to another function's class").isEmpty();
    }

    @Test
    void projectsAndAgentsAreTheCoresAndRegisteredByTheirAreasClasses() {
        final Map<String, Set<String>> registered = registered();

        assertThat(TasksContract.functions().get("TaskControl")).contains("Projects", "Agents");
        assertThat(registered.get("ProjectMethods")).contains("Projects");
        assertThat(registered.get("AgentMethods")).contains("Agents");
    }

    @Test
    void signForIsRegisteredByTheTaskSocketAloneAndOnTheTaskSocketOnly() throws IOException {
        assertThat(TasksContract.functions().get("TaskCertificates")).contains("SignFor");
        assertThat(PoreloDaemon.TASK_SOCKET_ONLY).containsExactly("SignFor");

        // The person's socket registers through the same code as a task's, which adds SignFor.
        final VarlinkServer person = server("person");
        final ReadingSweep sweep = new ReadingSweep(java.time.Duration.ofMinutes(1));
        try {
            final PoreloContext context = context();
            PoreloDaemon.register(
                    person,
                    context,
                    TaskInventory.deriving(context),
                    new TaskControl(context),
                    org.fuin.porelo.app.vault.AgentSignInRuns.of(context),
                    sweep,
                    ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()),
                    Callers.PERSON);
            assertThat(own(person))
                    .as("the person's socket")
                    .doesNotContain("SignFor")
                    .isNotEmpty();
        } finally {
            sweep.close();
            person.close();
        }

        final List<String> registering = new ArrayList<>();
        try (var files = Files.list(Path.of("src/main/java/org/fuin/porelo/daemon"))) {
            for (final Path file :
                    files.filter(each -> each.toString().endsWith(".java")).sorted().toList()) {
                if (Files.readString(file).contains("TaskRequests.SIGN_FOR")) {
                    registering.add(String.valueOf(file.getFileName()));
                }
            }
        }
        assertThat(registering)
                .as("the daemon's files that register SignFor")
                .containsExactly("McpTaskSockets.java");
    }

    /** Each class's methods, each class registered alone on a server of its own. */
    private Map<String, Set<String>> registered() {
        final PoreloContext context = context();
        final TaskInventory inventory = TaskInventory.deriving(context);
        final TaskControl control = new TaskControl(context);
        final org.fuin.porelo.app.vault.AgentSignInRuns signIns =
                org.fuin.porelo.app.vault.AgentSignInRuns.of(context);
        final ReviewParts reviews =
                ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns());
        final Map<String, Consumer<VarlinkServer>> registrars = new LinkedHashMap<>();
        final ReadingSweep sweep = new ReadingSweep(java.time.Duration.ofMinutes(1));
        registrars.put(
                "TaskLifecycleMethods",
                server ->
                        TaskLifecycleMethods.register(
                                server, context, inventory, control, reviews));
        registrars.put(
                "TaskStartMethods",
                server ->
                        TaskStartMethods.register(server, context, signIns, reviews, sweep, null));
        registrars.put("TaskLogMethods", server -> TaskLogMethods.register(server, context));
        registrars.put("TaskFilesMethods", server -> TaskFilesMethods.register(server, context));
        registrars.put(
                "TaskReportsMethods", server -> TaskReportsMethods.register(server, context));
        registrars.put(
                "TaskHistoryMethods",
                server -> TaskHistoryMethods.register(server, context, sweep));
        registrars.put(
                "TaskCertificatesMethods",
                server ->
                        TaskCertificatesMethods.register(
                                server,
                                context,
                                new org.fuin.porelo.app.task.CertificateWaits(context.limits())));
        registrars.put(
                "TaskCareMethods",
                server -> TaskCareMethods.register(server, context, control, () -> {}));
        registrars.put(
                "ProjectMethods",
                server -> ProjectMethods.register(server, context, inventory, control, sweep));
        registrars.put(
                "EgressMethods",
                server -> EgressMethods.register(server, context, inventory, control));
        registrars.put(
                "VaultMethods",
                server -> VaultMethods.register(server, context, inventory, control));
        registrars.put(
                "GateMethods",
                server ->
                        GateMethods.register(
                                server,
                                context,
                                inventory,
                                control,
                                sweep,
                                org.fuin.porelo.app.gate.CommentIntake.Parts.of(context),
                                reviews));
        registrars.put(
                "AgentMethods",
                server ->
                        AgentMethods.register(
                                server,
                                context,
                                inventory,
                                control,
                                signIns,
                                new org.fuin.porelo.app.agents.KnownAgents(context)));
        registrars.put(
                "MessagingMethods",
                server -> MessagingMethods.register(server, context, inventory, control, sweep));
        registrars.put(
                "MachineMethods",
                server -> MachineMethods.register(server, context, inventory, control));
        registrars.put(
                "EventMethods",
                server -> EventMethods.register(server, context, inventory, control));
        final Map<String, Set<String>> registered = new LinkedHashMap<>();
        try {
            registrars.forEach(
                    (type, registrar) -> {
                        // A socket for each: a server binds its own at once.
                        final VarlinkServer server = server(type);
                        try {
                            registrar.accept(server);
                            registered.put(type, own(server));
                        } finally {
                            server.close();
                        }
                    });
        } finally {
            sweep.close();
        }
        return registered;
    }

    /** The methods of the daemon's interface a server registered, without the interface. */
    private static Set<String> own(final VarlinkServer server) {
        return new TreeSet<>(
                server.methodNames().stream()
                        .filter(name -> name.startsWith(PoreloDaemon.INTERFACE + "."))
                        .map(name -> name.substring(PoreloDaemon.INTERFACE.length() + 1))
                        .toList());
    }

    private VarlinkServer server(final String name) {
        return new VarlinkServer(dir.resolve(name + ".sock"), PoreloDaemon.INTERFACE);
    }

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }
}
