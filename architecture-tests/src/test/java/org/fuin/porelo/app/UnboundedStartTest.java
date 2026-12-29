package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Keeps a new start of a program without a bound of memory out of the product. Harm: one program
 * added later takes the machine's memory, and the daemon and every other task with it.
 *
 * <p>A start is bounded where the command is wrapped right where the process is built. A runner
 * that sets no bound counts as a start without one.
 */
class UnboundedStartTest {

    private static final Pattern START =
            Pattern.compile("new\\s+(?:[\\w.]+\\.)?(ProcessBuilder|ProcessCommandRunner)\\s*\\(");

    /** What wraps a command in its bound. */
    private static final Pattern BOUNDED =
            Pattern.compile(
                    "\\s*(?:[\\w.]+\\.)?(?:BoundedPrograms\\s*\\.held|BoundedCommand\\s*\\.(?:of|toHold)"
                            + "|HelperScope\\s*\\.command|Scope\\s*\\.required)\\(");

    private static final String LIST = "(?:(?:java\\.util\\.)?List\\s*\\.\\s*of\\s*\\(\\s*)?";

    /** A command made for a runner, up to its program. */
    private static final Pattern GIVEN =
            Pattern.compile(
                    "\\b(?:new\\s+(?:[\\w.]+\\.)?Command|Command\\s*\\.\\s*of)\\s*\\(\\s*" + LIST);

    /** What bounds a program whole, whatever it starts. */
    private static final Pattern WHOLE = Pattern.compile("\\.runWhole\\(\\s*$");

    private static final Pattern LITERAL = Pattern.compile("\"([^\"]*)\"");

    private static final Pattern VARIABLE = Pattern.compile("(\\w+)\\s*[,)]");

    /** The programs that BoundedPrograms bounds by name. */
    private static final Set<String> NAMED =
            Set.of("git", "ssh", "ssh-add", "ssh-keygen", "ssh-keyscan");

    private static final Pattern HELPER_SCOPE = Pattern.compile("\\bScope\\s*\\.\\s*helper\\s*\\(");

    private static final String PODMAN =
            "podman: a container would inherit the bound; the project's limits.memory holds it";

    private static final String TERMINAL = "a program at the person's own terminal";

    private static final String PASSPHRASE =
            "the person's own passphrase command, at their word and not from anybody's content";

    private static final String HOOK =
            "a container's hook: nft, nsenter and Porelo's own helpers, in the container's start";

    private static final String FEATURE =
            "runs the command the person names, for as long as it takes";

    private static final String GIT = "git or an ssh tool, which the runner finds behind its words";

    private static final String TRANSPORT =
            "a verb of a transport, run through TransportVerbs, which bounds each";

    private static final String TRANSPORT_RUN = "puts the bound before each verb of a transport";

    private static final String SYSTEM =
            "a small program of the system, which reads nobody's content";

    private static final String VERSION = "a program of the system, asked for its version or help";

    private static final String SCOPE = "runs in a required scope with a bound of memory";

    private static final String STAGED = "tar, on an agent's archive whose checksum is pinned";

    private static final String FILTER = "puts the bound before each start of the message filter";

    private static final String HOST = "sudo and the host's own program, which bounds its own";

    private static final String NO_START = "makes a command and starts none";

    /**
     * The files that hand a runner a program whose bound cannot be read from its name, each with
     * its reason.
     */
    private static final Map<String, String> HANDED =
            Map.ofEntries(
                    Map.entry(file("apps/app-agents", "app/agents/AgentStaging"), STAGED),
                    Map.entry(file("apps/app-account", "app/account/ForgeIdentity"), GIT),
                    Map.entry(file("apps/app-account", "app/account/HostKeys"), GIT),
                    Map.entry(file("apps/app-account", "app/account/KeePassXcPrograms"), TERMINAL),
                    Map.entry(file("apps/app-account", "app/account/TerminalPrograms"), TERMINAL),
                    Map.entry(file("apps/app-base", "app/base/EventLog"), SYSTEM),
                    Map.entry(file("apps/app-base", "app/base/PoreloContext"), SYSTEM),
                    Map.entry(file("apps/app-base", "app/base/PastaFloor"), VERSION),
                    Map.entry(file("apps/app-gate", "app/gate/HostPush"), GIT),
                    Map.entry(file("apps/app-gate", "app/gate/ScannerTargets"), GIT),
                    Map.entry(file("apps/app-gate", "app/gate/ScannerImportRun"), SCOPE),
                    Map.entry(file("apps/app-messaging", "app/messaging/InboundFilterRun"), FILTER),
                    Map.entry(
                            file("apps/app-messaging", "app/messaging/TransportConversations"),
                            TRANSPORT),
                    Map.entry(
                            file("apps/app-messaging", "app/messaging/TransportDescription"),
                            TRANSPORT),
                    Map.entry(
                            file("apps/app-messaging", "app/messaging/TransportFence"), TRANSPORT),
                    Map.entry(file("apps/app-messaging", "app/messaging/TransportPoll"), TRANSPORT),
                    Map.entry(file("apps/app-messaging", "app/messaging/TransportRun"), TRANSPORT),
                    Map.entry(file("apps/app-messaging", "app/messaging/TransportSend"), TRANSPORT),
                    Map.entry(
                            file("apps/app-messaging", "app/messaging/TransportVerbs"),
                            TRANSPORT_RUN),
                    Map.entry(file("apps/app-model", "app/model/HostForgeLending"), HOST),
                    Map.entry(file("apps/app-model", "app/model/MachineInstallation"), SYSTEM),
                    Map.entry(file("apps/app-project", "app/project/HostGatherFlow"), GIT),
                    Map.entry(file("apps/app-project", "app/project/HostGatherPush"), SYSTEM),
                    Map.entry(file("apps/app-account", "app/account/PinnedHostSsh"), GIT),
                    Map.entry(file("apps/app-task", "app/task/HelperMemory"), SYSTEM),
                    Map.entry(file("apps/app-task", "app/task/MachineBoot"), SYSTEM),
                    Map.entry(file("apps/app-task", "app/task/RunningClearance"), SYSTEM),
                    Map.entry(file("apps/app-task", "app/task/ReviewerPin"), GIT),
                    Map.entry(file("apps/app-task", "app/task/TaskInit"), PODMAN),
                    Map.entry(file("apps/app-task", "app/task/TerminalAttach"), TERMINAL),
                    Map.entry(file("apps/app-vault", "app/vault/EchoOff"), TERMINAL),
                    Map.entry(file("apps/app-identity", "app/identity/KeePassXcKey"), TERMINAL),
                    Map.entry(file("apps/app-identity", "app/identity/KeePassXcNeeds"), TERMINAL),
                    Map.entry(file("apps/app-identity", "app/identity/ShellSession"), TERMINAL),
                    Map.entry(file("apps/app-vault", "app/vault/HostFollow"), HOST),
                    Map.entry(file("apps/app-vault", "app/vault/HostFollowCommand"), HOST),
                    Map.entry(file("apps/app-vault", "app/vault/HostForgeTokenCommand"), HOST),
                    Map.entry(
                            file("apps/app-identity", "app/identity/IdentityProposeCommand"), GIT),
                    Map.entry(file("apps/app", "app/AccountRemoval"), SYSTEM),
                    Map.entry(file("apps/app", "app/DaemonHardening"), SYSTEM),
                    Map.entry(file("apps/app", "app/InstallablePackages"), SYSTEM),
                    Map.entry(file("apps/app", "app/SetupCommand"), SYSTEM),
                    Map.entry(file("apps/app", "app/MachineReadiness"), VERSION),
                    Map.entry(file("apps/app", "app/SystemdFloor"), VERSION),
                    Map.entry(file("containers", "containers/PodmanEngine"), PODMAN),
                    Map.entry(file("core-process", "core/process/Command"), NO_START),
                    Map.entry(file("core-process", "core/process/Exec"), NO_START),
                    Map.entry(file("core-process", "core/process/ProcessCommandRunner"), SYSTEM),
                    Map.entry(file("daemon", "daemon/AgentSocket"), SYSTEM),
                    Map.entry(file("daemon", "daemon/SelfReplacement"), SYSTEM),
                    Map.entry(file("gate", "gate/IncomingMerge"), GIT),
                    Map.entry(file("gate", "gate/PinnedRepository"), GIT),
                    Map.entry(
                            file("organization/git-tree", "organization/gittree/MacTools"), SYSTEM),
                    Map.entry(file("runtime", "runtime/GvisorContainer"), SYSTEM),
                    Map.entry(file("runtime", "runtime/Podman"), PODMAN),
                    Map.entry(file("runtime", "runtime/PodmanCommands"), PODMAN),
                    Map.entry(file("runtime", "runtime/PodmanContainers"), PODMAN),
                    Map.entry(file("runtime", "runtime/PodmanImages"), PODMAN),
                    Map.entry(file("runtime", "runtime/PodmanSettings"), PODMAN),
                    Map.entry(file("runtime", "runtime/SharedSlice"), SYSTEM),
                    Map.entry(file("shield", "shield/EgressPolicy"), HOOK),
                    Map.entry(file("shield", "shield/NftEgressEnforcement"), HOOK),
                    Map.entry(file("testing", "testing/FakeCommandRunner"), NO_START),
                    Map.entry(file("vault", "vault/CommandPassphrase"), PASSPHRASE),
                    Map.entry(file("vault", "vault/SystemdCredential"), SYSTEM));

    /** The files that may start a program without a bound, each with its reason. */
    private static final Map<String, String> LISTED =
            Map.ofEntries(
                    Map.entry(
                            file("core-process", "core/process/ProcessCommandRunner"),
                            "the runner itself; the one that sets the bounds extends it"),
                    Map.entry(
                            file("core-process", "core/process/StepJournal"),
                            "logger, which is handed one short line of Porelo's own and is ended"
                                    + " after a second"),
                    Map.entry(
                            file("gate", "gate/HeldGit"),
                            "a runner that is not used: the git it is handed to reads in bytes,"
                                    + " behind its own limit"),
                    Map.entry(file("apps/app-account", "app/account/TerminalPrograms"), TERMINAL),
                    Map.entry(file("apps/app-account", "app/account/KeePassXcPrograms"), TERMINAL),
                    Map.entry(file("vault", "vault/Asterisks"), TERMINAL),
                    Map.entry(file("apps/app-vault", "app/vault/VaultAgentCommand"), PASSPHRASE),
                    Map.entry(file("apps/app-vault", "app/vault/VaultInitCommand"), PASSPHRASE),
                    Map.entry(
                            file("apps/app-vault", "app/vault/VaultPassphraseCommand"), PASSPHRASE),
                    Map.entry(file("apps/app", "app/FeatureHoldCommand"), FEATURE),
                    Map.entry(file("apps/app", "app/FeatureTakeCommand"), FEATURE),
                    Map.entry(
                            file("apps/app", "app/ServiceConnectCommand"),
                            "asks installed transports what they are, each bounded by"
                                    + " TransportVerbs"),
                    Map.entry(
                            file("apps/app-vault", "app/vault/HostGatherRunner"),
                            "runs git, which it bounds, and sudo with the host's own program"),
                    Map.entry(
                            file("apps/app-gate", "app/gate/ScannerImportRun"),
                            "its command is wrapped in a required scope of 256 MiB before"),
                    Map.entry(
                            file("apps/app-organization", "app/organization/OrgReading"),
                            "Porelo's own command, whose gits are bounded each"),
                    Map.entry(
                            file("apps/app-task", "app/task/TaskPortCommand"),
                            "Porelo's own port forward, for as long as the person holds it"),
                    Map.entry(
                            file("apps/app-egress", "app/egress/ShieldWatchCommand"),
                            "the watcher's reader, inside the watcher's bounded scope"),
                    Map.entry(file("containers", "containers/PodmanEngine"), PODMAN),
                    Map.entry(file("hooks", "hooks/NftHook"), HOOK),
                    Map.entry(file("hooks", "hooks/ReaderHook"), HOOK),
                    Map.entry(
                            file("host", "host/HostPrograms"),
                            "the host's own program, which the host's units bound"),
                    Map.entry(file("runtime", "runtime/PodmanCommands"), PODMAN),
                    Map.entry(file("runtime", "runtime/PodmanFiles"), PODMAN),
                    Map.entry(file("runtime", "runtime/PodmanSettings"), PODMAN),
                    Map.entry(
                            file("wire-adapter", "wire/adapter/DescribeOutput"),
                            "mkfifo, which reads nobody's content, and the describe, bounded by"
                                    + " its caller"),
                    Map.entry(
                            file("wire", "wire/MacAccess"),
                            "id and ls of macOS, which has no bound"),
                    Map.entry(
                            file("wire", "wire/ProcessGroup"),
                            "kill, which reads nobody's content"));

    @Test
    void everyStartIsBoundedOrListedWithItsReason() throws IOException {
        assertThat(unbounded(RepositoryFiles.root()))
                .as("the files that start a program without a bound of memory")
                .isEqualTo(new TreeSet<>(LISTED.keySet()));
    }

    // Harm: a git inside a shell, or a transport, runs without a bound and no list says so.
    @Test
    void everyProgramHandedToARunnerIsBoundedByItsNameOrListedWithItsReason() throws IOException {
        assertThat(handed(RepositoryFiles.root()))
                .as("the files that hand a runner a program the bounds do not name")
                .isEqualTo(new TreeSet<>(HANDED.keySet()));
    }

    // Harm: on Windows a program runs without a bound, since only its running process takes one.
    @Test
    void aProgramMadeToBeHeldIsHandedOverOnceItRuns() throws IOException {
        final Path root = RepositoryFiles.root();
        final Set<String> made = new TreeSet<>();
        final Set<String> held = new TreeSet<>();
        for (final Path file : MainSources.of(root)) {
            final String code = MainSources.code(file);
            if (code.contains("BoundedCommand.toHold(")) {
                made.add(MainSources.name(root, file));
            }
            if (code.contains("BoundedCommand.held(")) {
                held.add(MainSources.name(root, file));
            }
        }

        final String process = file("builds/api", "build/api/AdapterProcess");
        assertThat(made)
                .as("the files that make a command to be held")
                .containsExactlyInAnyOrder(
                        process,
                        file("wire-adapter", "wire/adapter/Describe"),
                        file("core-process", "core/process/BoundedPrograms"));
        assertThat(held)
                .as("the files that hold the process; the describe's output starts its own")
                .containsExactlyInAnyOrder(
                        process,
                        file("wire-adapter", "wire/adapter/DescribeOutput"),
                        file("core-process", "core/process/BoundedCommandRunner"));
    }

    // Harm: every verb of a transport runs without a bound, while the list says that it has one.
    @Test
    void theOnePlaceThatRunsATransportBoundsIt() throws IOException {
        final Path verbs =
                RepositoryFiles.root()
                        .resolve(file("apps/app-messaging", "app/messaging/TransportVerbs"));

        assertThat(MainSources.code(verbs)).contains("BoundedCommand.of(BoundedCommand.ADAPTER");
    }

    @Test
    void aPlantedShellIsFoundBesideAGitAndABoundedShell(@TempDir final Path directory)
            throws IOException {
        plant(directory, "Git", "Command.of(\"git\", \"status\")");
        plant(directory, "Shell", "runner.run(Command.of(\"sh\", \"-c\", \"git status\"))");
        plant(directory, "Whole", "git.runWhole(Command.of(\"sh\", \"-c\", \"git status\"))");
        plant(directory, "Path", "runner.run(Command.of(adapter.toString(), \"poll\"))");

        assertThat(handed(directory))
                .as("the planted files that hand over a program without a bound")
                .containsExactly(file("module", "Path"), file("module", "Shell"));
    }

    private static Set<String> handed(final Path root) throws IOException {
        final Set<String> found = new TreeSet<>();
        for (final Path file : MainSources.of(root)) {
            final String code = MainSources.code(file);
            final Matcher given = GIVEN.matcher(code);
            while (given.find()) {
                if (!WHOLE.matcher(code.substring(0, given.start())).find()
                        && !NAMED.contains(program(code, given.end()))) {
                    found.add(MainSources.name(root, file));
                }
            }
        }
        return found;
    }

    /** The program a command begins with: its literal, or the one its variable is made with. */
    private static String program(final String code, final int at) {
        final Matcher literal = LITERAL.matcher(code).region(at, code.length());
        if (literal.lookingAt()) {
            return literal.group(1);
        }
        final Matcher variable = VARIABLE.matcher(code).region(at, code.length());
        if (!variable.lookingAt()) {
            return "";
        }
        final String name = "\\b" + variable.group(1) + "\\s*";
        final Matcher made =
                Pattern.compile(name + "=[^;]*?\\bList\\s*\\.\\s*of\\s*\\(\\s*\"([^\"]+)\"")
                        .matcher(code);
        if (made.find()) {
            return made.group(1);
        }
        final Matcher added =
                Pattern.compile(name + "\\.\\s*add(?:All)?\\s*\\(\\s*" + LIST + "\"([^\"]+)\"")
                        .matcher(code);
        return added.find() ? added.group(1) : "";
    }

    @Test
    void aPlantedStartWithoutABoundIsFoundBesideABoundedOne(@TempDir final Path directory)
            throws IOException {
        plant(directory, "Held", "new ProcessBuilder(BoundedPrograms.held(List.of(\"git\")))");
        plant(
                directory,
                "Mixed",
                "List.of(new ProcessBuilder(BoundedPrograms.held(a)), new ProcessBuilder(a))");
        plant(directory, "Runner", "new org.fuin.porelo.core.process.ProcessCommandRunner()");

        assertThat(unbounded(directory))
                .as("the planted files that start without a bound")
                .containsExactly(file("module", "Mixed"), file("module", "Runner"));
    }

    private static Set<String> unbounded(final Path root) throws IOException {
        final Set<String> found = new TreeSet<>();
        for (final Path file : MainSources.of(root)) {
            final String code = MainSources.code(file);
            final Matcher start = START.matcher(code);
            while (start.find()) {
                if (!BOUNDED.matcher(code).region(start.end(), code.length()).lookingAt()) {
                    found.add(MainSources.name(root, file));
                }
            }
        }
        return found;
    }

    private static void plant(final Path directory, final String name, final String start)
            throws IOException {
        final Path file = directory.resolve(file("module", name));
        Files.createDirectories(file.getParent());
        Files.writeString(file, "class " + name + " { Object start = " + start + "; }\n");
    }

    private static String file(final String module, final String name) {
        return module + MainSources.MAIN + "org/fuin/porelo/" + name + ".java";
    }

    // Harm: a helper runs without its bounds, such as a task's gate once its task is resumed.
    @Test
    void everyHelperOfATaskIsStartedThroughTheOnePlaceThatBoundsIt() throws IOException {
        final Path root = RepositoryFiles.root();

        assertThat(
                        MainSources.of(root).stream()
                                .filter(file -> HELPER_SCOPE.matcher(MainSources.code(file)).find())
                                .map(file -> MainSources.name(root, file)))
                .as("the files that ask for a helper's scope themselves")
                .containsExactly(file("core-process", "core/process/HelperScope"));
    }
}
