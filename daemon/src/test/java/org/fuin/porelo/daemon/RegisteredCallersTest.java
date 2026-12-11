package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Holds which callers each of the person's methods answers against the interface description: a
 * method marked {@code x-mcp: true} answers the owner or a task, every other one the owner alone.
 *
 * <p>A method a task's own socket carries is held the same way in {@link McpTaskSocketsTest}.
 */
class RegisteredCallersTest {

    /** {@code method Name(...)} at the start of a line. */
    private static final Pattern METHOD =
            Pattern.compile("(?m)^method\\s+([A-Za-z][A-Za-z0-9]*)\\s*\\(");

    /** A method marked as meant for agents: the marker directly above it. */
    private static final Pattern MARKED_TRUE =
            Pattern.compile("(?m)^# x-mcp: true\\nmethod\\s+([A-Za-z][A-Za-z0-9]*)\\s*\\(");

    /**
     * The methods that record the person's decision, remove what cannot be had back, or carry a
     * credential or a host's identity: the owner's alone, whatever any marker or list says.
     */
    private static final Set<String> DECISIONS =
            Set.of(
                    "Approve",
                    "Reject",
                    "DecideItem",
                    "Release",
                    "SetClearance",
                    "Clear",
                    "VaultClear",
                    "Prune",
                    "RemoveProject",
                    "Remove",
                    "RestoreBackup",
                    "DeleteBackup",
                    "CredentialDeclare",
                    "CredentialRemove",
                    "CredentialReplace",
                    "CredentialReceiver",
                    "SealCredential",
                    "ReceiveCredential",
                    "ImportableCredentials",
                    "HostIdentityKeep",
                    "HostIdentityRead",
                    "HostIdentityPublic",
                    "HostIdentities");

    /**
     * Says what is wrong with a server's registrations against a description: a method described
     * and not registered, one registered and not described, and one whose callers disagree with its
     * marker. A name in {@code exempt} is left out of the marker's comparison alone.
     *
     * @param server The server, its methods registered.
     * @param description The interface description it serves.
     * @param exempt Names whose callers its caller checks itself.
     * @return Each fault, in a sentence.
     */
    static List<String> faults(
            final VarlinkServer server, final String description, final Set<String> exempt) {
        final String prefix = PoreloDaemon.INTERFACE + ".";
        final Set<String> registered = new TreeSet<>();
        for (final String name : server.methodNames()) {
            if (name.startsWith(prefix)) {
                registered.add(name.substring(prefix.length()));
            }
        }
        final Set<String> described = names(METHOD, description);
        final Set<String> offered = names(MARKED_TRUE, description);
        final List<String> faults = new ArrayList<>();
        for (final String name : described) {
            if (!registered.contains(name)) {
                faults.add(name + " is described and not registered");
            }
        }
        for (final String name : registered) {
            if (!described.contains(name)) {
                faults.add(name + " is registered and not described");
                continue;
            }
            if (exempt.contains(name)) {
                continue;
            }
            final Allowed expected = offered.contains(name) ? Allowed.OWNER_OR_TASK : Allowed.OWNER;
            final Allowed actual = server.allowedOf(prefix + name).orElse(null);
            if (actual != expected) {
                faults.add(
                        name
                                + " is registered for "
                                + actual
                                + " where its marker says "
                                + expected);
            }
        }
        return faults;
    }

    /** Every first group of a pattern in a text. */
    static Set<String> names(final Pattern pattern, final String text) {
        final Set<String> names = new TreeSet<>();
        final Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    @Test
    void theCheckFindsAMethodWhoseCallersDisagreeWithItsMarkerOrThatIsNotDescribed(
            @TempDir final Path dir) {
        final String description =
                "interface "
                        + PoreloDaemon.INTERFACE
                        + "\n# x-mcp: true\nmethod Offered() -> ()\n"
                        + "# x-mcp: false the person's\nmethod Kept() -> ()\n"
                        + "method Unmarked() -> ()\n"
                        + "# x-mcp: true\nmethod Missing() -> ()\n";
        final VarlinkServer.Method method = (parameters, replies) -> replies.last(Map.of());
        try (VarlinkServer server =
                new VarlinkServer(dir.resolve("c.sock"), PoreloDaemon.INTERFACE)
                        .requiringAllowed()) {
            server.method("Offered", Allowed.OWNER, method)
                    .method("Kept", Allowed.OWNER_OR_TASK, method)
                    .method("Unmarked", Allowed.OWNER, method)
                    .method("Extra", Allowed.OWNER, method);

            assertThat(faults(server, description, Set.of()))
                    .containsExactlyInAnyOrder(
                            "Missing is described and not registered",
                            "Extra is registered and not described",
                            "Offered is registered for OWNER where its marker says OWNER_OR_TASK",
                            "Kept is registered for OWNER_OR_TASK where its marker says OWNER");
            assertThat(faults(server, description, Set.of("Offered", "Kept")))
                    .as("an exempt name is left out of the marker's comparison alone")
                    .containsExactlyInAnyOrder(
                            "Missing is described and not registered",
                            "Extra is registered and not described");
        }
    }

    @Test
    void everyMethodOnThePersonsSocketAnswersTheCallersItsMarkerSays(@TempDir final Path dir) {
        try (VarlinkServer server =
                PoreloDaemon.serving(context(dir), dir.resolve("porelod.sock"))) {
            final String description = PoreloDaemon.ownDescription();

            assertThat(faults(server, description, Set.of())).isEmpty();

            final Set<String> offered = names(MARKED_TRUE, description);
            final Set<String> described = names(METHOD, description);
            final Map<Allowed, Integer> counts = counts(server, described);
            assertThat(offered).isNotEmpty();
            assertThat(counts.get(Allowed.OWNER_OR_TASK))
                    .as("one registration for the owner or a task per method marked true")
                    .isEqualTo(offered.size());
            assertThat(counts.get(Allowed.OWNER))
                    .as("every other method the owner's")
                    .isEqualTo(described.size() - offered.size());
            assertThat(counts.get(Allowed.TASK)).as("none for a task alone").isZero();
        }
    }

    @Test
    void theMethodsForTheOwnerOrATaskAreThoseAProjectsMcpMethodsMayName(@TempDir final Path dir) {
        try (VarlinkServer server =
                PoreloDaemon.serving(context(dir), dir.resolve("porelod.sock"))) {
            final Set<String> forTasks = new TreeSet<>();
            final Set<String> nameable = new TreeSet<>();
            for (final String name : names(METHOD, PoreloDaemon.ownDescription())) {
                if (server.allowedOf(PoreloDaemon.INTERFACE + "." + name).orElseThrow()
                        == Allowed.OWNER_OR_TASK) {
                    forTasks.add(name);
                }
                if (TaskRightsPolicy.refusals(List.of(name)).isEmpty()) {
                    nameable.add(name);
                }
            }

            assertThat(forTasks).isNotEmpty().isEqualTo(nameable);
        }
    }

    /**
     * Returns the methods of a server registered in the form that is not handed its caller.
     *
     * @param server The server, its methods registered.
     * @return Their qualified names, sorted.
     */
    static Set<String> notHandedTheirCaller(final VarlinkServer server) {
        final Set<String> found = new TreeSet<>();
        for (final String name : server.methodNames()) {
            if (!server.takesItsCaller(name).orElseThrow()) {
                found.add(name);
            }
        }
        return found;
    }

    @Test
    void everyMethodThePersonsSocketRegistersIsHandedItsCaller(@TempDir final Path dir) {
        try (VarlinkServer server =
                PoreloDaemon.serving(context(dir), dir.resolve("porelod.sock"))) {
            assertThat(server.methodNames())
                    .as("every area registered, the task area's Start among them")
                    .contains(PoreloDaemon.INTERFACE + ".Start", PoreloDaemon.INTERFACE + ".List");
            assertThat(notHandedTheirCaller(server))
                    .as("methods registered in the form that is not handed its caller")
                    .isEmpty();

            // And none can be added: a registration in the old form is refused as it is made.
            final VarlinkServer.Method twoArguments =
                    (parameters, replies) -> replies.last(Map.of());
            assertThatThrownBy(() -> server.method("Planted", Allowed.OWNER, twoArguments))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("not handed its caller");
            assertThatThrownBy(
                            () ->
                                    server.methodEndingWithItsCaller(
                                            "Planted", Allowed.OWNER, twoArguments))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("not handed its caller");
            assertThat(server.methodNames()).noneMatch(name -> name.endsWith(".Planted"));
        }
    }

    @Test
    void thePersonsSocketRefusesARegistrationThatNamesNoCallers(@TempDir final Path dir) {
        try (VarlinkServer server =
                PoreloDaemon.serving(context(dir), dir.resolve("porelod.sock"))) {
            final VarlinkServer.Method method = (parameters, replies) -> replies.last(Map.of());

            assertThatThrownBy(() -> server.method("Unnamed", method))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("without saying which callers it answers");
            assertThatThrownBy(() -> server.methodEndingWithItsCaller("Unnamed", method))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(server.methodNames()).noneMatch(name -> name.endsWith(".Unnamed"));
        }
    }

    @Test
    void everyNameNeverOfferedIsDescribedAndTheOwnersAlone(@TempDir final Path dir) {
        try (VarlinkServer server =
                PoreloDaemon.serving(context(dir), dir.resolve("porelod.sock"))) {
            final Set<String> described = names(METHOD, PoreloDaemon.ownDescription());

            assertThat(described).containsAll(McpMethods.NEVER);
            for (final String name : McpMethods.NEVER) {
                assertThat(server.allowedOf(PoreloDaemon.INTERFACE + "." + name))
                        .as(name)
                        .contains(Allowed.OWNER);
            }
        }
    }

    @Test
    void everyMethodThatRecordsADecisionIsTheOwnersAndUnmarkedForAgents(@TempDir final Path dir) {
        try (VarlinkServer server =
                PoreloDaemon.serving(context(dir), dir.resolve("porelod.sock"))) {
            final String description = PoreloDaemon.ownDescription();

            assertThat(names(METHOD, description)).containsAll(DECISIONS);
            assertThat(names(MARKED_TRUE, description)).doesNotContainAnyElementsOf(DECISIONS);
            for (final String name : DECISIONS) {
                assertThat(server.allowedOf(PoreloDaemon.INTERFACE + "." + name))
                        .as(name)
                        .contains(Allowed.OWNER);
            }
        }
    }

    @Test
    void thePersonsDescriptionOmitsWhatATasksSocketAloneCarries(@TempDir final Path dir) {
        try (VarlinkServer server =
                PoreloDaemon.serving(context(dir), dir.resolve("porelod.sock"))) {
            assertThat(PoreloDaemon.TASK_SOCKET_ONLY).isNotEmpty();
            assertThat(names(METHOD, PoreloDaemon.description()))
                    .containsAll(PoreloDaemon.TASK_SOCKET_ONLY);
            assertThat(names(METHOD, PoreloDaemon.ownDescription()))
                    .doesNotContainAnyElementsOf(PoreloDaemon.TASK_SOCKET_ONLY);
            for (final String name : PoreloDaemon.TASK_SOCKET_ONLY) {
                assertThat(server.allowedOf(PoreloDaemon.INTERFACE + "." + name))
                        .as(name)
                        .isEmpty();
            }
        }
    }

    @Test
    void thePersonsSocketNamesItsOwnUserTheOwnerAndNeverATask(@TempDir final Path dir)
            throws Exception {
        final AtomicInteger ran = new AtomicInteger();
        final VarlinkServer.CallerMethod probe =
                (caller, parameters, replies) -> {
                    ran.incrementAndGet();
                    replies.last(Map.of("answered", true));
                };
        try (VarlinkServer server =
                PoreloDaemon.serving(
                        context(dir),
                        dir.resolve("porelod.sock"),
                        client -> new VarlinkServer.Peer(1000, 123, true))) {
            server.method("OwnersProbe", Allowed.OWNER, probe)
                    .method("TasksProbe", Allowed.TASK, probe);
            final Thread serving = Thread.ofPlatform().start(server);
            try {
                try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                    assertThat(client.call(PoreloDaemon.INTERFACE + ".OwnersProbe", Map.of()))
                            .containsEntry("answered", true);
                }
                try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                    assertThatThrownBy(
                                    () ->
                                            client.call(
                                                    PoreloDaemon.INTERFACE + ".TasksProbe",
                                                    Map.of()))
                            .as("the person's own user is never a task")
                            .isInstanceOf(VarlinkException.class);
                }
                assertThat(ran).as("only the owner's probe ran").hasValue(1);
            } finally {
                server.close();
                serving.join();
            }
        }
    }

    /** How many of the described methods each value of Allowed is registered for. */
    private static Map<Allowed, Integer> counts(
            final VarlinkServer server, final Set<String> described) {
        final Map<Allowed, Integer> counts = new java.util.EnumMap<>(Allowed.class);
        for (final Allowed allowed : Allowed.values()) {
            counts.put(allowed, 0);
        }
        for (final String name : described) {
            server.allowedOf(PoreloDaemon.INTERFACE + "." + name)
                    .ifPresent(allowed -> counts.merge(allowed, 1, Integer::sum));
        }
        return counts;
    }

    private static PoreloContext context(final Path dir) {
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
