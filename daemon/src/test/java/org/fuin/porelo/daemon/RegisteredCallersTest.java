package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.task.TaskMethodRights;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Whom each call of the daemon answers: the person alone, unless its contract says it is meant for
 * agents. A call that answered a task by mistake would hand an agent the person's own decisions.
 */
class RegisteredCallersTest {

    /**
     * The methods that record the person's decision, remove what cannot be had back, or carry a
     * credential or a host's identity: the owner's alone, whatever any marker or list says.
     */
    private static final Set<String> DECISIONS =
            Set.of(
                    "Approve",
                    "Reject",
                    "HeldItemFile",
                    "DecideItem",
                    "EditItem",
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
     * Says what is wrong with the calls served against the contract: one described and not served,
     * one served and not described, and one whose callers disagree with its marker.
     *
     * @param served Each call served, with whom it answers.
     * @param markers Each call described, with empty for one meant for agents.
     * @return Each fault, in a sentence.
     */
    static List<String> faults(
            final Map<String, Allowed> served, final Map<String, Optional<String>> markers) {
        final List<String> faults = new ArrayList<>();
        for (final String name : new TreeSet<>(markers.keySet())) {
            if (!served.containsKey(name)) {
                faults.add(name + " is described and not served");
            }
        }
        served.forEach(
                (name, actual) -> {
                    final Optional<String> marker = markers.get(name);
                    if (marker == null) {
                        faults.add(name + " is served and not described");
                        return;
                    }
                    final Allowed expected = expected(name, marker);
                    if (actual != expected) {
                        faults.add(name + " answers " + actual + ", its marker says " + expected);
                    }
                });
        return faults;
    }

    private static Allowed expected(final String name, final Optional<String> marker) {
        if (TaskMethodRights.TASK_ONLY.contains(name)) {
            // A task signs as itself and takes in what it fetched: the person has no part in it.
            return Allowed.TASK;
        }
        // Whoever holds a socket is told who answers there.
        return marker.isEmpty() || "Info".equals(name) ? Allowed.OWNER_OR_TASK : Allowed.OWNER;
    }

    /** Every contract as each socket is given it, before a task's file and rights cut it. */
    private static List<ContractRoutes> routes(final Path dir) {
        final PoreloContext context = context(dir);
        final DaemonContracts contracts = new DaemonContracts(DaemonContracts.Rules.NONE);
        try (ReadingSweep sweep = new ReadingSweep(Duration.ofMinutes(1))) {
            PoreloDaemon.register(
                    contracts,
                    context,
                    TaskInventory.deriving(context),
                    new TaskControl(context),
                    org.fuin.porelo.app.vault.AgentSignInRuns.of(context),
                    sweep,
                    ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()),
                    Callers.PERSON);
        }
        return contracts.routes();
    }

    private static Map<String, Allowed> served(final Path dir) {
        final Map<String, Allowed> served = new TreeMap<>();
        for (final ContractRoutes contract : routes(dir)) {
            contract.routes()
                    .forEach(route -> served.put(route.operation().call(), route.allowed()));
        }
        return served;
    }

    @Test
    void theCheckFindsACallWhoseCallersDisagreeWithItsMarkerOrThatIsNotDescribed() {
        assertThat(
                        faults(
                                new TreeMap<>(
                                        Map.of(
                                                "Extra", Allowed.OWNER,
                                                "Kept", Allowed.OWNER_OR_TASK,
                                                "Offered", Allowed.OWNER,
                                                "Right", Allowed.OWNER)),
                                Map.of(
                                        "Kept", Optional.of("the person's"),
                                        "Missing", Optional.empty(),
                                        "Offered", Optional.empty(),
                                        "Right", Optional.of("the person's"))))
                .containsExactly(
                        "Missing is described and not served",
                        "Extra is served and not described",
                        "Kept answers OWNER_OR_TASK, its marker says OWNER",
                        "Offered answers OWNER, its marker says OWNER_OR_TASK");
    }

    @Test
    void everyCallAnswersTheCallersItsMarkerSays(@TempDir final Path dir) {
        assertThat(faults(served(dir), DaemonDocument.markers())).isEmpty();
    }

    @Test
    void theCallsForTheOwnerOrATaskAreThoseAProjectsMcpMethodsMayName(@TempDir final Path dir) {
        final Set<String> forTasks = new TreeSet<>();
        final Set<String> nameable = new TreeSet<>();
        served(dir)
                .forEach(
                        (name, allowed) -> {
                            if (allowed == Allowed.OWNER_OR_TASK && !"Info".equals(name)) {
                                forTasks.add(name);
                            }
                            if (TaskRightsPolicy.refusals(List.of(name)).isEmpty()) {
                                nameable.add(name);
                            }
                        });

        nameable.remove("Info");
        assertThat(forTasks).isNotEmpty().isEqualTo(nameable);
    }

    @Test
    void whatIsNeverOfferedAndWhatRecordsADecisionIsTheOwnersAlone(@TempDir final Path dir) {
        final Map<String, Allowed> served = served(dir);

        for (final Set<String> names : List.of(McpMethods.NEVER, DECISIONS)) {
            assertThat(served).containsKeys(names.toArray(String[]::new));
            for (final String name : names) {
                assertThat(served.get(name)).as(name).isEqualTo(Allowed.OWNER);
                assertThat(DaemonDocument.offered(name)).as(name).isFalse();
            }
        }
    }

    @Test
    void eachCallersDocumentHasTheCallsThatAnswerItAndNoOther(@TempDir final Path dir) {
        final List<ContractRoutes> routes = routes(dir);
        final Map<String, Allowed> served = served(dir);

        for (final Caller caller : List.of(Callers.PERSON, Callers.task("porelo-uc-lead"))) {
            final Set<String> answered = new TreeSet<>();
            served.forEach(
                    (name, allowed) -> {
                        if (allowed.admits(caller)) {
                            answered.add(name);
                        }
                    });

            assertThat(described(DaemonDocument.of(routes, caller)))
                    .as("the document of " + caller)
                    .isEqualTo(answered);
        }
    }

    /** The calls a document has, without the one that reads the document itself. */
    private static Set<String> described(final byte[] document) {
        final Set<String> names = new TreeSet<>();
        final Map<?, ?> paths =
                (Map<?, ?>)
                        ((Map<?, ?>)
                                        Json.parse(
                                                new String(
                                                        document,
                                                        java.nio.charset.StandardCharsets.UTF_8)))
                                .get("paths");
        paths.keySet()
                .forEach(
                        path ->
                                names.add(
                                        String.valueOf(path)
                                                .substring(
                                                        String.valueOf(path).lastIndexOf('/')
                                                                + 1)));
        names.remove("openapi");
        return names;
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
