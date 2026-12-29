package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.app.AgentChoiceTest;
import org.fuin.porelo.app.EcosystemFixture;
import org.fuin.porelo.app.HelperStandIn;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.PlacedFixture;
import org.fuin.porelo.app.PlantedLog;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.PortStandIn;
import org.fuin.porelo.app.ProviderRecords;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.TestAgent;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.certify.OrganizationHostPin;
import org.fuin.porelo.app.certify.RemoteStart;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.AgentWake;
import org.fuin.porelo.app.messaging.HostKinds;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.messaging.MessageRecord;
import org.fuin.porelo.app.messaging.TaskGuideText;
import org.fuin.porelo.app.messaging.TransportLifecycle;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.CredentialSeams;
import org.fuin.porelo.app.model.DefaultNamed;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.app.model.ModelChoice;
import org.fuin.porelo.app.model.RepositoryAllowance;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.SecretsKnown;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.taskstate.TaskDone;
import org.fuin.porelo.app.taskstate.TaskGiven;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.app.testsupport.NoAccount;
import org.fuin.porelo.app.testsupport.SocketPaths;
import org.fuin.porelo.app.testsupport.TestSshAgent;
import org.fuin.porelo.app.vault.CredentialChoice;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/**
 * Tests for {@link TaskRunCommand}.
 *
 * <p>Everything that touches the machine goes through {@link PoreloContext}. An earlier version of
 * this test had none, so running it built images, started containers and then replaced the test
 * process with a shell.
 */
@org.junit.jupiter.api.extension.ExtendWith({OwnPorelo.class, NoPodman.class})
public class TaskRunCommandTest {

    /**
     * The container's process as the runtime answers it: a live one, since a helper enters only a
     * process that still has the start instant it was found with.
     */
    private static final String RUNNING = String.valueOf(ProcessHandle.current().pid());

    @Test
    void aLocalInstallationsHelperAndDirectoryMakeNoHost(@TempDir Path dir) throws IOException {
        final PoreloContext context = plantedHelper(context(dir, true));
        HostKinds.record(context.paths().hostDirectory(), "local");
        hostPeople = machine -> HostKinds.reading(machine, machine.paths().hostProgram());

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("a local installation starts the task: %s", err).isZero();
        assertThat(err.toString())
                .as("no host's certification rule on a local installation")
                .doesNotContain("this host starts a task only with a key of its own");
        assertThat(runner.lines())
                .as("the start reaches container creation")
                .anyMatch(line -> line.contains("podman create"));
    }

    /** Plants the host's helper in the context, as root's package installs it. */
    private static PoreloContext plantedHelper(final PoreloContext context) throws IOException {
        final Path program = context.paths().hostProgram();
        Files.createDirectories(program.getParent());
        Files.writeString(program, "#!/bin/sh\nexit 0\n");
        Files.setPosixFilePermissions(
                program, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return context;
    }

    /** A context whose installation records a host, with its helper planted, read as root's. */
    private PoreloContext recordedHost(final PoreloContext context) throws IOException {
        plantedHelper(context);
        HostKinds.record(context.paths().hostDirectory(), "host");
        hostPeople = machine -> HostKinds.reading(machine, machine.paths().hostProgram());
        return context;
    }

    /** The host's helper every start of a test is given; this machine's unless a test says. */
    private java.util.function.Function<PoreloContext, HostPerson> hostPeople = HostPerson::new;

    @Test
    void aHostRecordedInTheContextMakesTaskStartRefuseCertification(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = recordedHost(context(dir, true));
        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("a host refuses an uncertifiable task: %s", err).isEqualTo(65);
        assertThat(err.toString())
                .as("the refusal is the host's certification rule")
                .contains("this host starts a task only with a key of its own that you certify");
        assertThat(runner.lines())
                .as("a refused host start creates no container")
                .noneMatch(line -> line.contains("podman create"));
    }

    /** Makes the context a host; the fake runner answers what it is asked. */
    private PoreloContext hostInTestMode(Path dir, String switches) throws IOException {
        final PoreloContext context = recordedHost(context(dir, true));
        runner.answering("test-switches --json", switches);
        return context;
    }

    private static final String TEST_MODE = "{\"switches\":[\"start-uncertified\"]}\n";

    private static final String WARNING =
            "this host is in test mode, so the task starts WITHOUT a certificate";

    @Test
    void aHostInTestModeStartsAnUncertifiedTaskWithYesAndNoInput(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = hostInTestMode(dir, TEST_MODE);

        final int code =
                startAt(
                        context,
                        false,
                        "--attach",
                        "shell",
                        "--no-input",
                        "--yes",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("--yes answers the question: %s", err).isZero();
        assertThat(err.toString())
                .as("the warning is said on standard error")
                .contains(WARNING)
                .contains("what it passes on is vouched for by nobody");
        assertThat(runner.only(" task start shell").input())
                .as("the host is asked for an uncertified start by an empty input")
                .isEmpty();
        assertThat(runner.lines())
                .as("the switches are asked of the host before")
                .anyMatch(line -> line.endsWith("porelo-host test-switches --json"))
                .anyMatch(line -> line.contains("podman create"));
    }

    @Test
    void aHostInTestModeRefusesAnUncertifiedStartWithoutTerminalOrYes(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = hostInTestMode(dir, TEST_MODE);

        final int code =
                startAt(context, false, "--attach", "shell", "-p", projectFile(dir, MINIMAL));

        assertThat(code).as("nobody answered: %s", err).isEqualTo(65);
        assertThat(err.toString())
                .contains(WARNING)
                .contains("this host starts a task only with a key of its own that you certify");
        assertThat(runner.lines())
                .noneMatch(line -> line.contains(" task start shell"))
                .noneMatch(line -> line.contains("podman create"));
    }

    @Test
    void aHostInTestModeRefusesAnUncertifiedStartAnsweredNo(@TempDir Path dir) throws IOException {
        final PoreloContext context = hostInTestMode(dir, TEST_MODE);
        final List<String> asked = new ArrayList<>();
        uncertifiedAnswer =
                question -> {
                    asked.add(question);
                    return "n";
                };

        final int code =
                startAt(context, true, "--attach", "shell", "-p", projectFile(dir, MINIMAL));

        assertThat(code).as("answered no: %s", err).isEqualTo(65);
        assertThat(asked).containsExactly("Start the task without the check? y/N");
        assertThat(err.toString()).contains(WARNING);
        assertThat(runner.lines())
                .noneMatch(line -> line.contains(" task start shell"))
                .noneMatch(line -> line.contains("podman create"));
    }

    @Test
    void aHostInTestModeStartsAnUncertifiedTaskAnsweredYesAtATerminal(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = hostInTestMode(dir, TEST_MODE);
        uncertifiedAnswer = question -> "y";

        final int code =
                startAt(context, true, "--attach", "shell", "-p", projectFile(dir, MINIMAL));

        assertThat(code).as("answered yes: %s", err).isZero();
        assertThat(runner.only(" task start shell").input()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"switches\":[]}\n",
                "{\"switches\":[\"start-uncertified-later\"]}\n",
                "",
                "start-uncertified\n"
            })
    void aHostNotInTestModeRefusesAsTodayWhateverTheFlags(String switches, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = hostInTestMode(dir, switches);

        final int code =
                startAt(
                        context,
                        false,
                        "--attach",
                        "shell",
                        "--no-input",
                        "--yes",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("no switch, no uncertified start: %s", err).isEqualTo(65);
        assertThat(err.toString())
                .doesNotContain(WARNING)
                .contains("this host starts a task only with a key of its own that you certify");
        assertThat(runner.lines())
                .noneMatch(line -> line.contains(" task start shell"))
                .noneMatch(line -> line.contains("podman create"));
    }

    @Test
    void aHostThatDoesNotKnowTheQuestionHasNoSwitches(@TempDir Path dir) throws IOException {
        final PoreloContext context = hostInTestMode(dir, "");
        runner.failing("test-switches --json", 64, "Unmatched argument at index 0\n");

        final int code =
                startAt(
                        context,
                        false,
                        "--attach",
                        "shell",
                        "--no-input",
                        "--yes",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("%s", err).isEqualTo(65);
        assertThat(err.toString()).doesNotContain(WARNING);
    }

    @Test
    void aTaskStartsWhenItsContextHasNoHostHelperOrDirectory(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);

        assertThat(context.paths().hostProgram())
                .as("this context has no host helper")
                .doesNotExist();
        assertThat(context.paths().hostDirectory())
                .as("this context has no host configuration")
                .doesNotExist();
        assertThat(new HostPerson(context).present())
                .as("host detection depends only on this context")
                .isFalse();
        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("a machine without a host starts the task: %s", err).isZero();
        assertThat(err.toString())
                .as("the machine's installed host package cannot impose certification")
                .doesNotContain(
                        "this host starts a task only with a key of its own that you certify");
        assertThat(runner.lines())
                .as("the start reaches container creation")
                .anyMatch(line -> line.contains("podman create"));
    }

    @Test
    void aStartByAnEncodedActualNameResumesItsRecordedLogicalTask(@TempDir Path dir)
            throws Exception {
        // The actual spelling must not become a different logical owner at the reservation.
        final PoreloContext context = context(dir, true);
        final String actual = "porelo-uc_shell";
        final String id = "a".repeat(64);
        TaskIdentityFixture.record(context.paths(), actual, "uc", "shell", id);
        LegacyTaskFixture.resolverAndProxy(
                context.paths().tasks().containerState(actual),
                context.paths().tasks().taskRecord(actual));
        existing(actual + "\tExited (0)\t\t\tuc\tguarded\tuc\t\t" + id + "\tshell\n");
        runner.answering("{{.Id}}", id);
        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        actual,
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--detach");

        assertThat(code).as("resume uses the verified logical owner: %s", err).isZero();
        assertThat(runner.lines())
                .as("resume never creates a container with a rebuilt name")
                .noneMatch(line -> line.contains("podman create"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(
            value = {
                "porelo, NULL, porelo-pi, pi",
                "porelo, NULL, porelo_pi, pi",
                "uc, ucshort, porelo-ucshort_shell, shell",
                "uc, u, porelo-u_shell, shell"
            },
            nullValues = "NULL")
    void outsideACheckoutAStoppedTaskIsBroughtBackByItsContainersNameWhateverItsForm(
            String project, String projectShort, String actual, String task, @TempDir Path dir)
            throws Exception {
        // Cut out of its name, the task was another one, or the cut ran past the name's end.
        final PoreloContext context = context(dir, true);
        projectFile(
                dir,
                MINIMAL.replace(
                        "name: \"uc\"",
                        "name: \""
                                + project
                                + "\""
                                + (projectShort == null ? "" : "\n  short: " + projectShort)));
        final String id = "a".repeat(64);
        final Path state = context.paths().tasks().taskRecord(actual);
        org.fuin.porelo.wire.Sidecar.recordId(state, id);
        Files.setPosixFilePermissions(
                state, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        new org.fuin.porelo.wire.Sidecar(
                        org.fuin.porelo.wire.Sidecar.VERSION,
                        project,
                        "guarded",
                        "ruleset.nft",
                        "porelo",
                        context.paths().tasks().containerState(actual).toString(),
                        task,
                        projectShort,
                        null,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT,
                        org.fuin.porelo.wire.Sidecar.NETWORK)
                .writeTo(state.resolve("sidecar.json"));
        LegacyTaskFixture.resolverAndProxy(context.paths().tasks().containerState(actual), state);
        existing(
                actual
                        + "\tExited (0)\t\t\t"
                        + project
                        + "\tguarded\t"
                        + project
                        + "\t\t"
                        + id
                        + "\t"
                        + task
                        + "\n");
        runner.answering("{{.Id}}", id);

        final int code =
                execute(context, "task", "start", actual, "--repository", project, "--detach");

        assertThat(code).as("its own task is brought back: %s", err).isZero();
        assertThat(out.toString())
                .as("the project its identity names")
                .contains("project        " + project + " - that of the task " + actual);
        assertThat(runner.lines())
                .as("the stopped container is started, and nothing is made beside it")
                .anyMatch(
                        line ->
                                line.contains("podman start")
                                        && (line.contains(actual) || line.contains(id)))
                .noneMatch(line -> line.contains("podman create"));
    }

    @Test
    void aRebootResumeRestoresOnlyTheOldOwnersPathsAndRouteTokens(@TempDir Path dir)
            throws Exception {
        // A resume must restore the mounted old paths and tokens without borrowing a sibling's
        // scope.
        final PoreloContext context =
                context(dir, true).asking(shown -> "fixture-passphrase".toCharArray());
        final String actual = "porelo-uc-shell";
        final String sibling = "porelo-uc_other";
        final String id = "a".repeat(64);
        TaskIdentityFixture.record(context.paths(), actual, "uc", "shell", id);
        TaskIdentityFixture.record(context.paths(), sibling, "uc", "other", "b".repeat(64));
        final Path durable = context.paths().tasks().taskRecord(actual);
        final Path siblingFile = context.paths().tasks().taskRecord(sibling).resolve("sentinel");
        Files.writeString(siblingFile, "sibling's file");
        Files.writeString(durable.resolve("ruleset.nft"), "original rules");
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        List.of("unused-helper"),
                                        java.util.Map.of(),
                                        TaskHelpers.AFTER),
                                new TaskHelpers.Helper(
                                        "vault",
                                        List.of(
                                                "unused-helper",
                                                "--credential",
                                                "account",
                                                "--route",
                                                "forge=https://forge.example",
                                                "--port",
                                                "41234"),
                                        java.util.Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(durable);
        runner.answering("ps", actual + "\tExited (0)\t\t\tuc\tguarded\tuc\t\t" + id + "\n");
        runner.answering("{{.Id}}", id);
        ProviderRecords.write(
                context,
                java.util.Map.of(
                        TaskSecrets.PREFIX + actual + "/gate-token",
                                org.fuin.porelo.vault.VaultEntry.of("old-gate"),
                        TaskSecrets.PREFIX + actual + "/provider-token",
                                org.fuin.porelo.vault.VaultEntry.of("old-provider"),
                        TaskSecrets.PREFIX + actual + "/route/forge",
                                org.fuin.porelo.vault.VaultEntry.of("old-route"),
                        TaskSecrets.PREFIX + sibling + "/route/forge",
                                org.fuin.porelo.vault.VaultEntry.of("sibling-route")),
                "fixture-passphrase".toCharArray());
        try {
            context.openerAsking(false, new PrintWriter(err));
            new TaskControl(context).resume(actual);
            final Path runtime = context.paths().tasks().containerState(actual);
            assertThat(runtime.resolve("ruleset.nft"))
                    .as("the original mount's policy returns")
                    .hasContent("original rules");
            assertThat(
                            "old-provider"
                                    .equals(
                                            Files.readString(
                                                    runtime.resolve(TaskSecrets.PROVIDER_FILE))))
                    .as("the original provider token returns to its original path")
                    .isTrue();
            assertThat("old-route".equals(Files.readString(runtime.resolve("routes/forge.token"))))
                    .as("the original route token returns to its original path")
                    .isTrue();
            assertThat(context.paths().tasks().containerState(sibling))
                    .as("resume creates no sibling runtime state")
                    .doesNotExist();
            assertThat(siblingFile)
                    .as("the sibling's durable files stay untouched")
                    .hasContent("sibling's file");
        } finally {
            context.forgetTyped();
        }
    }

    @Test
    void removalRefusesAReplacementBeforeDeletingAnyOwnersFiles(@TempDir Path dir)
            throws Exception {
        // A stale identity must never delete files or secrets after a different container takes its
        // name.
        final PoreloContext context = context(dir, true);
        final String actual = "porelo-uc-shell";
        TaskIdentityFixture.record(context.paths(), actual, "uc", "shell", "a".repeat(64));
        runner.answering(
                "ps", actual + "\tExited (0)\t\t\tuc\tguarded\tuc\t\t" + "b".repeat(64) + "\n");
        final Path sentinel = context.paths().tasks().taskRecord(actual).resolve("sentinel");
        Files.writeString(sentinel, "owner's file");

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new TaskControl(context).remove(actual, false, true))
                .as("replacement ownership refuses removal")
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);
        assertThat(sentinel).as("the original owner's files remain").hasContent("owner's file");
        assertThat(runner.lines())
                .as("no container is removed on contradictory ownership")
                .noneMatch(line -> line.contains("podman rm"));
    }

    @Test
    void aClaimOfAnotherProjectRefusesALegacyOverlapBeforeTaskFiles(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir, true);
        try (var original =
                new TaskReservations(context)
                        .reserve("web", "app-x", "porelo-web-app-x", "original")) {}
        final String file = projectFile(dir, MINIMAL.replace("\"uc\"", "\"web-app\""));
        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "x",
                        "-p",
                        file,
                        "--no-gate",
                        "--attach",
                        "shell");
        assertThat(code)
                .as("a collision must not create another owner's task: %s", err)
                .isEqualTo(64);
        assertThat(context.paths().tasks().containerState("porelo-web-app-x")).doesNotExist();
        assertThat(context.paths().messaging().mailbox("porelo-web-app-x")).doesNotExist();
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman create") || line.contains("podman build"));
    }

    @Test
    void aNewStartOfARetiredNameSeesNoOldMailOrRefusedOriginals(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        final String projectName = projectFile(dir, MINIMAL);
        final var project = ProjectReader.plain().read(ProjectSource.require(context, projectName));
        final String container = TaskRunner.of(context).containerName(project, "shell");
        final TaskReservations reservations = new TaskReservations(context);
        try (final var original = reservations.reserve("uc", "shell", container, "first")) {}
        reservations.retire(container);
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        mailbox.create();
        final Path message =
                Files.writeString(mailbox.inboxCur().resolve("old-message.json"), "{}");
        final Path original =
                Files.writeString(mailbox.rejected().resolve("old-original.json"), "{}");
        new MessageRecord(mailbox).append(MessageRecord.TAKEN, "old-message.json", "old", "signed");

        final int code =
                startAt(context, true, "--attach", "shell", "--no-gate", "-p", projectName);

        assertThat(code).as("the retired task's name can start anew: %s", err).isZero();
        assertThat(mailbox.root()).as("the new task has its own mailbox").isDirectory();
        assertThat(message).as("the new task cannot read the old task's mail").doesNotExist();
        assertThat(original)
                .as("the removed task's refused originals do not reach the new task")
                .doesNotExist();
        assertThat(mailbox.record().resolve(MessageRecord.FILE))
                .as("the old conversation record is not inherited either")
                .doesNotExist();
        assertThat(runner.lines())
                .as("a successful reservation reaches container creation")
                .anyMatch(line -> line.contains("podman create"));
    }

    private static final String MINIMAL =
            """
            project:
              name: "uc"
              security_class: "guarded"
            image:
              from: "ubuntu:24.04"
            """;

    /** What the attached session exits with. A shell reports its last command's status. */
    private int execExit;

    /** Whether the attached session ends without returning, as it does when it is signalled. */
    private boolean execDies;

    private final StringWriter out = new StringWriter();

    /** Why the start of each command refused itself, in order, as a value. */
    private final List<org.fuin.porelo.app.task.StartRefusal> refusedWith = new ArrayList<>();

    private final StringWriter err = new StringWriter();

    /** What a test does to the machine before each command the start runs; nothing by default. */
    private java.util.function.Consumer<org.fuin.porelo.core.process.Command> beforeEachCommand =
            command -> {};

    /**
     * What a session started with no terminal exits with, answered ahead of the runner, whose
     * answer to the session's script would be its {@code has-session}'s; unset, the runner answers.
     */
    private @org.jspecify.annotations.Nullable Integer detachedStartExit;

    /** Each session started with no terminal, as its arguments. */
    private final List<List<String>> detachedStarts = new ArrayList<>();

    private org.fuin.porelo.core.process.CommandResult beforeEach(
            final org.fuin.porelo.core.process.Command command) {
        beforeEachCommand.accept(command);
        if (command.describe().contains("new-session -d -A")) {
            detachedStarts.add(command.arguments());
            if (detachedStartExit != null) {
                return new org.fuin.porelo.core.process.CommandResult(
                        command, detachedStartExit, "", "");
            }
        }
        return runner.run(command);
    }

    /**
     * podman gives back the id of what it created, which Porelo records as what makes it its task.
     */
    private final FakeCommandRunner runner =
            new StoppingCommandRunner()
                    .answering("{{.State.Status}}", "")
                    .answering("stty -g", "saved-settings\n")
                    .answering(" create ", "0123456789abcdef");

    private final List<List<String>> execCalls = new ArrayList<>();

    /** What a test looks at as the session is entered. */
    private Runnable entering = () -> {};

    private Path root;

    /**
     * Serves only the definition a preview needs, without running a task or reading a credential.
     */
    public static final class PreviewAgent {

        /**
         * Serves a test agent's definition over the real agent protocol.
         *
         * @param args Definition file, the limits option and its line, serve verb and socket path.
         * @throws IOException If the definition cannot be read.
         */
        public static void main(String[] args) throws IOException {
            final var definition =
                    org.fuin.porelo.agent.api.AgentDefinitionReader.read(
                            new java.io.StringReader(Files.readString(Path.of(args[0]))), args[0]);
            if ("describe".equals(args[args.length - 1])) {
                System.out.println(
                        org.fuin.porelo.contracts.base.Json.write(
                                TestAgent.of(definition).describe().asMap()));
                return;
            }
            try (var server =
                    new org.fuin.porelo.agent.api.AgentServer(
                            new TestAgent() {
                                @Override
                                public org.fuin.porelo.agent.api.AgentDefinition definition() {
                                    return definition;
                                }

                                // Says what it was told, as the command it would run; a model goes
                                // by its
                                // declared flag, as a real agent's command carries it.
                                @Override
                                public List<String> headlessCommand(
                                        final org.fuin.porelo.agent.api.RunRequest request) {
                                    final List<String> command =
                                            new ArrayList<>(
                                                    List.of(
                                                            "preview",
                                                            request.prompt(),
                                                            "subagents=" + request.subagents()));
                                    if (request.model() != null
                                            && definition.headless().modelFlag() != null) {
                                        command.add(definition.headless().modelFlag());
                                        command.add(request.model());
                                    }
                                    return command;
                                }

                                // Its end is the line "ended", as a real agent knows its own end
                                // line.
                                @Override
                                public org.fuin.porelo.agent.api.@org.jspecify.annotations.Nullable
                                        AgentEnd
                                        ended(final String line) {
                                    return "ended".equals(line)
                                            ? new org.fuin.porelo.agent.api.AgentEnd(
                                                    true, "", "agent", null)
                                            : null;
                                }

                                @Override
                                public org.fuin.porelo.agent.api.ContainerSetup containerSetup() {
                                    return context -> {
                                        if (Files.exists(Path.of(args[0] + ".setup-fails"))) {
                                            throw new org.fuin.porelo.agent.api.AgentException(
                                                    "the setup broke");
                                        }
                                        // Beside its definition rather than in a container, which a
                                        // unit
                                        // test has none of.
                                        try {
                                            Files.writeString(
                                                    Path.of(args[0] + ".told"),
                                                    String.valueOf(context.subagents()));
                                        } catch (IOException ex) {
                                            throw new java.io.UncheckedIOException(ex);
                                        }
                                        return Files.exists(Path.of(args[0] + ".places"))
                                                ? List.of(
                                                        placed("/home/agent/.preview.json"),
                                                        placed(
                                                                context.workspace()
                                                                        + "/.preview/settings.json"))
                                                : List.of();
                                    };
                                }
                            },
                            Path.of(args[args.length - 1]))) {
                System.out.println("ready " + args[args.length - 1]);
                System.out.flush();
                server.serve();
            }
        }
    }

    private static org.fuin.porelo.agent.api.ContainerFile placed(String path) {
        return new org.fuin.porelo.agent.api.ContainerFile(path, "{}", false);
    }

    private void previewAgent(PoreloContext context, String name) throws IOException {
        previewAgent(context, name, "");
    }

    private void previewAgent(PoreloContext context, String name, String declared)
            throws IOException {
        final Path agents =
                Files.createDirectories(context.paths().xdg().data().resolve("adapters"));
        final Path definition = agents.resolve(name + ".yaml");
        Files.writeString(
                definition,
                """
                name: %s
                binary: preview
                git_identity: { name: Preview, email: preview@example.com }
                headless: { prompt_flag: "-p" }
                allowed_domains: [agent.example.com]
                refused_domains: [raw.githubusercontent.com]
                provider:
                  dialect: preview
                  default: preview
                  endpoint: url
                  base_url_env: PREVIEW_BASE_URL
                """
                                .formatted(name)
                        + declared);
        final Path executable = org.fuin.porelo.testing.Adapters.file(agents, name);
        Files.writeString(
                executable,
                "#!/bin/sh\nexec "
                        + shellArgument(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString())
                        + " -Xmx256m -cp "
                        + shellArgument(System.getProperty("java.class.path"))
                        + " "
                        + shellArgument(PreviewAgent.class.getName())
                        + " "
                        + shellArgument(definition.toString())
                        + " \"$@\"\n");
        Files.setPosixFilePermissions(
                executable, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final Path providers =
                Files.createDirectories(context.paths().xdg().data().resolve("providers"));
        Files.writeString(
                providers.resolve("preview.yaml"),
                """
                name: preview
                upstream: https://provider.example.com
                dialects: { preview: "" }
                auth_header: { _default: Authorization }
                auth_prefix: { _default: "Bearer " }
                """);
    }

    private static String shellArgument(String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }

    private PoreloContext previewContext(Path dir) throws IOException {
        return previewContext(dir, false);
    }

    private PoreloContext previewContext(Path dir, boolean hooksInstalled) throws IOException {
        final PoreloContext context = context(dir, hooksInstalled);
        final XdgPaths xdg = context.paths().xdg();
        // The shorter way to the sockets, so they fit the Unix limit wherever the checkout lies.
        final XdgPaths shortSockets =
                new XdgPaths(
                        xdg.config(),
                        xdg.data(),
                        xdg.state(),
                        SocketPaths.shortest(xdg.runtime()),
                        xdg.home());
        return new PoreloContext(
                        context.runner(),
                        new PoreloPaths(shortSockets, dir.resolve("bin")),
                        context.exec(),
                        context.environment())
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
    }

    private PoreloContext refusingProviderContext(Path dir, boolean stored) throws IOException {
        final PoreloContext context =
                previewContext(dir).asking(shown -> "test-passphrase".toCharArray());
        previewAgent(context, "preview");
        Files.writeString(
                context.paths().xdg().data().resolve("providers/preview.yaml"),
                """
                token_env: { _default: PREVIEW_TOKEN }
                unbrokerable:
                  api-key: "This provider takes a sign-in; use the key provider for an API key"
                """,
                java.nio.file.StandardOpenOption.APPEND);
        hookBinaries(dir);
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
        ProviderRecords.write(
                context,
                stored
                        ? java.util.Map.of(
                                "preview",
                                new org.fuin.porelo.vault.VaultEntry("test-key", "api-key"))
                        : java.util.Map.of(),
                "test-passphrase".toCharArray());
        assertThat(context.openerAsking(false, new PrintWriter(err)))
                .as("the fixture opens its own vault without depending on the machine's keyring")
                .isPresent();
        return context;
    }

    private int unattendedStart(PoreloContext context, Path dir, String... options)
            throws IOException {
        final List<String> args =
                new ArrayList<>(
                        List.of(
                                "-p",
                                projectFile(dir, MINIMAL),
                                "--agent",
                                "preview",
                                "--prompt",
                                "do the work",
                                "--no-gate"));
        args.addAll(List.of(options));
        return startAt(context, false, args.toArray(String[]::new));
    }

    private void refusesBeforeCreatingATask(int code) {
        assertThat(code)
                .as("an unauthenticated unattended start is refused: %s", err)
                .isEqualTo(69);
        assertThat(runner.lines())
                .as("a credential refusal must leave no image or container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
        assertThat(execCalls).as("a refused start must not enter a task").isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void anExistingTaskRefusesAnotherShortSpellingWithoutChangingIt(
            boolean running, @TempDir Path dir) throws Exception {
        // An ignored immutable option must not start work under a spelling the caller did not
        // request.
        final PoreloContext context = context(dir, true);
        runner.answering(
                "ps",
                running
                        ? RUNNING_SHELL
                        : RUNNING_SHELL.replace("Up 4 minutes", "Exited (0) 4 minutes ago"));
        assertThat(startAt(context, true, "-p", projectFile(dir, MINIMAL), "--short", "x"))
                .as("an existing task cannot change its spelling: %s", err)
                .isEqualTo(64);
        assertThat(err.toString())
                .as("the remedy is a new task, since stop cannot change the spelling")
                .contains("--short", "new task")
                .doesNotContain("effect only after");
        assertThat(runner.lines())
                .as("an immutable-name refusal must not resume or recreate the task")
                .noneMatch(line -> line.contains("podman start") || line.contains("podman create"));
    }

    @Test
    void recordsBothShortSpellingsAndCreatesTheNameTheyMake(@TempDir Path dir) throws Exception {
        // A later project edit must not lose the actual name or its original spelling.
        final PoreloContext context = context(dir, true);
        final String file =
                projectFile(dir, MINIMAL.replace("name: \"uc\"", "name: \"uc\"\n  short: ws"));
        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                "shell",
                                "-p",
                                file,
                                "--attach",
                                "shell",
                                "--short",
                                "x"))
                .as("a short spelling reaches the ordinary start: %s", err)
                .isZero();
        for (Path state :
                List.of(
                        context.paths().tasks().containerState("porelo-ws_x"),
                        context.paths().tasks().taskRecord("porelo-ws_x"))) {
            final var sidecar =
                    org.fuin.porelo.wire.Sidecar.readFrom(state.resolve("sidecar.json"));
            assertThat(sidecar.task()).as("the logical owner is recorded").isEqualTo("shell");
            assertThat(sidecar.projectShort())
                    .as("the original project spelling is recorded")
                    .isEqualTo("ws");
            assertThat(sidecar.taskShort())
                    .as("the requested task spelling is recorded")
                    .isEqualTo("x");
        }
        assertThat(runner.lines())
                .as("a new task is made under its short spellings")
                .anyMatch(
                        line ->
                                line.contains("podman create")
                                        && line.contains("--name porelo-ws_x "));
    }

    @Test
    void aNewTaskOfAProjectIsMadeUnderTheProjectAndTaskJoinedByAnUnderscore(@TempDir Path dir)
            throws Exception {
        // 'porelo-web-app-x' was both web's app-x and web-app's x; the underscore is in neither.
        final PoreloContext context = context(dir, true);

        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                "-p",
                                projectFile(dir, MINIMAL),
                                "--attach",
                                "shell"))
                .as("%s", err)
                .isZero();

        assertThat(runner.lines())
                .as("the new name, and never the old one")
                .anyMatch(
                        line ->
                                line.contains("podman create")
                                        && line.contains("--name porelo-uc_shell "))
                .noneMatch(line -> line.contains("porelo-uc-shell"));
        assertThat(context.paths().tasks().taskRecord("porelo-uc_shell")).isDirectory();
    }

    @Test
    void aNewTaskOfProjectPoreloIsMadeUnderItsTaskBehindAnUnderscore(@TempDir Path dir)
            throws Exception {
        // Repository porelo-pi's task is pi; 'porelo-porelo-pi' said the project twice, and
        // 'porelo-pi' was project pi's legacy task as well.
        final PoreloContext context = context(dir, true);
        final String file = projectFile(dir, MINIMAL.replace("name: \"uc\"", "name: \"porelo\""));

        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                "pi",
                                "-p",
                                file,
                                "--repository",
                                "porelo",
                                "--attach",
                                "shell"))
                .as("%s", err)
                .isZero();

        assertThat(runner.lines())
                .anyMatch(
                        line ->
                                line.contains("podman create")
                                        && line.contains("--name porelo_pi "))
                .noneMatch(line -> line.contains("porelo-porelo-pi"));
        assertThat(context.paths().tasks().taskRecord("porelo_pi")).isDirectory();
    }

    @Test
    void aTaskMadeUnderTheOldNameIsBroughtBackUnderItAndNeverMadeAgain(@TempDir Path dir)
            throws Exception {
        // Its gate, mail, keys and workspace are all under the name it was made with.
        final PoreloContext context = context(dir, true);
        final String file = projectFile(dir, MINIMAL.replace("name: \"uc\"", "name: \"porelo\""));
        final String id = "c0ffee".repeat(10) + "abcd";
        // Listed as podman lists a task made before: no task label, its project's label.
        existing(
                "porelo-porelo-pi\tExited (0) 4 minutes ago\t1700000000\t1700000100\tporelo\tguarded"
                        + "\t\t\t"
                        + id
                        + "\n");

        // What its stop saved, as a reboot leaves it.
        new TaskHelpers(List.of())
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().taskRecord("porelo-porelo-pi")));
        runner.answering("{{.Id}}", id);

        execute(context, "task", "start", "pi", "-p", file, "--repository", "porelo", "--detach");

        assertThat(runner.lines())
                .as("the old task is brought back: %s", err)
                .anyMatch(
                        line -> line.contains("podman start") && line.contains("porelo-porelo-pi"))
                .noneMatch(line -> line.contains("podman create"));
        assertThat(context.paths().tasks().taskRecord("porelo_pi"))
                .as("nothing is made under the new name")
                .doesNotExist();
    }

    @Test
    void aDryRunNamesNoNewTaskAndClaimsNoName(@TempDir Path dir) throws Exception {
        // A preview that held the name would refuse the start it previewed.
        final PoreloContext context = context(dir, true);

        assertThat(execute(context, "task", "start", "-p", projectFile(dir, MINIMAL), "--dry-run"))
                .isZero();

        assertThat(context.paths().tasks().identity("porelo-uc_shell")).doesNotExist();
        assertThat(context.paths().tasks().identity("porelo-uc-shell")).doesNotExist();
        assertThat(runner.invocations()).as("a dry run must touch nothing").isEmpty();
    }

    @Test
    void refusesAnInvalidShortNameBeforeMakingTaskState(@TempDir Path dir) throws Exception {
        // Invalid names must not leave state for a task that can never be created.
        final PoreloContext context = context(dir, true);
        assertThat(execute(context, "task", "start", "shell", "--short", "Upper"))
                .as("a wrong short spelling is a usage refusal")
                .isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal identifies the option and rule")
                .contains("--short", "lowercase");
        assertThat(Files.exists(context.paths().tasks().containerState("porelo-uc-shell")))
                .as("the refused start makes no task")
                .isFalse();
    }

    @Test
    void refusesNowAsAnOptionItDoesNotHave(@TempDir Path dir) throws Exception {
        // An option a person can type that changes nothing is a promise the start does not keep.
        final PoreloContext context = context(dir, true);
        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                "shell",
                                "-p",
                                projectFile(dir, MINIMAL),
                                "--now",
                                "--detach"))
                .as("an option the start does not have is wrong use, 64 as on every other command")
                .isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the option as unknown to the start")
                .contains("'--now' is not an option of 'porelo task start'");
        assertThat(Files.exists(context.paths().tasks().containerState("porelo-uc-shell")))
                .as("the refused start makes no task")
                .isFalse();
    }

    @Test
    void refusesAResultFileOutsideItsBoxBeforeMakingTaskState(@TempDir Path dir) throws Exception {
        // A directory part in the name would have the host take a file from outside the box.
        final PoreloContext context = context(dir, true);
        assertThat(execute(context, "task", "start", "shell", "--result", "../idea.json"))
                .as("a name that is no single file's is a usage refusal")
                .isEqualTo(64);
        assertThat(err.toString()).as("the refusal names the option").contains("--result");
        assertThat(Files.exists(context.paths().tasks().containerState("porelo-uc-shell")))
                .as("the refused start makes no task")
                .isFalse();
        assertThat(context.paths().tasks().result("porelo-uc-shell"))
                .as("and no box")
                .doesNotExist();
    }

    @Test
    void aHostRefusesAnUncertifiableStartBeforeStartingItsBroker(@TempDir Path dir)
            throws IOException {
        // A broker started for a task that cannot be certified needlessly holds a real credential.
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");
        Files.writeString(
                context.paths().xdg().data().resolve("providers/preview.yaml"),
                "token_env: { _default: PREVIEW_TOKEN }\n",
                java.nio.file.StandardOpenOption.APPEND);
        final Path projectFile =
                PlacedFixture.place(
                        context, "uc", MINIMAL, PlacedFixture.key("alice", "ssh-ed25519 AAAA"));
        ProviderRecords.write(
                context,
                java.util.Map.of(
                        "preview", new org.fuin.porelo.vault.VaultEntry("test-key", "api-key")),
                "test-passphrase".toCharArray());
        final Path events = Files.writeString(dir.resolve("start-events"), "");
        final Path helper = Files.writeString(dir.resolve("host-person"), "");
        HostKinds.record(context.paths().hostDirectory(), "host");
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        final Path broker = dir.resolve("recording-porelo");
        Files.writeString(
                broker,
                """
                #!/bin/sh
                if [ "$1" = vault ] && [ "$2" = serve ]; then
                  echo broker >> %s
                  while [ "$#" -gt 1 ]; do
                    case "$1" in
                      --socket) : > "$2" ;;
                      --token-file) echo stand-in-token > "$2" ;;
                    esac
                    shift
                  done
                  exit 0
                fi
                exec %s "$@"
                """
                        .formatted(shellArgument(events.toString()), shellArgument(ownPorelo)));
        Files.setPosixFilePermissions(
                broker, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        System.setProperty(PoreloBinary.NAMED, broker.toString());
        final int code;
        try {
            assertThat(
                            context.asking(shown -> "test-passphrase".toCharArray())
                                    .openerAsking(false, new PrintWriter(err)))
                    .as("the fixture opens only its own vault, without an account keyring")
                    .isPresent();
            code =
                    new TaskLaunch(
                                    context,
                                    LaunchRequest.builder()
                                            .task("first")
                                            .projectFile(projectFile)
                                            .agentName("preview")
                                            .providerName(null)
                                            .credentialType(null)
                                            .tokenHours(8)
                                            .upstream(null)
                                            .noGate(false)
                                            .dryRun(false)
                                            .clearance("deny")
                                            .keep(false)
                                            .minutes(60)
                                            .repository("uc")
                                            .build(),
                                    new StartSteps(step -> {}, new PrintWriter(err)),
                                    HostKinds.reading(context, helper),
                                    null)
                            .launch(
                                    new PrintedNotices(
                                            new PrintWriter(out, true), new PrintWriter(err, true)),
                                    running -> running.cleanUp().applyAsInt(0))
                            .exitCode();
            Files.writeString(events, "refused\n", java.nio.file.StandardOpenOption.APPEND);
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
        }

        assertThat(code)
                .as("the host refuses a task with no way to certify it: %s", err)
                .isEqualTo(65);
        assertThat(Files.readAllLines(events))
                .as("certification must refuse before any broker holds the task's credential")
                .containsExactly("refused");
        assertThat(runner.lines())
                .as("the refused task must prepare no image or container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
        assertThat(context.paths().tasks().containerState("porelo-uc-first"))
                .as("the refused task must leave no runtime state or helpers")
                .doesNotExist();
        assertThat(context.paths().messaging().mailbox("porelo-uc-first"))
                .as("the refused task must leave no mailbox")
                .doesNotExist();
        // A start refused certification is finished: its claim held the vault against a clear
        // and a lockout, for a task that never existed.
        final TaskReservations reservations = new TaskReservations(context);
        assertThat(reservations.unfinishedNames())
                .as("a start that took back all it made holds no start")
                .isEmpty();
        assertThat(reservations.projects()).as("nor any project against its removal").isEmpty();
    }

    @Test
    void aTaskMountsNeitherTheDaemonsSocketNorADirectoryAboveIt(@TempDir Path dir)
            throws IOException {
        // The daemon answers a credential's length to whoever reaches its socket. In a rootless
        // container the root user is the account itself, so its peer check is not what keeps a task
        // out: not being mounted is.
        final PoreloContext context = context(dir, true);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--attach",
                        "shell");

        assertThat(code).as(out + "\n" + err).isZero();
        final String create =
                runner.lines().stream()
                        .filter(line -> line.contains("podman create"))
                        .findFirst()
                        .orElseThrow();
        final List<Path> mounted =
                java.util.regex.Pattern.compile("--volume (/[^:]+):")
                        .matcher(create)
                        .results()
                        .map(found -> Path.of(found.group(1)))
                        .toList();
        assertThat(mounted).as("the mounts this reads: %s", create).isNotEmpty();
        assertThat(mounted).noneMatch(context.paths().daemonSocket()::startsWith);
    }

    @Test
    void anOpenSshBelowTheFloorRefusesAStartBeforeAnImageOrAContainer(@TempDir Path dir)
            throws IOException {
        runner.answering("ssh -V", "", "OpenSSH_8.8p1 Ubuntu-1, OpenSSL 3.0.2\n");
        final PoreloContext context = context(dir, true);

        final int code = execute(context, "task", "start", "-p", projectFile(dir, MINIMAL));

        assertThat(code).as(out + "\n" + err).isEqualTo(69);
        assertThat(err.toString()).contains("OpenSSH 8.8p1").contains("OpenSSH 8.9 or newer");
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
        assertThat(execCalls).isEmpty();
    }

    @Test
    void anOpenSshBelowTheFloorStillGoesIntoARunningTask(@TempDir Path dir) throws IOException {
        runner.answering("ssh -V", "", "OpenSSH_8.8p1 Ubuntu-1, OpenSSL 3.0.2\n");
        final PoreloContext context = context(dir, true);
        existing(RUNNING_SHELL);

        assertThat(startAt(context, true, "-p", projectFile(dir, MINIMAL)))
                .as("said: %s", err)
                .isZero();

        assertThat(err.toString()).doesNotContain("OpenSSH 8.9");
        assertThat(execCalls).as("the session it went into").hasSize(1);
    }

    @Test
    void anOpenSshBelowTheFloorRefusesToBringAStoppedTaskBack(@TempDir Path dir)
            throws IOException {
        runner.answering("ssh -V", "", "OpenSSH_8.8p1 Ubuntu-1, OpenSSL 3.0.2\n");
        final PoreloContext context = context(dir, true);
        runner.answering("ps", RUNNING_SHELL.replace("Up 4 minutes", "Exited (0) 4 minutes ago"));

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--detach");

        assertThat(code).as(out + "\n" + err).isEqualTo(69);
        assertThat(err.toString()).contains("OpenSSH 8.8p1").contains("OpenSSH 8.9 or newer");
        assertThat(runner.lines()).noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void anOpenSshThatCannotBeReadRefusesNoStart(@TempDir Path dir) throws IOException {
        runner.answering("ssh -V", "", "Sun_SSH_1.1.5\n");
        final PoreloContext context = context(dir, true);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--attach",
                        "shell");

        assertThat(code).as(out + "\n" + err).isZero();
        assertThat(runner.lines()).anyMatch(line -> line.equals("ssh -V"));
        assertThat(runner.lines()).anyMatch(line -> line.contains("podman create"));
    }

    @Test
    void aStartRefusedBeforeItMadeAnythingLeavesNoUnfinishedStart(@TempDir Path dir)
            throws IOException {
        // A start refused for a key in its tree left its claim, and the project could not be
        // removed until a task that never existed was (VM, 2026-11-14).
        final PoreloContext context = refusingProviderContext(dir, false);
        refusesBeforeCreatingATask(unattendedStart(context, dir));

        final TaskReservations reservations = new TaskReservations(context);
        assertThat(reservations.unfinishedNames())
                .as("a refusal before anything was made holds no start")
                .isEmpty();
        assertThat(reservations.projects()).as("nor any project against its removal").isEmpty();
    }

    @Test
    void anEmptyVaultDoesNotInventAStoredKindForAnUnattendedStart(@TempDir Path dir)
            throws IOException {
        // Inventing a refused kind sends the operator to a different provider instead of signing
        // in.
        final PoreloContext context = refusingProviderContext(dir, false);
        refusesBeforeCreatingATask(unattendedStart(context, dir));
        assertThat(err.toString())
                .as("the missing credential reaches the existing availability check")
                .contains("the vault holds no credential for 'preview'")
                .doesNotContain("stored");
    }

    @Test
    void anExplicitRefusedKindIsRejectedWithoutInventingAStoredEntry(@TempDir Path dir)
            throws IOException {
        // An explicit incompatible kind must be refused before a task can start without
        // authentication.
        final PoreloContext context = refusingProviderContext(dir, false);
        refusesBeforeCreatingATask(unattendedStart(context, dir, "--credential-type", "api-key"));
        assertThat(err.toString())
                .as("the refusal identifies the requested kind and the provider's remedy")
                .contains(
                        "the 'api-key' credential asked for 'preview' cannot be used.",
                        "This provider takes a sign-in; use the key provider for an API key.")
                .doesNotContain("stored", "the vault holds no credential");
    }

    @Test
    void aStoredRefusedKindStillPreventsAnUnattendedStart(@TempDir Path dir) throws IOException {
        // A stored incompatible credential must never reach a container that cannot authenticate.
        final PoreloContext context = refusingProviderContext(dir, true);
        refusesBeforeCreatingATask(unattendedStart(context, dir));
        assertThat(err.toString())
                .as("the stored-kind refusal keeps its existing explanation")
                .contains(
                        "the 'api-key' credential stored for 'preview' cannot be used.",
                        "This provider takes a sign-in; use the key provider for an API key.")
                .doesNotContain("asked for", "the vault holds no credential");
    }

    @Test
    void anExplicitRefusedKindOverridesTheStoredSignInWithoutCallingItStored(@TempDir Path dir)
            throws IOException {
        // An incompatible override must be refused without blaming a usable stored sign-in.
        final PoreloContext context = refusingProviderContext(dir, true);
        ProviderRecords.write(
                context,
                java.util.Map.of(
                        "preview", new org.fuin.porelo.vault.VaultEntry("test-sign-in", "oauth")),
                "test-passphrase".toCharArray());

        refusesBeforeCreatingATask(unattendedStart(context, dir, "--credential-type", "api-key"));

        assertThat(err.toString())
                .as(
                        "both refusal lines describe the explicit override rather than the stored sign-in")
                .contains(
                        "the 'api-key' credential asked for 'preview' cannot be used.",
                        "This provider takes a sign-in; use the key provider for an API key.",
                        "--credential-type selects the kind for one run")
                .doesNotContain("stored");
    }

    @Test
    void aRefusedStoredKindIsCheckedAfterTheStartOpensTheVault(@TempDir Path dir)
            throws IOException {
        // Unlocking must not let an incompatible credential bypass the guard before the build.
        final List<String> prompts = new ArrayList<>();
        final PoreloContext context =
                refusingProviderContext(dir, true)
                        .asking(
                                shown -> {
                                    prompts.add(shown);
                                    return "test-passphrase".toCharArray();
                                });
        final var keyring =
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            context.vaultSession().forgetAll();
            assertThat(context.readableCredentials())
                    .as("the vault must be shut when the start begins")
                    .isEmpty();
            runner.failing(" build ", 1, "the credential guard must refuse before building");

            final int code = unattendedStart(context, dir);

            assertThat(prompts).as("the start opens the vault exactly once").hasSize(1);
            assertThat(err.toString())
                    .as("the newly readable stored kind is refused before the build")
                    .contains(
                            "the 'api-key' credential stored for 'preview' cannot be used.",
                            "This provider takes a sign-in; use the key provider for an API key.",
                            "--credential-type overrides the stored kind for one run");
            refusesBeforeCreatingATask(code);
        } finally {
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                keyring.forget();
            }
        }
    }

    /** The paths of the machine the test made last, where an existing task's record lies. */
    private @org.jspecify.annotations.Nullable PoreloPaths made;

    /**
     * Answers podman's list of tasks with rows, each an existing task that recorded the parts a
     * start naming none gets, in its durable record, as every task made by this Porelo has: a task
     * that recorded none is never brought back or gone into.
     */
    private void existing(final String rows) throws IOException {
        final PoreloPaths paths = java.util.Objects.requireNonNull(made, "a machine first");
        for (final String row : rows.split("\n")) {
            if (!row.isBlank()) {
                RunPlace.recordParts(
                        Files.createDirectories(paths.tasks().taskRecord(row.split("\t")[0])),
                        TaskParts.ownWork());
            }
        }
        runner.answering("ps", rows);
    }

    private PoreloContext context(Path dir, boolean hooksInstalled) throws IOException {
        return context(dir, hooksInstalled, name -> null);
    }

    private PoreloContext context(
            Path dir, boolean hooksInstalled, java.util.function.UnaryOperator<String> environment)
            throws IOException {
        root = dir;
        // A machine Porelo will run on. Without this the fake answers nothing to 'podman version',
        // which is indistinguishable from a podman too old to support - and every run refuses.
        runner.answering("podman version", "5.8.1");
        // No session here ever writes the marker, so the question "did the shell end" has to answer
        // yes for the teardown to run at all. Without this the fake answers every command with
        // success anyway - which happens to be the right answer here, and is pinned rather than
        // relied on.
        runner.answering("test -f", "");
        // And no window of the session lives on, or tmux would veto the end the marker says.
        runner.failing("has-session", 1, "can't find session: porelo");
        // An image built as an adapter must build it: the preview agent's binary root-owned, so
        // its start goes ahead; a test of the refusal answers otherwise.
        runner.answering(
                org.fuin.porelo.runtime.PinnedBinary.CHECKED_BY + " preview",
                "run\t/usr/local/bin/preview\n");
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
        final PoreloPaths paths = new PoreloPaths(xdg, dir.resolve("bin"));
        if (hooksInstalled) {
            Files.createDirectories(dir.resolve("bin"));
            for (final String name :
                    List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
                final Path binary = dir.resolve("bin").resolve(name);
                Files.writeString(binary, "#!/bin/sh\n");
                binary.toFile().setExecutable(true);
            }
            // Binaries alone are not an installation: podman has to be told to run them, which is
            // what 'porelo setup' writes and what a task run now insists on.
            new org.fuin.porelo.runtime.HookInstaller(
                            paths.hooksDirectory(), paths.binaryDirectory())
                    .install();
        }
        // Workspace execution succeeds unless a test supplies a specific failure; other direct
        // podman calls still see no container. The checkout script itself has real-git tests.
        final Path workspacePodman = dir.resolve("workspace-podman");
        Files.writeString(
                workspacePodman,
                "#!/bin/sh\ncase \"$*\" in *'git fetch -q --multiple porelo origin'*) exit 0 ;; esac\nexit 125\n");
        workspacePodman.toFile().setExecutable(true);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, workspacePodman.toString());
        final var git = new org.fuin.porelo.core.process.ProcessCommandRunner();
        made = paths;
        // The mirror is a real repository, so the real git answers for it, named either way: a
        // scripted one would have the signatures of its porelo.yml judged against nothing.
        final String mirrors = paths.xdg().data().resolve("mirrors") + "/";
        return new PoreloContext(
                        new org.fuin.porelo.testing.OpeningRunner(
                                git,
                                command ->
                                        org.fuin.porelo.testing.GitCalls.isGit(command)
                                                        && command.arguments().stream()
                                                                .anyMatch(
                                                                        argument ->
                                                                                argument.startsWith(
                                                                                                mirrors)
                                                                                        || argument
                                                                                                .startsWith(
                                                                                                        "--git-dir="
                                                                                                                + mirrors))
                                                ? git.run(
                                                        command.withEnvironment(
                                                                java.util.Map.of(
                                                                        "GIT_CONFIG_GLOBAL",
                                                                        "/dev/null",
                                                                        "GIT_CONFIG_NOSYSTEM",
                                                                        "1")))
                                                : beforeEach(command)),
                        paths,
                        arguments -> {
                            execCalls.add(arguments);
                            entering.run();
                            if (execDies) {
                                // Stands in for the session dying under the command. A signal
                                // cannot be
                                // sent in a unit test, but it lands on the same branch: the line
                                // recording
                                // a clean exit is never reached, so the teardown runs with the
                                // value it was
                                // armed with.
                                throw new IllegalStateException("the session died");
                            }
                            return execExit;
                        },
                        environment)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
    }

    /** The hook binaries without the descriptors: what 'apt install' leaves behind. */
    private void hookBinaries(Path dir) throws IOException {
        Files.createDirectories(dir.resolve("bin"));
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = dir.resolve("bin").resolve(name);
            Files.writeString(binary, "#!/bin/sh\n");
            binary.toFile().setExecutable(true);
        }
    }

    @Test
    void aGuardedHostTaskIsToldItsBuildsWithOnlyFailedJobLogs(@TempDir Path dir) throws Exception {
        // Missing build failures leave the task unable to repair the work the host's forge judged.
        final List<String> called = startWithBuilds(dir, "guarded", true, true, "");

        assertThat(called)
                .as("the host's builds helper must actually start for a guarded task")
                .containsSequence("task", "watch-builds", "porelo-uc_shell")
                .containsSequence("--forge", "host-forge")
                .containsSequence("--api", "https://forge.example/api/v1")
                .containsSequence("--credential", "host-builds")
                .containsSequence("--branch", "porelo/shell")
                .containsSequence("--upstream", "file://" + dir.resolve("upstream.git"))
                .containsSequence("--logs", "failure")
                .contains("--builds-only")
                .as(
                        "told its builds come from the host's file, so a missing entry names its command")
                .contains("--from-host")
                .as("bound to the run it was started for, as the runtime read it then")
                .anyMatch(word -> word.startsWith("--run=0123456789abcdef/" + RUNNING + "/"));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"true,false", "false,true", "false,false"})
    void aGuardedTaskWithoutBuildsFromItsHostStartsNoBuildsHelper(
            boolean onHost, boolean hostBuilds, @TempDir Path dir) throws Exception {
        // A file left on an ordinary machine must grant no new host-side forge access.
        assertThat(startWithBuilds(dir, "guarded", onHost, hostBuilds, ""))
                .as("both a host and its builds declaration are required")
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"guarded", "online"})
    void aHostTaskWithoutItsBuildsCredentialStillStartsAndNamesTheCommandThatStoresIt(
            String securityClass, @TempDir Path dir) throws Exception {
        // A missing host credential must not leave a useless helper or stop the task's work.
        final List<String> called =
                startWithBuilds(
                        dir,
                        securityClass,
                        true,
                        true,
                        "",
                        java.util.Map.of(
                                "other-builds",
                                new org.fuin.porelo.vault.VaultEntry(
                                        "unrelated-fixture-secret", "api-key")));

        assertThat(err.toString())
                .as(
                        "a named credential is declared by its id, not by the host's forge-token command")
                .contains("host-builds", "porelo credentials declare --id host-builds")
                .doesNotContain("porelo host forge-token");
        assertThat(called)
                .as("a missing host builds credential must start no watch-builds helper")
                .isEmpty();
        assertThat(err.toString())
                .as("the diagnostic must never reveal any credential value")
                .doesNotContain("unrelated-fixture-secret");
    }

    @Test
    void anOnlineProjectsOwnBuildsWinOverTheHosts(@TempDir Path dir) throws Exception {
        final List<String> called =
                startWithBuilds(
                        dir,
                        "online",
                        true,
                        true,
                        """
                        builds:
                          adapter: project-forge
                          address: https://forge.example/
                          credential: project-builds
                          api: https://forge.example/api
                          logs: all
                        """,
                        java.util.Map.of());

        assertThat(called)
                .as("a host must not replace the project's chosen forge or credential")
                .containsSequence("--forge", "project-forge")
                .containsSequence("--credential", "project-builds")
                .containsSequence("--api", "https://forge.example/api")
                .containsSequence("--logs", "all")
                .doesNotContain("host-forge", "host-builds", "--builds-only", "--from-host");
    }

    @Test
    void aHostTaskWithoutAGateIsNotSentForATokenItsBuildsCouldNotUse(@TempDir Path dir)
            throws Exception {
        // A task with no branch at the forge is told no builds, so making the token would not help.
        final List<String> called =
                startWithBuilds(
                        dir,
                        "guarded",
                        true,
                        true,
                        "",
                        java.util.Map.of(
                                "other-builds",
                                new org.fuin.porelo.vault.VaultEntry(
                                        "unrelated-fixture-secret", "api-key")),
                        true);

        assertThat(err.toString())
                .as("only a task the forge builds may be sent to porelo host forge-token")
                .doesNotContain("porelo host forge-token")
                .contains("the task has no upstream branch");
        assertThat(called).as("a task without a gate starts no watch-builds helper").isEmpty();
    }

    private List<String> startWithBuilds(
            Path dir, String securityClass, boolean onHost, boolean hostBuilds, String ownBuilds)
            throws Exception {
        return startWithBuilds(
                dir,
                securityClass,
                onHost,
                hostBuilds,
                ownBuilds,
                java.util.Map.of(
                        "host-builds",
                        new org.fuin.porelo.vault.VaultEntry("fixture-forge-value", "api-key")));
    }

    private List<String> startWithBuilds(
            Path dir,
            String securityClass,
            boolean onHost,
            boolean hostBuilds,
            String ownBuilds,
            java.util.Map<String, org.fuin.porelo.vault.VaultEntry> stored)
            throws Exception {
        return startWithBuilds(dir, securityClass, onHost, hostBuilds, ownBuilds, stored, false);
    }

    private List<String> startWithBuilds(
            Path dir,
            String securityClass,
            boolean onHost,
            boolean hostBuilds,
            String ownBuilds,
            java.util.Map<String, org.fuin.porelo.vault.VaultEntry> stored,
            boolean noGate)
            throws Exception {
        final PoreloContext context =
                context(dir, true).asking(shown -> "test-passphrase".toCharArray());
        // The container runs once started: the builds helper follows that run by its mark.
        runner.answering("{{.State.Pid}}", RUNNING + " 0123456789abcdef");
        final var held = new java.util.LinkedHashMap<String, org.fuin.porelo.vault.VaultEntry>();
        for (final var each : stored.entrySet()) {
            if (each.getKey().equals("host-builds")) {
                // The host's builds credential is the person's token at the forge's instance.
                final var record =
                        new org.fuin.porelo.core.credential.Credential(
                                "host-builds",
                                org.fuin.porelo.core.credential.Credential.Instance.at(
                                        "host-forge", "https://forge.example/"),
                                null,
                                NeedCredentials.PERSON,
                                null,
                                "token",
                                java.util.Map.of(),
                                java.util.Map.of(),
                                org.fuin.porelo.core.credential.Credential.Source.VAULT,
                                null,
                                null,
                                false);
                CredentialSeams.recordOnly(new CredentialDeclarations(context), record);
                held.put(record.vaultName(), CredentialSecrets.bind(record, "fixture-forge-value"));
            } else held.put(each.getKey(), each.getValue());
        }
        ProviderRecords.write(context, held, "test-passphrase".toCharArray());
        final Path upstream = dir.resolve("upstream.git");
        git(dir, "init", "-q", "--bare", "--initial-branch=main", upstream.toString());
        final Path seed = Files.createDirectory(dir.resolve("seed"));
        git(seed, "init", "-q");
        git(seed, "commit", "-q", "--allow-empty", "-m", "initial");
        git(seed, "push", "-q", upstream.toString(), "HEAD:refs/heads/main");
        final String file =
                """
                project:
                  name: uc
                  security_class: %s
                  upstream: "file://%s"
                image:
                  from: ubuntu:24.04
                """
                                .formatted(securityClass, upstream)
                        + ownBuilds;
        final Path person = dir.resolve("person");
        final Process keygen =
                new ProcessBuilder(
                                "ssh-keygen",
                                "-q",
                                "-t",
                                "ed25519",
                                "-N",
                                "",
                                "-f",
                                person.toString())
                        .start();
        assertThat(keygen.waitFor()).as("the fixture creates its own certifier's key").isZero();
        final String[] key = Files.readString(dir.resolve("person.pub")).strip().split(" ");
        final Path projectFile =
                PlacedFixture.place(
                        context, "uc", file, PlacedFixture.key("alice", key[0] + " " + key[1]));
        final Path hostFiles = Files.createDirectory(dir.resolve("hosted"));
        final OrganizationProjects projects =
                new OrganizationProjects(
                        context.paths().projects().organizationProjects(), hostFiles);
        final var document = new java.util.LinkedHashMap<String, Object>();
        document.put("project", "uc");
        document.put("revision", "host-revision");
        document.put("address", "https://forge.example/uc.git");
        document.put(
                "signing_keys",
                List.of(
                        java.util.Map.of(
                                "login", "alice",
                                "role", "member",
                                "key", key[0] + " " + key[1],
                                "valid_from", "2000-01-01",
                                "valid_until", "2999-01-01")));
        document.put("host", "build");
        if (hostBuilds) {
            document.put(
                    "builds",
                    java.util.Map.of(
                            "adapter", "host-forge",
                            "address", "https://forge.example/",
                            "credential", "host-builds",
                            "api", "https://forge.example/api/v1",
                            "logs", "all"));
        }
        Files.writeString(
                hostFiles.resolve("uc.json"), org.fuin.porelo.contracts.base.Json.write(document));
        final Path hostHelper = dir.resolve("host-person");
        if (onHost) {
            Files.writeString(hostHelper, "");
            HostKinds.record(context.paths().hostDirectory(), "host");
        }
        final Path readers =
                Files.createDirectories(context.paths().xdg().data().resolve("adapters"));
        for (final String forge : List.of("host-forge", "project-forge")) {
            final Path reader =
                    Files.writeString(
                            org.fuin.porelo.testing.Adapters.file(readers, forge),
                            "#!/bin/sh\nexit 0\n");
            reader.toFile().setExecutable(true);
        }
        final Path called = dir.resolve("builds-called");
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        final Path recorder = dir.resolve("recording-porelo");
        Files.writeString(
                recorder,
                """
                #!/bin/sh
                if [ "$1" = task ] && [ "$2" = watch-builds ]; then
                  called=%s
                  printf '%%s\\n' "$@" > "$called.staged"
                  mv -- "$called.staged" "$called"
                  exit 0
                fi
                exec %s "$@"
                """
                        .formatted(shellArgument(called.toString()), shellArgument(ownPorelo)));
        recorder.toFile().setExecutable(true);
        final Path socket = dir.resolve("person.sock");
        try (TestSshAgent agents = new TestSshAgent()) {
            agents.start(socket);
            final ProcessBuilder add = new ProcessBuilder("ssh-add", "-q", person.toString());
            add.environment().put("SSH_AUTH_SOCK", socket.toString());
            assertThat(add.start().waitFor())
                    .as("the fixture's agent holds its certifier")
                    .isZero();
            assertThat(context.openerAsking(false, new PrintWriter(err)))
                    .as("the fixture unlocks only its own vault")
                    .isPresent();
            System.setProperty(PoreloBinary.NAMED, recorder.toString());
            final java.util.concurrent.atomic.AtomicBoolean started =
                    new java.util.concurrent.atomic.AtomicBoolean();
            final LaunchRequest launchRequest =
                    LaunchRequest.builder()
                            .task("shell")
                            .projectFile(projectFile)
                            .agentName(null)
                            .providerName(null)
                            .credentialType(null)
                            .tokenHours(8)
                            .upstream(null)
                            .noGate(noGate)
                            .dryRun(false)
                            .clearance("deny")
                            .keep(true)
                            .minutes(60)
                            .repository("uc")
                            .build();
            final int code =
                    new TaskLaunch(
                                    context,
                                    launchRequest,
                                    new StartSteps(step -> {}),
                                    HostKinds.reading(context, hostHelper),
                                    socket,
                                    projects,
                                    context::agents,
                                    LaunchOptions.builder(launchRequest).centralUpToDate().build())
                            .launch(
                                    new PrintedNotices(
                                            new PrintWriter(out, true), new PrintWriter(err, true)),
                                    running -> {
                                        started.set(true);
                                        return 0;
                                    })
                            .exitCode();
            assertThat(code).as("the task must reach its helpers: %s", err).isZero();
            assertThat(started)
                    .as("missing build information must not prevent the task from starting")
                    .isTrue();
            // The launch records each helper it started before it returns; only then is the
            // helper's own record of its arguments worth waiting for.
            final boolean watching =
                    TaskHelpers.readFrom(shellState(context)).helpers().stream()
                            .anyMatch(helper -> helper.command().contains("watch-builds"));
            for (int attempt = 0; watching && attempt < 250 && !Files.exists(called); attempt++) {
                Thread.sleep(20);
            }
            return watching ? Files.readAllLines(called) : List.of();
        } finally {
            TaskLifecycle.stopHelpers(shellState(context));
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
        }
    }

    /**
     * Runs the CLI, naming the repository for a task start that did not name one itself.
     *
     * <p>Every project here is the one-repository project called {@code uc}, and starting a task
     * always names a repository - there is no default, not even then. Added by the helper rather
     * than by thirty call sites, each of which is about something else; the requirement itself is
     * measured by {@link #startingATaskWithoutNamingARepositoryIsRefused}.
     */
    /** Supplies the id and sidecar a real start left for the old abbreviated runtime rows. */
    private void recordedTasks(PoreloContext context) {
        final String rows = ((StoppingCommandRunner) runner).listedTasks();
        if (rows.isBlank()) return;
        final List<String> complete = new ArrayList<>();
        for (String row : rows.lines().toList()) {
            final String[] original = row.split("\t", -1);
            if (!org.fuin.porelo.core.project.ContainerName.isTask(original[0])) {
                complete.add(row);
                continue;
            }
            final String[] fields = java.util.Arrays.copyOf(original, Math.max(9, original.length));
            java.util.Arrays.fill(fields, original.length, fields.length, "");
            if (fields[8].isEmpty())
                fields[8] =
                        java.util.Objects.requireNonNullElse(
                                context.recordedId(fields[0]), "0123456789abcdef");
            if (!fields[4].isEmpty()
                    && !Files.exists(
                            context.paths()
                                    .tasks()
                                    .taskRecord(fields[0])
                                    .resolve("sidecar.json"))) {
                try {
                    LegacyTaskFixture.record(context, fields[0], fields[4], fields[8]);
                } catch (IOException ex) {
                    throw new java.io.UncheckedIOException(ex);
                }
            }
            if (!fields[4].isEmpty()) {
                served(context, fields[0]);
            }
            if (fields[1].startsWith("Exited")) {
                // Brought back, it has a process again.
                runner.answeringOtherwise("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
            }
            complete.add(String.join("\t", fields));
        }
        runner.answering("ps", String.join("\n", complete) + "\n");
    }

    /** Records the resolver and proxy every start gives a task, where its record names none. */
    private static void served(final PoreloContext context, final String container) {
        final Path state = context.paths().tasks().containerState(container);
        final Path durable = context.paths().tasks().taskRecord(container);
        try {
            for (final Path record : List.of(durable, state)) {
                if (Files.isDirectory(record)
                        && TaskHelpers.readFrom(record).helpers().stream()
                                .noneMatch(helper -> "egress".equals(helper.name()))) {
                    LegacyTaskFixture.resolverAndProxy(state, record);
                }
            }
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /** What a test sets on the start command before it runs; nothing by default. */
    private java.util.function.Consumer<TaskRunCommand> startSet = start -> {};

    /** What the message filter says of a given file, where a test sets it; accepts everything. */
    private GivenScreen.Filter givenFilter = (peer, text) -> java.util.Optional.empty();

    private int execute(PoreloContext context, String... args) {
        if (args.length > 1 && args[0].equals("task") && args[1].equals("start"))
            recordedTasks(context);
        final CommandLine cmd = PoreloCli.commandLine(context);
        ((TaskRunCommand)
                        cmd.getSubcommands().get("task").getSubcommands().get("start").getCommand())
                .refusingTo(refusedWith::add)
                .screeningGivenBy(givenFilter);
        ((TaskRunCommand)
                                cmd.getSubcommands()
                                        .get("task")
                                        .getSubcommands()
                                        .get("start")
                                        .getCommand())
                        .hosts =
                hostPeople;
        startSet.accept(
                (TaskRunCommand)
                        cmd.getSubcommands()
                                .get("task")
                                .getSubcommands()
                                .get("start")
                                .getCommand());
        final RunPlace checked = checkedPlace;
        if (checked != null) {
            // The forge's reading of a place is measured by the check's own tests.
            ((TaskRunCommand)
                            cmd.getSubcommands()
                                    .get("task")
                                    .getSubcommands()
                                    .get("start")
                                    .getCommand())
                    .placedBy(
                            (c,
                                    file,
                                    task,
                                    repository,
                                    asked,
                                    credentials,
                                    clearance,
                                    place,
                                    branch,
                                    recorded) -> new StartParts(asked, checked.parts(), checked));
        }
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        final List<String> all = new java.util.ArrayList<>(List.of(args));
        if (all.size() > 1
                && "task".equals(all.get(0))
                && "start".equals(all.get(1))
                && !all.contains("--repository")
                && !all.contains("-r")
                // A task that reads every repository names none.
                && !all.contains("--all-repositories")) {
            all.add("--repository");
            all.add("uc");
        }
        // Named 'shell' unless a test names it: an unnamed start takes its repository's name, which
        // is measured on its own below, and every other test here is about something else.
        if (all.size() > 1
                && "task".equals(all.get(0))
                && "start".equals(all.get(1))
                && (all.size() == 2 || all.get(2).startsWith("-"))) {
            all.add(2, "shell");
        }
        return cmd.execute(all.toArray(new String[0]));
    }

    /**
     * Runs {@code task start} on the task {@code shell} of {@code uc}, as a person at a terminal or
     * as a script, which the test says since it has no terminal.
     */
    private int startAt(PoreloContext context, boolean terminal, String... args) {
        recordedTasks(context);
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        final TaskRunCommand start =
                (TaskRunCommand)
                        cmd.getSubcommands().get("task").getSubcommands().get("start").getCommand();
        start.terminal = () -> terminal;
        start.uncertifiedAsker = uncertifiedAnswer;
        start.hosts = hostPeople;
        final List<String> all =
                new ArrayList<>(List.of("task", "start", "shell", "--repository", "uc"));
        all.addAll(List.of(args));
        return cmd.execute(all.toArray(new String[0]));
    }

    /** What the person answers about a start without a certificate on a host in test mode. */
    private Offer.Asker uncertifiedAnswer = Offer.Asker.NOBODY;

    private boolean firstStartDetected;

    /** The checkout's origin, or {@code null} for a checkout that has none. */
    private @org.jspecify.annotations.Nullable StartPlaces firstStartPlaces;

    private @org.jspecify.annotations.Nullable String firstStartOrigin =
            "https://forge.example/acme/shop.git";

    private final List<String> firstStartAsked = new ArrayList<>();

    /** What the start asked about proposing a repository's tools, and what the person answers. */
    private final List<String> proposalAsked = new ArrayList<>();

    private @org.jspecify.annotations.Nullable String proposalAnswer;

    /** What the start asked about a task already there, and what the person answers. */
    private final List<String> taskAsked = new ArrayList<>();

    private @org.jspecify.annotations.Nullable String taskAnswer;

    /** The proxy settings each lookup a first start made was given. */
    private final List<java.util.Map<String, String>> firstStartLookedUp = new ArrayList<>();

    private static final String PROXY = "http://someone:not-a-real-one@proxy.example:3128";

    @Test
    void aFirstStartAtATerminalLooksUpThroughTheShellsProxyAndNeverSaysIt(@TempDir Path dir)
            throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        final PoreloContext context =
                context(
                        dir,
                        true,
                        name ->
                                switch (name) {
                                    case "HTTPS_PROXY", "no_proxy" -> PROXY;
                                    case "PORELO_OTHER" -> "kept-out";
                                    default -> null;
                                });

        firstStartAt(context, checkout, true, "n", "--attach", "shell", "--detach");

        assertThat(firstStartLookedUp)
                .as("one lookup, with the proxy settings of the shell and nothing else")
                .containsExactly(java.util.Map.of("HTTPS_PROXY", PROXY, "no_proxy", PROXY));
        assertThat(err.toString())
                .as("the fetched line is shown whole before the question")
                .contains("RUN echo fetched-maven");
        assertThat(out.toString() + err.toString())
                .as("a proxy's address may hold a credential")
                .doesNotContain("not-a-real-one");
    }

    @Test
    void aDryRunAndAStartWithNoInputLookNothingUp(@TempDir Path dir) throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        firstStartAt(context(dir, true), checkout, true, "y", "--dry-run");
        firstStartAt(
                context(dir, true),
                checkout,
                true,
                "y",
                "--no-input",
                "--attach",
                "shell",
                "--detach");

        assertThat(firstStartDetected).as("both still say what was found").isTrue();
        assertThat(firstStartLookedUp).as("a dry run promises nothing opened").isEmpty();
        assertThat(err.toString()).doesNotContain("fetched-maven");
    }

    @Test
    void aRefusedCallerKeyIsSaidBeforeAnyQuestionAndWritesNothing(@TempDir Path dir)
            throws IOException {
        // On a first start a question about the checkout is asked first; an argument that cannot
        // be kept is refused before it, with nothing written.
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        final int code =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        true,
                        "y",
                        "--caller-key",
                        "a\nb",
                        "--attach",
                        "shell",
                        "--detach");

        assertThat(code).isEqualTo(64);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: --caller-key holds a control character, so it cannot be kept"
                                + System.lineSeparator());
        assertThat(firstStartAsked).as("nothing is asked").isEmpty();
        assertThat(checkout.resolve("porelo.yml")).as("no file written").doesNotExist();
    }

    @Test
    void aNameThatIsNoConversationsIsRefusedBeforeAnyQuestionAndWritesNothing(@TempDir Path dir)
            throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        final int code =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        true,
                        "y",
                        "--conversation",
                        "Plan 7",
                        "--attach",
                        "shell",
                        "--detach");

        assertThat(code).isEqualTo(64);
        assertThat(err.toString())
                .startsWith("porelo: --conversation: a conversation's name starts with");
        assertThat(firstStartAsked).as("nothing is asked").isEmpty();
        assertThat(checkout.resolve("porelo.yml")).as("no file written").doesNotExist();
    }

    // Harm: the option that gave a task its work, removed, is still taken and starts a task the
    // gate no longer knows how to judge.
    @Test
    void aWorkOptionIsAUsageErrorNamingTheUnknownOption(@TempDir Path dir) throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        Files.writeString(checkout.resolve("project.yml"), APPROVED);

        final int code =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        true,
                        "y",
                        "--work",
                        "X:Y",
                        "--attach",
                        "shell",
                        "--detach");

        assertThat(code).as("said: %s", err).isEqualTo(64);
        assertThat(err.toString()).contains("'--work' is not an option of");
        assertThat(firstStartAsked).as("nothing is asked").isEmpty();
        assertThat(checkout.resolve("porelo.yml")).as("no file written").doesNotExist();
    }

    // Harm: an option Porelo no longer has is taken as input, or starts a task.
    @Test
    void anUnknownItemOptionIsAUsageErrorNamingTheUnknownOption(@TempDir Path dir)
            throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        Files.writeString(checkout.resolve("project.yml"), APPROVED);

        final int code =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        true,
                        "y",
                        "--item",
                        "PROJ-7",
                        "--attach",
                        "shell",
                        "--detach");

        assertThat(code).as("said: %s", err).isEqualTo(64);
        assertThat(err.toString()).contains("'--item' is not an option of");
        assertThat(firstStartAsked).as("nothing is asked").isEmpty();
        assertThat(checkout.resolve("porelo.yml")).as("no file written").doesNotExist();
    }

    @Test
    void aRefusedReadNameIsSaidBeforeAnyQuestionAndWritesNothing(@TempDir Path dir)
            throws IOException {

        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        final int code =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        true,
                        "y",
                        "--read-landed",
                        "a b",
                        "--attach",
                        "shell",
                        "--detach");

        assertThat(code).isEqualTo(64);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: 'a b' is no task's name, so it cannot be read"
                                + System.lineSeparator());
        assertThat(firstStartAsked).as("nothing is asked").isEmpty();
        assertThat(checkout.resolve("porelo.yml")).as("no file written").doesNotExist();
    }

    @Test
    void aRefusedRightIsSaidBeforeAnyQuestionAndWritesNothing(@TempDir Path dir)
            throws IOException {

        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        final int code =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        true,
                        "y",
                        "--right",
                        "bogus",
                        "--attach",
                        "shell",
                        "--detach");

        assertThat(code).isEqualTo(64);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: --right takes "
                                + String.join(", ", org.fuin.porelo.gate.review.Right.words())
                                + ", not bogus"
                                + System.lineSeparator());
        assertThat(firstStartAsked).as("nothing is asked").isEmpty();
        assertThat(checkout.resolve("porelo.yml")).as("no file written").doesNotExist();
    }

    @Test
    void aBroughtBackRunWhoseAgentExitsWithTheCodeOfAUsageRefusalEndsAsAFailedCommand(
            @TempDir Path dir) throws IOException {
        // The agent's own 64 is no refusal of the start: it ends as a failed command, 70.
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);

        final int code =
                withPodman(
                        dir,
                        "echo \"$@\"\ncase \"$*\" in *'read the refusal'*) exit 64 ;; esac",
                        () ->
                                startAt(
                                        context,
                                        false,
                                        "-p",
                                        project,
                                        "--detach",
                                        "--prompt",
                                        "read the refusal"));

        assertThat(code).as("said: %s", err).isEqualTo(70);
        assertThat(taskLog(context)).contains("preview read the refusal");
    }

    /** Runs {@code task start} with no project named, standing in a checkout with a plugin. */
    private int firstStartAt(
            PoreloContext context, Path checkout, boolean terminal, String answer, String... args)
            throws IOException {
        recordedTasks(context);
        runner.answering("--show-toplevel", checkout.toString());
        if (firstStartOrigin == null) {
            runner.failing("get-url origin", 2, "error: No such remote 'origin'");
        } else {
            runner.answering("get-url origin", firstStartOrigin);
        }
        final Path plugin =
                org.fuin.porelo.testing.Adapters.file(
                        context.paths().adapterRoots().getFirst(), "maven");
        Files.writeString(
                plugin, "#!/bin/sh\nprintf '" + EcosystemFixture.describe("maven") + "'\n");
        plugin.toFile().setExecutable(true);
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        final TaskRunCommand start =
                (TaskRunCommand)
                        cmd.getSubcommands().get("task").getSubcommands().get("start").getCommand();
        start.terminal = () -> terminal;
        start.standing = checkout;
        if (firstStartPlaces != null) {
            start.placedBy(firstStartPlaces);
        }
        start.firstStartAsker =
                question -> {
                    firstStartAsked.add(question);
                    return answer;
                };
        start.taskAsker =
                question -> {
                    taskAsked.add(question);
                    return taskAnswer;
                };
        start.proposalAsker =
                question -> {
                    proposalAsked.add(question);
                    return proposalAnswer;
                };
        start.detector =
                new EcosystemDetector() {
                    @Override
                    public org.fuin.porelo.ecosystem.api.Detection detect(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    described,
                            final Path directory,
                            final Path home) {
                        firstStartDetected = true;
                        return new org.fuin.porelo.ecosystem.api.Detection(
                                List.of(
                                        new org.fuin.porelo.ecosystem.api.Finding(
                                                org.fuin.porelo.ecosystem.api.Finding.Part.TOOLS,
                                                "package.maven",
                                                "",
                                                "pom.xml",
                                                1,
                                                org.fuin.porelo.ecosystem.api.Finding.Origin
                                                        .CHECKOUT,
                                                false,
                                                "")),
                                List.of());
                    }

                    @Override
                    public java.util.Optional<List<org.fuin.porelo.ecosystem.api.Finding>> resolve(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    described,
                            final Path directory,
                            final Path home,
                            final List<org.fuin.porelo.ecosystem.api.Finding> detected,
                            final java.util.Map<String, String> proxies) {
                        firstStartLookedUp.add(proxies);
                        return java.util.Optional.of(
                                List.of(
                                        new org.fuin.porelo.ecosystem.api.Finding(
                                                org.fuin.porelo.ecosystem.api.Finding.Part.TOOLS,
                                                "run.maven",
                                                "RUN echo fetched-maven",
                                                "pom.xml",
                                                1,
                                                org.fuin.porelo.ecosystem.api.Finding.Origin
                                                        .CHECKOUT,
                                                false,
                                                ""),
                                        new org.fuin.porelo.ecosystem.api.Finding(
                                                org.fuin.porelo.ecosystem.api.Finding.Part.RULES,
                                                "host.repo.example.org",
                                                "yes",
                                                "pom.xml",
                                                1,
                                                org.fuin.porelo.ecosystem.api.Finding.Origin.YOURS,
                                                false,
                                                "")));
                    }
                };
        final List<String> all = new ArrayList<>(List.of("task", "start"));
        all.addAll(List.of(args));
        return cmd.execute(all.toArray(new String[0]));
    }

    @Test
    void aClonedRepositorysImageLineIsNotBuiltWithNoInputUntilAllowed(@TempDir Path dir)
            throws IOException {
        // Its lines run as root while the image is built: nobody answered, so nothing is built.
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        Files.writeString(
                checkout.resolve("porelo.yml"), "image:\n  run: \"RUN echo cloned-line\"\n");

        final int refused =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        true,
                        "y",
                        "--no-input",
                        "--attach",
                        "shell",
                        "--detach");

        assertThat(refused).isNotZero();
        assertThat(firstStartAsked).as("a file already there is no first start's").isEmpty();
        assertThat(err.toString())
                .contains("has not allowed", "+ image.run[1] = RUN echo cloned-line");
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));

        final PoreloContext context = context(dir, true);
        final Path file = new DefaultProject(context).file();
        final String hash =
                RepositoryOwnSettings.of(
                                context, file, ProjectReader.plain().read(file).repository("shop"))
                        .hash();
        assertThat(RepositoryOwnSettings.allowIfUnchanged(context, "shop", hash)).isTrue();
        err.getBuffer().setLength(0);

        assertThat(
                        firstStartAt(
                                context,
                                checkout,
                                true,
                                "y",
                                "--no-input",
                                "--attach",
                                "shell",
                                "--detach"))
                .as("allowed, it starts unasked: %s", err)
                .isZero();
        assertThat(err.toString()).doesNotContain("has not allowed");
    }

    @Test
    void aDryRunInDefaultNamesEachLineNotAllowedOnce(@TempDir Path dir) throws IOException {
        // The checkout's settings are said once, the image among them: no second list for it.
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        Files.writeString(
                checkout.resolve("porelo.yml"), "image:\n  run: \"RUN echo cloned-line\"\n");

        final int code =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        true,
                        "y",
                        "--no-input",
                        "--dry-run",
                        "--attach",
                        "shell",
                        "--detach");

        assertThat(code).as("%s%s", out, err).isZero();
        assertThat(out.toString().lines().filter(line -> line.contains("RUN echo cloned-line")))
                .as("%s", out)
                .hasSize(1);
        assertThat(out.toString())
                .contains("not allowed on this machine yet")
                .doesNotContain("image settings not allowed");
    }

    @Test
    void aNoAtTheFirstStartBuildsNoLineOfThePersonsOwnFile(@TempDir Path dir) throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        Files.writeString(
                checkout.resolve(".porelo.yml"), "image:\n  run: \"RUN echo own-line\"\n");

        final int code =
                firstStartAt(
                        context(dir, true), checkout, true, "n", "--attach", "shell", "--detach");

        assertThat(firstStartAsked).hasSize(1);
        assertThat(checkout.resolve("porelo.yml")).doesNotExist();
        assertThat(code).as("the start is refused: %s", out).isNotZero();
        assertThat(err.toString()).contains("+ image.run[1] = RUN echo own-line");
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @Test
    void aYesAtTheFirstStartStartsFromTheFileItWrote(@TempDir Path dir) throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");

        assertThat(firstStartAsked).hasSize(1);
        assertThat(checkout.resolve("porelo.yml")).exists();
        assertThat(checkout.resolve("project.yml")).doesNotExist();
        assertThat(Files.readString(checkout.resolve("porelo.yml"))).contains("repo.example.org");
        assertThat(err.toString()).doesNotContain("has not allowed", "Allow it for");
        assertThat(out.toString())
                .as("the launch passed the settings check without another question")
                .contains("base image", "egress.domains[repo.example.org]");
        assertThat(out.toString()).contains("project        'default'");
        assertThat(out.toString()).contains("task           shop");
        assertThat(String.join("\n", runner.lines())).contains("porelo-default_shop");
    }

    @Test
    void aSecondStartWithNoNameAndNoTerminalStartsNothingAndNamesTheWayIn(@TempDir Path dir)
            throws IOException {

        // Each start with no name in a checkout with its own project file and no origin made one
        // more task, 'shop-2', 'shop-3', unasked; with nobody to ask, nothing starts at all.
        firstStartOrigin = null;
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");
        out.getBuffer().setLength(0);
        runner.answering("ps", SHOP_TASK);

        final int code =
                firstStartAt(
                        context(dir, true), checkout, false, "y", "--attach", "shell", "--detach");

        assertThat(code).as("try again, by name").isEqualTo(75);
        assertThat(err.toString())
                .as("the stopped task and how to start it again")
                .contains("nothing started", "  porelo task start shop\n");
        assertThat(out.toString()).as("no task named, none made").doesNotContain("task     ");
    }

    @Test
    void aSecondStartWithNoNameAtATerminalAsksAndNMakesANewTask(@TempDir Path dir)
            throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");
        out.getBuffer().setLength(0);
        runner.answering("ps", SHOP_TASK);

        taskAnswer = "n";
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");

        assertThat(taskAsked)
                .as("asked whether to go into the task there")
                .singleElement()
                .asString()
                .isEqualTo("shop is stopped. Start it again? [Y/n]")
                .as("the task's own name, not its container's")
                .doesNotContain("porelo-");
        assertThat(out.toString()).as("n makes a new one").contains("task           shop-2");
    }

    @Test
    void aStartWithNoNameSaysWhichNameIsHeldWhenItTakesTheNextOne(@TempDir Path dir)
            throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");
        assertThat(out.toString())
                .as("a free name says nothing of a held one")
                .contains("task           shop")
                .doesNotContain("is held by");
        out.getBuffer().setLength(0);
        runner.answering("ps", SHOP_TASK);

        taskAnswer = "n";
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");

        final String said = out.toString();
        final String line = "name shop is held by the task shop; this task is shop-2";
        assertThat(said).as("the line a person reads").contains(line + "\n");
        assertThat(said.indexOf(line))
                .as("before the task line")
                .isLessThan(said.indexOf("task           shop-2"));
    }

    @Test
    void aStartThatNamesItsTaskSaysNothingOfAHeldName(@TempDir Path dir) throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");
        out.getBuffer().setLength(0);
        runner.answering("ps", SHOP_TASK);

        firstStartAt(
                context(dir, true), checkout, true, "y", "shop", "--attach", "shell", "--detach");

        assertThat(out.toString())
                .as("the name was given, none was taken")
                .doesNotContain("is held by");
    }

    @Test
    void aCertifiedAheadStartWithANameOrWithoutACallerKeyIsRefusedBeforeAnyQuestion(
            @TempDir Path dir) throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        final int named =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        true,
                        "y",
                        "--certified-ahead",
                        "nightly",
                        "--caller-key",
                        "k",
                        "shop",
                        "--detach");
        final String namedSaid = err.toString();
        err.getBuffer().setLength(0);
        final int keyless =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        true,
                        "y",
                        "--certified-ahead",
                        "nightly",
                        "--detach");

        assertThat(named).isEqualTo(64);
        assertThat(namedSaid).contains("--certified-ahead:").contains("takes no task name");
        assertThat(keyless).isEqualTo(64);
        assertThat(err.toString()).contains("--certified-ahead:").contains("needs a caller key");
        assertThat(firstStartAsked).as("nothing is asked").isEmpty();
    }

    @Test
    void aCertifiedAheadStartWithNoNameInACheckoutHoldingATaskCreatesANewOneAndAsksNothing(
            @TempDir Path dir) throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");
        out.getBuffer().setLength(0);
        err.getBuffer().setLength(0);
        runner.answering("ps", SHOP_TASK);
        taskAnswer = "y";

        final int code =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        true,
                        "y",
                        "--certified-ahead",
                        "nightly",
                        "--caller-key",
                        "k",
                        "--detach");

        assertThat(taskAsked).as("the checkout's task is not offered").isEmpty();
        assertThat(out.toString())
                .doesNotContain("the one started from this checkout")
                .doesNotContain("named after its repository");
        assertThat(code).as("the stock holds no key, so it waits").isEqualTo(69);
        assertThat(err.toString()).contains("holds no certified key");
    }

    @Test
    void aSecondStartWithNoNameAtATerminalAndAYesStartsTheTaskThereAgain(@TempDir Path dir)
            throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");
        out.getBuffer().setLength(0);
        runner.answering("ps", SHOP_TASK);

        taskAnswer = "y";
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");

        assertThat(taskAsked).as("asked once").hasSize(1);
        assertThat(out.toString())
                .as("y takes the stopped task there")
                .contains("task           shop - the one started from this checkout")
                .doesNotContain("shop-2");
    }

    @Test
    void aSecondStartTakesTheTaskOfACheckoutWhoseRepositoryHasANumberedName(@TempDir Path dir)
            throws IOException {

        // A second checkout of a repository 'default' already holds is named 'shop-2'; on
        // snapshot.512 a start with no name there missed its task and made 'shop-2-2'.
        final Path earlier = Files.createDirectories(dir.resolve("earlier/shop")).toRealPath();
        try {
            new DefaultProject(context(dir, true))
                    .add(earlier.toString(), null, earlier.toString(), firstStartOrigin);
        } catch (DefaultProject.Refused ex) {
            throw new AssertionError(ex);
        }
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");
        assertThat(out.toString()).as("the first start's task").contains("task           shop-2");
        out.getBuffer().setLength(0);
        // A container a current start makes is named 'porelo-default_shop-2', not
        // 'porelo-default-shop-2'.
        TaskIdentityFixture.record(
                context(dir, true).paths(),
                "porelo-default_shop-2",
                "default",
                "shop-2",
                "0123456789abcdef");
        runner.answering("ps", encodedShopTask("shop-2", "Up 5 minutes"));

        taskAnswer = "";
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");

        assertThat(taskAsked)
                .as("asked about the task there, by its own name")
                .containsExactly("shop-2 is running. Attach to it instead? [Y/n]");
        assertThat(out.toString())
                .as("Enter takes the checkout's own task, not another")
                .contains("task           shop-2 - the one started from this checkout")
                .doesNotContain("shop-2-2");
    }

    @Test
    void enterStartsTheCheckoutsStoppedTaskAgainAndAYesAloneAnswersNothing(@TempDir Path dir)
            throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");
        TaskIdentityFixture.record(
                context(dir, true).paths(),
                "porelo-default_shop",
                "default",
                "shop",
                "0123456789abcdef");
        runner.answering("ps", encodedShopTask("shop", "Exited (0)"));
        out.getBuffer().setLength(0);

        final int refused =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        true,
                        "y",
                        "--yes",
                        "--attach",
                        "shell",
                        "--detach");

        assertThat(taskAsked).as("--yes does not answer which task").isEmpty();
        assertThat(refused).isEqualTo(75);
        assertThat(err.toString()).contains("  porelo task start shop\n");

        out.getBuffer().setLength(0);
        taskAnswer = "";
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");

        assertThat(taskAsked).containsExactly("shop is stopped. Start it again? [Y/n]");
        assertThat(out.toString())
                .as("Enter starts that task again, and no second one is made")
                .contains("task           shop - the one started from this checkout")
                .doesNotContain("shop-2");
    }

    @Test
    void noAnswerStartsNothingAndAnAnswerThatChoosesNothingIsRefused(@TempDir Path dir)
            throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");
        TaskIdentityFixture.record(
                context(dir, true).paths(),
                "porelo-default_shop",
                "default",
                "shop",
                "0123456789abcdef");
        runner.answering("ps", encodedShopTask("shop", "Up 5 minutes"));
        out.getBuffer().setLength(0);

        taskAnswer = null;
        final int unanswered =
                firstStartAt(
                        context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");

        assertThat(unanswered).as("the end of the input: nobody to ask").isEqualTo(75);
        assertThat(err.toString()).contains("  porelo task attach shop\n");

        err.getBuffer().setLength(0);
        taskAnswer = "2";
        final int refused =
                firstStartAt(
                        context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");

        assertThat(refused).isEqualTo(64);
        assertThat(err.toString()).contains("nothing started: answer y or n");
        assertThat(out.toString()).as("no task named, none made").doesNotContain("task     ");
    }

    /** A row of 'podman ps' for a task of 'default' a current start made, named as it names it. */
    private static String encodedShopTask(final String task, final String status) {
        return "porelo-default_"
                + task
                + "\t"
                + status
                + "\t1700000000\t1700000100\tdefault\tguarded\t"
                + task
                + "\t\t0123456789abcdef\t"
                + task
                + "\n";
    }

    @Test
    void severalTasksAreChosenAtATerminalAndRefusedWithNoInput(@TempDir Path dir)
            throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");
        LegacyTaskFixture.record(
                context(dir, true), "porelo-default-shop-2", "default", "0123456789abcdef");
        runner.answering(
                "ps",
                SHOP_TASK + SHOP_TASK.replace("porelo-default-shop\t", "porelo-default-shop-2\t"));
        out.getBuffer().setLength(0);

        taskAnswer = "a";
        final int refused =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        true,
                        "y",
                        "--no-input",
                        "--attach",
                        "shell",
                        "--detach");

        assertThat(taskAsked).as("--no-input asks nothing, even at a terminal").isEmpty();
        assertThat(refused).as("try again, by name").isEqualTo(75);
        assertThat(err.toString())
                .contains("  porelo task start shop\n", "  porelo task start shop-2\n");

        taskAnswer = "2";
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");

        assertThat(taskAsked)
                .as("asked, at a terminal, which of them, by number")
                .containsExactly(
                        "This checkout has 1) shop (stopped), 2) shop-2 (stopped). Which one,"
                                + " by number, or n for a new task? [1/n]");
        assertThat(out.toString()).contains("task           shop-2 - the one started");
    }

    private static final String PASSWORD_MARK = "marker-not-a-secret";

    /** Fails when the mark is in a file, a name, a command, its environment or what was said. */
    private void nowhereTheMark(final Path dir) throws IOException {
        assertThat(out.toString() + err).as("what was said").doesNotContain(PASSWORD_MARK);
        for (final org.fuin.porelo.core.process.Command each : runner.invocations()) {
            assertThat(each.arguments() + " " + each.environment())
                    .as("a command")
                    .doesNotContain(PASSWORD_MARK);
        }
        try (var files = Files.walk(dir)) {
            for (final Path file : files.toList()) {
                assertThat(file.toString()).as("a name").doesNotContain(PASSWORD_MARK);
                if (Files.isRegularFile(file)) {
                    assertThat(
                                    new String(
                                            Files.readAllBytes(file),
                                            java.nio.charset.StandardCharsets.ISO_8859_1))
                            .as("%s", file)
                            .doesNotContain(PASSWORD_MARK);
                }
            }
        }
    }

    // Harm: the password in a remote's address reaches the task, the state folder and the terminal.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "user:marker-not-a-secret@host.example",
                "https://user:pa/marker-not-a-secret@host.example/x.git",
                "hg::https://user:marker-not-a-secret@host.example/x"
            })
    void aStartWhoseOriginMayHoldAPasswordMakesNothing(final String origin, @TempDir Path dir)
            throws IOException {
        firstStartOrigin = origin;
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        final int code =
                firstStartAt(
                        context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");

        assertThat(code).as("said: %s", err).isNotZero();
        assertThat(err.toString()).contains("git remote set-url origin ADDRESS");
        assertThat(firstStartAsked).as("no question is asked of it").isEmpty();
        assertThat(runner.lines()).noneMatch(line -> line.contains("podman create"));
        assertThat(checkout.resolve("porelo.yml")).doesNotExist();
        nowhereTheMark(dir);
    }

    // Harm: a password in --upstream is written into the mirror's settings and said by git.
    @Test
    void anUpstreamThatMayHoldAPasswordIsWrongUseAndNeverRepeated(@TempDir Path dir)
            throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        final int code =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        true,
                        "y",
                        "--upstream",
                        "https://user:pa/marker-not-a-secret@host.example/x.git",
                        "--attach",
                        "shell",
                        "--detach");

        assertThat(code).as("said: %s", err).isEqualTo(64);
        assertThat(err.toString()).contains("may hold a password", "git remote");
        assertThat(firstStartAsked).as("refused before any question").isEmpty();
        nowhereTheMark(dir);
    }

    // Harm: a start on an entry an earlier start kept would carry its password on.
    @Test
    void aStartOnARepositoryKeptWithSuchAnAddressNamesItToTakeOut(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        final Path record =
                context.paths().xdg().state().resolve("default").resolve("repositories.json");
        Files.createDirectories(record.getParent());
        Files.writeString(
                record,
                "[{\"name\":\"kept\",\"upstream\":"
                        + "\"https://user:pa/marker-not-a-secret@host.example/x.git\"}]");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "fix",
                        "-p",
                        "default",
                        "-r",
                        "kept",
                        "--attach",
                        "shell",
                        "--detach");

        assertThat(code).as("said: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .contains("'porelo project default remove kept'")
                .doesNotContain(PASSWORD_MARK);
    }

    /** The task a first start in 'shop' made, as podman lists it. */
    private static final String SHOP_TASK =
            "porelo-default-shop\tExited (0)\t1700000000\t1700000100\tdefault\tguarded"
                    + "\tshop\t\t0123456789abcdef\n";

    @Test
    void aNoAtTheFirstStartGoesIntoDefaultAndKeepsNothing(@TempDir Path dir) throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        firstStartAt(context(dir, true), checkout, true, "n", "--attach", "shell", "--detach");

        assertThat(firstStartAsked).hasSize(1);
        assertThat(proposalAsked).as("one question about the adapters' findings").isEmpty();
        assertThat(checkout.resolve("project.yml")).doesNotExist();
        assertThat(checkout.resolve("porelo.yml")).doesNotExist();
        assertThat(out.toString()).contains("'default'");
    }

    /** Adds the checkout to 'default' as 'shop', its proposal never answered. */
    private DefaultProject.Entry shopInDefault(final Path dir, final Path checkout)
            throws Exception {
        return new DefaultProject(context(dir, true))
                .add(
                        checkout.toString(),
                        "shop",
                        checkout.toString(),
                        String.valueOf(firstStartOrigin));
    }

    private DefaultProject.Proposal shopsProposal(final Path dir) throws IOException {
        final DefaultProject defaults = new DefaultProject(context(dir, true));
        return DefaultNamed.proposal(
                context(dir, true),
                defaults.entries().stream()
                        .filter(each -> each.name().equals("shop"))
                        .findFirst()
                        .orElseThrow());
    }

    @Test
    void anUnaskedStartAtATerminalAsksOnceAndTheNextStartDoesNot(@TempDir Path dir)
            throws Exception {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        shopInDefault(dir, checkout);
        proposalAnswer = "n";

        firstStartAt(
                context(dir, true),
                checkout,
                true,
                "y",
                "-p",
                "default",
                "-r",
                "shop",
                "--attach",
                "shell",
                "--detach");

        assertThat(proposalAsked)
                .as("asked once, naming what a yes writes and where: %s", err)
                .singleElement()
                .asString()
                .contains("Propose them from its build files?", ".porelo.yml", "[y/N]");
        assertThat(shopsProposal(dir))
                .as("a no is recorded")
                .isEqualTo(DefaultProject.Proposal.ASKED);
        assertThat(checkout.resolve(".porelo.yml")).as("a no writes nothing").doesNotExist();

        firstStartAt(
                context(dir, true),
                checkout,
                true,
                "y",
                "-p",
                "default",
                "-r",
                "shop",
                "--attach",
                "shell",
                "--detach");

        assertThat(proposalAsked).as("the second start asks nothing").hasSize(1);
        assertThat(err.toString()).doesNotContain("porelo project init");
    }

    @Test
    void aRepositoryAddedByAddressWithNothingToReadIsNotAsked(@TempDir Path dir) throws Exception {
        // Added with 'porelo project default add' and no mirror yet: no answer could be acted on.
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        new DefaultProject(context(dir, true))
                .add("https://forge.example/acme/shop.git", "shop", "");
        proposalAnswer = "y";

        firstStartAt(
                context(dir, true),
                checkout,
                true,
                "y",
                "-p",
                "default",
                "-r",
                "shop",
                "--attach",
                "shell",
                "--detach");

        assertThat(proposalAsked).as("nothing to read, nothing asked: %s", err).isEmpty();
        assertThat(err.toString())
                .as("nor named as asked by a later start")
                .doesNotContain("porelo project init", "cannot be proposed");
        assertThat(shopsProposal(dir)).isEqualTo(DefaultProject.Proposal.UNASKED);
    }

    @Test
    void aYesWritesTheToolsDraftWhoseLinesTheStartReads(@TempDir Path dir) throws Exception {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        shopInDefault(dir, checkout);
        proposalAnswer = "y";

        firstStartAt(
                context(dir, true),
                checkout,
                true,
                "y",
                "-p",
                "default",
                "-r",
                "shop",
                "--attach",
                "shell",
                "--detach");

        assertThat(proposalAsked).hasSize(1);
        assertThat(checkout.resolve(".porelo.yml")).exists();
        assertThat(Files.readString(checkout.resolve(".porelo.yml")))
                .contains("RUN echo fetched-maven");
        assertThat(shopsProposal(dir))
                .as("a draft written is configured")
                .isEqualTo(DefaultProject.Proposal.CONFIGURED);
        assertThat(err.toString())
                .as("the image order reads the draft and asks for its line before building it")
                .contains("tools of shop written to", "+ image.run[1] = RUN echo fetched-maven");
        assertThat(runner.lines()).noneMatch(line -> line.contains("podman build"));
    }

    @Test
    void yesWithoutATerminalAsksNothingAndNamesProjectInit(@TempDir Path dir) throws Exception {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        shopInDefault(dir, checkout);
        proposalAnswer = "y";

        firstStartAt(
                context(dir, true),
                checkout,
                false,
                "y",
                "--yes",
                "-p",
                "default",
                "-r",
                "shop",
                "--attach",
                "shell",
                "--detach");

        assertThat(proposalAsked).as("--yes never answers it").isEmpty();
        assertThat(err.toString().lines().filter(line -> line.contains("porelo project init")))
                .as("one line: %s", err)
                .singleElement()
                .asString()
                .contains("porelo project init " + checkout);
        assertThat(checkout.resolve(".porelo.yml")).doesNotExist();
        assertThat(shopsProposal(dir)).isEqualTo(DefaultProject.Proposal.UNASKED);
    }

    @Test
    void yesAtATerminalAsksNothingEither(@TempDir Path dir) throws Exception {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        shopInDefault(dir, checkout);
        proposalAnswer = "y";

        firstStartAt(
                context(dir, true),
                checkout,
                true,
                "y",
                "--yes",
                "-p",
                "default",
                "-r",
                "shop",
                "--attach",
                "shell",
                "--detach");

        assertThat(proposalAsked).isEmpty();
        assertThat(err.toString()).contains("porelo project init");
        assertThat(shopsProposal(dir)).isEqualTo(DefaultProject.Proposal.UNASKED);
    }

    @Test
    void yesAsksNothingWritesNothingAndSaysWhatItFound(@TempDir Path dir) throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        firstStartAt(
                context(dir, true), checkout, true, "y", "--yes", "--attach", "shell", "--detach");

        assertThat(firstStartAsked).isEmpty();
        assertThat(checkout.resolve("project.yml")).doesNotExist();
        assertThat(checkout.resolve("porelo.yml")).doesNotExist();
        assertThat(err.toString()).contains("package.maven", "nothing written", "without --yes");
        assertThat(out.toString()).contains("'default'");
    }

    @Test
    void noTerminalAsksNothingAndWritesNothing(@TempDir Path dir) throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        firstStartAt(context(dir, true), checkout, false, "y", "--attach", "shell", "--detach");

        assertThat(firstStartAsked).isEmpty();
        assertThat(checkout.resolve("project.yml")).doesNotExist();
        assertThat(checkout.resolve("porelo.yml")).doesNotExist();
        assertThat(err.toString()).contains("package.maven", "nothing written");
    }

    @Test
    void aDryRunShowsWhatItFoundAndWritesNothing(@TempDir Path dir) throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        firstStartAt(context(dir, true), checkout, true, "y", "--dry-run");

        assertThat(firstStartAsked).isEmpty();
        assertThat(checkout.resolve("project.yml")).doesNotExist();
        assertThat(checkout.resolve("porelo.yml")).doesNotExist();
        assertThat(err.toString()).contains("package.maven", "A dry run writes nothing");
    }

    @Test
    void aProjectNamedAsksNoPlugin(@TempDir Path dir) throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        firstStartAt(context(dir, true), checkout, true, "y", "-p", "default", "--dry-run");

        assertThat(firstStartDetected).isFalse();
        assertThat(firstStartAsked).isEmpty();
    }

    @Test
    void aStartOnAHostAsksNoPlugin(@TempDir Path dir) throws IOException {
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();

        firstStartAt(context(dir, true), checkout, true, "y", "--host", "h1", "--dry-run");

        assertThat(firstStartDetected).isFalse();
        assertThat(firstStartAsked).isEmpty();
        assertThat(checkout.resolve("project.yml")).doesNotExist();
        assertThat(checkout.resolve("porelo.yml")).doesNotExist();
    }

    /**
     * Starts in 'default' on 'shop', a checkout whose origin the organization's 'acme' names as
     * 'storefront'; 'notes' is in 'default' too and named by nobody.
     */
    private PoreloContext startInDefaultNamedByTheOrganization(
            final Path dir, final boolean terminal, final String answer) throws IOException {
        final PoreloContext context = context(dir, true);
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        PlacedFixture.place(
                context,
                "acme",
                "project:\n  name: acme\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\n"
                        + "repositories:\n  storefront:\n    upstream: \""
                        + firstStartOrigin
                        + "\"\n");
        final DefaultProject fallback = new DefaultProject(context);
        try {
            fallback.add(
                    checkout.toString(),
                    "shop",
                    checkout.toString(),
                    java.util.Objects.requireNonNull(firstStartOrigin));
            fallback.add("https://forge.example/someone/notes.git", "notes", "");
        } catch (DefaultProject.Refused ex) {
            throw new IllegalStateException(ex);
        }
        firstStartAt(
                context,
                checkout,
                terminal,
                answer,
                "-p",
                "default",
                "-r",
                "shop",
                "--attach",
                "shell",
                "--detach");
        return context;
    }

    @org.junit.jupiter.api.extension.RegisterExtension
    final TestSshAgent personsAgent = new TestSshAgent();

    // Harm: '--online' starts guarded, or work goes to an address nobody was told before.
    @Test
    void onlineIsChosenForTheOneTaskAndItsAddressSaidFirst(@TempDir Path dir) throws Exception {
        final Path socket = dir.resolve("a.sock");
        final PoreloContext context =
                context(dir, true, name -> "SSH_AUTH_SOCK".equals(name) ? socket.toString() : null);
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        final String address = "https://forge.example/you/shop.git";
        firstStartOrigin = address;

        assertThat(firstStartAt(context, checkout, false, "", "chosen", "--online", "--no-input"))
                .as("nobody could certify its task")
                .isEqualTo(65);
        assertThat(err.toString()).contains("ssh-add ").contains("id_ed25519");
        final Path key = dir.resolve("person");
        assertThat(
                        new ProcessBuilder(
                                        "ssh-keygen",
                                        "-q",
                                        "-t",
                                        "ed25519",
                                        "-N",
                                        "",
                                        "-f",
                                        key.toString())
                                .start()
                                .waitFor())
                .isZero();
        personsAgent.start(socket);
        final ProcessBuilder add = new ProcessBuilder("ssh-add", "-q", key.toString());
        add.environment().put("SSH_AUTH_SOCK", socket.toString());
        assertThat(add.start().waitFor()).isZero();

        err.getBuffer().setLength(0);
        assertThat(firstStartAt(context, checkout, false, "", "chosen", "--online", "--no-input"))
                .as("no credential pushes there")
                .isEqualTo(69);
        assertThat(err.toString()).contains("porelo credentials ", "https://forge.example/");
        assertThat(inDefault(context)).as("nothing made").isEmpty();
        final Path registry = context.paths().vault().credentialRegistry();
        Files.createDirectories(registry.getParent());
        Files.writeString(
                registry,
                org.fuin.porelo.app.TestCredentials.yaml(
                        "https://forge.example/", "token", "env", "PUSH_TOKEN"));
        err.getBuffer().setLength(0);
        firstStartPlaces =
                (machine, file, task, repository, asked, added, clearance, place, branch, kept) -> {
                    throw new StartPlaces.Refused(64, "StartRuleBroken: comes from a fork");
                };
        assertThat(
                        firstStartAt(
                                context,
                                checkout,
                                false,
                                "",
                                "chosen",
                                "--online",
                                "--no-input",
                                "--place",
                                "https://forge.example/you/shop/pull/7"))
                .as("a pull request no work may go to: %s", err)
                .isEqualTo(64);
        assertThat(err.toString()).contains("comes from a fork");
        assertThat(inDefault(context)).as("no entry stays behind").isEmpty();
        firstStartPlaces = null;
        out.getBuffer().setLength(0);

        firstStartAt(
                context,
                checkout,
                false,
                "",
                "chosen",
                "--online",
                "--no-input",
                "--attach",
                "shell",
                "--detach");

        assertThat(out.toString())
                .as("said: %s", err)
                .contains("every push goes on to " + address)
                .contains("security class online");
        assertThat(out.toString().indexOf(address))
                .as("before anything of the task is said")
                .isLessThan(out.toString().indexOf("security class"));
        assertThat(new DefaultProject(context).entries())
                .singleElement()
                .satisfies(
                        entry -> {
                            assertThat(entry.upstream()).isEqualTo(address);
                            assertThat(entry.checkout()).isEqualTo(checkout.toString());
                        });

        out.getBuffer().setLength(0);
        firstStartAt(
                context,
                checkout,
                false,
                "",
                "after",
                "--no-input",
                "--attach",
                "shell",
                "--detach");
        assertThat(out.toString())
                .as("without the choice, whatever ran before: %s", err)
                .contains("security class guarded");
    }

    @Test
    void anOnlineStartThatCannotBeIsRefusedBeforeAnythingIsMade(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        for (final String option : List.of("--no-gate", "--read-only", "--all-repositories")) {
            err.getBuffer().setLength(0);
            assertThat(firstStartAt(context, checkout, false, "", "t", "--online", option))
                    .as(option)
                    .isEqualTo(64);
            assertThat(err.toString()).contains("--online").contains("takes no " + option);
        }
        firstStartOrigin = null;
        err.getBuffer().setLength(0);
        assertThat(firstStartAt(context, checkout, false, "", "t", "--online")).isEqualTo(64);
        assertThat(err.toString()).contains("has no origin", "central");
        firstStartOrigin = "https://forge.example/you/shop.git";
        Files.writeString(checkout.resolve("porelo.yml"), "project:\n  security_class: guarded\n");
        for (final List<String> start : List.of(List.of("t", "--online"), List.of("t"))) {
            err.getBuffer().setLength(0);
            assertThat(firstStartAt(context, checkout, false, "", start.toArray(String[]::new)))
                    .isEqualTo(64);
            assertThat(err.toString()).contains("porelo.yml", "--online");
        }
        err.getBuffer().setLength(0);
        assertThat(
                        firstStartAt(
                                context,
                                checkout,
                                false,
                                "",
                                "t",
                                "--online",
                                "-p",
                                projectFile(dir, MINIMAL)))
                .as("a named project")
                .isEqualTo(64);
        assertThat(err.toString()).contains("says its class in its project file");
        assertThat(inDefault(context)).as("nothing made").isEmpty();
    }

    private static List<String> inDefault(final PoreloContext context) {
        return new DefaultProject(context)
                .entries().stream().map(DefaultProject.Entry::name).toList();
    }

    // Harm: a start in 'default' asks the person to take their checkout out of it, or says the
    // project that names its origin is where it belongs.
    @Test
    void aStartInDefaultOnARepositoryTheOrganizationNamesStartsThereAndSaysNothingOfIt(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = startInDefaultNamedByTheOrganization(dir, true, "y");

        assertThat(out.toString() + err)
                .doesNotContain("names this repository", "project default remove", "'acme'");
        assertThat(String.join("\n", runner.lines())).contains("porelo-default_shop");
        assertThat(inDefault(context)).containsExactly("shop", "notes");
    }

    private static final String APPROVED =
            """
            project:
              name: "strangers"
              security_class: "guarded"
            image:
              from: "ubuntu:24.04"
            egress:
              domains:
                - "approved.example"
            repositories:
              shop:
                upstream: "https://forge.example/acme/shop.git"
            """;

    private static final String RUNNING_SHELL =
            "porelo-uc-shell\tUp 4 minutes\t1700000000\t0\tuc\tguarded\tuc\t\n";

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"shell", "porelo-uc-shell"})
    void aRunCannotChangeTheModelOfAnExistingTask(String taskName, @TempDir Path dir)
            throws IOException {
        // A changed model must be refused before the stopped container or its helpers start.
        final PoreloContext context = context(dir, true);
        existing(RUNNING_SHELL.replace("Up 4 minutes", "Exited (0) 4 minutes ago"));
        final Path state = context.paths().tasks().containerState("porelo-uc-shell");
        Files.createDirectories(state);
        Files.writeString(
                state.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\":5,\"agent\":\"example\",\"mode\":\"agent\",\"model\":\"original-model\"}");

        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                taskName,
                                "-p",
                                projectFile(dir, MINIMAL),
                                "--model",
                                "other-model",
                                "--detach"))
                .as("a different model is a refused start, said: %s", err)
                .isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal identifies the model fixed at start")
                .contains("original-model");
        assertThat(runner.lines().stream().filter(line -> line.contains("podman start")))
                .as("the task must stay stopped after a model mismatch")
                .isEmpty();
        assertThat(execCalls).as("a refused run cannot enter the task").isEmpty();
    }

    @Test
    void aStartAtATerminalGoesIntoARunningTaskAsAttachDoes(@TempDir Path dir) throws IOException {
        // After a reboot the container is back and its agent's session is gone; whoever typed
        // 'start' wants to work in it, and was sent to a second command instead.
        final PoreloContext context = context(dir, true);
        existing(RUNNING_SHELL);
        runner.answering("stty -g", "saved-settings\n");

        assertThat(startAt(context, true, "-p", projectFile(dir, MINIMAL)))
                .as("said: %s", err)
                .isZero();

        assertThat(err.toString()).doesNotContain("already running");
        assertThat(execCalls).as("the session it went into").hasSize(1);
        assertThat(String.join(" ", execCalls.get(0))).contains("porelo-uc-shell");
        assertThat(out.toString())
                .as("entering an already running task also restores the terminal")
                .endsWith(TerminalAttachTest.RESETS);
        assertThat(runner.only("stty \"$1\"").arguments())
                .as("the shared attach restores the settings it saved")
                .endsWith("saved-settings");
    }

    @Test
    void aStoppedTaskBroughtBackAtATerminalNamesItsOwnTaskInThePrompt(@TempDir Path dir)
            throws IOException {
        // Cut out of porelo-uc_shell, the prompt named no task: 'uc/'.
        final PoreloContext context = context(dir, true);
        final String id = "a".repeat(64);
        TaskIdentityFixture.record(context.paths(), "porelo-uc_shell", "uc", "shell", id);
        LegacyTaskFixture.resolverAndProxy(
                context.paths().tasks().containerState("porelo-uc_shell"),
                context.paths().tasks().taskRecord("porelo-uc_shell"));
        existing("porelo-uc_shell\tExited (0)\t\t\tuc\tguarded\tuc\t\t" + id + "\tshell\n");
        runner.answering("{{.Id}}", id);
        runner.answering("stty -g", "saved-settings\n");

        assertThat(startAt(context, true, "-p", projectFile(dir, MINIMAL)))
                .as("said: %s", err)
                .isZero();

        assertThat(execCalls).as("the session it went into").hasSize(1);
        assertThat(String.join(" ", execCalls.get(0)))
                .as("the prompt names the project and its task")
                .contains("uc/shell");
    }

    @Test
    void aRunningTaskGoneIntoAtATerminalNamesItsOwnTaskInThePrompt(@TempDir Path dir)
            throws IOException {
        // Cut out of porelo-uc_shell, the prompt named no task: 'uc/'.
        final PoreloContext context = context(dir, true);
        final String id = "a".repeat(64);
        TaskIdentityFixture.record(context.paths(), "porelo-uc_shell", "uc", "shell", id);
        LegacyTaskFixture.resolverAndProxy(
                context.paths().tasks().containerState("porelo-uc_shell"),
                context.paths().tasks().taskRecord("porelo-uc_shell"));
        existing("porelo-uc_shell\tUp 4 minutes\t\t\tuc\tguarded\tuc\t\t" + id + "\tshell\n");
        runner.answering("{{.Id}}", id);
        runner.answering("stty -g", "saved-settings\n");

        assertThat(startAt(context, true, "-p", projectFile(dir, MINIMAL)))
                .as("said: %s", err)
                .isZero();

        assertThat(execCalls).as("the session it went into").hasSize(1);
        assertThat(String.join(" ", execCalls.get(0)))
                .as("the prompt names the project and its task")
                .contains("porelo-uc_shell")
                .contains("uc/shell");
    }

    @Test
    void aStartOnARunningTaskNamesEachOptionThatWouldNoLongerTakeEffect(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        existing(RUNNING_SHELL);

        assertThat(
                        startAt(
                                context,
                                true,
                                "-p",
                                projectFile(dir, MINIMAL),
                                "--prompt",
                                "x",
                                "--model",
                                "m"))
                .as("said: %s", err)
                .isEqualTo(64);

        assertThat(err.toString())
                .contains("porelo-uc-shell is already running; --prompt, --model take effect only")
                .contains("'porelo task stop porelo-uc-shell'");
        assertThat(execCalls).as("nothing gone into").isEmpty();
    }

    @Test
    void aStartWithNoInputOnARunningTaskSaysItRunsEvenWithOptionsAndEvenAtATerminal(
            @TempDir Path dir) throws IOException {
        // A playbook's second run starts each task again with --detach --no-input and takes 65 as
        // "already so": the options are looked at only on the path that goes in.
        final PoreloContext context = context(dir, true);
        existing(RUNNING_SHELL);

        assertThat(
                        startAt(
                                context,
                                true,
                                "-p",
                                projectFile(dir, MINIMAL),
                                "--detach",
                                "--no-input"))
                .as("said: %s", err)
                .isEqualTo(65);
        assertThat(err.toString()).contains("porelo-uc-shell is already running");
        assertThat(execCalls).isEmpty();
    }

    @Test
    void aTaskUpWhoseRunEndedRunsItsAgentAgainWithThePromptGiven(@TempDir Path dir)
            throws IOException {
        // A task whose agent had ended its run was refused as "already running", and a prompt for
        // it reached nobody.
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);

        final int code =
                withEchoingPodman(
                        dir,
                        () ->
                                startAt(
                                        context,
                                        false,
                                        "-p",
                                        project,
                                        "--detach",
                                        "--prompt",
                                        "read the refusal"));

        assertThat(code).as("said: %s", err).isZero();
        assertThat(err.toString()).doesNotContain("already running");
        assertThat(out.toString())
                .as("its agent ran again in it")
                .contains("running   preview")
                .contains("session   ");
        assertThat(taskLog(context))
                .as("with the prompt given, never its first one")
                .contains("preview read the refusal")
                .doesNotContain("do the work");
    }

    @Test
    void aRunAgainForgetsWhatTheRunBeforeDeclaredAndHandedBack(@TempDir Path dir)
            throws IOException {
        // Brought back from a stop, a task's earlier "done" and result are cleared; a run again in
        // a container that stayed up kept showing them on the task list.
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);
        new TaskDone(context.paths()).record("porelo-uc-shell");
        assertThat(new TaskDone(context.paths()).read("porelo-uc-shell"))
                .as("declared by the run before")
                .isNotNull();

        final int code =
                withEchoingPodman(
                        dir,
                        () ->
                                startAt(
                                        context,
                                        false,
                                        "-p",
                                        project,
                                        "--detach",
                                        "--prompt",
                                        "read the refusal"));

        assertThat(code).as("said: %s", err).isZero();
        assertThat(new TaskDone(context.paths()).read("porelo-uc-shell"))
                .as("the new run has declared nothing yet")
                .isNull();
    }

    @Test
    void aRunAgainContinuesTheSessionRecordedForTheTask(@TempDir Path dir) throws IOException {
        final PoreloContext context = endedRunContext(dir, true, SESSIONS);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);
        new TaskSession(context).record("porelo-uc-shell", "earlier-session-7");

        final int code =
                withEchoingPodman(
                        dir,
                        () ->
                                startAt(
                                        context,
                                        false,
                                        "-p",
                                        project,
                                        "--detach",
                                        "--prompt",
                                        "read the refusal"));

        assertThat(code).as("said: %s", err).isZero();
        assertThat(out.toString())
                .as("the recorded session, not a fresh one")
                .contains("session   continuing earlier-session-7")
                .doesNotContain("a fresh one");
    }

    private static final String SESSIONS =
            """
            session:
              supports_resume: true
              resume_flag: "--resume"
              session_id:
                record: { stub: session }
                key: id
                directory: ".porelo-stub-sessions"
                suffix: ".session"
            """;

    @Test
    void aTaskWhoseRunEndedJustNowRunsAgainAtOnce(@TempDir Path dir) throws IOException {
        // Its log was written a moment ago, and nothing waits on the run or runs its agent.
        final PoreloContext context = endedRunContext(dir, false);

        assertThat(runAgain(context, dir)).as("said: %s", err).isZero();

        assertThat(err.toString()).doesNotContain("already running");
        assertThat(taskLog(context)).as("its agent ran again").contains("preview go on");
    }

    @Test
    void aTaskWhoseAgentWroteItsEndButStillRunsIsAlreadyRunning(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = endedRunContext(dir, false);
        runner.answering(" top ", NO_AGENT_RUNS + "/usr/local/bin/preview -p do the work\n");

        assertRefusedAsRunning(context, dir, "ended\n");
    }

    @Test
    void aTaskWhoseLogNamesNoEndIsAlreadyRunning(@TempDir Path dir) throws IOException {
        final PoreloContext context = endedRunContext(dir, false);
        Files.writeString(
                context.paths().tasks().containerState("porelo-uc-shell").resolve("task.log"),
                "working\n");

        assertRefusedAsRunning(context, dir, "working\n");
    }

    @Test
    void anUnattendedTaskUpWhoseRunEndedStartedDetachedWithoutAPromptRunsOnceOnItsInbox(
            @TempDir Path dir) throws IOException {
        // The walk's case: a Reject delivered to a task whose run had ended was answered "already
        // running", and its agent never read it.
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);

        final int code =
                withEchoingPodman(dir, () -> startAt(context, false, "-p", project, "--detach"));

        assertThat(code).as("said: %s", err).isZero();
        assertThat(err.toString()).doesNotContain("already running");
        assertThat(out.toString().split("running   preview", -1))
                .as("its agent ran exactly once: %s", out)
                .hasSize(2);
        assertThat(taskLog(context))
                .as("on Porelo's line to read its inbox, never its first prompt")
                .contains("preview " + AgentWake.LINE)
                .doesNotContain("do the work");
    }

    private static final String MCP_MINUTES =
            """
            mcp:
              methods: ["Start"]
              agents:
                other:
              minutes: 45
            """;

    /** Starts the up task's agent again in a project whose file holds mcp, with these options. */
    private String runAgainWithMcpFile(Path dir, String... options) throws IOException {
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL + MCP_MINUTES);
        final java.util.List<String> args =
                new java.util.ArrayList<>(java.util.List.of("-p", project, "--detach"));
        args.addAll(java.util.List.of(options));

        final int code =
                withEchoingPodman(dir, () -> startAt(context, false, args.toArray(String[]::new)));

        assertThat(code).as("said: %s", err).isZero();
        return out.toString();
    }

    @Test
    void aStartWithoutMinutesRunsTheFilesMcpMinutesAndNamesNoAgentItLists(@TempDir Path dir)
            throws IOException {
        // mcp.minutes is the default of a person's start; mcp.agents does not bind it.
        assertThat(runAgainWithMcpFile(dir, "--prompt", "go on"))
                .contains("running   preview (up to 45 minutes)");
    }

    @Test
    void aStartWithItsOwnMinutesAboveTheFilesMcpMinutesRunsThem(@TempDir Path dir)
            throws IOException {
        assertThat(runAgainWithMcpFile(dir, "--prompt", "go on", "--minutes", "90"))
                .contains("running   preview (up to 90 minutes)");
    }

    @Test
    void aStartWithItsOwnMinutesBelowTheFilesMcpMinutesRunsThem(@TempDir Path dir)
            throws IOException {
        assertThat(runAgainWithMcpFile(dir, "--prompt", "go on", "--minutes", "30"))
                .contains("running   preview (up to 30 minutes)");
    }

    @Test
    void aStartWithoutMinutesInAFileWithNoMcpMinutesRunsThirty(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);

        final int code =
                withEchoingPodman(
                        dir,
                        () ->
                                startAt(
                                        context,
                                        false,
                                        "-p",
                                        project,
                                        "--detach",
                                        "--prompt",
                                        "go on"));

        assertThat(code).as("said: %s", err).isZero();
        assertThat(out.toString()).contains("running   preview (up to 30 minutes)");
    }

    @Test
    void aTaskNotUnattendedUpWhoseRunEndedStartedWithoutAPromptIsNotCalledRunning(@TempDir Path dir)
            throws IOException {
        // Nothing to run again, so it is refused as before, but by what is true of it.
        final PoreloContext context = endedRunContext(dir, true);
        recordSubagents(
                context.paths().tasks().containerState("porelo-uc-shell"),
                "preview",
                0,
                org.fuin.porelo.wire.TaskMode.AGENT);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);

        final int code =
                withEchoingPodman(dir, () -> startAt(context, false, "-p", project, "--detach"));

        assertThat(code).as("said: %s", err).isEqualTo(65);
        assertThat(err.toString())
                .contains("porelo-uc-shell is up and its agent's run has ended")
                .doesNotContain("already running");
        assertThat(taskLog(context)).as("nothing was run").isEqualTo("ended\n");
    }

    @Test
    void aDetachedStartAtATerminalOfAnUnattendedTaskUpWhoseRunEndedRunsItOnItsInbox(
            @TempDir Path dir) throws IOException {
        // At a terminal the start went in, refused --detach as an option it would drop, and said
        // the task was already running.
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);

        final int code =
                withEchoingPodman(dir, () -> startAt(context, true, "-p", project, "--detach"));

        assertThat(code).as("said: %s", err).isZero();
        assertThat(err.toString()).doesNotContain("already running");
        assertThat(execCalls).as("nothing gone into").isEmpty();
        assertThat(taskLog(context)).contains("preview " + AgentWake.LINE);
    }

    @Test
    void aDetachedStartAtATerminalOfATaskNotUnattendedUpWhoseRunEndedSaysItsRunEnded(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = endedRunContext(dir, true);
        recordSubagents(
                context.paths().tasks().containerState("porelo-uc-shell"),
                "preview",
                0,
                org.fuin.porelo.wire.TaskMode.AGENT);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);

        final int code =
                withEchoingPodman(dir, () -> startAt(context, true, "-p", project, "--detach"));

        assertThat(code).as("said: %s", err).isEqualTo(65);
        assertThat(err.toString())
                .contains("porelo-uc-shell is up and its agent's run has ended")
                .doesNotContain("already running");
        assertThat(execCalls).as("nothing gone into").isEmpty();
        assertThat(taskLog(context)).as("nothing was run").isEqualTo("ended\n");
    }

    @Test
    void aBareStartAtATerminalOfATaskUpWhoseRunEndedStillGoesIn(@TempDir Path dir)
            throws IOException {
        // A person who typed 'start' with nothing more wants to work in it, whatever its agent did.
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        runner.answering("stty -g", "saved-settings\n");
        final String project = projectFile(dir, MINIMAL);

        final int code = withEchoingPodman(dir, () -> startAt(context, true, "-p", project));

        assertThat(code).as("said: %s", err).isZero();
        assertThat(execCalls).as("the session it went into").hasSize(1);
        assertThat(taskLog(context)).as("nothing was run").isEqualTo("ended\n");
    }

    @Test
    void aStartAtATerminalWithAPromptOfATaskUpWhoseRunEndedRunsIt(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);

        final int code =
                withEchoingPodman(
                        dir,
                        () ->
                                startAt(
                                        context,
                                        true,
                                        "-p",
                                        project,
                                        "--prompt",
                                        "read the refusal"));

        assertThat(code).as("said: %s", err).isZero();
        assertThat(execCalls).as("nothing gone into").isEmpty();
        assertThat(taskLog(context)).contains("preview read the refusal");
    }

    @Test
    void aSecondStartOfATaskUpWhoseRunEndedDoesNotRunItAgainBeforeTheFirstRunBegins(
            @TempDir Path dir) throws IOException {
        // The first start released the task before its run began, and a second start that came in
        // between found the run still ended and ran a second agent beside it.
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        final TaskLaunch first = rerunLaunch(context, dir);
        final TaskLaunch second = rerunLaunch(context, dir);
        final PrintWriter said = new PrintWriter(err);

        final LaunchExisting found = first.startExisting(new PrintedNotices(said, said), false);
        assertThat(found).isNotNull();
        assertThat(found.action()).as("said: %s", err).isEqualTo(TaskLaunch.RERUN);
        final LaunchExisting between = second.startExisting(new PrintedNotices(said, said), false);

        assertThat(between).isNotNull();
        assertThat(between.action())
                .as("a start before the first run began is not a second run: %s", err)
                .isNotEqualTo(TaskLaunch.RERUN);
        assertThat(between.code()).isNotZero();

        final int ran =
                withEchoingPodman(
                        dir,
                        () ->
                                first.runAgentInExisting(
                                                "porelo-uc-shell",
                                                null,
                                                new PrintedNotices(said, said))
                                        .exitCode());
        assertThat(ran).as("said: %s", err).isZero();
        final LaunchExisting after =
                rerunLaunch(context, dir).startExisting(new PrintedNotices(said, said), false);
        assertThat(after).isNotNull();
        assertThat(after.code())
                .as("once its run began, the task is free and runs: %s", err)
                .isEqualTo(65);
        assertThat(err.toString()).contains("porelo-uc-shell is already running");
    }

    // Harm: a person stops a task as it is brought back, and its agent starts working all the same.
    @Test
    void aStopAcceptedBeforeTheRunOfATaskBroughtBackBeginsRunsNoAgent(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        final TaskLaunch launch = rerunLaunch(context, dir);
        final java.util.concurrent.atomic.AtomicBoolean accepted =
                new java.util.concurrent.atomic.AtomicBoolean();
        final PrintWriter said =
                new PrintWriter(
                        new StringWriter() {
                            @Override
                            public void write(final String text, final int from, final int count) {
                                super.write(text, from, count);
                                if (text.contains("session   ")) {
                                    // Said once all is settled, just before the run begins.
                                    accepted.set(
                                            java.util.concurrent.CompletableFuture.supplyAsync(
                                                            () -> calledOff(context))
                                                    .join());
                                }
                            }
                        });
        final LaunchExisting found = launch.startExisting(new PrintedNotices(said, said), false);
        assertThat(found).isNotNull();
        assertThat(found.action()).as("said: %s", err).isEqualTo(TaskLaunch.RERUN);
        final java.util.concurrent.atomic.AtomicReference<StartResult> ended =
                new java.util.concurrent.atomic.AtomicReference<>();

        withEchoingPodman(
                dir,
                () -> {
                    ended.set(
                            launch.runAgentInExisting(
                                    "porelo-uc-shell", null, new PrintedNotices(said, said)));
                    return 0;
                });

        assertThat(accepted).as("the stop met the start").isTrue();
        assertThat(launch.runBegun()).isFalse();
        assertThat(taskLog(context)).doesNotContain("preview");
        assertThat(StartLines.lines(ended.get()))
                .containsExactly("porelo: shell was stopped while it was being started");
        assertThat(Thread.interrupted()).isFalse();
    }

    // Harm: a stop counts as having ended the start, while the agent of that start begins its work.
    @Test
    void aStopThatComesAsTheRunOfATaskBroughtBackBeginsCallsNoStartOff(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        final java.util.List<Boolean> calledOff = new java.util.ArrayList<>();
        final LaunchRequest request = rerunRequest(dir, "go on");
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        request,
                        new org.fuin.porelo.app.model.StartSteps(
                                step -> {}, new PrintWriter(new StringWriter())),
                        new org.fuin.porelo.app.messaging.HostPerson(context),
                        null,
                        org.fuin.porelo.app.account.OrganizationProjects.of(context),
                        context::agents,
                        LaunchOptions.builder(request)
                                .whenRunBegins(
                                        () ->
                                                calledOff.add(
                                                        java.util.concurrent.CompletableFuture
                                                                .supplyAsync(
                                                                        () -> calledOff(context))
                                                                .join()))
                                .build());
        final PrintWriter said = new PrintWriter(err);
        assertThat(launch.startExisting(new PrintedNotices(said, said), false)).isNotNull();

        final int code =
                withEchoingPodman(
                        dir,
                        () ->
                                launch.runAgentInExisting(
                                                "porelo-uc-shell",
                                                null,
                                                new PrintedNotices(said, said))
                                        .exitCode());

        assertThat(calledOff).as("the stop met a run, which it ends as any").containsExactly(false);
        assertThat(code).as("said: %s", err).isZero();
        assertThat(launch.runBegun()).isTrue();
        assertThat(Thread.interrupted()).isFalse();
    }

    private static boolean calledOff(final PoreloContext context) {
        try {
            return new TaskReservations(context)
                    .callOffStart("porelo-uc-shell")
                    .orElseThrow()
                    .calledOff();
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aSecondStartOfAStoppedTaskBroughtBackRunsNoSecondAgentBeforeTheFirstRunBegins(
            final boolean prompted, @TempDir Path dir) throws IOException {
        // Its container is up again and its log still shows the last run's end.
        final PoreloContext context = endedRunContext(dir, false);
        existing(STOPPED_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        runner.answering("{{.Id}}", context.recordedId("porelo-uc-shell"));
        LegacyTaskFixture.resolverAndProxy(
                context.paths().tasks().containerState("porelo-uc-shell"),
                context.paths().tasks().taskRecord("porelo-uc-shell"));
        final String prompt = prompted ? "go on" : null;
        final TaskLaunch first = rerunLaunch(context, dir, prompt);
        final TaskLaunch second = rerunLaunch(context, dir, prompt);
        final PrintedNotices said = new PrintedNotices(new PrintWriter(out), new PrintWriter(err));

        final LaunchExisting back = first.startExisting(said, false);
        assertThat(back).isNotNull();
        assertThat(back.action()).as("said: %s", err).isEqualTo("RESUME");
        assertThat(back.code()).as("said: %s", err).isZero();
        existing(RUNNING_SHELL);
        recordedTasks(context);
        final LaunchExisting between = second.startExisting(said, false);

        assertThat(between).isNotNull();
        assertThat(between.code())
                .as("the first start's agent is about to run: %s", err)
                .isNotZero();

        final int ran =
                withEchoingPodman(
                        dir,
                        () ->
                                (prompted
                                                ? first.runAgentInExisting(
                                                        "porelo-uc-shell", null, said)
                                                : first.runAgentFromInbox(
                                                        "porelo-uc-shell", null, said))
                                        .exitCode());
        assertThat(ran).as("the first start's own run: %s", err).isZero();
    }

    @Test
    void aStoppedUnattendedTaskGoneIntoWithoutATerminalIsNotHeldAgainstOtherStarts(
            @TempDir Path dir) throws IOException {
        // Held on, every other start was refused for as long as the session lasted.
        final PoreloContext context = endedRunContext(dir, false);
        existing(STOPPED_SHELL);
        final String project = projectFile(dir, MINIMAL);
        recordedTasks(context);
        runner.answering("{{.Id}}", context.recordedId("porelo-uc-shell"));
        LegacyTaskFixture.resolverAndProxy(
                context.paths().tasks().containerState("porelo-uc-shell"),
                context.paths().tasks().taskRecord("porelo-uc-shell"));

        final int code = startAt(context, false, "-p", project);

        assertThat(code).as("said: %s", err).isZero();
        assertThat(execCalls).as("the session it went into").hasSize(1);
        assertThatCode(
                        () ->
                                new TaskReservations(context)
                                        .checkClaim("uc", "shell", "porelo-uc-shell"))
                .as("no start holds it any more")
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aStartKeepsTheEndOfARunNothingSettledYet(final boolean up, @TempDir Path dir)
            throws IOException {
        // The next run's record took its place: that run was never counted.
        final PoreloContext context = endedRunContext(dir, true);
        existing(up ? RUNNING_SHELL : STOPPED_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        unsettled(context);
        Files.writeString(
                RunLimit.exitFile(
                        context.paths().tasks().containerState("porelo-uc-shell"), "aaaa"),
                "0\n");

        rerunLaunch(context, dir)
                .startExisting(
                        new PrintedNotices(new PrintWriter(out), new PrintWriter(err)), false);

        assertThat(new TaskRunRecords(context).since("uc", java.time.Instant.EPOCH).getFirst())
                .as("said: %s", err)
                .containsEntry("end", "done")
                .containsEntry("runs", 1L);
        assertThat(RunLimit.cleanUp(context.paths().tasks().containerState("porelo-uc-shell")))
                .as("not begun again, its clean-up is still to come")
                .isNotNull();
    }

    @Test
    void aStartWhileARunsEndCannotBeReadYetIsRefused(@TempDir Path dir) throws IOException {
        final PoreloContext context = endedRunContext(dir, false);
        existing(STOPPED_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        unsettled(context);

        final LaunchExisting refused =
                rerunLaunch(context, dir)
                        .startExisting(
                                new PrintedNotices(new PrintWriter(out), new PrintWriter(err)),
                                false);

        assertThat(refused).isNotNull();
        assertThat(refused.code()).as("said: %s", err).isEqualTo(75);
        assertThat(err.toString()).contains("ended just now");
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman start "));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aStartKeepsAnEndedRunThatLeftNoExitCodeInATaskStillUp(
            final boolean atItsLimit, @TempDir Path dir) throws IOException {
        // No client recorded, or a stop at the limit that did not go through: it was left open, and
        // the next run's record took its place.
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        unsettled(context);
        handedBack(context);
        if (atItsLimit) {
            RunLimit.ended(shellState(context), 30, java.time.Instant.now().minusSeconds(100));
        }

        final LaunchExisting started =
                rerunLaunch(context, dir)
                        .startExisting(
                                new PrintedNotices(new PrintWriter(out), new PrintWriter(err)),
                                false);

        assertThat(started).isNotNull();
        assertThat(started.action()).as("said: %s", err).isEqualTo("RERUN");
        assertThat(new TaskRunRecords(context).since("uc", java.time.Instant.EPOCH).getFirst())
                .as("the ended run is recorded before another takes its place")
                .containsEntry("runs", 1L)
                .hasEntrySatisfying("end", end -> assertThat(end).isNotNull());
        assertThat(
                        new org.fuin.porelo.app.taskstate.TaskResult(context.paths())
                                .taken("porelo-uc-shell"))
                .as("the file it handed back is kept")
                .isNotNull();
    }

    @Test
    void aStartIsRefusedWhileTheLastRunsFileCannotBeKept(@TempDir Path dir) throws IOException {
        // It was only warned of, the run was closed, and the next one wrote over its file.
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        unsettled(context);
        Files.writeString(RunLimit.exitFile(shellState(context), "aaaa"), "0\n");
        final Path box = handedBack(context);
        keepingFails(box);

        final LaunchExisting refused =
                rerunLaunch(context, dir)
                        .startExisting(
                                new PrintedNotices(new PrintWriter(out), new PrintWriter(err)),
                                false);

        assertThat(refused).isNotNull();
        assertThat(refused.reason()).as("said: %s", err).isEqualTo(StartRefusal.LAST_RUN_NOT_KEPT);
        assertThat(err.toString())
                .contains("The result of the last run of porelo-uc-shell could not be saved")
                .as("a person is told where it is")
                .contains(
                        "The file is still there, on the machine porelo-uc-shell runs on: "
                                + box.resolve("out.txt"));
        assertThat(box.resolve("out.txt")).hasContent("the last run's answer");
    }

    @Test
    void aStartIsRefusedAfterAWaitedRunWhoseFileCouldNotBeKept(@TempDir Path dir)
            throws IOException {
        // Its own start closed it although its file was only in the box, for the next to write
        // over.
        final PoreloContext context = endedRunContext(dir, true);
        final Path box = handedBack(context);
        Files.delete(box.resolve("out.txt"));
        keepingFails(box);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);
        final java.util.function.IntSupplier start =
                () -> startAt(context, false, "-p", project, "--detach", "--prompt", "go on");
        final String answers =
                "printf %s \"the last run's answer\" > '"
                        + box.resolve("out.txt")
                        + "'; echo ended";
        assertThat(withPodman(dir, answers, start)).as("said: %s", err).isZero();
        assertThat(err.toString()).contains("the file this task hands back could not be kept");

        final int next = withPodman(dir, "echo a second run", start);

        assertThat(next)
                .as("log: %s, said: %s", taskLog(context), err)
                .isEqualTo(StartRefusal.LAST_RUN_NOT_KEPT.exitCode());
        assertThat(taskLog(context)).as("no agent ran").isEqualTo("ended\n");
        assertThat(box.resolve("out.txt")).hasContent("the last run's answer");
    }

    @Test
    void aPromptedStartOfATaskAnotherStartBroughtUpMeanwhileIsRefused(@TempDir Path dir)
            throws IOException {
        // It had listed the task as stopped, and the daemon ran its prompt beside the first agent.
        final PoreloContext context = endedRunContext(dir, true);
        existing(STOPPED_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        LegacyTaskFixture.resolverAndProxy(
                shellState(context), context.paths().tasks().taskRecord("porelo-uc-shell"));
        runner.answering("{{.Id}}", context.recordedId("porelo-uc-shell"));
        final List<String> listed = broughtUpMeanwhile(context);

        final LaunchExisting second =
                rerunLaunch(context, dir)
                        .startExisting(
                                new PrintedNotices(new PrintWriter(out), new PrintWriter(err)),
                                false);

        assertThat(listed).as("the task came up in between").hasSize(1);
        assertThat(second).isNotNull();
        assertThat(second.code())
                .as("%s, on which the daemon runs the prompt; said: %s", second.action(), err)
                .isEqualTo(65);
        assertThat(err.toString()).contains("porelo-uc-shell is already running");
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "false, true, false",
        "true, true, false",
        "false, false, true",
        "true, false, true"
    })
    void aPersonGoingIntoATaskWhosePromptedRunWorksGetsNoSecondAgent(
            final boolean attach, final boolean waited, final boolean there, @TempDir Path dir)
            throws IOException {
        // Its waiter alone says so, or its agent alone, which goes on without its waiter.
        final PoreloContext context = endedRunContext(dir, true);
        recordSubagents(shellState(context), "preview", 0, org.fuin.porelo.wire.TaskMode.AGENT);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);
        recordedTasks(context);
        if (waited) {
            waitedOn(shellState(context));
        }
        if (there) {
            runner.answering(" top ", NO_AGENT_RUNS + "/usr/local/bin/preview -p do the work\n");
        }

        final int code =
                attach
                        ? execute(context, "task", "attach", "porelo-uc-shell")
                        : startAt(context, true, "-p", project);

        assertThat(code).as("said: %s", err).isZero();
        assertThat(execCalls).as("the person is let in").hasSize(1);
        assertThat(String.join(" ", execCalls.getFirst()))
                .as("with no agent beside the one that works, in a shell of their own")
                .doesNotContain("/usr/local/bin/preview", "tmux");
        assertThat(err.toString())
                .contains(
                        "The agent of porelo-uc-shell is working on a prompt, so this is only a"
                                + " shell. To reach the agent, leave and attach again once the run"
                                + " has ended.");
    }

    /**
     * Has another start bring the stopped task up and run its agent, once this one reserved it.
     *
     * @return One element once that happened.
     */
    private List<String> broughtUpMeanwhile(final PoreloContext context) {
        return broughtUpMeanwhile(context, command -> command.startsWith("ssh -V"));
    }

    private List<String> broughtUpMeanwhile(
            final PoreloContext context, final java.util.function.Predicate<String> when) {
        final List<String> listed = new ArrayList<>();
        beforeEachCommand =
                command -> {
                    // Asked once the task is reserved: the other start let go of it before.
                    if (listed.isEmpty() && when.test(command.describe())) {
                        listed.add(command.describe());
                        try {
                            existing(RUNNING_SHELL);
                            recordedTasks(context);
                            waitedOn(shellState(context));
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                        runner.answering(
                                " top ", NO_AGENT_RUNS + "/usr/local/bin/preview -p the first\n");
                    }
                };
        return listed;
    }

    @Test
    void aPersonsStartOfATaskAnotherStartBroughtUpMeanwhileGoesIntoIt(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = endedRunContext(dir, true);
        existing(STOPPED_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        LegacyTaskFixture.resolverAndProxy(
                shellState(context), context.paths().tasks().taskRecord("porelo-uc-shell"));
        runner.answering("{{.Id}}", context.recordedId("porelo-uc-shell"));
        final List<String> listed = broughtUpMeanwhile(context);

        final LaunchExisting second =
                rerunLaunch(context, dir, null)
                        .startExisting(
                                new PrintedNotices(new PrintWriter(out), new PrintWriter(err)),
                                true);

        assertThat(listed).as("the task came up in between").hasSize(1);
        assertThat(second).isNotNull();
        assertThat(second.code()).as("said: %s", err).isZero();
        assertThat(second.action()).isEqualTo("RUNNING");
    }

    @Test
    void aPromptedStartOfATaskBroughtUpRightBeforeItsResumeIsRefused(@TempDir Path dir)
            throws IOException {
        // Up only after the start had looked a second time: the resume is what finds it.
        final PoreloContext context = endedRunContext(dir, true);
        existing(STOPPED_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        LegacyTaskFixture.resolverAndProxy(
                shellState(context), context.paths().tasks().taskRecord("porelo-uc-shell"));
        runner.answering("{{.Id}}", context.recordedId("porelo-uc-shell"));
        final java.util.concurrent.atomic.AtomicInteger looks =
                new java.util.concurrent.atomic.AtomicInteger();
        final List<String> listed =
                broughtUpMeanwhile(
                        context,
                        command -> command.contains(" ps ") && looks.incrementAndGet() == 6);

        final LaunchExisting second =
                rerunLaunch(context, dir)
                        .startExisting(
                                new PrintedNotices(new PrintWriter(out), new PrintWriter(err)),
                                false);

        assertThat(listed).as("the task came up in between").hasSize(1);
        assertThat(second).isNotNull();
        assertThat(second.code()).as("%s; said: %s", second.action(), err).isEqualTo(65);
        assertThat(err.toString()).contains("porelo-uc-shell is already running");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anEndedRunNothingSettledKeepsItsOwnEndAtAStopOrAnAttach(
            final boolean attach, @TempDir Path dir) throws IOException {
        // It was closed as stopped, and neither its end nor its run was counted.
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        unsettled(context);
        Files.writeString(RunLimit.exitFile(shellState(context), "aaaa"), "0\n");

        if (attach) {
            assertThat(execute(context, "task", "attach", "porelo-uc-shell"))
                    .as("said: %s", err)
                    .isZero();
        } else {
            new TaskControl(context).stop("porelo-uc-shell");
        }

        assertThat(new TaskRunRecords(context).since("uc", java.time.Instant.EPOCH).getFirst())
                .containsEntry("runs", 1L)
                .containsEntry("end", "done");
        assertThat(RunLimit.cleanUp(shellState(context)))
                .as("nothing cleans up under the person, or after the stop")
                .isNull();
    }

    @Test
    void anEndedRunWhoseClientStillEndsIsNotSettledByAnAttach(@TempDir Path dir)
            throws IOException {
        // It writes the exit code in a moment, which may say failed where the log says finished.
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        unsettled(context);
        final ProcessHandle living = ProcessHandle.current().parent().orElseThrow();
        RunLimit.client(shellState(context), "aaaa", RunLimit.Waiter.of(living));

        assertThat(execute(context, "task", "attach", "porelo-uc-shell"))
                .as("said: %s", err)
                .isZero();

        assertThat(new TaskRunRecords(context).current("porelo-uc-shell").get("end")).isNull();
    }

    @Test
    void aResumeKeepsWhatTheLastRunLeftAndSaysWhichFileItCouldNot(@TempDir Path dir)
            throws IOException {
        // It closed the run unrecorded and forgot its file unsaid.
        final PoreloContext context = endedRunContext(dir, true);
        existing(STOPPED_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        LegacyTaskFixture.resolverAndProxy(
                shellState(context), context.paths().tasks().taskRecord("porelo-uc-shell"));
        runner.answering("{{.Id}}", context.recordedId("porelo-uc-shell"));
        unsettled(context);
        Files.writeString(RunLimit.exitFile(shellState(context), "aaaa"), "0\n");
        final Path box = handedBack(context);
        keepingFails(box);

        final int code =
                TaskResumeCommand.resume(
                        context,
                        "porelo-uc-shell",
                        new PrintWriter(out, true),
                        new PrintWriter(err, true),
                        null);

        assertThat(code).as("no agent starts, so nothing holds it: %s", err).isZero();
        assertThat(new TaskRunRecords(context).since("uc", java.time.Instant.EPOCH).getFirst())
                .as("the ended run is counted before the record opens again")
                .containsEntry("runs", 1L);
        assertThat(box.resolve("out.txt")).hasContent("the last run's answer");
        assertThat(err.toString())
                .contains(
                        "The result of the last run of porelo-uc-shell could not be saved: ",
                        ". The file is still there, on the machine porelo-uc-shell runs on: "
                                + box.resolve("out.txt"))
                .as("a resume opens no shell")
                .doesNotContain("only a shell");
    }

    /** Leaves a file the task's last run hands back in its box, not taken yet. */
    private static Path handedBack(final PoreloContext context) throws IOException {
        final var result = new org.fuin.porelo.app.taskstate.TaskResult(context.paths());
        result.prepare("porelo-uc-shell", "out.txt");
        final Path box = result.box("porelo-uc-shell");
        Files.writeString(box.resolve("out.txt"), "the last run's answer");
        return box;
    }

    /** Makes keeping the task's file fail, as a full disk does: its copy cannot be written. */
    private static void keepingFails(final Path box) throws IOException {
        Files.createDirectories(box.resolveSibling("taken.new").resolve("in-the-way"));
    }

    /** Records a run of the task that a live process waits on. */
    private static void waitedOn(final Path state) throws IOException {
        final ProcessHandle parent =
                ProcessHandle.current()
                        .parent()
                        .orElseThrow(() -> new IllegalStateException("a parent"));
        RunLimit.started(
                state,
                30,
                java.time.Instant.now().minusSeconds(60),
                new RunLimit.Waiter(
                        parent.pid(),
                        org.fuin.porelo.wire.ProcessStart.ticks(parent.pid()).orElse(null)));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(
            value = org.fuin.porelo.wire.TaskMode.class,
            names = {"UNATTENDED", "AGENT"})
    void goingIntoAStoppedTaskStartsNoAgentUntilItsFileCanBeKept(
            final org.fuin.porelo.wire.TaskMode mode, @TempDir Path dir) throws IOException {
        // An agent started in it could write over the one copy, which is in the box.
        final PoreloContext context = endedRunContext(dir, true);
        recordSubagents(shellState(context), "preview", 0, mode);
        existing(STOPPED_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        LegacyTaskFixture.resolverAndProxy(
                shellState(context), context.paths().tasks().taskRecord("porelo-uc-shell"));
        runner.answering("{{.Id}}", context.recordedId("porelo-uc-shell"));
        unsettled(context);
        Files.writeString(RunLimit.exitFile(shellState(context), "aaaa"), "0\n");
        final var result = new org.fuin.porelo.app.taskstate.TaskResult(context.paths());
        final Path box = handedBack(context);
        keepingFails(box);
        assertThatThrownBy(() -> result.take("porelo-uc-shell")).isInstanceOf(IOException.class);
        final TaskAttachCommand attach =
                new TaskAttachCommand() {
                    @Override
                    boolean offerToStart(
                            final PrintWriter asked,
                            final java.io.@org.jspecify.annotations.Nullable Console tty) {
                        return true;
                    }
                };
        attach.setContext(context);
        attach.terminal = () -> true;
        final CommandLine cmd = new CommandLine(attach);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        final int unsaved = cmd.execute("porelo-uc-shell");

        assertThat(unsaved).as("said: %s", err).isZero();
        assertThat(execCalls).as("the person is let in").hasSize(1);
        assertThat(box.resolve("out.txt")).hasContent("the last run's answer");
        assertThat(String.join(" ", execCalls.getFirst()))
                .as("with a shell alone")
                .doesNotContain("/usr/local/bin/preview");
        assertThat(err.toString().split(" could not be saved", -1))
                .as("said once: %s", err)
                .hasSize(2);
        if (mode == org.fuin.porelo.wire.TaskMode.AGENT) {
            assertThat(err.toString()).contains(ONLY_A_SHELL, FETCH_IT);
            assertThat(String.join(" ", execCalls.getFirst()))
                    .as("a shell of their own, not the session its agent comes up in")
                    .doesNotContain("tmux");
        }

        Files.delete(box.resolveSibling("taken.new").resolve("in-the-way"));
        execCalls.clear();
        existing(RUNNING_SHELL);
        recordedTasks(context);
        final int saved = cmd.execute("porelo-uc-shell");

        assertThat(saved).as("said: %s", err).isZero();
        assertThat(execCalls).hasSize(1);
        assertThat(String.join(" ", execCalls.getFirst()).contains("/usr/local/bin/preview"))
                .as("the agent of an attended task is back")
                .isEqualTo(mode == org.fuin.porelo.wire.TaskMode.AGENT);
    }

    /** What a person who gets no agent is told while the task's file is not kept. */
    private static final String ONLY_A_SHELL =
            "The result of the last run of porelo-uc-shell could not be saved, so this is only a"
                    + " shell: ";

    /** Where a shell finds that file, and what to do. */
    private static final String FETCH_IT =
            ". The file is /run/porelo/result/out.txt. Fix that, then leave and attach again.";

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(
            delimiter = '|',
            quoteCharacter = '"',
            value = {
                "head -c 1048577 /dev/zero|out.txt is larger than 1 MiB",
                "printf '\\001'|out.txt is not a readable text file",
                "printf good|",
                "rm -f|"
            })
    void aRunsEndSaysThatItsResultCanNeverBeSaved(
            final String writes,
            final @org.jspecify.annotations.Nullable String why,
            @TempDir Path dir)
            throws IOException {
        // It was dropped unsaid, and the next run wrote over it.
        final PoreloContext context = endedRunContext(dir, true);
        final Path file = handedBack(context).resolve("out.txt");
        Files.delete(file);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);
        final String written =
                writes.startsWith("rm") ? "rm -f '" + file + "'" : writes + " > '" + file + "'";

        final int code =
                withPodman(
                        dir,
                        written + "; echo ended",
                        () ->
                                startAt(
                                        context,
                                        false,
                                        "-p",
                                        project,
                                        "--detach",
                                        "--prompt",
                                        "go on"));

        assertThat(code).as("said: %s", err).isZero();
        if (why == null) {
            assertThat(err.toString()).doesNotContain("could not be saved");
        } else {
            assertThat(err.toString())
                    .contains(
                            "porelo: The result of porelo-uc-shell could not be saved: "
                                    + why
                                    + ". It is still there, on the machine porelo-uc-shell runs on: "
                                    + file
                                    + ". The next run can overwrite it.");
        }
    }

    @Test
    void aStartAtATerminalOfATaskUpWhoseFileCannotBeKeptStartsNoAgent(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = endedRunContext(dir, true);
        recordSubagents(shellState(context), "preview", 0, org.fuin.porelo.wire.TaskMode.AGENT);
        existing(RUNNING_SHELL);
        final Path box = handedBack(context);
        keepingFails(box);

        assertThat(startAt(context, true, "-p", projectFile(dir, MINIMAL)))
                .as("said: %s", err)
                .isZero();

        assertThat(execCalls).as("the person is let in").hasSize(1);
        assertThat(String.join(" ", execCalls.getFirst())).doesNotContain("/usr/local/bin/preview");
        assertThat(out.toString() + err).contains(ONLY_A_SHELL);
    }

    @Test
    void aSessionAskedForAtOnceIsNotStartedWhileTheLastRunsFileCannotBeKept(@TempDir Path dir)
            throws IOException {
        final String container = "porelo-uc-shell";
        final PoreloContext context = attendedTask(dir, container, null);
        keepingFails(handedBack(context));
        detachedStartExit = 0;

        final StartResult.Failed refused =
                AttendedSessionStart.start(context, container, "uc", OPENING, new Said());

        assertThat(detachedStarts).as("no agent beside the one copy").isEmpty();
        assertThat(refused).isNotNull();
        assertThat(context.paths().tasks().containerState(container).resolve("opening"))
                .as("kept for the next attach")
                .hasContent(OPENING);
    }

    private static void unsettled(final PoreloContext context) throws IOException {
        new TaskRunRecords(context)
                .started(
                        "porelo-uc-shell",
                        "uc",
                        null,
                        java.util.Map.of(),
                        "preview",
                        null,
                        "default");
        RunLimit.started(
                context.paths().tasks().containerState("porelo-uc-shell"),
                30,
                java.time.Instant.now().minusSeconds(60),
                GONE_WAITER,
                new RunLimit.Run("aaaa", MachineBoot.current(), true));
    }

    /** A start of the task with a prompt, as the command line or the daemon makes one. */
    private static TaskLaunch rerunLaunch(PoreloContext context, Path dir) {
        return rerunLaunch(context, dir, "go on");
    }

    private static TaskLaunch rerunLaunch(
            PoreloContext context, Path dir, @org.jspecify.annotations.Nullable String prompt) {
        return new TaskLaunch(context, rerunRequest(dir, prompt));
    }

    private static LaunchRequest rerunRequest(
            Path dir, @org.jspecify.annotations.Nullable String prompt) {
        return LaunchRequest.builder()
                .task("shell")
                .projectFile(dir.resolve("project.yml"))
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .tokenHours(8)
                .upstream(null)
                .noGate(true)
                .dryRun(false)
                .clearance("deny")
                .keep(true)
                .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                .prompt(prompt)
                .minutes(1)
                .repository("uc")
                .build();
    }

    /**
     * A machine with the preview agent and its unattended task, whose log ends with its agent's end
     * line, quiet for two minutes or written just now.
     */
    private PoreloContext endedRunContext(Path dir, boolean quiet) throws IOException {
        return endedRunContext(dir, quiet, "");
    }

    private PoreloContext endedRunContext(Path dir, boolean quiet, String declared)
            throws IOException {
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview", declared);
        recordSubagents(context, "preview", 0);
        final Path log =
                Files.writeString(
                        context.paths()
                                .tasks()
                                .containerState("porelo-uc-shell")
                                .resolve("task.log"),
                        "ended\n");
        if (quiet) {
            Files.setLastModifiedTime(
                    log,
                    java.nio.file.attribute.FileTime.from(
                            java.time.Instant.now().minusSeconds(120)));
        }
        runner.answering(" top ", NO_AGENT_RUNS);
        return context;
    }

    /** The processes of a task's container in which no agent runs, as podman's table lists them. */
    private static final String NO_AGENT_RUNS =
            "COMMAND\n"
                    + "/run/podman-init -- sleep infinity\n"
                    + "sleep infinity\n"
                    + "tmux new-session -A -s porelo\n"
                    + "/bin/bash\n";

    @Test
    void aTaskWhoseLimitEndedItsRunWhileItsAgentStillRunsIsAlreadyRunning(@TempDir Path dir)
            throws IOException {
        // The end at the limit is recorded before the stop, and a stop that failed left the agent
        // running: a second one was started beside it.
        final PoreloContext context = endedRunContext(dir, true);
        final Path state = context.paths().tasks().containerState("porelo-uc-shell");
        Files.writeString(state.resolve("task.log"), "working\n");
        RunLimit.started(state, 30, java.time.Instant.now().minusSeconds(1900), GONE_WAITER);
        RunLimit.ended(state, 30, java.time.Instant.now().minusSeconds(100));
        runner.answering(" top ", NO_AGENT_RUNS + "/usr/local/bin/preview -p do the work\n");

        assertRefusedAsRunning(context, dir, "working\n");
    }

    @Test
    void aTaskWhoseLogReadsAsEndedWhileItsRunIsStillWaitedOnIsAlreadyRunning(@TempDir Path dir)
            throws IOException {
        // A log that reads as ended and was quiet is not a run that ended while its waiter waits.
        final PoreloContext context = endedRunContext(dir, true);
        final Path state = context.paths().tasks().containerState("porelo-uc-shell");
        final ProcessHandle parent =
                ProcessHandle.current()
                        .parent()
                        .orElseThrow(() -> new IllegalStateException("a parent"));
        RunLimit.started(
                state,
                30,
                java.time.Instant.now().minusSeconds(60),
                new RunLimit.Waiter(
                        parent.pid(),
                        org.fuin.porelo.wire.ProcessStart.ticks(parent.pid()).orElse(null)));

        assertRefusedAsRunning(context, dir, "ended\n");
    }

    @Test
    void aTaskWhoseAgentAPersonRunsInItsSessionIsAlreadyRunning(@TempDir Path dir)
            throws IOException {
        // An agent run in the task's session writes no log, and an earlier run's log read as ended.
        final PoreloContext context = endedRunContext(dir, true);
        runner.answering(" top ", NO_AGENT_RUNS + "/usr/bin/node /usr/local/bin/preview\n");

        assertRefusedAsRunning(context, dir, "ended\n");
    }

    @Test
    void aTaskWhoseAgentRunsBehindAnInterpretersOptionsIsAlreadyRunning(@TempDir Path dir)
            throws IOException {
        // Its path was the fourth word, and only the first three were read.
        final PoreloContext context = endedRunContext(dir, true);
        runner.answering(
                " top ",
                NO_AGENT_RUNS
                        + "/usr/bin/node --enable-source-maps --no-warnings /opt/preview.mjs\n");

        assertRefusedAsRunning(context, dir, "ended\n");
    }

    @Test
    void aTmuxThatNamesTheAgentItStartedIsNotTheAgentRunning(@TempDir Path dir) throws IOException {
        // The session's tmux names the agent on its command line, which is no agent running.
        final PoreloContext context = endedRunContext(dir, true);
        runner.answering(
                " top ", NO_AGENT_RUNS + "tmux new-session -d -s porelo /usr/local/bin/preview\n");
        assertThat(RunEndedReading.works(context, "porelo-uc-shell"))
                .as("a window may offer the next run")
                .isFalse();
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);

        final int code =
                withEchoingPodman(
                        dir,
                        () ->
                                startAt(
                                        context,
                                        false,
                                        "-p",
                                        project,
                                        "--detach",
                                        "--prompt",
                                        "read the refusal"));

        assertThat(code).as("said: %s", err).isZero();
        assertThat(err.toString()).doesNotContain("already running");
        assertThat(taskLog(context)).contains("preview read the refusal");
    }

    @Test
    void aTaskWhoseProcessesCannotBeReadIsAlreadyRunning(@TempDir Path dir) throws IOException {
        // What cannot be read is no proof that nothing runs.
        final PoreloContext context = endedRunContext(dir, true);
        runner.failing(" top ", 125, "Error: no such container\n");

        assertRefusedAsRunning(context, dir, "ended\n");
    }

    @Test
    void aTaskWhoseRunLimitRecordCannotBeReadIsAlreadyRunning(@TempDir Path dir)
            throws IOException {
        // A record that cannot be read may name a waiter that still waits.
        final PoreloContext context = endedRunContext(dir, true);
        Files.writeString(
                context.paths().tasks().containerState("porelo-uc-shell").resolve(RunLimit.GIVEN),
                "{\"minutes\": 30, \"waiterPid\":");

        assertRefusedAsRunning(context, dir, "ended\n");
    }

    @Test
    void aRunThatEndsIsClosedWithItsEnd(@TempDir Path dir) throws IOException {
        final PoreloContext context = endedRunContext(dir, true);
        final Path state = context.paths().tasks().containerState("porelo-uc-shell");
        new TaskRunRecords(context)
                .started(
                        "porelo-uc-shell",
                        "uc",
                        null,
                        java.util.Map.of(),
                        "preview",
                        null,
                        "default");
        runner.answering("systemctl is-system-running", "running\n");

        assertThat(runAgain(context, dir)).as("said: %s", err).isZero();

        assertThat(workRecord(context)).containsEntry("end", "done");
        assertThat(RunLimit.open(state)).as("closed").isNull();
        assertThat(RunLimit.mayBeWaitedOn(state, waiter -> true)).isFalse();
    }

    @Test
    void aRunThatEndsAsTheMachineGoesDownIsLeftOpen(@TempDir Path dir) throws IOException {
        // A shutdown ends the client and the agent while the waiter still waits: it recorded the
        // run as failed, though nothing but the restart interrupted it.
        final PoreloContext context = endedRunContext(dir, true);
        final Path state = context.paths().tasks().containerState("porelo-uc-shell");
        new TaskRunRecords(context)
                .started(
                        "porelo-uc-shell",
                        "uc",
                        null,
                        java.util.Map.of(),
                        "preview",
                        null,
                        "default");
        Files.createDirectories(
                new TaskRepositories(context.paths(), "porelo-uc-shell").directory(true));
        runner.answering("systemctl is-system-running", "stopping\n");

        assertThat(runAgain(context, dir)).as("said: %s", err).isZero();
        assertThat(taskLog(context)).as("it ran").contains("go on");

        assertThat(workRecord(context).get("endedAt")).as("said: %s", err).isNull();
        final RunLimit.Open open = RunLimit.open(state);
        assertThat(open).isNotNull();
        assertThat(open.waited(state, waiter -> true)).as("let go").isFalse();
        assertThat(runner.invocations().stream().map(command -> command.describe()))
                .as("its task is neither stopped nor removed")
                .noneMatch(
                        line -> line.startsWith("podman rm ") || line.startsWith("podman stop "));
    }

    @Test
    void aRunWhoseWaitIsInterruptedIsLeftOpenWithItsTask(@TempDir Path dir) throws Exception {
        // The agent goes on: its task was stopped under it, and a half-written result kept.
        final PoreloContext context = endedRunContext(dir, true);
        final Path state = context.paths().tasks().containerState("porelo-uc-shell");
        new TaskRunRecords(context)
                .started(
                        "porelo-uc-shell",
                        "uc",
                        null,
                        java.util.Map.of(),
                        "preview",
                        null,
                        "default");
        Files.createDirectories(
                new TaskRepositories(context.paths(), "porelo-uc-shell").directory(true));
        runner.answering("systemctl is-system-running", "running\n");
        final Thread waiting = Thread.currentThread();
        final java.util.concurrent.atomic.AtomicBoolean gaveUp =
                new java.util.concurrent.atomic.AtomicBoolean();
        // The helper interrupts only while the run is inside startAt, under this lock, so an
        // interrupt can never reach the test's own join after it.
        final Object inRun = new Object();
        final boolean[] running = {true};
        final java.util.concurrent.atomic.AtomicBoolean delivered =
                new java.util.concurrent.atomic.AtomicBoolean();
        final Thread interrupting =
                Thread.ofPlatform()
                        .daemon()
                        .start(
                                () -> {
                                    final long deadline =
                                            System.nanoTime()
                                                    + java.time.Duration.ofSeconds(30).toNanos();
                                    while (RunLimit.open(state) == null
                                            || RunLimit.open(state).client() == null) {
                                        if (System.nanoTime() > deadline) {
                                            // Released rather than waited on for ever: the test
                                            // fails below, with the reason.
                                            gaveUp.set(true);
                                            break;
                                        }
                                        Thread.onSpinWait();
                                    }
                                    synchronized (inRun) {
                                        if (running[0]) {
                                            delivered.set(true);
                                            waiting.interrupt();
                                        }
                                    }
                                });

        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);
        final int code =
                withPodman(
                        dir,
                        "sleep 5",
                        () ->
                                startAt(
                                        context,
                                        false,
                                        "-p",
                                        project,
                                        "--detach",
                                        "--prompt",
                                        "go on"));
        synchronized (inRun) {
            running[0] = false;
        }
        boolean joined = false;
        while (!joined) {
            try {
                interrupting.join();
                joined = true;
            } catch (InterruptedException ex) {
                // Not ours to end the test with: the assertions below say what went wrong.
            }
        }
        Thread.interrupted();

        assertThat(delivered.get())
                .as("the interrupt reached the run while it was open, not after it; said: %s", err)
                .isTrue();
        assertThat(gaveUp.get())
                .as("the run opened its client within 30 seconds; said: %s", err)
                .isFalse();
        assertThat(code).as("said: %s", err).isNotZero();
        assertThat(err.toString())
                .as("its task's end is not even begun")
                .doesNotContain("cleaning up after it");
        assertThat(workRecord(context).get("endedAt")).as("said: %s", err).isNull();
        assertThat(RunLimit.open(state)).isNotNull();
        assertThat(runner.invocations().stream().map(command -> command.describe()))
                .as("its task is neither stopped nor removed")
                .noneMatch(
                        line -> line.startsWith("podman rm ") || line.startsWith("podman stop "));
    }

    @Test
    void aRunWhoseClientIsGoneIsSettledOnceItsAgentRunsNoMore(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = endedRunContext(dir, true);
        final String container = "porelo-uc-shell";
        final Path state = context.paths().tasks().containerState(container);
        new TaskRunRecords(context)
                .started(container, "uc", null, java.util.Map.of(), "preview", null, "");
        RunLimit.started(
                state,
                30,
                java.time.Instant.now().minusSeconds(60),
                GONE_WAITER,
                new RunLimit.Run("aaaa", MachineBoot.current(), true));
        RunLimit.client(state, "aaaa", GONE_WAITER);
        final RunSettling settling =
                new RunSettling(
                        context,
                        line -> {},
                        java.time.Instant::now,
                        RunLimit.Waiter::alive,
                        MachineBoot::current,
                        new AgentEnding(
                                new org.fuin.porelo.runtime.Podman(runner),
                                java.time.Clock.systemUTC(),
                                (agent, lines) -> null));

        runner.answering(" top ", NO_AGENT_RUNS + "/usr/local/bin/preview -p do the work\n");
        assertThat(settling.settle(container, true)).as("its agent goes on").isFalse();

        runner.answering(" top ", NO_AGENT_RUNS);
        assertThat(settling.settle(container, true)).as("nothing of it runs").isTrue();
        assertThat(workRecord(context))
                .as("nobody saw how it ended, and its log does not say")
                .containsEntry("end", "stopped");
    }

    private static java.util.Map<String, Object> workRecord(PoreloContext context)
            throws IOException {
        return new TaskRunRecords(context).since("uc", java.time.Instant.EPOCH).getFirst();
    }

    /** Runs the up task's agent again, with a client that ends at once. */
    private int runAgain(PoreloContext context, Path dir) throws IOException {
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);
        return withEchoingPodman(
                dir, () -> startAt(context, false, "-p", project, "--detach", "--prompt", "go on"));
    }

    /** A waiter that is gone: no process has this pid. */
    private static final RunLimit.Waiter GONE_WAITER = new RunLimit.Waiter(Integer.MAX_VALUE, 1L);

    /** Starts the up task with a prompt and finds it refused as running, with nothing run. */
    private void assertRefusedAsRunning(PoreloContext context, Path dir, String log)
            throws IOException {
        assertThat(RunEndedReading.works(context, "porelo-uc-shell"))
                .as("a window is told what the start would say")
                .isTrue();
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);

        final int code =
                withEchoingPodman(
                        dir,
                        () ->
                                startAt(
                                        context,
                                        false,
                                        "-p",
                                        project,
                                        "--detach",
                                        "--prompt",
                                        "read the refusal"));

        assertThat(code).as("said: %s", err).isEqualTo(65);
        assertThat(err.toString()).contains("porelo-uc-shell is already running");
        assertThat(taskLog(context)).as("nothing was run").isEqualTo(log);
    }

    /** Runs a start with a podman that writes what it was asked to run into the task's log. */
    private static int withEchoingPodman(Path dir, java.util.function.IntSupplier start)
            throws IOException {
        return withPodman(dir, "echo \"$@\"", start);
    }

    private static int withPodman(Path dir, String script, java.util.function.IntSupplier start)
            throws IOException {
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\n" + script + "\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        try {
            return start.getAsInt();
        } finally {
            if (standIn == null) {
                System.clearProperty(org.fuin.porelo.runtime.Podman.NAMED);
            } else {
                System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
            }
        }
    }

    @Test
    void aScriptsStartOnARunningTaskSaysItRunsAndEndsAsBefore(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        existing(RUNNING_SHELL);

        assertThat(startAt(context, false, "-p", projectFile(dir, MINIMAL)))
                .as("said: %s", err)
                .isEqualTo(65);
        assertThat(err.toString())
                .contains("porelo-uc-shell is already running")
                .contains("porelo task attach porelo-uc-shell");
        assertThat(execCalls).isEmpty();
    }

    @Test
    void aStartOnARunningTaskWithHooksAnUpgradeLeftBehindStillFindsItRunning(@TempDir Path dir)
            throws IOException {

        // Hooks to repair hid the task from the start, which went on to make it again beside the
        // one running: a second broker took over its records, and the create that failed on the
        // taken name then stopped the running task.
        final PoreloContext context = context(dir, true);
        existing(RUNNING_SHELL);
        final Path descriptor =
                dir.resolve("config/containers/oci/hooks.d/porelo-hook-nft-poststop.json");
        Files.writeString(descriptor, "{\"version\":\"1.0.0\",\"hook\":{}}");

        assertThat(startAt(context, false, "-p", projectFile(dir, MINIMAL)))
                .as("said: %s", err)
                .isEqualTo(65);
        assertThat(err.toString()).contains("porelo-uc-shell is already running");
        assertThat(runner.lines())
                .as("nothing is made for it again: %s", runner.lines())
                .noneMatch(line -> line.contains("podman create"))
                .noneMatch(line -> line.contains("podman stop"));
        assertThat(Files.readString(descriptor))
                .as("and its hooks are brought up to date all the same")
                .contains("porelo-hook-nft");
    }

    @Test
    void startingATaskWithoutNamingARepositoryIsRefused(@TempDir Path dir) throws IOException {

        final CommandLine cmd = PoreloCli.commandLine(context(dir, true));
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        // No --repository, and the project has exactly one. Porelo still does not pick: a project
        // that grew a second repository would otherwise silently change what this command does.
        final int code =
                cmd.execute(
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "--detach",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).isEqualTo(64);
        // And the refusal is one somebody can act on without opening the file.
        assertThat(err.toString()).contains("--repository").contains("uc");
        // Unnamed, the task has no name yet: a hint that put one in suggested 'shell', a name
        // nobody chose.
        assertThat(err.toString()).doesNotContain("task start shell");
    }

    @Test
    void anUnnamedStartIsNamedAfterItsRepositoryAndSaysSo(@TempDir Path dir) throws IOException {

        final CommandLine cmd = PoreloCli.commandLine(context(dir, true));
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        cmd.execute(
                "task",
                "start",
                "--attach",
                "shell",
                "--detach",
                "-p",
                projectFile(dir, MINIMAL),
                "--repository",
                "uc");

        assertThat(out.toString()).contains("task           uc - named after its repository");
        assertThat(String.join("\n", runner.lines()))
                .contains("porelo-uc_uc")
                .doesNotContain("porelo-uc_shell");
    }

    private PoreloContext twoAgentsOneSignedIn(Path dir) throws IOException {
        final PoreloContext context = previewContext(dir, true);
        AgentChoiceTest.provider(context, "alpha", "spoken");
        AgentChoiceTest.provider(context, "beta", "spoken");
        AgentChoiceTest.installed(context, "first", AgentChoiceTest.NOT_SIGNED_IN);
        AgentChoiceTest.installed(context, "second", AgentChoiceTest.SIGNED_IN_BETA);
        return context;
    }

    /**
     * A person with no organization and nothing to follow still starts an offline project: the file
     * written in its place is the whole registration, so losing this would leave them no way in.
     */
    @Test
    void anOfflineProjectWrittenInItsPlaceStartsByItsName(@TempDir Path dir) throws IOException {

        final PoreloContext context = previewContext(dir);
        final Path file = context.paths().projects().defaultProjectFile("off");
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                """
                project:
                  name: "off"
                  security_class: "offline"
                image:
                  from: "ubuntu:24.04"
                """);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        "off",
                        "--repository",
                        "off",
                        "--dry-run");

        assertThat(code).as(err.toString()).isZero();
        assertThat(out.toString()).contains("security class offline");
    }

    @Test
    void aDryRunNamesTheAgentFoundSignedInAndWhere(@TempDir Path dir) throws IOException {

        final PoreloContext context = twoAgentsOneSignedIn(dir);

        final int code =
                execute(context, "task", "start", "-p", projectFile(dir, MINIMAL), "--dry-run");

        assertThat(code).as(err.toString()).isZero();
        assertThat(out.toString())
                .contains("agent second, provider beta (subscription), found in /home/x/.tool/in");
    }

    @Test
    void aDryRunNamesAnAgentSignedInThroughTheVault(@TempDir Path dir) throws IOException {

        // Prevents the start saying "not found signed in" of an agent the vault's credential
        // serves.
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.fuin.porelo.vault.KernelKeyring.available(), "no kernel keyring here");
        final PoreloContext context = previewContext(dir, true);
        AgentChoiceTest.provider(context, "alpha", "spoken");
        AgentChoiceTest.installed(context, "only", AgentChoiceTest.NOT_SIGNED_IN);
        final org.fuin.porelo.vault.KernelKeyring keyring =
                AgentChoiceTest.openVault(
                        context,
                        java.util.Map.of(
                                "alpha", org.fuin.porelo.vault.VaultEntry.of("made-up-value")));

        try {
            final int code =
                    execute(context, "task", "start", "-p", projectFile(dir, MINIMAL), "--dry-run");

            assertThat(code).as(err.toString()).isZero();
            assertThat(out.toString())
                    .as("the chosen agent's line names the vault and its provider")
                    .contains("agent only, signed in through the Porelo-Vault to alpha");
        } finally {
            keyring.forget();
        }
    }

    @Test
    void aDryRunSettlesTheModelForTheProviderTheAgentWasFoundSignedInTo(@TempDir Path dir)
            throws IOException {

        // Settled for the agent's default provider instead, a dry run would promise a start the
        // start then refuses.
        final PoreloContext context = twoAgentsOneSignedIn(dir);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL + "providers:\n  beta:\n    model: \"model-a\"\n"),
                        "--dry-run");

        assertThat(code)
                .as("beta's model, for an agent that takes none, is refused: %s", err)
                .isEqualTo(2);
    }

    @Test
    void aStartWithoutTheCredentialNamesTheImportForTheProviderFound(@TempDir Path dir)
            throws IOException {

        // Named under another provider, the import would store what the task then does not find.
        final PoreloContext context = twoAgentsOneSignedIn(dir);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--prompt",
                        "work");

        assertThat(code).as(out + "\n" + err).isEqualTo(69);
        assertThat(out.toString()).contains("agent second, provider beta");
        assertThat(err.toString()).contains("porelo vault import second --provider beta");
    }

    @Test
    void anAgentAPersonPicksIsSaidWithTheProviderFoundForIt(@TempDir Path dir) throws IOException {

        // They picked the agent; the provider its finding brings may not be its default.
        final PoreloContext context = previewContext(dir, true);
        AgentChoiceTest.provider(context, "alpha", "spoken");
        AgentChoiceTest.provider(context, "beta", "spoken");
        AgentChoiceTest.installed(context, "first", AgentChoiceTest.SIGNED_IN_BETA);
        AgentChoiceTest.installed(context, "second", "SIGNED_IN,true,alpha,API_KEY,/home/x/a");
        projectFile(dir, MINIMAL);
        final PrintWriter said = new PrintWriter(err, true);

        final LaunchRequest launchRequest =
                LaunchRequest.builder()
                        .task("t")
                        .projectFile(dir.resolve("project.yml"))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("prompt")
                        .keep(true)
                        .mode(org.fuin.porelo.wire.TaskMode.AGENT)
                        .prompt("work")
                        .minutes(60)
                        .repository("uc")
                        .build();
        new TaskLaunch(
                        context,
                        launchRequest,
                        new StartSteps(step -> {}, said),
                        LaunchOptions.builder(launchRequest)
                                .offering(new Offer(question -> "1", false, false, said))
                                .build())
                .launch(new PrintedNotices(new PrintWriter(out, true), said), running -> 0)
                .exitCode();

        assertThat(out.toString()).as(err.toString()).contains("agent first, provider beta");
    }

    @Test
    void aDryRunNeedsNoRepositoryBecauseItStartsNothing(@TempDir Path dir) throws IOException {

        // The refusal protects against starting a task on a guessed repository; a dry run starts
        // nothing. What it reports without one is the project-level plan - the project's own block,
        // which is true of every repository because a repository only ever ADDS to it.
        final CommandLine cmd = PoreloCli.commandLine(context(dir, true));
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        final int code =
                cmd.execute("task", "start", "-p", projectFile(dir, TWO_REPOSITORIES), "--dry-run");

        assertThat(code).isZero();
        // And it says which plan this is, or a project-level answer reads as a task's.
        assertThat(out.toString()).contains("every repository");
    }

    @Test
    void namingARepositoryTheProjectDoesNotHaveIsRefusedByName(@TempDir Path dir)
            throws IOException {

        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--repository",
                        "nowhere",
                        "--dry-run");

        assertThat(code).isEqualTo(64);
        assertThat(err.toString()).contains("nowhere").contains("uc");
    }

    /**
     * Writes a project file and records where it is, then answers its NAME.
     *
     * <p>Commands take a project name now, and a name resolves through what this machine knows: the
     * judged clone of a placed project, then where a task last read one. A fixture that only wrote
     * a file into a temporary directory would be a project this machine has never heard of - which
     * is exactly what the refusal is for, and not what these tests are about.
     */
    private String projectFile(Path dir, String content) throws IOException {
        final Path file = dir.resolve("project.yml");
        Files.writeString(file, content);
        // Read out of the text rather than through the reader: one of these fixtures is a file the
        // reader refuses on purpose, and it still has to be a project this machine can name.
        final java.util.regex.Matcher named =
                java.util.regex.Pattern.compile("(?m)^\\s+name:\\s*\"?([a-z0-9-]+)\"?")
                        .matcher(content);
        final String name = named.find() ? named.group(1) : "uc";
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(
                dir.resolve("data/porelo/projects").resolve(name), file.toAbsolutePath() + "\n");
        return name;
    }

    private static final String WITH_PARAMETERS =
            MINIMAL
                    + """
                    parameters:
                      type:
                        values: [feature, bugfix]
                        default: feature
                      ticket:
                        pattern: "[A-Z]+-[0-9]+"
                        env: "TASK_TICKET"
                      label:
                        required: false
                    """;

    @Test
    void eachValueIsSettledFromTheWaysItWasGivenAndShownWithItsOrigin(@TempDir Path dir)
            throws IOException {

        // The command line wins over a file, a file over the shell, the shell over a default.
        final Path file = dir.resolve("values.yml");
        Files.writeString(file, "ticket: FILE-1\nlabel: from-the-file\n");
        final int code =
                execute(
                        context(dir, true, name -> "TASK_TICKET".equals(name) ? "ENV-1" : null),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_PARAMETERS),
                        "--set-env",
                        "--set-file",
                        file.toString(),
                        "--set",
                        "ticket=CLI-1",
                        "--dry-run");

        assertThat(code).as(err.toString()).isZero();
        assertThat(out.toString())
                .contains("value          type=feature (default)")
                .contains("value          ticket=CLI-1 (command line)")
                .contains("value          label=from-the-file (file " + file + ")");
    }

    // Harm: a value read from the shell by a bare --set is recorded as typed on the command line,
    // so the record and the guide give the wrong source for where a branch's ticket came from.
    @Test
    void aBareSetTakesTheValueFromTheShellAndSaysItCameFromTheEnvironment(@TempDir Path dir)
            throws IOException {
        final int code =
                execute(
                        context(dir, true, name -> "TASK_TICKET".equals(name) ? "CD-34" : null),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_PARAMETERS),
                        "--set",
                        "ticket",
                        "--dry-run");

        assertThat(code).as(err.toString()).isZero();
        assertThat(out.toString())
                .contains("value          ticket=CD-34 (environment)")
                .doesNotContain("(command line)");
    }

    private static final String WITH_LIST =
            MINIMAL
                    + """
                    parameters:
                      CUSTOMER:
                        list: true
                    """;

    @Test
    void aSetFileListIsTakenEntryByEntryAndOneThatIsNoStringIsRefused(@TempDir Path dir)
            throws IOException {
        final Path good = dir.resolve("good.yml");
        Files.writeString(good, "CUSTOMER: [acme, globex]\n");
        final Path bad = dir.resolve("bad.yml");
        Files.writeString(bad, "CUSTOMER: [acme, 7]\n");
        final PoreloContext context = context(dir, true);

        final int ok =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_LIST),
                        "--set-file",
                        good.toString(),
                        "--dry-run");

        assertThat(ok).as(err.toString()).isZero();
        assertThat(out.toString()).contains("value          CUSTOMER=acme,globex (file " + good);

        out.getBuffer().setLength(0);
        err.getBuffer().setLength(0);
        final int refused =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_LIST),
                        "--set-file",
                        bad.toString(),
                        "--dry-run");

        assertThat(refused).isEqualTo(64);
        assertThat(err.toString()).contains("an entry of 'CUSTOMER' is not a string");
    }

    // Harm: a value given twice for a parameter that takes one is read as the first, or as both, so
    // a task is named and branched from a value the person had already replaced.
    @Test
    void aParameterThatIsNoListKeepsTheLastValueGivenAndAListKeepsAll(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);

        final int single =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_PARAMETERS),
                        "--set",
                        "ticket=AB-1",
                        "--set",
                        "ticket=CD-2",
                        "--dry-run");

        assertThat(single).as(err.toString()).isZero();
        assertThat(out.toString())
                .contains("value          ticket=CD-2 (command line)")
                .doesNotContain("AB-1");

        out.getBuffer().setLength(0);
        final int list =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_LIST),
                        "--set",
                        "CUSTOMER=acme",
                        "--set",
                        "CUSTOMER=globex",
                        "--dry-run");

        assertThat(list).as(err.toString()).isZero();
        assertThat(out.toString()).contains("value          CUSTOMER=acme,globex (command line)");
    }

    // Harm: a list's values reach the task in some other shape than the one its guide and the
    // gate's trailers are made from, so the task reads one value where it was given two.
    @Test
    void aListParametersValuesReachTheTasksVariableJoinedByNewlinesAndItsGuideShowsOneLineEach(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "--detach",
                "-p",
                projectFile(dir, WITH_LIST),
                "--set",
                "CUSTOMER=acme",
                "--set",
                "CUSTOMER=globex");

        assertThat(runner.only("create").environment())
                .containsEntry("PORELO_PARAM_CUSTOMER", "acme\nglobex");
        final String guide =
                Files.readString(new TaskGuide(context.paths(), "porelo-uc_shell").file());
        assertThat(guide)
                .contains("- `CUSTOMER`, in `$PORELO_PARAM_CUSTOMER`, one value per line:")
                .contains("  - `acme`\n")
                .contains("  - `globex`\n");
    }

    // Harm: a value holding a line break, given to a list, splits into two values at the task's
    // variable and one of them is a trailer nobody asked for.
    @Test
    void aListValueHoldingANewlineIsRefusedAsAControlCharacter(@TempDir Path dir)
            throws IOException {
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_LIST),
                        "--set",
                        "CUSTOMER=a\nb",
                        "--dry-run");

        assertThat(code).isEqualTo(64);
        assertThat(err.toString()).contains("control character");
    }

    private static final String WITH_BRANCH =
            WITH_PARAMETERS
                    + """
                    branch:
                      template: "{type}/porelo/{task}"
                      pattern: "^(feature|bugfix)/porelo/[a-z0-9-]+$"
                    """;

    @Test
    void aTasksBranchIsMadeByTheProjectsSchemeAndShownBeforeAnythingExists(@TempDir Path dir)
            throws IOException {
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_BRANCH),
                        "--set",
                        "type=bugfix",
                        "--dry-run");

        assertThat(code).as(err.toString()).isZero();
        assertThat(out.toString()).contains("branch         bugfix/porelo/shell");
    }

    @Test
    void aProjectWithoutABlockNamesItsTasksBranchAsToday(@TempDir Path dir) throws IOException {
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_PARAMETERS),
                        "--dry-run");

        assertThat(code).as(err.toString()).isZero();
        assertThat(out.toString()).contains("branch         porelo/shell");
    }

    @Test
    void aBranchThePatternRefusesCreatesNothing(@TempDir Path dir) throws IOException {
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_BRANCH),
                        "--branch",
                        "main");

        assertThat(code).isEqualTo(64);
        assertThat(err.toString())
                .contains("'main' is not one the project's branch.pattern")
                .contains("nothing was created");
        assertThat(runner.invocations())
                .as("no container made")
                .noneMatch(command -> command.arguments().contains("create"));
    }

    @Test
    void aTaskRecordsItsBranchAndABranchAnotherTaskHoldsIsRefused(@TempDir Path dir)
            throws IOException {

        // Two tasks of one repository on one branch would pass their work on onto one, and one
        // would move the other's.
        final PoreloContext context = context(dir, true);
        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "--detach",
                "-p",
                projectFile(dir, WITH_BRANCH),
                "--set",
                "type=bugfix");
        assertThat(
                        Files.readString(
                                dir.resolve("state/porelo/tasks/porelo-uc_shell")
                                        .resolve(org.fuin.porelo.wire.TaskProfile.FILE)))
                .contains("\"forgeBranch\":\"bugfix/porelo/shell\"");

        runner.answering(
                "ps", "porelo-uc_shell\tUp 4 minutes\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        err.getBuffer().setLength(0);
        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "other",
                        "--attach",
                        "shell",
                        "--detach",
                        "-p",
                        projectFile(dir, WITH_BRANCH),
                        "--branch",
                        "bugfix/porelo/shell");

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString()).contains("porelo-uc_shell's already");
    }

    @Test
    void aValueTheDeclarationDoesNotAllowCreatesNothing(@TempDir Path dir) throws IOException {

        // Refused before anything exists: no container, no state, no gate.
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_PARAMETERS),
                        "--set",
                        "type=hotfix");

        assertThat(code).isEqualTo(64);
        assertThat(err.toString()).contains("[feature, bugfix]").contains("nothing was created");
        assertThat(runner.invocations())
                .as("no container made")
                .noneMatch(command -> command.arguments().contains("create"));
    }

    @Test
    void aStoppedTaskBroughtBackKeepsItsValuesAndRefusesNewOnes(@TempDir Path dir)
            throws IOException {

        // Its environment and record were fixed when it was created; a value handed in now would
        // change neither and look applied.
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, WITH_PARAMETERS),
                        "--set",
                        "type=bugfix");

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString()).contains("stay as they were");
    }

    @Test
    void aStoppedTaskBroughtBackKeepsItsBranchAndRefusesANewOne(@TempDir Path dir)
            throws IOException {

        // Its branch was settled and recorded when it was created; a new one would change
        // nothing and look applied.
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, WITH_BRANCH),
                        "--branch",
                        "fix/porelo/other");

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString()).contains("stays as it was");
    }

    @ParameterizedTest
    @ValueSource(strings = {"--stop-on-exit", "--end-with-agent"})
    void aStoppedTaskBroughtBackKeepsItsSessionEndChoices(final String option, @TempDir Path dir)
            throws IOException {

        // Its session end was chosen when it was made; a choice given now would look applied.
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        final int code =
                execute(context, "task", "start", "shell", "-p", projectFile(dir, MINIMAL), option);

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString()).contains("keeps the session end choices it was started with");
        assertThat(runner.lines())
                .as("nothing is resumed for a choice it would not take")
                .noneMatch(line -> line.contains("podman start"));
    }

    @ParameterizedTest
    @CsvSource({
        // What its start recorded, and what a later start asks for beside it.
        "'', --end-when-settled",
        "stop, --end-when-settled --rm",
        "stop, --rm",
        "remove, --end-when-settled"
    })
    void aStoppedTaskBroughtBackKeepsWhatBecomesOfItOnceSettled(
            final String recorded, final String asked, @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordWhenSettled(context, recorded);
        final java.util.List<String> arguments =
                new ArrayList<>(List.of("task", "start", "shell", "-p", projectFile(dir, MINIMAL)));
        arguments.addAll(List.of(asked.split(" ")));
        previewAgent(context, "preview");

        final int code = execute(context, arguments.toArray(String[]::new));

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString())
                .contains("--end-when-settled", "as it was started")
                .contains("give a new task name");
        assertThat(runner.lines())
                .as("nothing is resumed for a choice it would not take")
                .noneMatch(line -> line.contains("podman start"));
    }

    private void recordWhenSettled(final PoreloContext context, final String recorded)
            throws IOException {
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        Files.writeString(
                state.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\":11,\"agent\":\"preview\",\"mode\":\"agent\",\"whenSettled\":\""
                        + recorded
                        + "\"}");
    }

    // Harm: the task runs on for good, since only the daemon would ever end it.
    @Test
    void aTaskThatEndsWhenSettledIsNotStartedWithoutADaemon(@TempDir Path dir) throws IOException {
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--end-when-settled",
                        "--rm",
                        "--agent",
                        "preview",
                        "--prompt",
                        "echo marker",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as(err.toString()).isEqualTo(69);
        assertThat(err.toString()).contains("porelod does not answer", "--end-when-settled");
        assertThat(runner.lines())
                .as("nothing is made")
                .noneMatch(line -> line.startsWith("podman create "));
    }

    @Test
    void aStoppedTaskThatEndsWhenSettledIsNotBroughtBackWithoutADaemon(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordWhenSettled(context, "stop");

        final int code =
                execute(context, "task", "start", "shell", "-p", projectFile(dir, MINIMAL));

        assertThat(code).as(err.toString()).isEqualTo(69);
        assertThat(err.toString()).contains("porelod does not answer", "--end-when-settled");
        assertThat(runner.lines())
                .as("it stays stopped")
                .noneMatch(line -> line.contains("podman start"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"--stop-on-exit", "--end-with-agent", "--attach shell", "--no-agent"})
    void endingWhenSettledIsRefusedBesideWhatEndsTheSessionOrHasNoAgent(
            final String beside, @TempDir Path dir) throws IOException {
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");
        final java.util.List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "--end-when-settled",
                                "-p",
                                projectFile(dir, MINIMAL)));
        arguments.addAll(List.of(beside.split(" ")));

        final int code = execute(context, arguments.toArray(String[]::new));

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString()).contains("--end-when-settled");
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman create "));
    }

    @Test
    void aStoppedTaskBroughtBackKeepsItsSubagentsAndRefusesANewNumber(@TempDir Path dir)
            throws IOException {

        // Its agent was set up for its number when it was created; a new one would change nothing
        // and look applied.
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--subagents",
                        "2");

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString())
                .as("a task that recorded no number was told none")
                .contains("was started with --subagents 0");
        assertThat(runner.lines())
                .as("nothing is resumed for a number it would not take")
                .noneMatch(line -> line.contains("podman start"));
    }

    private void recordSubagents(PoreloContext context, String agent, int subagents)
            throws IOException {
        recordSubagents(
                context.paths().tasks().containerState("porelo-uc-shell"), agent, subagents);
    }

    private static void recordSubagents(Path directory, String agent, int subagents)
            throws IOException {
        recordSubagents(directory, agent, subagents, org.fuin.porelo.wire.TaskMode.UNATTENDED);
    }

    private static void recordSubagents(
            Path directory, String agent, int subagents, org.fuin.porelo.wire.TaskMode mode)
            throws IOException {
        final Path state = Files.createDirectories(directory);
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        agent,
                        mode,
                        "do the work",
                        null,
                        "2026-10-31T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        subagents)
                .writeTo(state);
    }

    /**
     * A machine with the preview agent installed, taking no brokered credential and able to bound
     * its subagents, and its hooks registered.
     */
    private PoreloContext countingContext(Path dir) throws IOException {
        return countingContext(dir, "");
    }

    private PoreloContext countingContext(Path dir, String more) throws IOException {
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: count\n" + more);
        final Path definition = context.paths().xdg().data().resolve("adapters/preview.yaml");
        final String declared = Files.readString(definition);
        Files.writeString(
                definition,
                declared.substring(0, declared.indexOf("provider:"))
                        + declared.substring(declared.indexOf("subagents:")));
        hookBinaries(dir);
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
        return context;
    }

    @Test
    void aNewTaskRecordsItsNumberForAStartThatContinuesIt(@TempDir Path dir) throws IOException {

        // A continuation hands its agent the number from the record; one never written is none.
        final PoreloContext context = countingContext(dir);

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--subagents",
                        "2");

        assertThat(started).as("started: %s", err).isZero();
        assertThat(
                        org.fuin.porelo.wire.TaskProfile.readFrom(
                                        context.paths().tasks().containerState("porelo-uc_shell"))
                                .subagents())
                .as("its record keeps the number")
                .isEqualTo(2);
        assertThat(
                        Files.readString(
                                context.paths().xdg().data().resolve("adapters/preview.yaml.told")))
                .as("its agent's setup is told the number, attended as it starts")
                .isEqualTo("2");
    }

    @Test
    void aNewTasksStartBuildsTheRecordOfItsAgentsBinaryIntoAnImageBuiltBeforeIt(@TempDir Path dir)
            throws IOException {

        // An image built before the record existed is still the project's: a start that reused it
        // as it was refused every new task with nothing a person could do but rebuild by hand.
        final PoreloContext context = countingContext(dir);

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("started: %s", err).isZero();
        final List<String> builds =
                runner.lines().stream().filter(line -> line.contains(" build ")).toList();
        assertThat(builds)
                .as("every start builds, the cache keeping what did not change")
                .isNotEmpty()
                .noneMatch(line -> line.contains("--no-cache"));
        final Path containerfile;
        try (var tree = Files.walk(dir)) {
            containerfile =
                    tree.filter(path -> path.getFileName().toString().equals("Containerfile"))
                            .findFirst()
                            .orElseThrow();
        }
        assertThat(Files.readString(containerfile))
                .as("the build it runs records the agent's binary, a layer the old image lacks")
                .contains("command -v 'preview'")
                .contains(org.fuin.porelo.runtime.PinnedBinary.RECORDS + "/preview");
    }

    @Test
    void aTasksImageCarriesPorelosOneCommitHookNamedInItsSystemGitConfiguration(@TempDir Path dir)
            throws IOException {
        final PoreloContext context =
                countingContext(
                        dir,
                        "commit_trailer:\n"
                                + "  arguments: [\"/usr/local/bin/preview-trailer\", \"it's one\"]\n");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("started: %s", err).isZero();
        final Path containerfile;
        try (var tree = Files.walk(dir)) {
            containerfile =
                    tree.filter(path -> path.getFileName().toString().equals("Containerfile"))
                            .findFirst()
                            .orElseThrow();
        }
        assertThat(Files.readString(containerfile))
                .as("the hook is written where only root writes, and git is told to run it")
                .contains("> " + org.fuin.porelo.runtime.CommitHook.HOOK)
                .contains(
                        "git config --system core.hooksPath "
                                + org.fuin.porelo.runtime.CommitHook.DIRECTORY)
                .as("the agent's command is written one quoted word a line, as it named it")
                .contains(
                        "printf '%s\\n' '/usr/local/bin/preview-trailer' 'it'\\''s one' > "
                                + org.fuin.porelo.runtime.CommitHook.TRAILER_COMMAND);
    }

    @Test
    void aTaskStartedByAnotherRecordsItsParentAndTheLogSaysWhoStartedIt(@TempDir Path dir)
            throws IOException {

        // A start through a task's MCP endpoint names that task: its stop takes only its own, and
        // the event log shows who started what.
        final PoreloContext context = countingContext(dir);
        projectFile(dir, MINIMAL);
        final PrintWriter said = new PrintWriter(err, true);

        final int code =
                new TaskLaunch(
                                context,
                                LaunchRequest.builder()
                                        .task("shell")
                                        .projectFile(dir.resolve("project.yml"))
                                        .agentName("preview")
                                        .providerName(null)
                                        .credentialType(null)
                                        .tokenHours(8)
                                        .upstream(null)
                                        .noGate(true)
                                        .dryRun(false)
                                        .clearance("prompt")
                                        .keep(true)
                                        .minutes(60)
                                        .parent("porelo-uc-lead")
                                        .build(),
                                new StartSteps(step -> {}, said))
                        .launch(new PrintedNotices(new PrintWriter(out, true), said), running -> 0)
                        .exitCode();

        assertThat(code).as("started: %s", err).isZero();
        assertThat(
                        org.fuin.porelo.wire.TaskProfile.readFrom(
                                        context.paths().tasks().containerState("porelo-uc_shell"))
                                .parent())
                .as("its record names the task that started it")
                .isEqualTo("porelo-uc-lead");
        assertThat(EventLog.of(context).entries(null))
                .as("the log says who started it")
                .anySatisfy(
                        event -> {
                            assertThat(event.get("kind")).isEqualTo(EventLog.STARTED);
                            assertThat(event.get("task")).isEqualTo("porelo-uc_shell");
                            assertThat(event.get("project")).isEqualTo("uc");
                            assertThat(String.valueOf(event.get("detail")))
                                    .contains("porelo-uc-lead");
                        });
    }

    @Test
    void aStartGivenNoNameRecordsNoneSoItIsShownByItsShortName(@TempDir Path dir)
            throws IOException {
        // A default recorded as a person's name would show every task as chosen by somebody.
        final PoreloContext context = countingContext(dir);
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        // Not through execute, which names every start 'shell'.
        final int started =
                cmd.execute(
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--repository",
                        "uc",
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("started: %s", err).isZero();
        assertThat(
                        org.fuin.porelo.wire.TaskProfile.readFrom(
                                        context.paths().tasks().containerState("porelo-uc_uc"))
                                .named())
                .as("named after its repository by nobody, so its record names nothing")
                .isNull();
    }

    @Test
    void aStartGivenANameRecordsItAsThePersonGaveIt(@TempDir Path dir) throws IOException {
        // The name a person typed is what every client shows; lost, the row falls back to another.
        final PoreloContext context = countingContext(dir);

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "fix",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("started: %s", err).isZero();
        assertThat(
                        org.fuin.porelo.wire.TaskProfile.readFrom(
                                        context.paths().tasks().containerState("porelo-uc_fix"))
                                .named())
                .as("its record keeps the name the person gave")
                .isEqualTo("fix");
    }

    @Test
    void aStartWhoseProbeReachedTheHostIsRefusedItsTaskRemovedAndNoSessionStarted(@TempDir Path dir)
            throws IOException {
        final java.util.List<String> probed = new java.util.ArrayList<>();
        final PoreloContext context =
                countingContext(dir)
                        .withRuntimes(
                                org.fuin.porelo.runtime.TestRuntimes.probing(
                                        (container, target, listening) -> {
                                            probed.add(container);
                                            return new org.fuin.porelo.runtime.container.ProbeResult
                                                    .Open(
                                                    "169.254.1.2:41234, a port no rule opens");
                                        }));

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("refused: %s", err).isEqualTo(69);
        assertThat(probed).as("probed once, in the task it made").hasSize(1);
        assertThat(err.toString())
                .as("the line names what was reached")
                .contains("network block of " + probed.get(0) + " does not hold")
                .contains("169.254.1.2:41234");
        assertThat(runner.lines())
                .as("the task it made is removed, not kept: %s", runner.lines())
                .anyMatch(line -> line.startsWith("podman rm "));
        assertThat(err.toString()).doesNotContain("kept      ");
        assertThat(execCalls).as("no agent's session came up").isEmpty();
    }

    @Test
    void aStartWhoseForwarderDoesNotComeUpIsRefusedAndItsTaskRemoved(@TempDir Path dir)
            throws IOException {
        // Harm: a task nobody worked in is kept, and offered for a start that fails as this one.
        final PoreloContext context =
                countingContext(dir)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.withoutForwarder());

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("refused: %s", err).isEqualTo(70);
        assertThat(err.toString()).contains("install the package socat");
        assertThat(runner.lines())
                .as("the task it made is removed, not kept: %s", runner.lines())
                .anyMatch(line -> line.startsWith("podman rm "));
        assertThat(out.toString() + err).doesNotContain("kept      ");
        assertThat(execCalls).as("no agent's session came up").isEmpty();
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "RootlessNetworkCmd, slirp4netns, slirp4netns, true",
        "RootlessNetworkCmd, slirp4netns, slirp4netns, false",
        "cat /etc/hosts, 10.1.0.194 host.containers.internal, 10.1.0.194, true",
        "cat /etc/hosts, 10.1.0.194 host.containers.internal, 10.1.0.194, false"
    })
    void aMachineWithoutPastasMappingRefusesAStartNamesThePackageAndMakesNothing(
            final String asked,
            final String answer,
            final String named,
            final boolean gated,
            @TempDir Path dir)
            throws IOException {
        // Harm: a task whose gate listens on this machine's network, or that never reaches it.
        final PoreloContext context = countingContext(dir);
        runner.answering(asked, answer);
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "-p",
                                projectFile(dir, MINIMAL),
                                "--agent",
                                "preview"));
        if (!gated) {
            arguments.add("--no-gate");
        }

        final int started = execute(context, arguments.toArray(String[]::new));

        assertThat(started).as("refused: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .contains(named, "package passt")
                .doesNotContain("bound to every interface");
        assertThat(runner.lines())
                .as("nothing of the task was made")
                .noneMatch(line -> line.startsWith("podman create"))
                .noneMatch(line -> line.contains("podman start"));
        assertThat(context.paths().tasks().containerState("porelo-uc_shell"))
                .as("no state, so no helper of it runs or listens")
                .doesNotExist();
    }

    /** An image of one digest, as a project's line copies from it. */
    private static final String COPIED_IMAGE =
            "registry.test/tool@sha256:" + "0123456789abcdef".repeat(4);

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void anImageMadeForAnotherProcessorRefusesAStartAndBuildsNothing(
            final boolean copied, @TempDir Path dir) throws IOException {
        // Harm: an agent and tools fetched for the wrong processor, on an image that cannot run, or
        // runs in an emulation.
        final PoreloContext context = countingContext(dir);
        final boolean arm = List.of("aarch64", "arm64").contains(System.getProperty("os.arch"));
        final String image = copied ? COPIED_IMAGE : "ubuntu:24.04";
        runner.answering("{{.Architecture}} " + image, (arm ? "amd64" : "arm64") + "\n");
        final String project =
                projectFile(
                        dir,
                        MINIMAL + "  run: |\n    COPY --from=" + COPIED_IMAGE + " /tool /tool\n");

        final int started = execute(context, "task", "start", "-p", project, "--agent", "preview");

        assertThat(started).as("refused: %s", err).isEqualTo(69);
        assertThat(err.toString().lines())
                .containsExactly(
                        "porelo: the image "
                                + image
                                + " is made for "
                                + (arm ? "amd64" : "arm64")
                                + ", and this machine is "
                                + (arm ? "arm64" : "amd64"));
        assertThat(runner.lines())
                .as("nothing is built, no container is made, and none ran the base image")
                .noneMatch(line -> line.startsWith("podman build") && line.contains("--tag"))
                .noneMatch(line -> line.startsWith("podman create"))
                .noneMatch(line -> !copied && line.startsWith("podman run"));
        assertThat(context.paths().tasks().containerState("porelo-uc_shell"))
                .as("nothing of the task is left")
                .doesNotExist();
    }

    @Test
    void aStartWhoseLoadedRulesDifferIsStoppedKeptAndRefusedBeforeAnyHelperServesItsAgent(
            @TempDir Path dir) throws IOException {
        final PoreloContext base = countingContext(dir);
        final Path states = base.paths().tasks().containerState("porelo-uc_shell").getParent();
        final org.fuin.porelo.shield.recording.RecordingEnforcement enforcement =
                new org.fuin.porelo.shield.recording.RecordingEnforcement(states);
        enforcement.differences = List.of("not decided: ip daddr 0.0.0.0/0 accept");
        final PoreloContext context = base.withEnforcement(any -> enforcement);

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("refused: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .as("each difference on a line of its own, and what to do")
                .contains(
                        "the egress rules loaded in porelo-uc_shell differ: not decided: ip daddr"
                                + " 0.0.0.0/0 accept")
                .contains("porelo doctor");
        assertThat(out.toString())
                .as("kept, stopped, for a look: %s", out)
                .contains("kept      porelo-uc_shell - it failed");
        assertThat(runner.lines())
                .as("stopped and kept, never removed: %s", runner.lines())
                .anyMatch(line -> line.contains("podman stop"))
                .noneMatch(line -> line.startsWith("podman rm "));
        assertThat(enforcement.calls)
                .as("compared with what this start prepared, before the probe")
                .contains("verify porelo-uc_shell")
                .noneMatch(call -> call.startsWith("probe"));
        assertThat(
                        TaskHelpers.readFrom(
                                        context.paths().tasks().containerState("porelo-uc_shell"))
                                .helpers())
                .as("no helper after the container's start was started")
                .noneMatch(helper -> TaskHelpers.AFTER.equals(helper.phase()));
        assertThat(
                        Files.readString(
                                context.paths()
                                        .tasks()
                                        .containerState("porelo-uc_shell")
                                        .resolve("hooks.log")))
                .contains("not decided: ip daddr 0.0.0.0/0 accept");
        assertThat(execCalls).as("no agent's session came up").isEmpty();
    }

    @Test
    void aGatedStartWhoseLoadedRulesDifferStartsNoGateNoMcpNoWatcherAndEntersNothingFirst(
            @TempDir Path dir) throws IOException {
        // With a gate, as most starts are: refused before its gate, its MCP endpoint and its
        // clearance watcher, and before anything went into the task - its screen writer went in
        // before the comparison, while a resume compared first.
        final PoreloContext base = countingContext(dir);
        final org.fuin.porelo.shield.recording.RecordingEnforcement enforcement =
                new org.fuin.porelo.shield.recording.RecordingEnforcement(
                        base.paths().tasks().containerState("porelo-uc_shell").getParent());
        enforcement.differences = List.of("not decided: ip daddr 0.0.0.0/0 accept");
        final PoreloContext context = base.withEnforcement(any -> enforcement);
        // Every helper this build's porelo is asked to run, by its arguments, each a stand-in.
        final Path directory = Files.createDirectories(dir.resolve("helpers"));
        final Path asked = dir.resolve("helpers.asked");
        final Path helpers = directory.resolve("porelo");
        Files.writeString(
                helpers,
                "#!/bin/sh\nprintf '%s\\n' \"$*\" >> "
                        + shellArgument(asked.toString())
                        + "\n"
                        + OwnPorelo.watcher(HelperStandIn.registry(directory), true)
                        + HelperStandIn.lines(HelperStandIn.registry(directory), true));
        Files.setPosixFilePermissions(
                helpers, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        // What goes into the container, in the order it went.
        final Path said = dir.resolve("podman.said");
        final Path podman = dir.resolve("logging-podman");
        Files.writeString(
                podman,
                "#!/bin/sh\nprintf '%s\\n' \"$*\" >> " + shellArgument(said.toString()) + "\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        final int started;
        try {
            started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview");
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(directory);
        }

        assertThat(started).as("refused: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .contains(
                        "the egress rules loaded in porelo-uc_shell differ: not decided: ip daddr"
                                + " 0.0.0.0/0 accept");
        assertThat(enforcement.calls).contains("verify porelo-uc_shell");
        final List<String> helpersAsked =
                Files.exists(asked) ? Files.readAllLines(asked) : List.of();
        assertThat(helpersAsked)
                .as("no gate and no clearance watcher was asked for: %s", helpersAsked)
                .noneMatch(
                        line -> line.startsWith("gate serve") || line.startsWith("shield watch"));
        assertThat(
                        TaskHelpers.readFrom(
                                        context.paths().tasks().containerState("porelo-uc_shell"))
                                .helpers())
                .as("no gate, MCP endpoint or clearance watcher was recorded as started")
                .noneMatch(helper -> TaskHelpers.AFTER.equals(helper.phase()))
                .noneMatch(helper -> List.of("gate", "mcp", "watcher").contains(helper.name()));
        final List<String> entered = Files.exists(said) ? Files.readAllLines(said) : List.of();
        assertThat(entered)
                .as("nothing went into the task before its rules were compared: %s", entered)
                .noneMatch(line -> line.contains("display-message"));
    }

    @Test
    void aStartWhoseLoadedRulesAreThePreparedOnesGoesOnToTheProbe(@TempDir Path dir)
            throws IOException {
        final PoreloContext base = countingContext(dir);
        final org.fuin.porelo.shield.recording.RecordingEnforcement enforcement =
                new org.fuin.porelo.shield.recording.RecordingEnforcement(
                        base.paths().tasks().containerState("porelo-uc_shell").getParent());
        final PoreloContext context = base.withEnforcement(any -> enforcement);

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("started: %s", err).isZero();
        assertThat(enforcement.calls)
                .containsSubsequence("verify porelo-uc_shell", "probe porelo-uc_shell");
    }

    @Test
    void aStartWhoseProbeShowedNothingIsRefusedAsUnreadable(@TempDir Path dir) throws IOException {
        final PoreloContext context =
                countingContext(dir)
                        .withRuntimes(
                                org.fuin.porelo.runtime.TestRuntimes.probing(
                                        (container, target, listening) ->
                                                new org.fuin.porelo.runtime.container.ProbeResult
                                                        .Unreadable(
                                                        "the probe did not end within 30 seconds")));

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("refused: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .contains("could not be shown to hold: the probe did not end within 30 seconds");
    }

    @Test
    void aTaskAPersonStartsRecordsNoParentAndNoStartedEvent(@TempDir Path dir) throws IOException {
        final PoreloContext context = countingContext(dir);

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("started: %s", err).isZero();
        assertThat(
                        org.fuin.porelo.wire.TaskProfile.readFrom(
                                        context.paths().tasks().containerState("porelo-uc_shell"))
                                .parent())
                .isNull();
        assertThat(EventLog.of(context).entries(null))
                .noneSatisfy(event -> assertThat(event.get("kind")).isEqualTo(EventLog.STARTED));
    }

    @Test
    void anAttendedTaskWhoseAgentSetupFailsIsNotStarted(@TempDir Path dir) throws IOException {

        // Attended, its agent hears its number only from its setup: run without it, it would start
        // as many subagents as its own default allows while the task said none.
        final PoreloContext context = countingContext(dir);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/preview.yaml.setup-fails"), "");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(saidBy(dir, started))
                .isEqualTo(
                        """
                exit 70
                err:
                porelo: could not prepare the agent's files: the setup broke
                porelo: preview is started attended and hears how many subagents it may run (none) only from these files, so the task is not started without them
                out:
                step      Reading the project and its source
                agent preview, named with --agent
                step      Checking the machine, the egress and the upstream
                task           shell
                project        uc
                repository     uc (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (uc))
                task image     porelo/uc
                subagents      none
                step      Opening the vault and the task's credentials
                agent     preview\s
                step      No conversation: the start named none, so the task works on its own
                step      Preparing and building the task's image
                reachable      agent.example.com          agent preview
                               raw.githubusercontent.com  refused on purpose by agent preview
                               ports 80 and 443; everything else is NXDOMAIN
                policy    <dir>/run/porelo/porelo-uc_shell/ruleset.nft
                resolver  <dir>/run/porelo/porelo-uc_shell/resolver.log (1 domains)
                sidecar   <dir>/run/porelo/porelo-uc_shell/sidecar.json
                waiting   podman build
                image     porelo/uc
                step      Creating and starting the container
                limits    8g memory, 4 cpus, 2048 processes, files handed in up to 64 MiB
                container porelo-uc_shell
                started   yes
                kept      porelo-uc_shell - it failed, so nothing was removed
                          look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                          - which offers to start it again -
                          discard with 'porelo task remove porelo-uc_shell'
                """);
        assertThat(execCalls).as("nobody is put into a task whose agent is not set up").isEmpty();
    }

    @Test
    void aKeptTaskWhoseAgentSetupFailsIsStoppedWithItsHelpers(@TempDir Path dir)
            throws IOException {

        // Kept, as every start without --rm is: left up, its container, broker, relay and gate ran
        // on while the start answered that it had failed. The helper stands for the broker, which
        // runs before the container does; its container runs too, so nothing reaps it as an
        // orphan.
        final PoreloContext context = countingContext(dir);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/preview.yaml.setup-fails"), "");
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        anEarlierAttemptOfTheTask(context);
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc_shell"));
        final Process helper = new ProcessBuilder("sleep", "60").start();
        try {
            org.fuin.porelo.wire.HelperPid.record(state.resolve("vault.pid"), helper.toHandle());

            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(started).as("refused: %s", err).isEqualTo(70);
            assertThat(helper.waitFor(5, java.util.concurrent.TimeUnit.SECONDS))
                    .as("its helper is stopped with it: %s", out)
                    .isTrue();
            assertThat(runner.lines())
                    .as("the container it started is stopped: %s", runner.lines())
                    .anyMatch(line -> line.contains("podman stop"));
            assertThat(out.toString())
                    .as("and kept, stopped, for a look: %s", out)
                    .contains("kept      porelo-uc_shell - it failed");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        } finally {
            helper.destroyForcibly();
        }
    }

    @Test
    void aTaskKeptAfterItsStartFailedIsRemovedAsTheStartSaysWithoutForce(@TempDir Path dir)
            throws IOException {

        // Stopped before its workspace was a checkout, nothing could say what it held, and the
        // removal its start named refused without --force: but nobody had worked in it yet.
        final PoreloContext context = countingContext(dir);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/preview.yaml.setup-fails"), "");
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");
        assertThat(started).as("refused: %s", err).isEqualTo(70);
        assertThat(out.toString())
                .as("kept, and named for removal: %s", out)
                .contains("discard with 'porelo task remove porelo-uc_shell'");
        runner.answering("{{.State.Pid}}", "0 a1b2c3d4e5f6");
        runner.answering("{{.State.Status}}", "exited");

        assertThat(new TaskControl(context).remove("porelo-uc_shell", false, false).outcome())
                .as("it is removed as it was named, held nothing")
                .isNotEqualTo(TaskControl.Outcome.NOTHING_KNOWS);
    }

    @Test
    void aStartThatFailedAfterItsStateWasMadeStillListsItsTaskWithTheCallersKey(@TempDir Path dir)
            throws IOException {

        // The caller that started it may die before it keeps what it started: listed again, the
        // task carries the key it was given, failed or not, and so does the copy a reboot reads.
        final PoreloContext context = countingContext(dir);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/preview.yaml.setup-fails"), "");
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--caller-key",
                        "offer-17");

        assertThat(started).as("failed: %s", err).isEqualTo(70);
        runner.answering(
                "ps",
                "porelo-uc_shell\tExited (0) 1 minute ago\t1788500000\t0\tuc\tguarded\tuc\t\t\n");
        final TaskInventory inventory = new TaskInventory(TaskInventory.Parts.of(context), null);
        assertThat(inventory.rows(inventory.tasks()))
                .singleElement()
                .satisfies(row -> assertThat(row).containsEntry("callerKey", "offer-17"));
        assertThat(
                        (java.util.Map<?, ?>)
                                org.fuin.porelo.contracts.base.Json.parse(
                                        Files.readString(
                                                context.paths()
                                                        .tasks()
                                                        .taskRecord("porelo-uc_shell")
                                                        .resolve(
                                                                org.fuin.porelo.wire.TaskProfile
                                                                        .FILE))))
                .as("saved where a reboot does not reach")
                .extracting(document -> document.get("callerKey"))
                .isEqualTo("offer-17");
    }

    @Test
    void aTaskKeptStoppedWhenItsContainerNeverRanCarriesTheCallersKeyAfterAReboot(@TempDir Path dir)
            throws IOException {

        // Made, but podman could not start it: the task is kept, stopped, and a caller that comes
        // back after the machine restarted must still find it by its key, or it starts another.
        final PoreloContext context = countingContext(dir);
        runner.failing("podman start ", 125, "Error: unable to start container: crun failed");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--caller-key",
                        "offer-17");

        assertThat(started).as("failed: %s", err).isNotZero();
        assertThat(out.toString()).as("kept: %s", out).contains("kept      porelo-uc_shell");
        // The reboot empties the runtime directory.
        try (java.util.stream.Stream<Path> paths =
                Files.walk(context.paths().tasks().containerState("porelo-uc_shell"))) {
            for (final Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
        runner.answering("ps", "porelo-uc_shell\tCreated\t1788500000\t0\tuc\tguarded\tuc\t\t\n");
        final TaskInventory inventory = new TaskInventory(TaskInventory.Parts.of(context), null);
        assertThat(inventory.rows(inventory.tasks()))
                .singleElement()
                .satisfies(row -> assertThat(row).containsEntry("callerKey", "offer-17"));
    }

    @Test
    void aStartRecordsTheConversationItNamedWhereARebootDoesNotReach(@TempDir Path dir)
            throws IOException {

        // Harm: the task comes back after a reboot outside the conversation it was started in.
        final PoreloContext context =
                countingContext(dir).asking(shown -> "test-passphrase".toCharArray());
        final String project = roomProject(context, dir);
        runner.failing("podman start ", 125, "Error: unable to start container: crun failed");

        execute(
                context,
                "task",
                "start",
                "-p",
                project,
                "--agent",
                "preview",
                "--no-gate",
                "--conversation",
                "plan-7");

        assertThat(out.toString()).as("kept: %s", err).contains("kept      porelo-uc_shell");
        assertThat(
                        org.fuin.porelo.wire.TaskProfile.readFrom(
                                context.paths().tasks().taskRecord("porelo-uc_shell")))
                .as("saved beside the task")
                .extracting(org.fuin.porelo.wire.TaskProfile::conversation)
                .isEqualTo("plan-7");
    }

    @ParameterizedTest(name = "reads its project {0}, its run ends {1}")
    @org.junit.jupiter.params.provider.CsvSource({"false, 0", "true, 3", "true, 0"})
    void aTaskPastItsHandOverCarriesTheCallersKeyAfterAReboot(
            boolean reading, int exit, @TempDir Path dir) throws IOException {

        // Past the hand-over, its cleanUp saves nothing: a run that ends leaves its task up, and a
        // task that read is stopped and kept, whose stop saves again. The task left up has only the
        // save before the hand-over to carry its caller's key past a reboot.
        final PoreloContext context = modelContext(dir, false);
        final String project = projectFile(dir, MINIMAL);
        ownMain(context, dir);
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\nexit " + exit + "\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        final List<String> arguments = new ArrayList<>(List.of("task", "start"));
        if (reading) {
            arguments.add("--all-repositories");
        }
        arguments.addAll(
                List.of(
                        "--agent",
                        "preview",
                        "--prompt",
                        "work",
                        "--caller-key",
                        "offer-17",
                        "-p",
                        project));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final int code;
        try {
            code = execute(context, arguments.toArray(String[]::new));
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }

        assertThat(code).as("the run's own verdict: %s", err).isEqualTo(exit == 0 ? 0 : 70);
        if (reading) {
            assertThat(out.toString()).as("kept: %s", out).contains("kept      ");
        } else {
            assertThat(out.toString())
                    .as("handed over, and left up after its run: %s", out)
                    .doesNotContain("kept      ");
        }
        final String container;
        try (java.util.stream.Stream<Path> records =
                Files.list(context.paths().tasks().taskRecord("x").getParent())) {
            container =
                    records.map(path -> path.getFileName().toString())
                            .filter(name -> name.startsWith("porelo-"))
                            .findFirst()
                            .orElseThrow();
        }
        // The reboot empties the runtime directory.
        final Path runtime = context.paths().tasks().containerState(container);
        if (Files.exists(runtime)) {
            try (java.util.stream.Stream<Path> paths = Files.walk(runtime)) {
                for (final Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
        runner.answering(
                "ps",
                container + "\tExited (0) 1 minute ago\t1788500000\t0\tuc\tguarded\tuc\t\t\n");
        final TaskInventory inventory = new TaskInventory(TaskInventory.Parts.of(context), null);
        assertThat(inventory.rows(inventory.tasks()))
                .singleElement()
                .satisfies(row -> assertThat(row).containsEntry("callerKey", "offer-17"));
    }

    @ParameterizedTest(name = "reads its project {0}")
    @ValueSource(booleans = {false, true})
    void aStartNamingNoPartsOrPlaceWorksOnItsOwnAtItsOwnGatePushAndOneWithoutAGateHasNoPlace(
            boolean reading, @TempDir Path dir) throws IOException {

        // As the window starts a task today: no parts and no place, and List shows the parts and
        // place it recorded after it.
        final PoreloContext context = modelContext(dir, false);
        final String project = projectFile(dir, MINIMAL);
        ownMain(context, dir);
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\nexit 0\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        final List<String> arguments = new ArrayList<>(List.of("task", "start"));
        if (reading) {
            arguments.add("--all-repositories");
        }
        arguments.addAll(List.of("--agent", "preview", "--prompt", "work", "-p", project));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final int code;
        try {
            code = execute(context, arguments.toArray(String[]::new));
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }

        assertThat(code).as("started: %s", err).isZero();
        final String container;
        try (java.util.stream.Stream<Path> records =
                Files.list(context.paths().tasks().taskRecord("x").getParent())) {
            container =
                    records.map(path -> path.getFileName().toString())
                            .filter(name -> name.startsWith("porelo-"))
                            .findFirst()
                            .orElseThrow();
        }
        runner.answering("ps", container + "\tUp 4 minutes\t1788500000\t0\tuc\tguarded\tuc\t\t\n");
        final TaskInventory inventory = new TaskInventory(TaskInventory.Parts.of(context), null);
        final java.util.Map<String, Object> row = inventory.rows(inventory.tasks()).getFirst();
        final java.util.Map<String, Object> record =
                new TaskRunRecords(context).since("uc", java.time.Instant.EPOCH).getFirst();
        assertThat(row).as("nothing held, with a gate or without").containsEntry("held", 0);
        if (reading) {
            assertThat(row)
                    .as("no gate: every repository read, no right and no place")
                    .containsEntry("workspace", "allRepositories")
                    .containsEntry("rights", List.of())
                    .doesNotContainKey("place");
            assertThat(record)
                    .as("nor in its record")
                    .containsEntry("workspace", "allRepositories")
                    .containsEntry("rights", List.of())
                    .doesNotContainKey("place");
        } else {
            final Object own =
                    java.util.Map.of(
                            "gatePush", java.util.Map.of("name", String.valueOf(row.get("named"))));
            assertThat(row).as("its own work").containsEntry("workspace", "own");
            assertThat(List.<Object>copyOf((List<?>) row.get("rights")))
                    .as("with the default rights")
                    .containsExactlyInAnyOrder("push", "reply");
            assertThat(row).as("at its own gate push").containsEntry("place", own);
            assertThat(record)
                    .as("and its record says the same")
                    .containsEntry("workspace", "own")
                    .containsEntry("place", own)
                    .containsEntry("held", 0L);
            assertThat(List.<Object>copyOf((List<?>) record.get("rights")))
                    .as("with the default rights in its record")
                    .containsExactlyInAnyOrder("push", "reply");
        }
    }

    @ParameterizedTest(name = "{0} characters")
    @ValueSource(ints = {201, 3})
    void aCallerKeyTooLongOrWithAControlCharacterIsRefusedBeforeAnythingIsMade(
            int length, @TempDir Path dir) throws IOException {

        // 3 stands for a short key with a line break in it, which no listing can show as one line.
        final PoreloContext context = countingContext(dir);
        final String key = length == 3 ? "a\nb" : "k".repeat(length);

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--caller-key",
                        key);

        assertThat(started).as("refused: %s", err).isEqualTo(64);
        assertThat(err.toString()).contains("--caller-key");
        assertThat(runner.lines())
                .as("nothing was made")
                .noneMatch(line -> line.contains("podman create"));
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "with --rm: {0}")
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void aStartThatFailsBeforeItsContainerLeavesItsConversationAndRecords(
            boolean removed, @TempDir Path dir) throws IOException {

        // Failed before podman made the container, kept or not, the start removed a container
        // that never was: its account at the transport, the secret that retires it, its mailbox
        // and its state stayed, with no recorded task a removal could reach them by.
        final char[] passphrase = "test-passphrase".toCharArray();
        final PoreloContext context = countingContext(dir).asking(shown -> passphrase.clone());
        Files.createDirectories(context.vault().path().getParent());
        ProviderRecords.write(context, java.util.Map.of(), passphrase.clone());
        context.openerAsking(false, new PrintWriter(new StringWriter()));
        final Path adapters =
                TransportDirectory.of(context.paths().messaging()).locations().getFirst();
        Files.createDirectories(adapters);
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"retire\"]}");
        runner.answering(
                " setup ", "{\"conversation\":\"!room\",\"reaches\":[\"127.0.0.1:18008\"]}");
        runner.answering(" enroll ", "{\"secrets\":{\"TASK\":\"t-1\"}}");
        runner.answering(" retire ", "{}");
        runner.failing("podman build", 125, "the image does not build");
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "-p",
                                projectFile(
                                        dir,
                                        MINIMAL
                                                + "mail:\n  transports:\n    room: {}\n"
                                                + "  peers:\n    reviewer: { address: 'room:',"
                                                + " trust: vouched }\n"),
                                "--agent",
                                "preview",
                                "--no-gate",
                                "--conversation",
                                "plan-1"));
        if (removed) {
            arguments.add("--rm");
        }

        final int started = execute(context, arguments.toArray(String[]::new));

        assertThat(started).as("it failed: %s", err).isNotZero();
        assertThat(runner.lines())
                .as("it joined the project's conversation first: %s", runner.lines())
                .anyMatch(line -> line.contains(" enroll "));
        assertThat(runner.lines())
                .as("and leaves it: %s", err)
                .anyMatch(line -> line.contains(" retire "));
        assertThat(
                        new TransportLifecycle(
                                        context, TransportDirectory.of(context.paths().messaging()))
                                .secrets("room", "task/porelo-uc-shell"))
                .as("nothing is kept to retire it by")
                .isEmpty();
        assertThat(context.paths().messaging().mailbox("porelo-uc-shell"))
                .as("its mailbox goes")
                .doesNotExist();
        assertThat(context.paths().tasks().containerState("porelo-uc-shell"))
                .as("and its state")
                .doesNotExist();
    }

    @Test
    void aStartIntoAClosedConversationIsRefusedAndLeavesNothingOfTheTask(@TempDir Path dir)
            throws IOException {

        // Harm: the refused start kept its claim on the name, so the task's removal and the
        // project's had an unfinished start to finish that never made anything.
        final char[] passphrase = "test-passphrase".toCharArray();
        final PoreloContext context = countingContext(dir).asking(shown -> passphrase.clone());
        Files.createDirectories(context.vault().path().getParent());
        ProviderRecords.write(context, java.util.Map.of(), passphrase.clone());
        context.openerAsking(false, new PrintWriter(new StringWriter()));
        final Path adapters =
                TransportDirectory.of(context.paths().messaging()).locations().getFirst();
        Files.createDirectories(adapters);
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"conversations\":true,"
                        + "\"lifecycle\":[\"setup\",\"enroll\",\"retire\",\"close\"]}");
        final Path closed = context.paths().xdg().state().resolve("transport/room/retired/uc.json");
        Files.createDirectories(closed.getParent());
        Files.writeString(closed, "[\"plan-1\"]");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(
                                dir,
                                MINIMAL
                                        + "mail:\n  transports:\n    room: {}\n"
                                        + "  peers:\n    reviewer: { address: 'room:',"
                                        + " trust: vouched }\n"),
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--conversation",
                        "plan-1");

        assertThat(started).as("refused: %s", err).isNotZero();
        assertThat(err.toString()).as("said why").contains("plan-1", "has ended");
        assertThat(runner.lines())
                .as("no transport verb and no container: %s", runner.lines())
                .noneMatch(line -> line.contains(" setup ") || line.contains(" enroll "))
                .noneMatch(line -> line.contains("podman create"));
        assertThat(new TaskReservations(context).protectedNames())
                .as("the name is free again")
                .isEmpty();
        assertThat(new TaskReservations(context).projectBusy("uc"))
                .as("no unfinished start holds the project")
                .isNull();
        assertThat(context.paths().tasks().containerState("porelo-uc_shell"))
                .as("no state of it")
                .doesNotExist();
        assertThat(
                        new TransportLifecycle(
                                        context, TransportDirectory.of(context.paths().messaging()))
                                .secrets("room", "task/porelo-uc_shell"))
                .as("and nothing of it in the vault")
                .isEmpty();
    }

    @Test
    void aStartThatFailsBeforeItsContainerLeavesAContainerOfItsNameItDidNotMake(@TempDir Path dir)
            throws IOException {

        // Existing state without a proven owner prevents reservation. This attempt cannot stop
        // the container or helper that another attempt may own.
        final PoreloContext context = countingContext(dir);
        runner.failing("podman build", 125, "the image does not build");
        runner.answering("{{.Id}}", "0123456789ab");
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        final Process helper = new ProcessBuilder("sleep", "60").start();
        try {
            org.fuin.porelo.wire.HelperPid.record(state.resolve("vault.pid"), helper.toHandle());

            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(started).as("it failed: %s", err).isNotZero();
            assertThat(runner.lines())
                    .as("the container it did not make is left alone: %s", runner.lines())
                    .noneMatch(line -> line.contains("podman stop"))
                    .noneMatch(line -> line.contains("podman rm"));
            assertThat(helper.waitFor(100, java.util.concurrent.TimeUnit.MILLISECONDS))
                    .as("a refusal before reservation cannot stop an unowned helper: %s", err)
                    .isFalse();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        } finally {
            helper.destroyForcibly();
        }
    }

    @Test
    void aKeptTaskWhoseStartFailsAfterItsContainerIsUpIsStopped(@TempDir Path dir)
            throws IOException {

        // Any start that fails once its container is up, not only one whose setup failed: kept, it
        // was left running with its helpers while the start answered that it had failed.
        final PoreloContext context = countingContext(dir);
        runner.timingOut("{{.State.Pid}}");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate");

        assertThat(started).as("failed: %s", err).isEqualTo(70);
        assertThat(runner.lines())
                .as("the container it started is stopped: %s", runner.lines())
                .anyMatch(line -> line.contains("podman stop"));
    }

    @Test
    void aGatedTaskWhoseAgentSetupFailsStartsNothingAfterItsContainer(@TempDir Path dir)
            throws IOException {

        // Set up after its gate, a host's forge token had been taken for it, right before the gate,
        // and nothing recorded that a removal would retire it by. The host's helper is at a fixed
        // root-owned path no unit test has, so the gate stands for what follows the container.
        final PoreloContext context = countingContext(dir);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/preview.yaml.setup-fails"), "");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview");

        assertThat(started).as("refused: %s", err).isEqualTo(70);
        assertThat(out.toString())
                .as("its gate is never started: %s", out)
                .contains("started   yes")
                .doesNotContain("gate      http");
        assertThat(err.toString())
                .as("nor its workspace prepared: %s", err)
                .contains("could not prepare the agent's files")
                .doesNotContain("workspace");
    }

    @Test
    void anAgentsFileInTheWorkspaceIsPlacedOnlyOnceTheWorkspaceIsCheckedOut(@TempDir Path dir)
            throws IOException {

        // Placed first, a file the repository also tracks stopped the workspace's checkout, which
        // refuses to overwrite it, and the workspace was left without the push that reaches the
        // gate. What goes elsewhere is still placed before the gate.
        final PoreloContext context = countingContext(dir);
        Files.writeString(context.paths().xdg().data().resolve("adapters/preview.yaml.places"), "");
        // What goes into the container, the files and the checkout alike, in the order it went.
        final Path said = dir.resolve("podman.said");
        final Path podman = dir.resolve("logging-podman");
        Files.writeString(
                podman,
                "#!/bin/sh\nprintf '%s\\n' \"$*\" >> " + shellArgument(said.toString()) + "\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        // Its helpers are no part of it: run as this build's porelo, its gate served whatever
        // project of that name the account itself has, and outlived the test.
        final Path helpers = helperStandIns(dir);
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        final int started;
        try {
            started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview");
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers.getParent());
        }

        assertThat(started).as("started: %s", err).isZero();
        assertThat(
                        ProcessHandle.allProcesses()
                                .map(process -> process.info().commandLine().orElse(""))
                                .filter(line -> line.contains(dir.toString()))
                                .filter(line -> line.contains(" gate serve ")))
                .as("no gate of this build is left serving the account's own projects")
                .isEmpty();
        final List<String> lines = Files.readAllLines(said);
        final int checkout = indexOf(lines, "git init -q");
        assertThat(checkout).as("the workspace is checked out: %s", lines).isNotNegative();
        assertThat(indexOf(lines, "tee " + TaskWorkspace.MOUNT + "/.preview/settings.json"))
                .as("the file in the workspace is placed after its checkout: %s", lines)
                .isGreaterThan(checkout);
        assertThat(indexOf(lines, "tee /home/agent/.preview.json"))
                .as("the agent's own file before it: %s", lines)
                .isNotNegative()
                .isLessThan(checkout);
    }

    /** A start at a pull request, its run's start told through the hook given. */
    private int launchAtPullRequest(
            final PoreloContext context,
            final Path dir,
            final TaskLaunch.RunStarts starts,
            final List<String> order)
            throws IOException {
        return launchAtPullRequest(context, dir, TaskParts.ownWork(), starts, order, () -> {});
    }

    /**
     * A start in a role at a pull request, its run's start told through the hook given and its
     * agent's run through the other.
     */
    private int launchAtPullRequest(
            final PoreloContext context,
            final Path dir,
            final TaskParts role,
            final TaskLaunch.RunStarts starts,
            final List<String> order,
            final Runnable agentRuns)
            throws IOException {
        projectFile(dir, MINIMAL);
        final Path helpers = helperStandIns(dir);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        try {
            final LaunchRequest launchRequest =
                    LaunchRequest.builder()
                            .task("shell")
                            .projectFile(dir.resolve("project.yml"))
                            .agentName("preview")
                            .providerName(null)
                            .credentialType(null)
                            .tokenHours(8)
                            .upstream(null)
                            .noGate(false)
                            .dryRun(false)
                            .clearance("deny")
                            .keep(false)
                            .minutes(60)
                            .repository("uc")
                            .build();
            return new TaskLaunch(
                            context,
                            launchRequest,
                            new StartSteps(step -> {}),
                            LaunchOptions.builder(launchRequest)
                                    .at(
                                            new StartParts(
                                                    TaskParts.Asked.nothing(),
                                                    role,
                                                    RunPlace.atPullRequest(
                                                            role,
                                                            "shell",
                                                            "https://review.stub.invalid/uc/uc/pull/7")))
                                    .startingRuns(starts)
                                    .build())
                    .launch(
                            new PrintedNotices(
                                    new PrintWriter(out, true), new PrintWriter(err, true)),
                            running -> {
                                order.add("agent");
                                agentRuns.run();
                                return running.cleanUp().applyAsInt(0);
                            })
                    .exitCode();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers.getParent());
        }
    }

    @Test
    void aRunAtAPullRequestStartsOnceTheMailboxExistsAndBeforeTheAgent(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = countingContext(dir);
        final List<String> order = new ArrayList<>();
        final List<String> seen = new ArrayList<>();

        final int code =
                launchAtPullRequest(
                        context,
                        dir,
                        (container, place) -> {
                            order.add("run");
                            seen.add(container + " " + place.pullRequest());
                            assertThat(context.paths().messaging().mailbox(container))
                                    .as("its mailbox exists when its run starts")
                                    .isDirectory();
                            assertThat(
                                            RunPlace.readFrom(
                                                    context.paths()
                                                            .tasks()
                                                            .containerState(container)))
                                    .as("its place is recorded when its run starts")
                                    .isEqualTo(place);
                        },
                        order);

        assertThat(code).as("started: %s", err).isZero();
        assertThat(seen)
                .as("the run started for the task at its pull request")
                .containsExactly("porelo-uc_shell https://review.stub.invalid/uc/uc/pull/7");
        assertThat(order).as("the run before the agent").containsExactly("run", "agent");
    }

    @Test
    void aRunThatRefusesToStartRemovesTheTaskAndReachesTheCallerAsItWas(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = countingContext(dir);
        final List<String> order = new ArrayList<>();
        final IllegalStateException refusal = new IllegalStateException("the forge said no");

        final Throwable thrown =
                org.assertj.core.api.Assertions.catchThrowable(
                        () ->
                                launchAtPullRequest(
                                        context,
                                        dir,
                                        (container, place) -> {
                                            throw refusal;
                                        },
                                        order));

        assertThat(thrown).as("the refusal as the run gave it").isSameAs(refusal);
        assertThat(order).as("no agent ran").isEmpty();
        assertThat(runner.lines())
                .as("the container it made is removed: %s", runner.lines())
                .anyMatch(line -> line.contains("podman rm") || line.contains("podman stop"));
    }

    /**
     * {@link #MINIMAL} as an offline project: nothing connects out for it, so a start that names an
     * upstream opens no gate.
     */
    private static final String OFFLINE =
            """
            project:
              name: "uc"
              security_class: "offline"
            image:
              from: "ubuntu:24.04"
            """;

    /** A start straight through the launch, handed over to {@code after} once it is up. */
    private int launchHandingOver(
            final PoreloContext context,
            final Path dir,
            final String project,
            final @org.jspecify.annotations.Nullable String upstream,
            final boolean noGate,
            final org.fuin.porelo.wire.TaskMode mode,
            final TaskLaunch.AfterStart after)
            throws IOException {
        return launchEnded(context, dir, project, upstream, noGate, mode, after).exitCode();
    }

    /** A start straight through the launch, and how it ended as a value. */
    private StartResult launchEnded(
            final PoreloContext context,
            final Path dir,
            final String project,
            final @org.jspecify.annotations.Nullable String upstream,
            final boolean noGate,
            final org.fuin.porelo.wire.TaskMode mode,
            final TaskLaunch.AfterStart after)
            throws IOException {
        projectFile(dir, project);
        final Path helpers = helperStandIns(dir);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        try {
            return new TaskLaunch(
                            context,
                            LaunchRequest.builder()
                                    .task("shell")
                                    .projectFile(dir.resolve("project.yml"))
                                    .agentName("preview")
                                    .providerName(null)
                                    .credentialType(null)
                                    .tokenHours(8)
                                    .upstream(upstream)
                                    .noGate(noGate)
                                    .dryRun(false)
                                    .clearance("deny")
                                    .keep(false)
                                    .mode(mode)
                                    .minutes(60)
                                    .repository("uc")
                                    .build())
                    .launch(
                            new PrintedNotices(
                                    new PrintWriter(out, true), new PrintWriter(err, true)),
                            after);
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers.getParent());
        }
    }

    @Test
    void anAgentRefusalOnceTheTaskIsUpIsSaidInItsOwnWordsAndEndsTheStartWith69(@TempDir Path dir)
            throws IOException {
        // "Several agents are installed" is a sentence for a person: printed as an object it
        // reached an interface as a Java class name, with the exit code of a defect.
        final PoreloContext context = countingContext(dir);

        final int code =
                launchHandingOver(
                        context,
                        dir,
                        MINIMAL,
                        null,
                        true,
                        org.fuin.porelo.wire.TaskMode.SHELL,
                        running -> {
                            throw new org.fuin.porelo.agent.api.AgentException(
                                    "marker agent refusal");
                        });

        assertThat(code).as("an agent's refusal: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .as("said in its own words, every line in order")
                .isEqualTo(
                        "porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked\n"
                                + "porelo: marker agent refusal\n");
        assertThat(out.toString().replace(dir.toString(), "<dir>"))
                .as("what the output said, every line in order")
                .isEqualTo(
                        SHELL_STARTED
                                + """
                                kept      porelo-uc_shell - it failed, so nothing was removed
                                          look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                          - which offers to start it again -
                                          discard with 'porelo task remove porelo-uc_shell'
                                """);
        assertThat(err.toString()).as("never as a class name").doesNotContain("AgentException");
        assertThat(runner.lines())
                .as("the container it made is removed: %s", runner.lines())
                .anyMatch(line -> line.contains("podman rm") || line.contains("podman stop"));
    }

    @Test
    void anyOtherFailureOnceTheTaskIsUpEndsTheStartWith70AndRemovesWhatItMade(@TempDir Path dir)
            throws IOException {
        // A failure nothing names still ends the start as a failed one: thrown on, it left the
        // container and its helpers running while the caller learned of no exit code at all.
        final PoreloContext context = countingContext(dir);

        final int code =
                launchHandingOver(
                        context,
                        dir,
                        MINIMAL,
                        null,
                        true,
                        org.fuin.porelo.wire.TaskMode.SHELL,
                        running -> {
                            throw new IllegalStateException("marker failure");
                        });

        assertThat(code).as("a failed start: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .as("what failed is named, every line in order")
                .isEqualTo(
                        "porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked\n"
                                + "porelo: java.lang.IllegalStateException: marker failure\n");
        assertThat(out.toString().replace(dir.toString(), "<dir>"))
                .as("what the output said, every line in order")
                .isEqualTo(
                        SHELL_STARTED
                                + """
                                kept      porelo-uc_shell - it failed, so nothing was removed
                                          look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                          - which offers to start it again -
                                          discard with 'porelo task remove porelo-uc_shell'
                                """);
        assertThat(runner.lines())
                .as("the container it made is removed: %s", runner.lines())
                .anyMatch(line -> line.contains("podman rm") || line.contains("podman stop"));
    }

    /** What a shell start of the counting context says on its output once its container is up. */
    private static final String SHELL_STARTED =
            """
            agent preview, named with --agent
            task           shell
            project        uc
            repository     uc (the project's own)
            security class guarded
            base image     ubuntu:24.04  (from the project's image (uc))
            task image     porelo/uc
            subagents      none
            agent     preview\s
            reachable      agent.example.com          agent preview
                           raw.githubusercontent.com  refused on purpose by agent preview
                           ports 80 and 443; everything else is NXDOMAIN
            policy    <dir>/run/porelo/porelo-uc_shell/ruleset.nft
            resolver  <dir>/run/porelo/porelo-uc_shell/resolver.log (1 domains)
            sidecar   <dir>/run/porelo/porelo-uc_shell/sidecar.json
            image     porelo/uc
            limits    8g memory, 4 cpus, 2048 processes, files handed in up to 64 MiB
            container porelo-uc_shell
            started   yes

            """;

    /**
     * Agents whose {@code close} fails once the hand-over has returned, over the agent directories
     * given.
     */
    private static java.util.function.Supplier<org.fuin.porelo.agent.api.InstalledAgents>
            agentsFailingToCloseAfter(
                    final PoreloContext context,
                    final java.util.List<Path> directories,
                    final java.util.concurrent.atomic.AtomicBoolean handedOver) {
        return () ->
                new org.fuin.porelo.agent.api.InstalledAgents(
                        new org.fuin.porelo.agent.api.AgentDirectory(directories),
                        context.paths().xdg().runtime(),
                        context.limits()) {
                    @Override
                    public void close() {
                        super.close();
                        if (handedOver.get()) {
                            throw new IllegalStateException("marker close");
                        }
                    }
                };
    }

    /** A shell start through the launch whose agents come from {@code agents}, on one stream. */
    private String saidOnOneStream(
            final PoreloContext context,
            final Path dir,
            final TaskLaunch.AfterStart after,
            final java.util.function.Supplier<org.fuin.porelo.agent.api.InstalledAgents> agents)
            throws IOException {
        final StringWriter both = new StringWriter();
        final PrintWriter writer = new PrintWriter(both, true);
        final StartResult result = shellStart(context, dir, after, agents, writer, writer);
        return (both + "exit " + result.exitCode() + "\n").replace(dir.toString(), "<dir>");
    }

    /** A shell start through the launch, its agents from {@code agents}, and how it ended. */
    private StartResult shellStart(
            final PoreloContext context,
            final Path dir,
            final TaskLaunch.AfterStart after,
            final java.util.function.Supplier<org.fuin.porelo.agent.api.InstalledAgents> agents,
            final PrintWriter outWriter,
            final PrintWriter errWriter)
            throws IOException {
        projectFile(dir, MINIMAL);
        final Path helpers = helperStandIns(dir);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        try {
            return new TaskLaunch(
                            context,
                            LaunchRequest.builder()
                                    .task("shell")
                                    .projectFile(dir.resolve("project.yml"))
                                    .agentName("preview")
                                    .providerName(null)
                                    .credentialType(null)
                                    .tokenHours(8)
                                    .upstream(null)
                                    .noGate(true)
                                    .dryRun(false)
                                    .clearance("deny")
                                    .keep(false)
                                    .mode(org.fuin.porelo.wire.TaskMode.SHELL)
                                    .minutes(60)
                                    .repository("uc")
                                    .build(),
                            new StartSteps(step -> {}),
                            new HostPerson(context),
                            null,
                            OrganizationProjects.of(context),
                            agents)
                    .launch(new PrintedNotices(outWriter, errWriter), after);
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers.getParent());
        }
    }

    @Test
    void aStartThatSucceedsSaysItsLinesOnBothStreamsInOrderAndEndsStartedWithTheHandOversCode(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = countingContext(dir);

        final StartResult result =
                shellStart(
                        context,
                        dir,
                        running -> 0,
                        context::agents,
                        new PrintWriter(out, true),
                        new PrintWriter(err, true));

        assertThat(result).isEqualTo(new StartResult.Started(0));
        assertThat(err.toString().replace(dir.toString(), "<dir>"))
                .as("what the error stream said")
                .isEqualTo(
                        "porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked\n");
        assertThat(out.toString().replace(dir.toString(), "<dir>"))
                .as("what the output said")
                .isEqualTo(SHELL_STARTED);
    }

    @Test
    void agentsThatFailToCloseAfterTheHandOverReturnedEndTheStartWith70AndStopAndKeepWhatItMade(
            @TempDir Path dir) throws IOException {
        // The agents are closed by the same scope that handed the task over: a close that fails
        // is a failure of the start like any other, not an exception thrown past its caller.
        final PoreloContext context = countingContext(dir);
        final java.util.concurrent.atomic.AtomicBoolean handedOver =
                new java.util.concurrent.atomic.AtomicBoolean();

        final String said =
                saidOnOneStream(
                        context,
                        dir,
                        running -> {
                            handedOver.set(true);
                            return 0;
                        },
                        agentsFailingToCloseAfter(
                                context,
                                new AgentDirectory(context.paths().adapterRoots()).locations(),
                                handedOver));

        assertThat(handedOver).as("the hand-over ran: %s", said).isTrue();
        assertThat(said.substring(said.indexOf("porelo: ")))
                .as("the cause, then what the clean-up did, in order")
                .isEqualTo(
                        """
                        porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked
                        porelo: java.lang.IllegalStateException: marker close
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 70
                        """);
        assertThat(runner.lines())
                .as("the container it made is stopped and kept, never removed: %s", runner.lines())
                .filteredOn(line -> line.contains("podman rm") || line.contains("podman stop"))
                .containsExactly("podman stop --time 5 0123456789abcdef");
    }

    /** What a start says on one stream when its hand-over fails with {@code failure}. */
    private String saidWhenHandOverFailsWith(final Path dir, final RuntimeException failure)
            throws IOException {
        final PoreloContext context = countingContext(dir);
        // Asked first: the answer below is no process id, and an answer that names none is none.
        runner.answering("{{.State.Pid}}", "0 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        final String said =
                saidOnOneStream(
                        context,
                        dir,
                        running -> {
                            throw failure;
                        });
        return said.substring(said.indexOf("porelo: ", said.indexOf("started   yes")));
    }

    @Test
    void aCertificationRefusedOnceTheTaskIsUpEndsTheStartWith65AndSaysItThenItsCleanUp(
            @TempDir Path dir) throws IOException {
        assertThat(
                        saidWhenHandOverFailsWith(
                                dir, new TaskCertification.Refused("marker certification")))
                .isEqualTo(
                        """
                        porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked
                        porelo: marker certification
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 65
                        """);
    }

    @Test
    void aHoldOnceTheTaskIsUpEndsTheStartWith75AndSaysItThenItsCleanUp(@TempDir Path dir)
            throws IOException {
        assertThat(saidWhenHandOverFailsWith(dir, new StartsHolds.Refused("marker hold")))
                .isEqualTo(
                        """
                        porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked
                        porelo: marker hold
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 75
                        """);
    }

    @Test
    void aBrokerThatIsDownOnceTheTaskIsUpEndsTheStartWith70AndSaysItThenItsCleanUp(
            @TempDir Path dir) throws IOException {
        assertThat(saidWhenHandOverFailsWith(dir, new CredentialWiring.BrokerDown("marker broker")))
                .isEqualTo(
                        """
                        porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 70
                        """);
    }

    @Test
    void anEndpointThisMachineLacksOnceTheTaskIsUpEndsTheStartWith69AndSaysItThenItsCleanUp(
            @TempDir Path dir) throws IOException {
        assertThat(
                        saidWhenHandOverFailsWith(
                                dir,
                                new McpWiring.Refused(
                                        McpWiring.Refusal.NOT_INSTALLED, "marker endpoint")))
                .isEqualTo(
                        """
                        porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked
                        porelo: marker endpoint
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 69
                        """);
    }

    @Test
    void anEndpointThatFailsOnceTheTaskIsUpEndsTheStartWith70AndSaysItThenItsCleanUp(
            @TempDir Path dir) throws IOException {
        assertThat(
                        saidWhenHandOverFailsWith(
                                dir,
                                new McpWiring.Refused(McpWiring.Refusal.FAILED, "marker endpoint")))
                .isEqualTo(
                        """
                        porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked
                        porelo: marker endpoint
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 70
                        """);
    }

    @Test
    void aSessionEndThatCannotBeKeptOnceTheTaskIsUpEndsTheStartWith70AndSaysItThenItsCleanUp(
            @TempDir Path dir) throws IOException {
        assertThat(saidWhenHandOverFailsWith(dir, new TaskRecords.ProfileNotKept("marker profile")))
                .isEqualTo(
                        """
                        porelo: the container reports no process, so no clearance watcher was started; blocked connections will stay blocked
                        porelo: marker profile
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 70
                        """);
    }

    @Test
    void aStartThatFailsOnceHandedOverSaysItsCauseAndThenItsCleanUp(@TempDir Path dir)
            throws IOException {
        // One stream for both, as a terminal shows them: the cause first, then what the clean-up
        // did with the task, each line as it is said.
        final PoreloContext context = countingContext(dir);
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");

        final String said =
                saidOnOneStream(
                        context,
                        dir,
                        running -> {
                            throw new org.fuin.porelo.agent.api.AgentException(
                                    "marker agent refusal");
                        });

        assertThat(said.substring(said.indexOf("porelo: marker agent refusal")))
                .isEqualTo(
                        """
                        porelo: marker agent refusal
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 69
                        """);
    }

    @Test
    void aStartWhoseContainerDoesNotStartSaysItsCauseAndThenItsCleanUp(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = countingContext(dir);
        runner.answering("{{.State.Pid}}", "0 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        runner.failing("start", 125, "hook failed");

        final String said =
                saidOnOneStream(
                        context,
                        dir,
                        running -> {
                            throw new AssertionError("a container that did not start is no task");
                        });

        assertThat(said.substring(said.indexOf("porelo: ")))
                .isEqualTo(
                        """
                        porelo: 'podman start porelo-uc_shell' failed with exit code 125: hook failed
                        kept      porelo-uc_shell - it failed, so nothing was removed
                                  look with 'porelo task list', go back in with 'porelo task attach porelo-uc_shell'
                                  - which offers to start it again -
                                  discard with 'porelo task remove porelo-uc_shell'
                        exit 70
                        """);
    }

    /**
     * Starts a shell task through the launch with its output and its error stream on one writer,
     * and answers what it said there, with the exit code on a last line and the test's folder
     * named.
     */
    private String saidOnOneStream(
            final PoreloContext context, final Path dir, final TaskLaunch.AfterStart after)
            throws IOException {
        projectFile(dir, MINIMAL);
        final Path helpers = helperStandIns(dir);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        final StringWriter both = new StringWriter();
        final PrintWriter writer = new PrintWriter(both, true);
        try {
            final int code =
                    new TaskLaunch(
                                    context,
                                    LaunchRequest.builder()
                                            .task("shell")
                                            .projectFile(dir.resolve("project.yml"))
                                            .agentName("preview")
                                            .providerName(null)
                                            .credentialType(null)
                                            .tokenHours(8)
                                            .upstream(null)
                                            .noGate(true)
                                            .dryRun(false)
                                            .clearance("deny")
                                            .keep(false)
                                            .mode(org.fuin.porelo.wire.TaskMode.SHELL)
                                            .minutes(60)
                                            .repository("uc")
                                            .build())
                            .launch(new PrintedNotices(writer, writer), after)
                            .exitCode();
            return (both + "exit " + code + "\n").replace(dir.toString(), "<dir>");
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers.getParent());
        }
    }

    @Test
    void aTaskAuthorityThatIsNoRegularFileRefusesTheStartInItsOwnWords(@TempDir Path dir)
            throws IOException {
        // The host authority a task is handed is read before its container exists; one that is
        // no regular file of this account's is refused with how to fix it, never as a class name.
        final PoreloContext context = countingContext(dir);
        final Path authority = context.paths().taskCaCertificates();
        Files.createDirectories(authority);

        final int code =
                launchHandingOver(
                        context,
                        dir,
                        MINIMAL,
                        null,
                        true,
                        org.fuin.porelo.wire.TaskMode.SHELL,
                        running -> 0);

        assertThat(saidBy(dir, code))
                .isEqualTo(
                        """
                exit 70
                err:
                porelo: <dir>/config/porelo/task-ca-certificates.pem must be a regular file owned by this account; replace it with the host authority's PEM certificates and run chmod 600 <dir>/config/porelo/task-ca-certificates.pem
                out:
                agent preview, named with --agent
                task           shell
                project        uc
                repository     uc (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (uc))
                task image     porelo/uc
                subagents      none
                agent     preview\s
                reachable      agent.example.com          agent preview
                               raw.githubusercontent.com  refused on purpose by agent preview
                               ports 80 and 443; everything else is NXDOMAIN
                """);
        assertThat(err.toString()).as("never as a class name").doesNotContain("Refused");
        assertThat(runner.lines())
                .as("no container is made for it: %s", runner.lines())
                .noneMatch(line -> line.contains("podman create"));
    }

    @Test
    void anAgentTaskWhoseGateDidNotOpenIsRefusedBeforeAnythingIsBuilt(@TempDir Path dir)
            throws IOException {
        // An agent's work leaves through the gate: started without one, it worked on an empty
        // workspace with nowhere to hand its work back, and the start said exit 0.
        final PoreloContext context = countingContext(dir);

        final StartResult ended =
                launchEnded(
                        context,
                        dir,
                        OFFLINE,
                        nowhere(dir),
                        false,
                        org.fuin.porelo.wire.TaskMode.AGENT,
                        running -> 0);

        assertThat(reasonOf(ended)).isEqualTo(StartRefusal.GATE_NOT_OPEN);
        assertThat(saidBy(dir, ended.exitCode()))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: 'uc' is offline, so it takes no --upstream: nothing connects out for it, not even the host. Bring the repository in as a file with 'porelo gate restore', or start from a checkout of it on this machine.
                porelo: nothing was created; the agent would work in an empty workspace with nowhere to hand its work back. Fix what is said above, or '--attach shell' starts a shell without a gate
                out:
                agent preview, named with --agent
                task           shell
                project        uc
                repository     uc (the project's own)
                security class offline
                base image     ubuntu:24.04  (from the project's image (uc))
                task image     porelo/uc
                subagents      none
                branch         porelo/shell
                """);
        assertGateRefusedThenStartStopped(
                "porelo: nothing was created; the agent would work in an empty workspace with"
                        + " nowhere to hand its work back. Fix what is said above, or '--attach"
                        + " shell' starts a shell without a gate");
        assertThat(runner.lines())
                .as("nothing is built or made for it: %s", runner.lines())
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @Test
    void aTaskWithHostServicesWhoseGateDidNotOpenIsRefusedInEveryMode(@TempDir Path dir)
            throws IOException {
        // A host service is answered with the gate's address: a task whose gate did not open has
        // none, a shell as much as an agent, and it failed late, at the image.
        final PoreloContext context = countingContext(dir);

        final StartResult ended =
                launchEnded(
                        context,
                        dir,
                        OFFLINE
                                + """
                                egress:
                                  host_services: ["forge.internal.example"]
                                """,
                        nowhere(dir),
                        false,
                        org.fuin.porelo.wire.TaskMode.SHELL,
                        running -> 0);

        assertThat(reasonOf(ended)).isEqualTo(StartRefusal.GATE_NOT_OPEN);
        assertThat(saidBy(dir, ended.exitCode()))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: 'uc' is offline, so it takes no --upstream: nothing connects out for it, not even the host. Bring the repository in as a file with 'porelo gate restore', or start from a checkout of it on this machine.
                porelo: nothing was created; the project's host services (forge.internal.example) are reached at the gate's address, and this task would have no gate, since it did not open: fix what is said above
                out:
                agent preview, named with --agent
                task           shell
                project        uc
                repository     uc (the project's own)
                security class offline
                base image     ubuntu:24.04  (from the project's image (uc))
                task image     porelo/uc
                subagents      none
                branch         porelo/shell
                """);
        assertGateRefusedThenStartStopped(
                "porelo: nothing was created; the project's host services (forge.internal.example)"
                        + " are reached at the gate's address, and this task would have no gate,"
                        + " since it did not open: fix what is said above");
        assertThat(runner.lines())
                .as("nothing is built or made for it: %s", runner.lines())
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    /** An upstream on this machine, never reached: an offline project's gate refuses any. */
    private static String nowhere(final Path dir) {
        return dir.resolve("nowhere.git").toString();
    }

    /**
     * Asserts that why the offline project's gate did not open is said first, and then the line the
     * start stops with: the second points at the first as what to fix.
     */
    private void assertGateRefusedThenStartStopped(final String stopped) {
        final List<String> said = err.toString().lines().toList();
        final int notOpened = indexOf(said, "porelo: 'uc' is offline, so it takes no --upstream");
        assertThat(notOpened).as("why the gate did not open: %s", err).isNotNegative();
        assertThat(said).as("why the start stops: %s", err).contains(stopped);
        assertThat(said.indexOf(stopped))
                .as("said after why the gate did not open: %s", err)
                .isGreaterThan(notOpened);
    }

    /**
     * The move of a reviewer's workspace to its pinned head, as the stand-in runtime is told it.
     */
    private static final String TO_PINNED = "-B pinned porelo/pinned";

    /**
     * Writes a stand-in runtime that keeps, one line each, what it is asked to run in a container,
     * and refuses the move to a pinned head when told to.
     */
    private static Path loggingPodman(final Path dir, final boolean refusingPinned)
            throws IOException {
        final Path podman = dir.resolve("logging-podman");
        Files.writeString(
                podman,
                "#!/bin/sh\nprintf '%s\\n' \"$*\" >> "
                        + shellArgument(dir.resolve("podman.said").toString())
                        + "\n"
                        + (refusingPinned
                                ? "case \"$*\" in *'" + TO_PINNED + "'*) exit 1;; esac\n"
                                : ""));
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return podman;
    }

    /** What the stand-in runtime was asked to run in a container so far. */
    private static List<String> said(final Path dir) {
        try {
            final Path said = dir.resolve("podman.said");
            return Files.isRegularFile(said) ? Files.readAllLines(said) : List.of();
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /** Runs a start with the given stand-in runtime in place of the usual one. */
    private static <T> T withPodman(final Path podman, final java.util.concurrent.Callable<T> start)
            throws Exception {
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        try {
            return start.call();
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }
    }

    /** Whether one line moves the workspace to its pinned head, its fetch first. */
    private static boolean fetchesThenStandsAtPinned(final String line) {
        final int fetch = line.indexOf("git fetch -q porelo");
        return fetch >= 0
                && line.contains(TaskWorkspace.MOUNT)
                && line.indexOf("git checkout -q " + TO_PINNED) > fetch;
    }

    @Test
    void aNewReviewerAtAPullRequestStandsAtItsPinnedHeadBeforeItsAgentRuns(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = countingContext(dir);
        final Path podman = loggingPodman(dir, false);
        final List<String> order = new ArrayList<>();
        final List<String> atBegin = new ArrayList<>();
        final List<String> atAgent = new ArrayList<>();

        final int code =
                withPodman(
                        podman,
                        () ->
                                launchAtPullRequest(
                                        context,
                                        dir,
                                        org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                                java.util.List.of(
                                                        org.fuin.porelo.gate.review.Right.REPLY,
                                                        org.fuin.porelo.gate.review.Right
                                                                .OPEN_THREADS)),
                                        (container, place) -> {
                                            order.add("run");
                                            atBegin.addAll(said(dir));
                                        },
                                        order,
                                        () -> atAgent.addAll(said(dir))));

        assertThat(code).as("started: %s", err).isZero();
        assertThat(order).as("the run before the agent").containsExactly("run", "agent");
        assertThat(atBegin)
                .as("its workspace is made before its run is pinned: %s", atBegin)
                .noneMatch(line -> line.contains(TO_PINNED));
        assertThat(atAgent)
                .as("its workspace fetched and stood at its pinned head before its agent ran")
                .filteredOn(line -> line.contains(TO_PINNED))
                .singleElement()
                .matches(TaskRunCommandTest::fetchesThenStandsAtPinned, "fetches, then checks out");
    }

    @Test
    void aReaderAtAnotherTasksPullRequestRecordsNoAccount(@TempDir Path dir) throws Exception {
        // Built as the start builds it, from what was named.
        final TaskParts parts =
                new TaskParts.Asked(
                                java.util.Set.of(org.fuin.porelo.gate.review.Right.REPLY),
                                null,
                                null,
                                false,
                                false,
                                false,
                                false)
                        .atAnothersWork();
        final PoreloContext context = countingContext(dir);
        final List<RunPlace> seen = new ArrayList<>();

        final int code =
                withPodman(
                        loggingPodman(dir, false),
                        () ->
                                launchAtPullRequest(
                                        context,
                                        dir,
                                        parts,
                                        (container, place) ->
                                                seen.add(
                                                        RunPlace.readFrom(
                                                                context.paths()
                                                                        .tasks()
                                                                        .containerState(
                                                                                container))),
                                        new ArrayList<>(),
                                        () -> {}));

        assertThat(code).as("started: %s", err).isZero();
        assertThat(seen).as("its place, recorded when its run starts").hasSize(1);
        final RunPlace recorded = seen.getFirst();
        assertThat(recorded).as("its place, recorded").isNotNull();
        assertThat(recorded.parts().readsAnothersWork()).as("another task's work").isTrue();
        assertThat(recorded.parts().document())
                .as("no account is recorded")
                .doesNotContainKey("writeAs");
    }

    @Test
    void aNewReviewerWhoseWorkspaceCannotStandAtItsPinnedHeadIsRefusedBeforeItsAgentRuns(
            @TempDir Path dir) throws Exception {
        final PoreloContext context = countingContext(dir);
        final Path podman = loggingPodman(dir, true);
        final List<String> order = new ArrayList<>();

        final Throwable thrown =
                org.assertj.core.api.Assertions.catchThrowable(
                        () ->
                                withPodman(
                                        podman,
                                        () ->
                                                launchAtPullRequest(
                                                        context,
                                                        dir,
                                                        org.fuin.porelo.gate.review.TaskParts
                                                                .anothersWork(
                                                                        java.util.List.of(
                                                                                org.fuin.porelo.gate
                                                                                        .review
                                                                                        .Right
                                                                                        .REPLY,
                                                                                org.fuin.porelo.gate
                                                                                        .review
                                                                                        .Right
                                                                                        .OPEN_THREADS)),
                                                        (container, place) -> order.add("run"),
                                                        order,
                                                        () -> {})));

        assertThat(thrown)
                .as("refused as a run that cannot begin, which the start answers with 69")
                .isInstanceOf(TaskLaunch.RunStarts.Refused.class)
                .hasMessageContaining("workspace " + TaskWorkspace.MOUNT);
        assertThat(order).as("its run began, its agent never ran").containsExactly("run");
        assertThat(runner.lines())
                .as("the container it made is stopped: %s", runner.lines())
                .anyMatch(line -> line.contains("podman rm") || line.contains("podman stop"));
    }

    @Test
    void anAuthorAtItsOwnPullRequestIsNotMovedToAPinnedHead(@TempDir Path dir) throws Exception {
        final PoreloContext context = countingContext(dir);
        final Path podman = loggingPodman(dir, false);
        final List<String> order = new ArrayList<>();

        final int code =
                withPodman(
                        podman,
                        () ->
                                launchAtPullRequest(
                                        context,
                                        dir,
                                        TaskParts.ownWork(),
                                        (container, place) -> order.add("run"),
                                        order,
                                        () -> {}));

        assertThat(code).as("started: %s", err).isZero();
        assertThat(order).as("its run began and its agent ran").containsExactly("run", "agent");
        assertThat(said(dir))
                .as("its workspace stays as its start made it")
                .noneMatch(line -> line.contains(TO_PINNED));
    }

    /** The command line a task's gate was started with, as its start recorded it. */
    private List<String> gateStartedFor(final Path dir, final TaskParts parts) throws Exception {
        final PoreloContext context = countingContext(dir);
        final Path podman = loggingPodman(dir, false);
        final List<String> gate = new ArrayList<>();

        final int code =
                withPodman(
                        podman,
                        () ->
                                launchAtPullRequest(
                                        context,
                                        dir,
                                        parts,
                                        (container, place) -> {},
                                        new ArrayList<>(),
                                        () ->
                                                gate.addAll(
                                                        TaskHelpers.readFrom(
                                                                        context.paths()
                                                                                .tasks()
                                                                                .containerState(
                                                                                        "porelo-uc_shell"))
                                                                .helpers()
                                                                .stream()
                                                                .filter(
                                                                        helper ->
                                                                                helper.name()
                                                                                        .equals(
                                                                                                "gate"))
                                                                .findFirst()
                                                                .orElseThrow()
                                                                .command())));

        assertThat(code).as("started: %s", err).isZero();
        return gate;
    }

    @Test
    void theGateOfATaskWhoseRightsHoldNoPushIsToldToRefusePushes(@TempDir Path dir)
            throws Exception {
        final TaskParts withoutPush =
                new TaskParts(
                        TaskParts.Workspace.OWN,
                        List.of(),
                        true,
                        java.util.Set.of(org.fuin.porelo.gate.review.Right.REPLY),
                        false);

        assertThat(gateStartedFor(dir, withoutPush))
                .as("the gate's recorded command line")
                .contains(GateWiring.NO_PUSH);
    }

    @Test
    void theGateOfATaskThatMayPushTakesItsPushes(@TempDir Path dir) throws Exception {
        assertThat(gateStartedFor(dir, TaskParts.ownWork()))
                .as("the gate's recorded command line")
                .doesNotContain(GateWiring.NO_PUSH);
    }

    @Test
    void thePinnedGateOfATaskThatReadsAnothersWorkIsNeverToldOfPushes(@TempDir Path dir)
            throws Exception {
        // Its gate takes no push of any kind already; the option is for a gate that otherwise
        // would.
        assertThat(
                        gateStartedFor(
                                dir,
                                TaskParts.anothersWork(
                                        List.of(org.fuin.porelo.gate.review.Right.REPLY))))
                .as("the pinned gate's recorded command line")
                .contains("--pinned-repository")
                .doesNotContain(GateWiring.NO_PUSH);
    }

    /** A reviewer recorded at a pull request, brought back without a place, resumable here. */
    private @org.jspecify.annotations.Nullable LaunchExisting reviewerResumed(
            final PoreloContext context,
            final Path dir,
            final Path podman,
            final List<String> order)
            throws Exception {
        final Path state = Files.createDirectories(context.paths().tasks().containerState(RESUMED));
        RunPlace.atPullRequest(
                        org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                java.util.List.of(
                                        org.fuin.porelo.gate.review.Right.REPLY,
                                        org.fuin.porelo.gate.review.Right.OPEN_THREADS)),
                        "shell",
                        BROUGHT_BACK_AT)
                .writeTo(state);
        runner.answering("{{.Id}}", "e".repeat(64));
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        return withPodman(
                podman,
                () -> resumedWithoutAPlace(context, dir, (container, place) -> order.add("run")));
    }

    @Test
    void aReviewerBroughtBackWithoutAPlaceStandsAtItsPinnedHeadBeforeItsAgentRuns(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir, true);
        final List<String> order = new ArrayList<>();

        final @org.jspecify.annotations.Nullable LaunchExisting resumed =
                reviewerResumed(context, dir, loggingPodman(dir, false), order);

        assertThat(order).as("its run began").containsExactly("run");
        assertThat(resumed)
                .as("brought back, for its agent to run: %s", err)
                .isNotNull()
                .extracting(LaunchExisting::code)
                .isEqualTo(0);
        assertThat(said(dir))
                .as("its workspace fetched and stood at its pinned head")
                .filteredOn(line -> line.contains(TO_PINNED))
                .singleElement()
                .matches(TaskRunCommandTest::fetchesThenStandsAtPinned, "fetches, then checks out");
    }

    @Test
    void aReviewerBroughtBackWhoseWorkspaceCannotStandAtItsPinnedHeadIsRefused(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir, true);
        final List<String> order = new ArrayList<>();

        final @org.jspecify.annotations.Nullable LaunchExisting resumed =
                reviewerResumed(context, dir, loggingPodman(dir, true), order);

        assertThat(resumed)
                .as("refused, so its agent does not run: %s", err)
                .isNotNull()
                .extracting(LaunchExisting::code)
                .isEqualTo(69);
        assertThat(err.toString())
                .as("says its workspace, never a token")
                .contains("workspace " + TaskWorkspace.MOUNT)
                .doesNotContain("GIT_CONFIG");
    }

    @Test
    void aTaskKeptAfterItsStartFailedComesBackWithTheHelpersItHad(@TempDir Path dir)
            throws IOException {

        // Its gate was up when its agent's file in the workspace could not be placed; kept, the
        // start recorded none of it, and a start that brought it back brought no gate.
        final PoreloContext context = countingContext(dir);
        Files.writeString(context.paths().xdg().data().resolve("adapters/preview.yaml.places"), "");
        final Path podman = dir.resolve("refusing-podman");
        Files.writeString(
                podman,
                "#!/bin/sh\ncase \"$*\" in *'tee "
                        + TaskWorkspace.MOUNT
                        + "/'*) exit 1 ;; esac\nexit 0\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final Path helpers = helperStandIns(dir);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        try {
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview");
            assertThat(started).as("refused: %s", err).isEqualTo(70);
            assertThat(out.toString())
                    .as("its gate was up, and it is kept to start again: %s", out)
                    .contains("gate      http")
                    .contains("which offers to start it again");
            // As podman lists it: the id the start recorded and the task's label.
            final String recorded =
                    org.fuin.porelo.wire.Sidecar.recordedId(
                            context.paths().tasks().containerState("porelo-uc_shell"));
            assertThat(recorded).as("the kept start recorded its container's id").isNotNull();
            runner.answering("{{.State.Status}}", "exited");
            runner.answering("{{.Id}}", recorded);
            runner.answering(
                    "ps",
                    RUNNING_SHELL
                            .replace("porelo-uc-shell", "porelo-uc_shell")
                            .replace("Up 4 minutes", "Exited (0) 4 minutes ago")
                            .replace("\t\n", "\t\t" + recorded + "\tshell\n"));

            assertThat(new TaskControl(context).resume("porelo-uc_shell").outcome())
                    .as("it comes back with what it had: %s", err)
                    .isNotEqualTo(TaskControl.Outcome.NO_HELPERS_RECORDED)
                    .isNotEqualTo(TaskControl.Outcome.NO_CONTAINER);
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers.getParent());
        }
    }

    @Test
    void aStartWhoseGateNeverRecordsItsPidFailsAndLeavesNoHelperRunning(@TempDir Path dir)
            throws IOException {

        // Answered 0, such a start left a task with no gate, and the gate it had started was named
        // by no pid file, so nothing that cleans up ever found it.
        final PoreloContext context =
                countingContext(dir)
                        .withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        PlantedLog.store(context);
        PlantedLog.open(context);
        final Path directory = Files.createDirectories(dir.resolve("helpers"));
        final Path helpers = directory.resolve("porelo");
        Files.writeString(
                helpers,
                "#!/bin/sh\n"
                        + org.fuin.porelo.app.testsupport.NetworkServicesStandIn.serves()
                        + OwnPorelo.watcher(HelperStandIn.registry(directory), true)
                        + "if [ \"$1\" = gate ] && [ \"$2\" = serve ]; then\n"
                        + HelperStandIn.lines(HelperStandIn.registry(directory), false)
                        + "fi\n"
                        + HelperStandIn.lines(HelperStandIn.registry(directory), true));
        Files.setPosixFilePermissions(
                helpers, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        try {
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview");

            assertThat(started)
                    .as("a gate that never came up fails the start: %s", err)
                    .isEqualTo(70);
            assertThat(err.toString()).contains("the git gate did not come up");
            PlantedLog.assertSaidWithoutVaultValues(err.toString());
            assertThat(HelperStandIn.started(directory))
                    .as("its gate was started: %s", out)
                    .isPositive();
            assertThat(HelperStandIn.anyRunning(directory))
                    .as("and nothing the start made is left running")
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(directory);
        }
    }

    @Test
    void aStartThatLosesTheNameToAnotherStartStopsNothingOfThatOne(@TempDir Path dir)
            throws IOException {

        // Two starts of one name: the one whose create was refused for the taken name cleaned up by
        // the record on disk, which by then was the other's, and stopped the other's task.
        final PoreloContext context = context(dir, true);
        final String other = "f".repeat(64);
        final java.util.concurrent.atomic.AtomicReference<String> named =
                new java.util.concurrent.atomic.AtomicReference<>();
        ((StoppingCommandRunner) runner)
                .beforeCreate(
                        command -> {
                            final String container =
                                    command.arguments()
                                            .get(command.arguments().indexOf("--name") + 1);
                            named.set(container);
                            try {
                                // What the other start recorded, the moment before this create.
                                org.fuin.porelo.wire.Sidecar.recordId(
                                        context.paths().tasks().containerState(container), other);
                                TaskIdentityFixture.record(
                                        context.paths(), container, "uc", "shell", other);
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                            runner.answering(
                                    "ps",
                                    container
                                            + "\tUp 1 second\t\t\tuc\tguarded\tuc\t\t"
                                            + other
                                            + "\tshell\n");
                        });
        runner.failing(
                " create ",
                125,
                "Error: creating container storage: the container name is already in use");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("the second start fails: %s", err).isNotZero();
        assertThat(named.get()).as("it reached its create: %s", err).isNotNull();
        assertThat(runner.lines())
                .as("nothing is stopped or removed of the other start's task")
                .noneMatch(
                        line ->
                                (line.startsWith("podman stop") || line.startsWith("podman rm"))
                                        && line.contains(other));
        assertThat(context.recordedId(named.get()))
                .as("whose record stays as that start wrote it")
                .isEqualTo(other);
    }

    @Test
    void aFailedStartForgetsTheNamesRecordOfAContainerThatIsGone(@TempDir Path dir)
            throws IOException {

        // A start that made nothing left the name's record of a container podman no longer
        // knows: it touched nothing, as for a live one, and the record named a task that was
        // gone.
        final PoreloContext context = context(dir, true);
        final String gone = "e".repeat(64);
        final java.util.concurrent.atomic.AtomicReference<String> named =
                new java.util.concurrent.atomic.AtomicReference<>();
        ((StoppingCommandRunner) runner)
                .beforeCreate(
                        command -> {
                            final String container =
                                    command.arguments()
                                            .get(command.arguments().indexOf("--name") + 1);
                            named.set(container);
                            try {
                                // A record of a container that is gone, the moment before this
                                // create.
                                org.fuin.porelo.wire.Sidecar.recordId(
                                        context.paths().tasks().containerState(container), gone);
                                TaskIdentityFixture.record(
                                        context.paths(), container, "uc", "shell", gone);
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        });
        runner.failing(
                " create ",
                125,
                "Error: creating container storage: the container name is already in use");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("the start fails: %s", err).isNotZero();
        assertThat(named.get()).as("it reached its create: %s", err).isNotNull();
        assertThat(context.recordedId(named.get()))
                .as("the record of the container that is gone is forgotten: %s", err)
                .isNull();
    }

    @Test
    void aStartWhoseBrokerNeverGivesItsTokenFailsAndLeavesItNotRunning(@TempDir Path dir)
            throws IOException {

        // Taken for "nothing brokered", a broker that never wrote its token let the start go on and
        // answer 0 for an agent with no credential, while the broker it started ran on.
        final PoreloContext context =
                brokeredContext(dir)
                        .withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, broker(helpers, false, ownPorelo).toString());
        try {
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(started)
                    .as("a broker that never came up fails the start: %s", err)
                    .isEqualTo(70);
            assertThat(err.toString())
                    .contains("the credential proxy did not come up: it still ran after 2")
                    .contains("'limits.machines'");
            assertThat(HelperStandIn.started(helpers)).as("its broker was started").isEqualTo(1);
            assertThat(HelperStandIn.anyRunning(helpers))
                    .as("and is not left running: %s", out)
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            // What the start's opening cached, as the account's keyring would have kept it.
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aStartWaitsForABrokerThatIsSlowAndStillRuns(@TempDir Path dir) throws IOException {

        final PoreloContext context =
                brokeredContext(dir)
                        .withLimits(org.fuin.porelo.wire.LimitFactors.parse("services=0.1"));
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        final Path program = broker(helpers, true, ownPorelo);
        Files.writeString(
                program,
                Files.readString(program).replaceFirst("previous=\n", "sleep 5\n  previous=\n"));
        System.setProperty(PoreloBinary.NAMED, program.toString());
        try {
            final long before = System.nanoTime();
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");
            final long seconds = java.time.Duration.ofNanos(System.nanoTime() - before).toSeconds();
            assertThat(err.toString())
                    .as("after %s s, exit %s", seconds, started)
                    .doesNotContain("did not come up");
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aStartSaysThatItsBrokerEndedAndHow(@TempDir Path dir) throws IOException {

        final PoreloContext context = brokeredContext(dir);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        final Path program = broker(helpers, true, ownPorelo);
        Files.writeString(
                program,
                Files.readString(program).replaceFirst("previous=\n", "exit 3\n  previous=\n"));
        System.setProperty(PoreloBinary.NAMED, program.toString());
        try {
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");
            assertThat(started).isEqualTo(70);
            assertThat(err.toString())
                    .contains("the credential proxy did not come up: it ended with exit code 3");
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aStartWhoseBrokerNeverRecordsItsPidFailsAndLeavesItNotRunning(@TempDir Path dir)
            throws IOException {

        // Taken as up once its token was there, a broker that never recorded its pid let the start
        // answer 0, and nothing that cleans up by the pid files ever found it.
        final PoreloContext context =
                brokeredContext(dir)
                        .withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(
                PoreloBinary.NAMED, broker(helpers, true, ownPorelo, false, false).toString());
        try {
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(started)
                    .as("a broker that never recorded its pid fails the start: %s", err)
                    .isEqualTo(70);
            assertThat(err.toString()).contains("the credential proxy did not come up");
            PlantedLog.assertSaidWithoutSecrets(err.toString());
            // Nothing was made, so the clean-up removed the task's folder and the log in it.
            assertThat(context.paths().tasks().containerState("porelo-uc_shell")).doesNotExist();
            assertThat(pathsNamed(dir, err + "\n" + out))
                    .as("every path the start names is there after its clean-up: %s", err)
                    .allMatch(Files::exists);
            assertThat(HelperStandIn.started(helpers)).as("its broker was started").isEqualTo(1);
            assertThat(HelperStandIn.anyRunning(helpers))
                    .as("and is not left running: %s", out)
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            // What the start's opening cached, as the account's keyring would have kept it.
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    /** The paths under a directory that a start's words name. */
    private static List<Path> pathsNamed(final Path dir, final String said) {
        return java.util.regex.Pattern.compile(
                        java.util.regex.Pattern.quote(dir.toString()) + "[^\\s'\",;)]*")
                .matcher(said)
                .results()
                .map(named -> Path.of(named.group()))
                .toList();
    }

    @Test
    void aStartThatCannotReadTheRecordsFailsBeforeAnythingIsMadeOnlyForAProjectWithRepositories(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = brokeredContext(dir);
        installedAdapter(context, "maven");
        final EcosystemDetector adapters =
                new EcosystemDetector() {
                    @Override
                    public org.fuin.porelo.ecosystem.api.Detection detect(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    plugin,
                            final Path checkout,
                            final Path home) {
                        throw new AssertionError("a start with a project file detects nothing");
                    }

                    @Override
                    public List<org.fuin.porelo.ecosystem.api.File> configure(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    plugin,
                            final List<org.fuin.porelo.ecosystem.api.Repository> repositories,
                            final org.fuin.porelo.ecosystem.api.Extension extension,
                            final org.fuin.porelo.wire.LimitFactors limits) {
                        return List.of();
                    }
                };
        // A records file no YAML reader takes.
        final Path records = context.paths().vault().credentialRegistry();
        Files.createDirectories(records.getParent());
        Files.writeString(records, "credentials: [unclosed\n");
        projectFile(
                dir,
                MINIMAL
                        + """
                        tool_repositories:
                          - ecosystem: maven
                            name: corp
                            url: "https://repo.example.org/maven/"
                            credential: corp-nexus
                        """);

        try {
            final int started =
                    startWithAdapters(
                            context, adapters, "-p", "uc", "--agent", "preview", "--no-gate");

            assertThat(started).as("the records cannot be read: %s", err).isEqualTo(69);
            assertThat(err.toString())
                    .contains("the credentials this machine records cannot be read")
                    .contains("nothing was created");

            err.getBuffer().setLength(0);
            projectFile(dir, MINIMAL);
            startWithAdapters(context, adapters, "-p", "uc", "--agent", "preview", "--no-gate");
            assertThat(err.toString())
                    .as("a project that declares no repository never reads the records")
                    .doesNotContain("the credentials this machine records cannot be read");
        } finally {
            // What the start's opening cached, as the account's keyring would have kept it.
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aStartWhoseRepositoryBrokerNeverRecordsItsPidFailsAndLeavesItNotRunning(@TempDir Path dir)
            throws IOException {

        // Taken as up once it listened, and said and gone on without when it was not, a
        // repository broker that never recorded its pid let the start answer 0, and nothing that
        // cleans up by the pid files ever found it.
        final PoreloContext context =
                brokeredContext(dir)
                        .withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        recordsNexus(context);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(
                PoreloBinary.NAMED, repositoryBroker(helpers, ownPorelo, false).toString());
        installedAdapter(context, "maven");
        final EcosystemDetector adapters =
                new EcosystemDetector() {
                    @Override
                    public org.fuin.porelo.ecosystem.api.Detection detect(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    plugin,
                            final Path checkout,
                            final Path home) {
                        throw new AssertionError("a start with a project file detects nothing");
                    }

                    @Override
                    public List<org.fuin.porelo.ecosystem.api.File> configure(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    plugin,
                            final List<org.fuin.porelo.ecosystem.api.Repository> repositories,
                            final org.fuin.porelo.ecosystem.api.Extension extension,
                            final org.fuin.porelo.wire.LimitFactors limits) {
                        return List.of();
                    }
                };
        try {
            projectFile(
                    dir,
                    MINIMAL
                            + """
                            tool_repositories:
                              - ecosystem: maven
                                name: corp
                                url: "https://repo.example.org/maven/"
                                credential: corp-nexus
                            """);
            final int started =
                    startWithAdapters(
                            context, adapters, "-p", "uc", "--agent", "preview", "--no-gate");

            assertThat(started)
                    .as("a repository broker that never recorded its pid fails the start: %s", err)
                    .isEqualTo(70);
            assertThat(err.toString()).contains("the repository broker did not come up");
            PlantedLog.assertSaidWithoutVaultValues(err.toString());
            assertThat(HelperStandIn.started(helpers))
                    .as("the credential broker and the repository broker were started")
                    .isEqualTo(2);
            assertThat(HelperStandIn.anyRunning(helpers))
                    .as("and neither is left running: %s", out)
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            // What the start's opening cached, as the account's keyring would have kept it.
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    /** Records the credential {@code corp-nexus} beside the agent's own, both in the vault. */
    private static void recordsNexus(final PoreloContext context) throws IOException {
        // The credential recorded at the repository's address, its secret bound to the record.
        final var nexus =
                new org.fuin.porelo.core.credential.Credential(
                        "corp-nexus",
                        org.fuin.porelo.core.credential.Credential.Instance.at(
                                "packages", "https://repo.example.org/"),
                        null,
                        NeedCredentials.PERSON,
                        new org.fuin.porelo.core.credential.Credential.Account(null, "builder"),
                        "basic",
                        java.util.Map.of(),
                        java.util.Map.of(),
                        org.fuin.porelo.core.credential.Credential.Source.VAULT,
                        null,
                        null,
                        false);
        CredentialSeams.recordOnly(new CredentialDeclarations(context), nexus);
        ProviderRecords.write(
                context,
                java.util.Map.of(
                        "preview",
                        new org.fuin.porelo.vault.VaultEntry("test-key", "api-key"),
                        nexus.vaultName(),
                        CredentialSecrets.bind(nexus, PlantedLog.STORED)),
                "test-passphrase".toCharArray());
    }

    /** The token the stand-in for the repository broker gives: no secret, but of its shape. */
    private static final String REPOSITORY_TOKEN = "porelo_pt_" + "FAKE".repeat(8);

    /** The container of the task {@code shell} of {@code uc}. */
    private static final String MADE = "porelo-uc_shell";

    private static final String READ_WITH_A_CREDENTIAL =
            MINIMAL
                    + """
                    tool_repositories:
                      - ecosystem: maven
                        name: corp
                        url: "https://repo.example.org/maven/"
                        credential: corp-nexus
                    """;

    /** An adapter that notes the address of each question and answers what {@code answer} does. */
    private static EcosystemDetector notingAddresses(
            final List<String> asked, final java.util.function.UnaryOperator<String> answer) {
        return new EcosystemDetector() {
            @Override
            public org.fuin.porelo.ecosystem.api.Detection detect(
                    final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description plugin,
                    final Path checkout,
                    final Path home) {
                throw new AssertionError("a start with a project file detects nothing");
            }

            @Override
            public List<org.fuin.porelo.ecosystem.api.File> configure(
                    final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description plugin,
                    final List<org.fuin.porelo.ecosystem.api.Repository> repositories,
                    final org.fuin.porelo.ecosystem.api.Extension extension,
                    final org.fuin.porelo.wire.LimitFactors limits) {
                final String address = repositories.getFirst().url();
                asked.add(address);
                return List.of(
                        new org.fuin.porelo.ecosystem.api.File(
                                ".m2/settings.xml", answer.apply(address), true));
            }
        };
    }

    private static void forgetsTheOpenedVault(final PoreloContext context) {
        if (org.fuin.porelo.vault.KernelKeyring.available()) {
            new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                    .forget();
        }
    }

    @Test
    void anAdapterThatRefusesTheBrokersAddressLeavesNothingOfTheStart(@TempDir Path dir)
            throws Exception {

        // Only the second question has the real address: refused there, the brokers run, the ports
        // are held and the name is claimed, and what is left would keep the next start out.
        final PoreloContext context = brokeredContext(dir);
        recordsNexus(context);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(
                PoreloBinary.NAMED, repositoryBroker(helpers, ownPorelo, true).toString());
        installedAdapter(context, "maven");
        final List<String> asked = new ArrayList<>();
        try {
            projectFile(dir, READ_WITH_A_CREDENTIAL);
            final int started =
                    startWithAdapters(
                            context,
                            notingAddresses(
                                    asked,
                                    address -> {
                                        if (address.contains(REPOSITORY_TOKEN)) {
                                            throw new IllegalStateException("not " + address);
                                        }
                                        return address;
                                    }),
                            "-p",
                            "uc",
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(started).as("refused: %s", err).isEqualTo(69);
            assertThat(asked).as("asked early, and with the broker's address").hasSize(2);
            assertThat(asked.getFirst()).doesNotContain(REPOSITORY_TOKEN);
            assertThat(err.toString()).contains("'maven'", "failed");
            assertThat(out.toString() + err).doesNotContain(REPOSITORY_TOKEN);
            assertThat(runner.lines())
                    .as("no container is made")
                    .noneMatch(line -> line.contains("podman create"));
            assertThat(HelperStandIn.started(helpers)).as("both brokers came up").isEqualTo(2);
            assertThat(HelperStandIn.anyRunning(helpers)).as("and are ended").isFalse();
            assertThat(context.paths().tasks().containerState(MADE)).as("its state").doesNotExist();
            assertThat(context.paths().messaging().mailbox(MADE)).as("its mailbox").doesNotExist();
            assertThat(new TaskReservations(context).protectedNames())
                    .as("its name is free again")
                    .doesNotContain(MADE);
            letGo(java.net.URI.create(asked.getLast()).getPort());
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            forgetsTheOpenedVault(context);
        }
    }

    /** Asserts that nothing holds the port any more, once what held it had its time to end. */
    private static void letGo(final int port) throws InterruptedException {
        final long until = System.nanoTime() + java.time.Duration.ofSeconds(10).toNanos();
        while (true) {
            try (java.net.ServerSocket free =
                    new java.net.ServerSocket(
                            port, 1, java.net.InetAddress.ofLiteral("127.0.0.1"))) {
                assertThat(free.isBound()).isTrue();
                return;
            } catch (final IOException ex) {
                assertThat(System.nanoTime()).as("port %s is still held", port).isLessThan(until);
                Thread.sleep(50);
            }
        }
    }

    @Test
    void aStartGivesTheBuildToolTheBrokersAddressAndSaysItsTokenNowhere(@TempDir Path dir)
            throws Exception {

        // The token lets whoever has it read the repositories for as long as the task runs.
        final PoreloContext context = brokeredContext(dir);
        recordsNexus(context);
        runner.answering("/usr/bin/cat /etc/hosts", "169.254.1.2\thost.containers.internal\n");
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final Path placed = dir.resolve("placed");
        final Path said = dir.resolve("podman.said");
        final Path podman = dir.resolve("placing-podman");
        Files.writeString(
                podman,
                "#!/bin/sh\nprintf '%s\\n' \"$*\" >> "
                        + shellArgument(said.toString())
                        + "\ncase \"$*\" in *' tee /home/agent/.m2/settings.xml') cat > "
                        + shellArgument(placed.toString())
                        + " ;; esac\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        System.setProperty(
                PoreloBinary.NAMED, repositoryBroker(helpers, ownPorelo, true).toString());
        installedAdapter(context, "maven");
        final List<String> asked = new ArrayList<>();
        try {
            projectFile(dir, READ_WITH_A_CREDENTIAL);
            final int started =
                    startWithAdapters(
                            context,
                            notingAddresses(asked, address -> address),
                            "-p",
                            "uc",
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(started).as("started: %s", err).isZero();
            assertThat(asked).hasSize(2);
            assertThat(asked.getFirst()).doesNotContain(REPOSITORY_TOKEN);
            assertThat(asked.getLast())
                    .matches(
                            "http://host\\.containers\\.internal:[1-9][0-9]*/"
                                    + REPOSITORY_TOKEN
                                    + "/corp/");
            assertThat(placed).as("the second answer's file").hasContent(asked.getLast());
            assertThat(out.toString() + err)
                    .as("what the start says")
                    .contains("PORELO_REPOSITORY_CORP_URL")
                    .doesNotContain(REPOSITORY_TOKEN);
            assertThat(org.fuin.porelo.app.base.EventLog.of(context).entries(null).toString())
                    .as("the event log")
                    .doesNotContain(REPOSITORY_TOKEN);
            assertThat(String.join("\n", runner.lines()) + Files.readString(said))
                    .as("no command line")
                    .doesNotContain(REPOSITORY_TOKEN);
            final Path state = context.paths().tasks().containerState(MADE);
            assertThat(context.paths().messaging().mailbox(MADE))
                    .as("the name its mailbox is under")
                    .exists();
            assertThat(new TaskReservations(context).protectedNames())
                    .as("the name it is claimed under")
                    .contains(MADE);
            try (var files = Files.list(state)) {
                for (final Path each :
                        files.filter(Files::isRegularFile)
                                .filter(file -> !file.endsWith("repository.token"))
                                .toList()) {
                    assertThat(Files.readString(each, StandardCharsets.ISO_8859_1))
                            .as("%s", each.getFileName())
                            .doesNotContain(REPOSITORY_TOKEN);
                }
            }
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            forgetsTheOpenedVault(context);
        }
    }

    /**
     * A porelo whose {@code vault serve} is a stand-in that comes up, as {@link #broker(Path,
     * boolean, String)} makes it, and whose {@code vault repositories} listens at its port, gives a
     * token and records its pid only when {@code recordsItsPid}; everything else is this build's.
     */
    private static Path repositoryBroker(Path helpers, String ownPorelo, boolean recordsItsPid)
            throws IOException {
        final Path program = helpers.resolve("repository-porelo");
        Files.writeString(
                program,
                """
                #!/bin/sh
                if [ "$1" = vault ] && [ "$2" = serve ]; then
                  previous=
                  for argument; do
                    case "$previous" in
                      --token-file) echo stand-in-token > "$argument" ;;
                    esac
                    previous=$argument
                  done
                %4$s
                %1$s
                fi
                if [ "$1" = vault ] && [ "$2" = repositories ]; then
                  previous=
                  for argument; do
                    [ "$previous" = --token-file ] && echo '%5$s' > "$argument"
                    previous=$argument
                  done
                %4$s
                %2$s
                fi
                exec %3$s "$@"
                """
                        .formatted(
                                HelperStandIn.lines(HelperStandIn.registry(helpers), true),
                                HelperStandIn.lines(HelperStandIn.registry(helpers), recordsItsPid),
                                shellArgument(ownPorelo),
                                PortStandIn.lines(),
                                REPOSITORY_TOKEN));
        Files.setPosixFilePermissions(
                program, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return program;
    }

    @Test
    void aStartWhoseWatcherNeverRecordsItsPidFailsAndLeavesNoHelperRunning(@TempDir Path dir)
            throws IOException {

        // Taken as up once it listened, a watcher that never recorded its pid let the start answer
        // 0, and nothing that cleans up by the pid files ever found it.
        final PoreloContext context =
                countingContext(dir)
                        .withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        PlantedLog.store(context);
        PlantedLog.open(context);
        final Path directory = Files.createDirectories(dir.resolve("helpers"));
        final Path helpers = directory.resolve("porelo");
        // Every other helper comes up; the watcher listens and never records its pid.
        Files.writeString(
                helpers,
                "#!/bin/sh\n"
                        + OwnPorelo.watcher(HelperStandIn.registry(directory), false)
                        + HelperStandIn.lines(HelperStandIn.registry(directory), true));
        Files.setPosixFilePermissions(
                helpers, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        try {
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--clearance",
                            "prompt");

            assertThat(started)
                    .as("a watcher that never recorded its pid fails the start: %s", err)
                    .isEqualTo(70);
            assertThat(err.toString()).contains("the clearance watcher did not come up");
            PlantedLog.assertSaidWithoutVaultValues(err.toString());
            assertThat(HelperStandIn.started(directory))
                    .as("its helpers were started: %s", out)
                    .isGreaterThanOrEqualTo(2);
            assertThat(HelperStandIn.anyRunning(directory))
                    .as("and nothing the start made is left running")
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(directory);
        }
    }

    @Test
    void aStartWhoseWatcherNeverListensFailsAndLeavesNoHelperRunning(@TempDir Path dir)
            throws IOException {

        // Only warned about, a watcher that never listened left the start answering 0 with no one
        // to ask about a blocked connection, and the watcher running.
        final PoreloContext context = countingContext(dir);
        final Path directory = Files.createDirectories(dir.resolve("helpers"));
        final Path helpers = directory.resolve("porelo");
        // Every helper comes up, recording its pid; the watcher never makes its socket.
        Files.writeString(
                helpers,
                "#!/bin/sh\n" + HelperStandIn.lines(HelperStandIn.registry(directory), true));
        Files.setPosixFilePermissions(
                helpers, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        try {
            final int started =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--clearance",
                            "prompt");

            assertThat(started)
                    .as("a watcher that never listened fails the start: %s", err)
                    .isEqualTo(70);
            assertThat(err.toString()).contains("the clearance watcher");
            assertThat(HelperStandIn.started(directory))
                    .as("its helpers were started: %s", out)
                    .isGreaterThanOrEqualTo(2);
            assertThat(HelperStandIn.anyRunning(directory))
                    .as("and nothing the start made is left running")
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(directory);
        }
    }

    @Test
    void aStartThatLosesTheNameEndsTheBrokerItStartedAndNoHelperOfTheOther(@TempDir Path dir)
            throws Exception {

        // Returned at once, the start that lost the name left the broker it had started before its
        // create running; swept by the pid files instead, it would end the winner's helpers, which
        // write theirs in the same directory.
        final PoreloContext context = brokeredContext(dir);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, broker(helpers, true, ownPorelo).toString());
        final String other = "f".repeat(64);
        final Process theirs = new ProcessBuilder("sleep", "60").start();
        ((StoppingCommandRunner) runner)
                .beforeCreate(
                        command -> {
                            final String container =
                                    command.arguments()
                                            .get(command.arguments().indexOf("--name") + 1);
                            try {
                                final Path state =
                                        context.paths().tasks().containerState(container);
                                org.fuin.porelo.wire.Sidecar.recordId(state, other);
                                TaskIdentityFixture.record(
                                        context.paths(), container, "uc", "shell", other);
                                // The other start's gate, recorded where every start of the name
                                // records its helpers.
                                org.fuin.porelo.wire.HelperPid.record(
                                        state.resolve("gate.pid"), theirs.toHandle());
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                            runner.answering(
                                    "ps",
                                    container
                                            + "\tUp 1 second\t\t\tuc\tguarded\tuc\t\t"
                                            + other
                                            + "\tshell\n");
                        });
        runner.failing(
                " create ",
                125,
                "Error: creating container storage: the container name is already in use");
        try {
            final int code =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(code).as("the second start fails: %s", err).isNotZero();
            assertThat(HelperStandIn.started(helpers))
                    .as("it had started its broker: %s", err)
                    .isEqualTo(1);
            assertThat(HelperStandIn.anyRunning(helpers)).as("which it ends, as its own").isFalse();
            assertThat(theirs.isAlive()).as("and the other start's gate runs on").isTrue();
        } finally {
            theirs.destroyForcibly();
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            // What the start's opening cached, as the account's keyring would have kept it.
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void anUnnamedStartBesideAProjectNameThatLeavesNoRoomSaysTheProjectsNameIsTooLong(
            @TempDir Path dir) throws Exception {

        // Written by hand, a project's name of 56 characters leaves no task any room: even the
        // default name does not fit, and the start says what has to change instead of choosing.
        final String long56 = "p".repeat(56);
        final String project =
                projectFile(dir, MINIMAL.replace("name: \"uc\"", "name: \"" + long56 + "\""));

        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        project,
                        "-r",
                        long56,
                        "--dry-run");

        assertThat(code).as("%s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("the project's name is what must change")
                .contains("the project's name leaves no room for any task")
                .contains("project.yml");
        assertThat(runner.invocations())
                .as("nothing made")
                .noneMatch(command -> command.arguments().contains("create"));
    }

    @Test
    void aStartWrongTwiceAnswersOneCodeWhicheverCheckComesFirst(@TempDir Path dir)
            throws Exception {

        // An unknown -r exited 64 and a --set the project cannot read exited 2, so a start wrong
        // in both was answered by whichever check came first. Both are what was typed.
        final String project = projectFile(dir, WITH_PARAMETERS);

        final int setAlone =
                execute(context(dir, true), "task", "start", "-p", project, "--set", "nope");
        final String setSaid = err.toString();
        err.getBuffer().setLength(0);
        final int repositoryAlone =
                execute(context(dir, true), "task", "start", "-p", project, "-r", "absent");
        err.getBuffer().setLength(0);
        final int both =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        project,
                        "-r",
                        "absent",
                        "--set",
                        "nope");

        assertThat(setSaid).contains("--set nope");
        assertThat(List.of(setAlone, repositoryAlone, both))
                .as("one code for what was typed wrong: %s", setSaid)
                .containsOnly(64);
        assertThat(runner.invocations())
                .as("both refuse before anything is made")
                .noneMatch(command -> command.arguments().contains("create"));
    }

    @Test
    void aStartWhoseFirstIdRecordFailsRemovesTheContainerItMadeAndEndsItsBroker(@TempDir Path dir)
            throws Exception {

        // Rolled back through the stop of a recorded task, a start whose first id record failed
        // was refused for the record it had not written: its container stayed, recorded nowhere,
        // and the broker it had started ran on.
        final PoreloContext context = brokeredContext(dir);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, broker(helpers, true, ownPorelo).toString());
        ((StoppingCommandRunner) runner)
                .beforeCreate(
                        command -> {
                            final String container =
                                    command.arguments()
                                            .get(command.arguments().indexOf("--name") + 1);
                            try {
                                // Where the id goes, a directory with something in it: as a full
                                // filesystem, the first record fails.
                                Files.createDirectories(
                                        context.paths()
                                                .tasks()
                                                .containerState(container)
                                                .resolve(org.fuin.porelo.wire.Sidecar.RECORDED_ID)
                                                .resolve("taken"));
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        });
        try {
            final int code =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(code).as("the start fails: %s", err).isNotZero();
            assertThat(HelperStandIn.started(helpers))
                    .as("it had started its broker: %s", err)
                    .isEqualTo(1);
            assertThat(runner.lines())
                    .as("the container it made is removed by the id its create gave back")
                    .anyMatch(
                            line ->
                                    line.startsWith("podman rm")
                                            && line.contains("0123456789abcdef"));
            assertThat(HelperStandIn.anyRunning(helpers))
                    .as("and its broker is not left running: %s", err)
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aBrokeredTaskIsCreatedWithNoSocketMountedFromTheHost(@TempDir Path dir) throws Exception {

        // A socket file bind-mounted from the host is one any process of the account can replace
        // before the task starts, and the agent then sends its requests to whatever bound it.
        final PoreloContext context = brokeredContext(dir);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, broker(helpers, true, ownPorelo).toString());
        try {
            execute(
                    context,
                    "task",
                    "start",
                    "-p",
                    projectFile(dir, MINIMAL),
                    "--agent",
                    "preview",
                    "--no-gate");

            assertThat(out.toString()).as("the agent's credential was brokered").contains("vault ");
            final String create =
                    runner.lines().stream()
                            .filter(line -> line.contains("podman create"))
                            .findFirst()
                            .orElseThrow(() -> new AssertionError("no create: " + err));
            final List<String> mounted =
                    java.util.regex.Pattern.compile("--volume ([^ ]+)")
                            .matcher(create)
                            .results()
                            .map(found -> found.group(1))
                            .toList();
            assertThat(mounted).as("the mounts this reads: %s", create).isNotEmpty();
            assertThat(mounted)
                    .as("no socket is mounted into the task")
                    .noneMatch(volume -> volume.contains(".sock"));
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aStartThatLosesTheNameToAMadeTaskTakesNoneOfItsBrokerFiles(@TempDir Path dir)
            throws Exception {

        // Found nothing to bring back while the other start was still making the task, a start
        // took that start's finished claim as its own attempt and went on to its broker: it
        // deleted the other's token and started a broker over its pid file, in the
        // other's state directory, before its own create failed on the taken name.
        final PoreloContext context = brokeredContext(dir);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, broker(helpers, true, ownPorelo).toString());
        projectFile(dir, MINIMAL);
        final Path projectFile = dir.resolve("project.yml");
        final Process theirs = new ProcessBuilder("sleep", "60").start();
        try {
            assertThat(context.openerAsking(false, new PrintWriter(err)))
                    .as("the fixture opens only its own vault")
                    .isPresent();
            final TaskLaunch losing =
                    new TaskLaunch(
                            context,
                            LaunchRequest.builder()
                                    .task("shell")
                                    .projectFile(projectFile)
                                    .agentName("preview")
                                    .providerName(null)
                                    .credentialType(null)
                                    .tokenHours(8)
                                    .upstream(null)
                                    .noGate(true)
                                    .dryRun(false)
                                    .clearance("deny")
                                    .keep(false)
                                    .mode(org.fuin.porelo.wire.TaskMode.AGENT)
                                    .minutes(60)
                                    .repository("uc")
                                    .build());
            assertThat(
                            losing.startExisting(
                                    new PrintedNotices(
                                            new PrintWriter(out, true), new PrintWriter(err, true)),
                                    false))
                    .as("nothing to bring back yet: %s", err)
                    .isNull();

            // The other start, finished meanwhile: its claim made, its container up, its broker's
            // files where every start of the name writes them.
            final String container =
                    TaskRunner.of(context)
                            .containerName(ProjectReader.plain().read(projectFile), "shell");
            final String other = "f".repeat(64);
            try (var made = new TaskReservations(context).start("uc", "shell", container)) {
                TaskIdentityFixture.running(context.paths(), container, "uc", "shell", other);
                made.created(other);
            }
            final Path state = context.paths().tasks().containerState(container);
            org.fuin.porelo.wire.HelperPid.record(state.resolve("vault.pid"), theirs.toHandle());
            Files.writeString(state.resolve("vault.token"), "theirs\n");
            final java.util.Map<String, String> written = new java.util.TreeMap<>();
            for (String file : List.of("vault.pid", "vault.token")) {
                written.put(file, Files.readString(state.resolve(file)));
            }
            runner.answering(
                    "ps",
                    container + "\tUp 1 second\t\t\tuc\tguarded\tuc\t\t" + other + "\tshell\n");

            final int code =
                    losing.launch(
                                    new PrintedNotices(
                                            new PrintWriter(out, true), new PrintWriter(err, true)),
                                    running -> 0)
                            .exitCode();

            assertThat(code).as("the losing start fails: %s", err).isNotZero();
            final java.util.Map<String, String> after = new java.util.TreeMap<>();
            for (String file : written.keySet()) {
                after.put(
                        file,
                        Files.exists(state.resolve(file))
                                ? Files.readString(state.resolve(file))
                                : "(gone)");
            }
            assertThat(after)
                    .as("the other start's broker files stay as it wrote them: %s", out)
                    .isEqualTo(written);
            assertThat(HelperStandIn.started(helpers))
                    .as("and the losing start started no broker of its own there")
                    .isZero();
            assertThat(theirs.isAlive()).as("the other start's broker runs on").isTrue();
        } finally {
            theirs.destroyForcibly();
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    @Test
    void aStartThatFailsAfterItsBrokerCameUpKillsABrokerThatIgnoresTheSignal(@TempDir Path dir)
            throws Exception {

        // Its rollback only asked: a broker that came up and ignores SIGTERM outlived the start
        // whose container then failed to start.
        final PoreloContext context = brokeredContext(dir);
        final Path helpers = Files.createDirectories(dir.resolve("helpers"));
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, broker(helpers, true, ownPorelo, true).toString());
        runner.failing("podman start", 125, "Error: the hook refused the start");
        try {
            final int code =
                    execute(
                            context,
                            "task",
                            "start",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--agent",
                            "preview",
                            "--no-gate");

            assertThat(code).as("the start fails: %s", err).isNotZero();
            assertThat(HelperStandIn.started(helpers))
                    .as("its broker came up: %s", err)
                    .isEqualTo(1);
            assertThat(HelperStandIn.anyRunning(helpers))
                    .as("and is ended, though it ignores SIGTERM: %s", err)
                    .isFalse();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers);
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    /** A context whose preview agent is brokered, its credential in a vault the start opens. */
    private PoreloContext brokeredContext(Path dir) throws IOException {
        final PoreloContext context =
                previewContext(dir, true).asking(shown -> "test-passphrase".toCharArray());
        previewAgent(context, "preview");
        Files.writeString(
                context.paths().xdg().data().resolve("providers/preview.yaml"),
                "token_env: { _default: PREVIEW_TOKEN }\n",
                java.nio.file.StandardOpenOption.APPEND);
        ProviderRecords.write(
                context,
                java.util.Map.of(
                        "preview", new org.fuin.porelo.vault.VaultEntry("test-key", "api-key")),
                "test-passphrase".toCharArray());
        return context;
    }

    /**
     * A porelo whose {@code vault serve} is a stand-in that listens at its port, records its pid
     * and blocks, writing its token only when asked to; everything else is this build's.
     */
    private static Path broker(Path helpers, boolean givesToken, String ownPorelo)
            throws IOException {
        return broker(helpers, givesToken, ownPorelo, false);
    }

    /**
     * A porelo whose {@code vault serve} is a stand-in, as {@link #broker(Path, boolean, String)}
     * makes it, that ignores {@code SIGTERM} when {@code stubborn}.
     */
    private static Path broker(Path helpers, boolean givesToken, String ownPorelo, boolean stubborn)
            throws IOException {
        return broker(helpers, givesToken, ownPorelo, stubborn, true);
    }

    /**
     * A porelo whose {@code vault serve} is a stand-in, as {@link #broker(Path, boolean, String,
     * boolean)} makes it, that writes its {@code --pid-file} only when {@code recordsItsPid}.
     */
    private static Path broker(
            Path helpers,
            boolean givesToken,
            String ownPorelo,
            boolean stubborn,
            boolean recordsItsPid)
            throws IOException {
        final Path program = helpers.resolve("brokering-porelo");
        Files.writeString(
                program,
                """
                #!/bin/sh
                if [ "$1" = vault ] && [ "$2" = serve ]; then
                  previous=
                  for argument; do
                    case "$previous" in
                      --token-file) %s ;;
                    esac
                    previous=$argument
                  done
                %s
                %s
                %s
                fi
                exec %s "$@"
                """
                        .formatted(
                                givesToken ? "echo stand-in-token > \"$argument\"" : ":",
                                PortStandIn.lines(),
                                stubborn ? "trap '' TERM" : "",
                                HelperStandIn.lines(HelperStandIn.registry(helpers), recordsItsPid),
                                shellArgument(ownPorelo)));
        Files.setPosixFilePermissions(
                program, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return program;
    }

    @Test
    void aHostStartRefusedForItsKeyIsRefusedAgainRatherThanResumed(@TempDir Path dir)
            throws Exception {

        // Refused once its resume record was saved and its container kept, the next start of the
        // name brought it back, without the key the host refused it for and without its token.
        final PoreloContext context = context(dir, true);
        final Path upstream = dir.resolve("upstream.git");
        git(dir, "init", "-q", "--bare", "--initial-branch=main", upstream.toString());
        final Path seed = Files.createDirectory(dir.resolve("seed"));
        git(seed, "init", "-q");
        git(seed, "commit", "-q", "--allow-empty", "-m", "initial");
        git(seed, "push", "-q", upstream.toString(), "HEAD:refs/heads/main");
        final Path person = dir.resolve("person");
        final Process keygen =
                new ProcessBuilder(
                                "ssh-keygen",
                                "-q",
                                "-t",
                                "ed25519",
                                "-N",
                                "",
                                "-f",
                                person.toString())
                        .start();
        assertThat(keygen.waitFor()).as("the fixture creates its own certifier's key").isZero();
        final String[] key = Files.readString(dir.resolve("person.pub")).strip().split(" ");
        final Path projectFile =
                PlacedFixture.place(
                        context,
                        "uc",
                        """
                        project:
                          name: uc
                          security_class: guarded
                          upstream: "file://%s"
                        image:
                          from: ubuntu:24.04
                        """
                                .formatted(upstream),
                        PlacedFixture.key("alice", key[0] + " " + key[1]));
        final Path hostFiles = Files.createDirectory(dir.resolve("hosted"));
        final OrganizationProjects projects =
                new OrganizationProjects(
                        context.paths().projects().organizationProjects(), hostFiles);
        final var document = new java.util.LinkedHashMap<String, Object>();
        document.put("project", "uc");
        document.put("revision", "host-revision");
        document.put("address", "https://forge.example/uc.git");
        document.put(
                "signing_keys",
                List.of(
                        java.util.Map.of(
                                "login", "alice",
                                "role", "member",
                                "key", key[0] + " " + key[1],
                                "valid_from", "2000-01-01",
                                "valid_until", "2999-01-01")));
        document.put("host", "build");
        Files.writeString(
                hostFiles.resolve("uc.json"), org.fuin.porelo.contracts.base.Json.write(document));
        final Path hostHelper = Files.writeString(dir.resolve("host-person"), "");
        HostKinds.record(context.paths().hostDirectory(), "host");
        assertThat(context.vault().exists())
                .as("no vault here, so no task's key can be kept")
                .isFalse();
        final java.util.concurrent.atomic.AtomicReference<String> named =
                new java.util.concurrent.atomic.AtomicReference<>();
        ((StoppingCommandRunner) runner)
                .beforeCreate(
                        command ->
                                named.set(
                                        command.arguments()
                                                .get(command.arguments().indexOf("--name") + 1)));
        final Path socket = dir.resolve("person.sock");
        try (TestSshAgent agents = new TestSshAgent()) {
            agents.start(socket);
            final ProcessBuilder add = new ProcessBuilder("ssh-add", "-q", person.toString());
            add.environment().put("SSH_AUTH_SOCK", socket.toString());
            assertThat(add.start().waitFor())
                    .as("the fixture's agent holds its certifier")
                    .isZero();
            final LaunchRequest launchRequest =
                    LaunchRequest.builder()
                            .task("shell")
                            .projectFile(projectFile)
                            .agentName(null)
                            .providerName(null)
                            .credentialType(null)
                            .tokenHours(8)
                            .upstream(null)
                            .noGate(false)
                            .dryRun(false)
                            .clearance("deny")
                            .keep(false)
                            .minutes(60)
                            .repository("uc")
                            .build();
            final java.util.function.Supplier<TaskLaunch> launch =
                    () ->
                            new TaskLaunch(
                                    context,
                                    launchRequest,
                                    new StartSteps(step -> {}),
                                    HostKinds.reading(context, hostHelper),
                                    socket,
                                    projects,
                                    context::agents,
                                    LaunchOptions.builder(launchRequest).centralUpToDate().build());

            final int first =
                    launch.get()
                            .launch(
                                    new PrintedNotices(
                                            new PrintWriter(out, true), new PrintWriter(err, true)),
                                    running -> 0)
                            .exitCode();
            assertThat(first)
                    .as("the host refuses a task whose key is not kept: %s", err)
                    .isEqualTo(65);
            // As podman lists it now, made by that start under the id the fake's create gives:
            // kept, it is there to bring back; removed, podman no longer lists it.
            assertThat(named.get()).as("the refused start had made its container").isNotNull();
            runner.answering(
                    "ps",
                    named.get()
                            + "\tExited (0) 1 second ago\t\t\tuc\tguarded\tuc\t\t"
                            + "0123456789abcdef"
                            + "\tshell\n");

            final TaskLaunch again = launch.get();
            final LaunchExisting existing =
                    again.startExisting(
                            new PrintedNotices(
                                    new PrintWriter(out, true), new PrintWriter(err, true)),
                            false);
            final int second =
                    existing != null
                            ? existing.code()
                            : again.launch(
                                            new PrintedNotices(
                                                    new PrintWriter(out, true),
                                                    new PrintWriter(err, true)),
                                            running -> 0)
                                    .exitCode();

            assertThat(second)
                    .as("the second start is refused as the first was, not resumed: %s", err)
                    .isEqualTo(65);
            assertThat(runner.lines().stream().filter(line -> line.startsWith("podman create")))
                    .as("each start made its own container, and none brought the refused one back")
                    .hasSize(2);
        } finally {
            TaskLifecycle.stopHelpers(shellState(context));
        }
    }

    /**
     * Writes a {@code porelo} whose helpers are stand-ins: a watcher that makes its socket, and
     * every helper one that records its pid and blocks until the test stops it.
     */
    private static Path helperStandIns(Path dir) throws IOException {
        final Path directory = Files.createDirectories(dir.resolve("helpers"));
        final Path helpers = directory.resolve("porelo");
        Files.writeString(
                helpers,
                "#!/bin/sh\n"
                        + OwnPorelo.watcher(HelperStandIn.registry(directory), true)
                        + HelperStandIn.lines(HelperStandIn.registry(directory), true));
        Files.setPosixFilePermissions(
                helpers, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return helpers;
    }

    private static int indexOf(List<String> lines, String part) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(part)) {
                return i;
            }
        }
        return -1;
    }

    @Test
    void aShellTaskWhoseAgentSetupFailsStillStarts(@TempDir Path dir) throws IOException {

        // Porelo starts no agent in a shell, so the failure is said and the shell comes up.
        final PoreloContext context = countingContext(dir);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/preview.yaml.setup-fails"), "");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--attach",
                        "shell");

        assertThat(started).as("started: %s", err).isZero();
        assertThat(err.toString())
                .contains("could not prepare the agent's files")
                .doesNotContain("is started attended");
        assertThat(execCalls).as("the shell it went into").hasSize(1);
    }

    @Test
    void aStartWithoutAnAgentSelectsNoneAndPreparesNoAgentFiles(@TempDir Path dir)
            throws IOException {

        // The machine's one agent fails its setup, so a start that prepared its files would say so.
        final PoreloContext context = countingContext(dir);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/preview.yaml.setup-fails"), "");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--no-gate",
                        "--no-agent");

        assertThat(started).as("started: %s", err).isZero();
        assertThat(err.toString())
                .as("no agent's files are prepared")
                .doesNotContain("could not prepare the agent's files");
        assertThat(out.toString() + err).as("no agent is chosen").doesNotContain("agent preview");
        assertThat(execCalls).as("the shell it went into").hasSize(1);
    }

    @Test
    void aStoppedTaskBroughtBackTakesTheNumberItWasStartedWithAndRefusesAnother(@TempDir Path dir)
            throws IOException {

        // Its record keeps the number; saying it again changes nothing, and is no mistake.
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordSubagents(context, "preview", 2);

        final int other =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--subagents",
                        "3",
                        "--detach");

        assertThat(other).as(err.toString()).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the number it keeps")
                .contains("was started with --subagents 2");
        assertThat(runner.lines())
                .as("nothing is resumed for a number it would not take")
                .noneMatch(line -> line.contains("podman start"));

        err.getBuffer().setLength(0);
        final int before = runner.lines().size();
        execute(
                context,
                "task",
                "start",
                "shell",
                "-p",
                projectFile(dir, MINIMAL),
                "--subagents",
                "2",
                "--detach");

        assertThat(err.toString())
                .as("its own number is taken")
                .doesNotContain("was started with --subagents");
        assertThat(runner.lines().subList(before, runner.lines().size()))
                .as("brought back with its own number: its container is asked for")
                .anyMatch(line -> line.contains("container inspect"));
    }

    /** The place the start's check takes, standing in for this machine's forges; none: theirs. */
    private @org.jspecify.annotations.Nullable RunPlace checkedPlace;

    private static final String BROUGHT_BACK_AT = "https://forge.example/uc/uc/pull/7";

    /**
     * A stopped task brought back at a place, its own work naming no right and another task's work
     * naming the rights a reader there holds, as the scenario brings back its author.
     */
    private int broughtBackAt(final PoreloContext context, final Path dir, final String role)
            throws IOException {
        checkedPlace =
                RunPlace.atPullRequest(
                        "author".equals(role)
                                ? TaskParts.ownWork()
                                : org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                        java.util.List.of(
                                                org.fuin.porelo.gate.review.Right.REPLY,
                                                org.fuin.porelo.gate.review.Right.OPEN_THREADS)),
                        "shell",
                        BROUGHT_BACK_AT);
        runner.answering(
                "ps",
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        final List<String> arguments =
                new ArrayList<>(List.of("task", "start", "shell", "-p", projectFile(dir, MINIMAL)));
        if (!"author".equals(role)) {
            arguments.addAll(List.of("--right", "reply", "--right", "openThreads"));
        }
        arguments.addAll(List.of("--place", BROUGHT_BACK_AT, "--detach"));
        return execute(context, arguments.toArray(String[]::new));
    }

    @Test
    void anAuthorAtItsOwnGatePushBroughtBackAtAPullRequestBeginsItsRunThereInTheDaemon(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        // The stand-in runtime confirms it has no container for it, so its bring-back goes on
        // to its resume.
        runner.failing("{{.Id}}", 125, "Error: no such container");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        RunPlace.ownPush("uc", null, "shell").writeTo(state);

        final int code = broughtBackAt(context, dir, "author");

        assertThat(RunPlace.readFrom(state))
                .as("its place is now the pull request, as an author")
                .isEqualTo(RunPlace.atPullRequest(TaskParts.ownWork(), "shell", BROUGHT_BACK_AT));
        assertThat(code).as("no daemon to begin its run in: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .as("its run is asked of the daemon, never dropped")
                .contains("porelod does not answer");
        assertThat(runner.lines())
                .as("nothing is resumed without its run")
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aNewReviewerAtAPullRequestWithoutADaemonIsRefusedAndKeptStopped(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = countingContext(dir);
        checkedPlace =
                RunPlace.atPullRequest(
                        org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                java.util.List.of(
                                        org.fuin.porelo.gate.review.Right.REPLY,
                                        org.fuin.porelo.gate.review.Right.OPEN_THREADS)),
                        "shell",
                        BROUGHT_BACK_AT);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--right",
                        "reply",
                        "--right",
                        "openThreads",
                        "--place",
                        BROUGHT_BACK_AT,
                        "--detach",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("its run cannot begin: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .as("says the daemon is where it begins")
                .contains("porelod does not answer");
        assertThat(runner.lines())
                .as("the container it made is stopped: %s", runner.lines())
                .anyMatch(line -> line.contains("podman stop"));
        assertThat(out.toString())
                .as("kept to be brought back once its daemon answers")
                .contains("kept      porelo-uc_shell");
    }

    @Test
    void aTaskBroughtBackWithOtherPartsThanItsRecordedOnesIsRefused(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        RunPlace.ownPush("uc", null, "shell").writeTo(state);

        final int code = broughtBackAt(context, dir, "reviewer");

        assertThat(code).as("refused: %s", err).isEqualTo(69);
        assertThat(err.toString()).as("in the start's words").contains("RightsChanged:");
        assertThat(RunPlace.readFrom(state))
                .as("its place stays as it was")
                .isEqualTo(RunPlace.ownPush("uc", null, "shell"));
        assertThat(runner.lines())
                .as("nothing is resumed")
                .noneMatch(line -> line.contains("podman start"));
    }

    /**
     * The container a launch of task shell in project uc names, which a direct launch looks for.
     */
    private static final String RESUMED = "porelo-uc_shell";

    /** A stopped task brought back by a start that names no role and no place. */
    private @org.jspecify.annotations.Nullable LaunchExisting resumedWithoutAPlace(
            final PoreloContext context, final Path dir, final TaskLaunch.RunStarts starts)
            throws IOException {
        return resumedWithoutAPlace(context, dir, MINIMAL, starts);
    }

    private @org.jspecify.annotations.Nullable LaunchExisting resumedWithoutAPlace(
            final PoreloContext context,
            final Path dir,
            final String project,
            final TaskLaunch.RunStarts starts)
            throws IOException {
        final String id = "e".repeat(64);
        TaskIdentityFixture.running(context.paths(), RESUMED, "uc", "shell", id);
        served(context, RESUMED);
        runner.answering(
                "ps",
                RESUMED
                        + "\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\t"
                        + id
                        + "\tshell\n");
        projectFile(dir, project);
        final LaunchRequest launchRequest =
                LaunchRequest.builder()
                        .task("shell")
                        .projectFile(dir.resolve("project.yml"))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(false)
                        .mode(org.fuin.porelo.wire.TaskMode.AGENT)
                        .minutes(60)
                        .build();
        return new TaskLaunch(
                        context,
                        launchRequest,
                        new StartSteps(step -> {}),
                        LaunchOptions.builder(launchRequest).startingRuns(starts).build())
                .startExisting(
                        new PrintedNotices(new PrintWriter(out, true), new PrintWriter(err, true)),
                        false);
    }

    @Test
    void aReviewerRecordedAtAPullRequestStartedAgainWithoutAPlaceBeginsItsRunThere(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        // The stand-in runtime confirms it has no container for it, so its bring-back goes on
        // to its resume.
        runner.failing("{{.Id}}", 125, "Error: no such container");
        final Path state = Files.createDirectories(context.paths().tasks().containerState(RESUMED));
        final RunPlace recorded =
                RunPlace.atPullRequest(
                        org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                java.util.List.of(
                                        org.fuin.porelo.gate.review.Right.REPLY,
                                        org.fuin.porelo.gate.review.Right.OPEN_THREADS)),
                        "shell",
                        BROUGHT_BACK_AT);
        recorded.writeTo(state);
        final List<String> begun = new ArrayList<>();

        resumedWithoutAPlace(
                context,
                dir,
                (container, place) -> {
                    begun.add(container);
                    assertThat(place)
                            .as("its run begins at its recorded place")
                            .isEqualTo(recorded);
                });

        assertThat(begun)
                .as("a further run begins at its pull request: %s", err)
                .containsExactly(RESUMED);
    }

    @Test
    void aReviewerRecordedAtAPullRequestWhoseRunCannotBeginIsRefusedAndNotResumed(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        // The stand-in runtime confirms it has no container for it, so its bring-back goes on
        // to its resume.
        runner.failing("{{.Id}}", 125, "Error: no such container");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        RunPlace.atPullRequest(
                        org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                java.util.List.of(
                                        org.fuin.porelo.gate.review.Right.REPLY,
                                        org.fuin.porelo.gate.review.Right.OPEN_THREADS)),
                        "shell",
                        BROUGHT_BACK_AT)
                .writeTo(state);
        runner.answering(
                "ps",
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--detach");

        assertThat(code).as("no daemon to begin its run in: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .as("its run is asked of the daemon, never skipped")
                .contains("porelod does not answer");
        assertThat(runner.lines())
                .as("nothing is resumed without its run")
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aTaskRecordedAtItsOwnGatePushStartedAgainWithoutAPlaceBeginsNoRun(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        // The stand-in runtime confirms it has no container for it, so its bring-back goes on
        // to its resume.
        runner.failing("{{.Id}}", 125, "Error: no such container");
        final Path state = Files.createDirectories(context.paths().tasks().containerState(RESUMED));
        RunPlace.ownPush("uc", null, "shell").writeTo(state);
        final List<String> begun = new ArrayList<>();

        final @org.jspecify.annotations.Nullable LaunchExisting resumed =
                resumedWithoutAPlace(context, dir, (container, place) -> begun.add(container));

        assertThat(begun).as("no run begins at a gate push: %s", err).isEmpty();
        assertThat(resumed)
                .as("it is brought back, as before: %s", err)
                .isNotNull()
                .extracting(LaunchExisting::container)
                .isEqualTo(RESUMED);
        assertThat(err.toString())
                .as("it goes on to its resume, which the stand-in runtime has no container for")
                .contains("no container " + RESUMED + " to resume");
    }

    /** Harm: a file that releases more by then widens a task that is only brought back. */
    @Test
    void aTaskBroughtBackKeepsItsRecordedGrantOfAnOutsideServerWhateverTheFileReleasesNow(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        // The stand-in runtime confirms it has no container for it, so its bring-back goes on
        // to its resume.
        runner.failing("{{.Id}}", 125, "Error: no such container");
        final Path state = Files.createDirectories(context.paths().tasks().containerState(RESUMED));
        final Map<String, org.fuin.porelo.core.project.ToolRelease> recorded =
                Map.of(
                        "my_search",
                        org.fuin.porelo.core.project.ToolRelease.of(
                                Map.of("tools", List.of("read_a"))));
        RunPlace.record(
                context,
                RESUMED,
                new RunPlace(TaskParts.ownWork().granted(recorded), null, "shell"),
                TaskParts.ownWork());

        final @org.jspecify.annotations.Nullable LaunchExisting resumed =
                resumedWithoutAPlace(
                        context,
                        dir,
                        MINIMAL
                                + """
                                mcp_servers: {my_search: vendor-search}
                                tools: {my_search: {tools: [read_a, read_b]}}
                                """,
                        (container, place) -> {});

        assertThat(resumed).as("it is brought back: %s", err).isNotNull();
        assertThat(java.util.Objects.requireNonNull(RunPlace.partsIn(state)).grants())
                .as("what its gateway reads")
                .isEqualTo(recorded);
    }

    @Test
    void anAuthorAtOnePullRequestBroughtBackAtAnotherIsRefused(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        final RunPlace first =
                RunPlace.atPullRequest(
                        TaskParts.ownWork(), "shell", "https://forge.example/uc/uc/pull/3");
        first.writeTo(state);

        final int code = broughtBackAt(context, dir, "author");

        assertThat(code).as("refused: %s", err).isEqualTo(69);
        assertThat(RunPlace.readFrom(state)).as("its place stays as it was").isEqualTo(first);
    }

    /** A project file whose conversation is a room on a transport that shows a task's name. */
    private String roomProject(final PoreloContext context, final Path dir) throws IOException {
        final char[] passphrase = "test-passphrase".toCharArray();
        Files.createDirectories(context.vault().path().getParent());
        ProviderRecords.write(context, java.util.Map.of(), passphrase.clone());
        context.openerAsking(false, new PrintWriter(new StringWriter()));
        final Path adapters =
                TransportDirectory.of(context.paths().messaging()).locations().getFirst();
        Files.createDirectories(adapters);
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"display\":true,"
                        + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"retire\"]}");
        runner.answering(
                " setup ", "{\"conversation\":\"!room\",\"reaches\":[\"127.0.0.1:18008\"]}");
        runner.answering(" enroll ", "{\"secrets\":{\"TASK\":\"t-1\"}}");
        runner.answering(" retire ", "{}");
        return projectFile(
                dir,
                MINIMAL
                        + "mail:\n  transports:\n    room: {}\n"
                        + "  peers:\n    reviewer: { address: 'room:', trust: vouched }\n");
    }

    /** Records an unattended task whose start named the conversation plan-1. */
    private static void recordInConversation(final Path directory, final String agent)
            throws IOException {
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        agent,
                        org.fuin.porelo.wire.TaskMode.UNATTENDED,
                        "do the work",
                        null,
                        "2026-10-31T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        "",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        "plan-1")
                .writeTo(Files.createDirectories(directory));
    }

    /** Asserts the task was enrolled once, under the given name in the room. */
    private void enrolledAs(final String display) {
        assertThat(runner.invocations())
                .as("enrolled in the project's room: %s", err)
                .filteredOn(command -> command.arguments().contains("enroll"))
                .singleElement()
                .satisfies(
                        command ->
                                assertThat(command.arguments())
                                        .as("under the task's own name")
                                        .containsSubsequence("--display", display));
    }

    @Test
    void aChatTaskSeesItsRoomAndPeersWhenItsAgentStarts(@TempDir Path dir) throws IOException {
        // Harm: a task that thinks it has no chat never sends to the other tasks in it.
        final PoreloContext context =
                countingContext(dir).asking(shown -> "test-passphrase".toCharArray());
        final String project = roomProject(context, dir);
        final String sibling = "porelo-uc_api";
        final String id = "a".repeat(64);
        TaskIdentityFixture.running(context.paths(), sibling, "uc", "api", id);
        recordInConversation(context.paths().tasks().containerState(sibling), "preview");
        existing(sibling + "\tUp 2 minutes\t\t\tuc\tguarded\tuc\t\t" + id + "\tapi\n");
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox("porelo-uc_shell"));
        final List<String> cards = new ArrayList<>();
        entering =
                () -> {
                    try {
                        cards.add(Files.readString(mailbox.card()));
                    } catch (IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                };

        final int code =
                startAt(
                        context,
                        true,
                        "--attach",
                        "agent",
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--conversation",
                        "plan-1",
                        "-p",
                        project);

        assertThat(code).as("the chat task starts its agent: %s", err).isZero();
        assertThat(execCalls)
                .as("the session starts the agent")
                .singleElement()
                .satisfies(
                        arguments ->
                                assertThat(String.join(" ", arguments))
                                        .as("the attached session runs the agent")
                                        .contains("/usr/local/bin/preview"));
        assertThat(cards)
                .as("the card the agent can read as its session starts")
                .singleElement()
                .satisfies(
                        card ->
                                assertThat(card)
                                        .as("the task knows whom to talk to immediately")
                                        .contains(
                                                "\"room\":[\"Agent Shell\"]", "\"name\":\"api\""));
    }

    @Test
    void aNewTaskIsEnrolledInTheRoomUnderItsOwnNameWhateverAgentRunsIt(@TempDir Path dir)
            throws IOException {
        // Enrolled by its agent's name, a task named fix is "Agent Preview", and "Agent Fix:"
        // reaches nobody.
        final PoreloContext context =
                countingContext(dir).asking(shown -> "test-passphrase".toCharArray());
        final String project = roomProject(context, dir);

        execute(
                context,
                "task",
                "start",
                "fix",
                "-p",
                project,
                "--agent",
                "preview",
                "--no-gate",
                "--conversation",
                "plan-1");

        enrolledAs("Agent Fix");
    }

    @Test
    void aStoppedTaskStartedAgainIsEnrolledInTheRoomUnderItsOwnName(@TempDir Path dir)
            throws IOException {
        // Enrolled by its recorded agent's name on the way back, the task would no longer answer
        // to its own name in the room.
        final PoreloContext context =
                context(dir, true).asking(shown -> "test-passphrase".toCharArray());
        // The stand-in runtime confirms it has no container for it, so its bring-back goes on
        // to its resume.
        runner.failing("{{.Id}}", 125, "Error: no such container");
        final String project = roomProject(context, dir);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordInConversation(context.paths().tasks().containerState("porelo-uc-shell"), "preview");

        execute(context, "task", "start", "shell", "-p", project, "--detach");

        enrolledAs("Agent Shell");
    }

    @Test
    void aStoppedTaskThatReadsAnotherTasksWorkStartsAgainInNoConversation(@TempDir Path dir)
            throws IOException {
        // Enrolled on its way back, a task reading another task's work could hand what it read
        // to everyone in the project's room.
        final PoreloContext context =
                context(dir, true).asking(shown -> "test-passphrase".toCharArray());
        final String project = roomProject(context, dir);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordInConversation(context.paths().tasks().containerState("porelo-uc-shell"), "preview");
        RunPlace.recordParts(
                context.paths().tasks().containerState("porelo-uc-shell"),
                org.fuin.porelo.gate.review.TaskParts.anothersWork(
                        List.of(org.fuin.porelo.gate.review.Right.REPLY)));

        execute(context, "task", "start", "shell", "-p", project, "--detach");

        assertThat(runner.lines())
                .as("neither set up nor enrolled: %s", err)
                .noneMatch(line -> line.contains(" setup ") || line.contains(" enroll "));
    }

    @ParameterizedTest(name = "recorded: {0}")
    @ValueSource(strings = {"reader", "read-only"})
    void aStoppedTaskStartedAgainNamingNoPartIsBroughtBackAsItWasRecordedNeverAsANewStart(
            final String kind, @TempDir Path dir) throws IOException {
        // A start that names no part carries the defaults - own work, project services on. Brought
        // back through a new start's steps, a reader or a read-only task would be given the
        // project's egress, credentials and package repositories its record never had.
        final PoreloContext context = context(dir, true);
        final String project = projectFile(dir, WITH_TOOL_REPOSITORY);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordSubagents(context, "preview", 0);
        runner.answering("{{.Id}}", "e".repeat(64));
        final TaskParts recorded =
                "reader".equals(kind)
                        ? TaskParts.anothersWork(List.of(org.fuin.porelo.gate.review.Right.REPLY))
                        : TaskParts.withoutGate(false, true);
        final Path state = context.paths().tasks().containerState("porelo-uc-shell");
        RunPlace.recordParts(state, recorded);
        final int before = runner.lines().size();

        execute(context, "task", "start", "shell", "-p", project, "--detach");

        assertThat(err.toString()).as("its parts are its record's").doesNotContain("RightsChanged");
        assertThat(runner.lines().subList(before, runner.lines().size()))
                .as("resumed from its record, with nothing a new start makes: %s", err)
                .anyMatch(line -> line.contains("podman start"))
                .noneMatch(
                        line ->
                                line.contains("podman create")
                                        || line.contains("podman build")
                                        || line.contains("repo.example.org"));
        assertThat(RunPlace.partsIn(state)).as("its parts as recorded").isEqualTo(recorded);
    }

    @Test
    void aTaskBroughtBackAfterARebootIsEnrolledUnderItsOwnName(@TempDir Path dir)
            throws IOException {
        // A reboot empties the runtime directory before the resume puts the record back: the task
        // must still come back into its room under its own name, not its agent's.
        final PoreloContext context =
                context(dir, true).asking(shown -> "test-passphrase".toCharArray());
        final String project = roomProject(context, dir);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordInConversation(context.paths().tasks().taskRecord("porelo-uc-shell"), "preview");
        org.fuin.porelo.wire.Sidecar.recordId(
                context.paths().tasks().taskRecord("porelo-uc-shell"), "0123456789abcdef");
        runner.answering("{{.Id}}", "0123456789abcdef");

        execute(context, "task", "start", "shell", "-p", project, "--detach");

        enrolledAs("Agent Shell");
    }

    @Test
    void aTaskBroughtBackAfterARebootReadsItsNumberFromItsDurableRecord(@TempDir Path dir)
            throws IOException {

        // A reboot clears the runtime directory, and its records are put back only by the resume
        // the check comes before: read from there alone, the task's own number was refused and
        // none taken, while its agent was still told the kept one.
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        // Not unattended: a detached start of an unattended task runs its agent, which this test
        // is not about.
        recordSubagents(
                context.paths().tasks().taskRecord("porelo-uc-shell"),
                "preview",
                2,
                org.fuin.porelo.wire.TaskMode.AGENT);
        // The container a reboot leaves, under the id its durable record keeps.
        org.fuin.porelo.wire.Sidecar.recordId(
                context.paths().tasks().taskRecord("porelo-uc-shell"), "0123456789abcdef");
        runner.answering("{{.Id}}", "0123456789abcdef");

        final int none =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--subagents",
                        "0",
                        "--detach");

        assertThat(none).as(err.toString()).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the number its durable record keeps")
                .contains("was started with --subagents 2");

        err.getBuffer().setLength(0);
        final int own =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--subagents",
                        "2",
                        "--detach");

        assertThat(own).as("brought back with its own number: %s", err).isZero();
        assertThat(err.toString())
                .as("its own number is taken")
                .doesNotContain("was started with --subagents");
        assertThat(runner.lines())
                .as("and it is brought back: %s", runner.lines())
                .anyMatch(line -> line.contains("podman start"));
    }

    @Test
    void aTaskBroughtBackAfterARebootWithAnotherModelIsRefusedAndNotBroughtBack(@TempDir Path dir)
            throws IOException {

        // Its runtime record is gone until the resume: read from there alone, the task came back on
        // its old model while the start was asked for another and said nothing.
        final PoreloContext context = context(dir, true);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordSubagents(context.paths().tasks().taskRecord("porelo-uc-shell"), "preview", 0);
        org.fuin.porelo.wire.Sidecar.recordId(
                context.paths().tasks().taskRecord("porelo-uc-shell"), "0123456789abcdef");
        runner.answering("{{.Id}}", "0123456789abcdef");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--model",
                        "model-a",
                        "--detach");

        assertThat(code).as("refused: %s", err).isEqualTo(64);
        assertThat(runner.lines())
                .as("and not brought back: %s", runner.lines())
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void anArtifactItsAdapterGivesToRootIsFetchedAsRootInTheImageBuiltForIt(@TempDir Path dir)
            throws IOException {

        // Every hop: the adapter's definition, its Describe over the agent protocol, the
        // definition the start reads back, the layers it builds and the Containerfile podman gets.
        // Measured on 2026-11-13: the agent's root artifact was fetched after 'USER agent', and its
        // install into /usr/local/share was refused.
        final PoreloContext context = previewContext(dir);
        previewAgent(
                context,
                "preview",
                """
                install:
                  version: "1.0.0"
                  artifacts:
                    - url: https://example.com/preview.tar.gz
                      sha256: "%s"
                      target: /usr/local/share/preview/preview.tar.gz
                      mode: "0644"
                      owner: root
                    - url: https://example.com/preview-helper
                      sha256: "%s"
                      target: /home/agent/.local/bin/preview-helper
                  as_root:
                    - "RUN tar -xzf /usr/local/share/preview/preview.tar.gz -C /usr/local/bin"
                """
                        .formatted("a".repeat(64), "b".repeat(64)));

        final int code =
                execute(
                        context,
                        "task",
                        "prepare",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview");

        assertThat(code).as("prepared: %s", err).isZero();
        final Path containerfile;
        try (var tree = Files.walk(dir)) {
            containerfile =
                    tree.filter(path -> path.getFileName().toString().equals("Containerfile"))
                            .findFirst()
                            .orElseThrow();
        }
        final List<String> lines = Files.readAllLines(containerfile);
        final int user = lines.indexOf("USER agent");
        final int root = indexContaining(lines, "https://example.com/preview.tar.gz");
        final int unpack = indexContaining(lines, "tar -xzf /usr/local/share/preview");
        final int helper = indexContaining(lines, "https://example.com/preview-helper");
        assertThat(root)
                .as("the root artifact is fetched as root, before the root step that unpacks it")
                .isGreaterThan(-1)
                .isLessThan(unpack)
                .isLessThan(user);
        assertThat(helper).as("the agent's own, after the switch, as before").isGreaterThan(user);
    }

    private static int indexContaining(List<String> lines, String text) {
        for (int index = 0; index < lines.size(); index++) {
            if (lines.get(index).contains(text)) {
                return index;
            }
        }
        return -1;
    }

    @Test
    void aStoppedTaskContinuedWithAPromptHandsItsAgentTheNumberItWasStartedWith(@TempDir Path dir)
            throws IOException {

        // The run request is where an unattended agent hears its number; continued with none, it
        // would be told zero, or with the transient default, whatever its start said.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: count\n");
        recordSubagents(context, "preview", 2);
        // What runs the agent in its container says what it was asked to run, into the task's log.
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final int code;
        try {
            code =
                    new TaskLaunch(
                                    context,
                                    LaunchRequest.builder()
                                            .task("shell")
                                            .projectFile(dir.resolve("project.yml"))
                                            .agentName(null)
                                            .providerName(null)
                                            .credentialType(null)
                                            .tokenHours(8)
                                            .upstream(null)
                                            .noGate(true)
                                            .dryRun(false)
                                            .clearance("deny")
                                            .keep(true)
                                            .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                                            .prompt("go on")
                                            .minutes(1)
                                            .repository("uc")
                                            .build())
                            .runAgentInExisting(
                                    "porelo-uc-shell",
                                    null,
                                    new PrintedNotices(new PrintWriter(out), new PrintWriter(err)))
                            .exitCode();
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }

        assertThat(code).as("the run went ahead: %s", err).isZero();
        assertThat(
                        Files.readString(
                                context.paths()
                                        .tasks()
                                        .containerState("porelo-uc-shell")
                                        .resolve("task.log")))
                .as("the agent is asked for its run with the task's own number")
                .contains("go on subagents=2");
    }

    /** Runs a start of the stopped task with no prompt, its podman echoing what it is asked. */
    private String startedWithoutAPromptThatEchoes(
            final Path dir, final org.fuin.porelo.wire.TaskMode mode) throws IOException {
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");
        final String id = "c".repeat(64);
        existing(
                RUNNING_SHELL.replace("Up 4 minutes", "Exited (0) 4 minutes ago").stripTrailing()
                        + "\t"
                        + id
                        + "\n");
        runner.answering("{{.Id}}", id);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", id + "\n");
        org.fuin.porelo.wire.Sidecar.recordId(
                context.paths().tasks().taskRecord("porelo-uc-shell"), id);
        org.fuin.porelo.wire.Sidecar.recordId(
                context.paths().tasks().containerState("porelo-uc-shell"), id);
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "preview",
                        mode,
                        "do the work",
                        null,
                        "2026-10-31T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0)
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().containerState("porelo-uc-shell")));
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        try {
            final int code =
                    execute(
                            context,
                            "task",
                            "start",
                            "shell",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--detach");
            assertThat(code).as("said: %s", err).isZero();
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }
        final Path log =
                context.paths().tasks().containerState("porelo-uc-shell").resolve("task.log");
        return Files.exists(log) ? Files.readString(log) : "";
    }

    @Test
    void aDetachedStartOfAStoppedUnattendedTaskWithoutAPromptRunsItsAgentOnItsInbox(
            @TempDir Path dir) throws IOException {

        final String log =
                startedWithoutAPromptThatEchoes(dir, org.fuin.porelo.wire.TaskMode.UNATTENDED);

        assertThat(log)
                .as("the agent is asked for the one fixed line, never the task's first prompt")
                .contains(AgentWake.LINE)
                .doesNotContain("do the work");
    }

    @Test
    void aDetachedStartOfAStoppedTaskThatIsNotUnattendedWithoutAPromptRunsNoAgent(@TempDir Path dir)
            throws IOException {

        assertThat(startedWithoutAPromptThatEchoes(dir, org.fuin.porelo.wire.TaskMode.AGENT))
                .as("nothing was run")
                .isEmpty();
    }

    @Test
    void anAgentWhoseBinaryItsOwnUserCouldWriteIsNotStarted(@TempDir Path dir) throws IOException {

        // A binary under the agent's home is the agent's to replace: the next start ran what the
        // agent wrote in an earlier task.
        final PinnedRun ran =
                runPinned(
                        dir,
                        check ->
                                runner.failing(
                                        check,
                                        3,
                                        "changeable\t/home/agent/.local/bin/preview\n",
                                        ""));

        assertThat(ran.code()).as("refused: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .as("names the agent and the path, and says who must change")
                .contains(
                        "porelo: the agent preview is not started: /home/agent/.local/bin/preview"
                                + " can be written by the agent's user")
                .contains("its adapter must install its binary as root");
        assertThat(ran.log()).as("nothing was run in the container").isEmpty();
    }

    @Test
    void anAgentWhoseBinaryRootOwnsStartsByItsAbsolutePath(@TempDir Path dir) throws IOException {

        // Looked up by its bare name, the start ran whatever the agent left first on PATH.
        final PinnedRun ran =
                runPinned(dir, check -> runner.answering(check, "run\t/usr/local/bin/preview\n"));

        assertThat(ran.code()).as("the run went ahead: %s", err).isZero();
        assertThat(runner.only(org.fuin.porelo.runtime.PinnedBinary.CHECKED_BY).describe())
                .as("checked as the container's root")
                .startsWith("podman exec --user root ");
        assertThat(ran.log())
                .as("the agent is started by the path its image recorded")
                .contains(" /usr/local/bin/preview go on ")
                .doesNotContain(" preview go on ");
    }

    @Test
    void aStartThatAttachesItsAgentRunsItByThePathItsImageRecorded(@TempDir Path dir)
            throws IOException {

        // An attended start by the bare name ran whatever the agent left first on PATH.
        final PoreloContext context = countingContext(dir);

        final int code =
                startAt(
                        context,
                        true,
                        "--attach",
                        "agent",
                        "--agent",
                        "preview",
                        "--no-gate",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("started: %s", err).isZero();
        assertThat(execCalls).as("the session it went into: %s", err).hasSize(1);
        assertThat(String.join(" ", execCalls.getFirst()))
                .as("its agent started by the recorded absolute path")
                .contains("/usr/local/bin/preview");
    }

    @Test
    void aStartThatWouldAttachAnAgentItsUserCouldChangeEntersNothing(@TempDir Path dir)
            throws IOException {

        // Refused only in words, the session still started what the agent wrote last time.
        final PoreloContext context = countingContext(dir);
        refuseThePreviewBinary();

        final int code =
                startAt(
                        context,
                        true,
                        "--attach",
                        "agent",
                        "--agent",
                        "preview",
                        "--no-gate",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("refused: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .as("names the agent and the path")
                .contains(
                        "the agent preview is not started: /home/agent/.local/bin/preview can be"
                                + " written by the agent's user");
        assertThat(execCalls).as("no session is entered").isEmpty();
    }

    @Test
    void goingIntoATaskWhoseSessionIsGoneTakesTheMemoryCountsFirst(@TempDir Path dir)
            throws IOException {
        // Harm: why the agent ended is never named, or an earlier end is said of this one.
        final PoreloContext context = agentTaskWithoutSession(dir);
        final Path earlier =
                Files.writeString(
                        context.paths()
                                .tasks()
                                .containerState("porelo-uc-shell")
                                .resolve("ended-by-memory.json"),
                        "{}");
        final List<Boolean> kept = new ArrayList<>();
        entering = () -> kept.add(Files.exists(earlier));

        assertThat(startAt(context, true, "-p", projectFile(dir, MINIMAL)))
                .as("went in: %s", err)
                .isZero();

        assertThat(String.join(" ", execCalls.getFirst()))
                .as("it starts the agent")
                .contains("/usr/local/bin/preview");
        assertThat(kept).as("the earlier end, as the session is entered").containsExactly(false);
    }

    @Test
    void aFirstStartThatAttachesItsAgentTakesTheMemoryCountsFirst(@TempDir Path dir)
            throws IOException {
        // Harm: why the agent ended is never named.
        final PoreloContext context = countingContext(dir);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        new org.fuin.porelo.app.MemoryCounts(context, ProcessHandle.current().pid());
        final List<Boolean> taken = new ArrayList<>();
        entering =
                () ->
                        taken.add(
                                Files.exists(
                                        context.paths()
                                                .tasks()
                                                .containerState(containerName())
                                                .resolve("memory-began.json")));

        assertThat(
                        startAt(
                                context,
                                true,
                                "--attach",
                                "agent",
                                "--agent",
                                "preview",
                                "--no-gate",
                                "-p",
                                projectFile(dir, MINIMAL)))
                .as("started: %s", err)
                .isZero();

        assertThat(taken).as("the counts, as the session is entered").containsExactly(true);
    }

    @Test
    void goingIntoATaskWhoseSessionIsGoneStartsItsAgentByThePathItsImageRecorded(@TempDir Path dir)
            throws IOException {

        // The agent of an attended task is started again when its session is gone: by name, it
        // was what the agent had left on PATH.
        final PoreloContext context = agentTaskWithoutSession(dir);

        final int code = startAt(context, true, "-p", projectFile(dir, MINIMAL));

        assertThat(code).as("went in: %s", err).isZero();
        assertThat(execCalls).as("the session it went into").hasSize(1);
        assertThat(String.join(" ", execCalls.getFirst()))
                .as("its agent started by the recorded absolute path")
                .contains("/usr/local/bin/preview");
    }

    @Test
    void goingIntoATaskWhoseAgentItsUserCouldChangeEntersNothing(@TempDir Path dir)
            throws IOException {

        // Refused only in words, the session still started what the agent wrote last time.
        final PoreloContext context = agentTaskWithoutSession(dir);
        refuseThePreviewBinary();

        final int code = startAt(context, true, "-p", projectFile(dir, MINIMAL));

        assertThat(code).as("refused: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .as("names the agent and the path")
                .contains("the agent preview is not started: /home/agent/.local/bin/preview");
        assertThat(execCalls).as("no session is entered").isEmpty();
    }

    /** A running attended task of the preview agent, its session gone. */
    private PoreloContext agentTaskWithoutSession(Path dir) throws IOException {
        final PoreloContext context = countingContext(dir);
        existing(RUNNING_SHELL);
        runner.failing("has-session", 1, "");
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "preview",
                        org.fuin.porelo.wire.TaskMode.AGENT,
                        null,
                        null,
                        "2026-11-14T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0)
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().containerState("porelo-uc-shell")));
        return context;
    }

    private void refuseThePreviewBinary() {
        runner.failing(
                org.fuin.porelo.runtime.PinnedBinary.CHECKED_BY + " preview",
                3,
                "changeable\t/home/agent/.local/bin/preview\n",
                "");
    }

    private record PinnedRun(int code, String log) {}

    /** Runs a prompt in an existing task with a podman that writes what it was asked to run. */
    private PinnedRun runPinned(Path dir, java.util.function.Consumer<String> check)
            throws IOException {
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview");
        recordSubagents(context, "preview", 0);
        check.accept(org.fuin.porelo.runtime.PinnedBinary.CHECKED_BY + " preview");
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final int code;
        try {
            code =
                    new TaskLaunch(
                                    context,
                                    LaunchRequest.builder()
                                            .task("shell")
                                            .projectFile(dir.resolve("project.yml"))
                                            .agentName(null)
                                            .providerName(null)
                                            .credentialType(null)
                                            .tokenHours(8)
                                            .upstream(null)
                                            .noGate(true)
                                            .dryRun(false)
                                            .clearance("deny")
                                            .keep(true)
                                            .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                                            .prompt("go on")
                                            .minutes(1)
                                            .repository("uc")
                                            .build())
                            .runAgentInExisting(
                                    "porelo-uc-shell",
                                    null,
                                    new PrintedNotices(new PrintWriter(out), new PrintWriter(err)))
                            .exitCode();
        } finally {
            if (standIn == null) {
                System.clearProperty(org.fuin.porelo.runtime.Podman.NAMED);
            } else {
                System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
            }
        }
        final Path log =
                context.paths().tasks().containerState("porelo-uc-shell").resolve("task.log");
        return new PinnedRun(code, Files.exists(log) ? Files.readString(log) : "");
    }

    @Test
    void aRunInAnExistingTaskNamesItsContainerOnTheAgentStep(@TempDir Path dir) throws IOException {

        // A client that takes the task as started at the agent's step and stops reading the start
        // must still be able to follow the task; without the container it waited for a reply that
        // comes only when the run ends.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: count\n");
        recordSubagents(context, "preview", 2);
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final List<StartStep> steps = new java.util.ArrayList<>();
        try {
            new TaskLaunch(
                            context,
                            LaunchRequest.builder()
                                    .task("shell")
                                    .projectFile(dir.resolve("project.yml"))
                                    .agentName(null)
                                    .providerName(null)
                                    .credentialType(null)
                                    .tokenHours(8)
                                    .upstream(null)
                                    .noGate(true)
                                    .dryRun(false)
                                    .clearance("deny")
                                    .keep(true)
                                    .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                                    .prompt("go on")
                                    .minutes(1)
                                    .repository("uc")
                                    .build(),
                            new StartSteps(steps::add, new PrintWriter(err)))
                    .runAgentInExisting(
                            "porelo-uc-shell",
                            null,
                            new PrintedNotices(new PrintWriter(out), new PrintWriter(err)))
                    .exitCode();
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }

        assertThat(steps)
                .as("the agent's step names the task's container: %s", err)
                .filteredOn(step -> step.step() == StartStep.Step.AGENT)
                .isNotEmpty()
                .allSatisfy(
                        step ->
                                assertThat(step.asMap())
                                        .containsEntry("container", "porelo-uc-shell"));
    }

    @Test
    void aWaiterGoneBeforeItsCleanUpLeavesItMarkedAndOneThatDidItDoesNot(@TempDir Path dir)
            throws IOException {
        // Closed without a word of it, nothing stopped a task that read its project any more.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: count\n");
        recordSubagents(context, "preview", 2);
        Files.createDirectories(
                new TaskRepositories(context.paths(), "porelo-uc-shell").directory(false));
        final Path given =
                context.paths().tasks().containerState("porelo-uc-shell").resolve(RunLimit.GIVEN);
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        try {
            assertThatThrownBy(
                            () ->
                                    unattended(context, dir)
                                            .runAgentInExisting(
                                                    "porelo-uc-shell",
                                                    (agent, task) -> {
                                                        throw new AssertionError("it died");
                                                    },
                                                    new PrintedNotices(
                                                            new PrintWriter(out),
                                                            new PrintWriter(err)))
                                            .exitCode())
                    .hasMessage("it died");
            assertThat(Files.readString(given)).contains("\"closed\":true", "\"cleanUp\":0");
            assertThat(
                            RunLimit.cleanUp(given.getParent())
                                    .run()
                                    .waited(given.getParent(), waiter -> true))
                    .as("the next pass does it, this process waits on it no more")
                    .isFalse();

            unattended(context, dir)
                    .runAgentInExisting(
                            "porelo-uc-shell",
                            null,
                            new PrintedNotices(new PrintWriter(out), new PrintWriter(err)))
                    .exitCode();
            assertThat(Files.readString(given))
                    .as("%s", err)
                    .contains("\"closed\":true")
                    .doesNotContain("cleanUp");
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }
    }

    private static TaskLaunch unattended(final PoreloContext context, final Path dir) {
        return new TaskLaunch(
                context,
                LaunchRequest.builder()
                        .task("shell")
                        .projectFile(dir.resolve("project.yml"))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(true)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                        .prompt("go on")
                        .minutes(1)
                        .repository("uc")
                        .build());
    }

    /** The minimal project, naming the model its preview provider's tasks run on. */
    private static final String WITH_MODEL =
            MINIMAL + "providers:\n  preview:\n    model: \"model-a\"\n    label: \"Model A\"\n";

    /**
     * A machine with the preview agent brokered to the preview provider, which needs no credential,
     * taking a model by its flag or declaring none, and its hooks registered.
     */
    private PoreloContext modelContext(Path dir, boolean takesAModel) throws IOException {
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");
        if (takesAModel) {
            final Path definition = context.paths().xdg().data().resolve("adapters/preview.yaml");
            Files.writeString(
                    definition,
                    Files.readString(definition)
                            .replace(
                                    "headless: { prompt_flag: \"-p\" }",
                                    "headless: { prompt_flag: \"-p\", model_flag: \"--model\" }"));
        }
        return context;
    }

    /**
     * Runs a start whose agent's run writes the command it was asked to run into the task's log.
     */
    private int echoingStart(PoreloContext context, Path dir, String project, String... options)
            throws IOException {
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final List<String> args =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "-p",
                                projectFile(dir, project),
                                "--agent",
                                "preview",
                                "--prompt",
                                "do the work",
                                "--no-gate"));
        args.addAll(List.of(options));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        try {
            return execute(context, args.toArray(String[]::new));
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }
    }

    /**
     * The shell task's runtime state, under the name it was made with: the new name for a task this
     * test started, the old one for a task a fixture lists as made before.
     */
    private static Path shellState(PoreloContext context) {
        final Path made = context.paths().tasks().containerState("porelo-uc_shell");
        return Files.isDirectory(made)
                ? made
                : context.paths().tasks().containerState("porelo-uc-shell");
    }

    private static String taskLog(PoreloContext context) throws IOException {
        return Files.readString(shellState(context).resolve("task.log"));
    }

    private static org.fuin.porelo.wire.TaskProfile recorded(PoreloContext context) {
        return java.util.Objects.requireNonNull(
                org.fuin.porelo.wire.TaskProfile.readFrom(shellState(context)),
                "the start records its task");
    }

    @Test
    void aProjectsModelReachesItsAgentAndTheTaskSaysItCameFromTheProject(@TempDir Path dir)
            throws IOException {

        // A start that names no model runs on the file's for its provider, never on the agent's
        // own.
        final PoreloContext context = modelContext(dir, true);

        final int code = echoingStart(context, dir, WITH_MODEL);

        assertThat(code).as("started and run: %s", err).isZero();
        assertThat(taskLog(context))
                .as("the agent's command carries the project's model by its flag")
                .contains("--model model-a");
        assertThat(recorded(context).model())
                .as("the task records the model it runs on")
                .isEqualTo("model-a");
        assertThat(recorded(context).modelFrom())
                .as("the task says the project's file chose it")
                .isEqualTo("project");
        assertThat(recorded(context).modelLabel())
                .as("the label the file gave it is kept for the row")
                .isEqualTo("Model A");
    }

    @Test
    void aStartsModelWinsOverTheProjectsAndTheTaskSaysItCameFromTheStart(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = modelContext(dir, true);

        final int code = echoingStart(context, dir, WITH_MODEL, "--model", "model-b");

        assertThat(code).as("started and run: %s", err).isZero();
        assertThat(taskLog(context))
                .as("the person's choice is the one the agent is given")
                .contains("--model model-b")
                .doesNotContain("model-a");
        assertThat(recorded(context).modelFrom())
                .as("the task says the start chose it")
                .isEqualTo("start");
        assertThat(recorded(context).modelLabel())
                .as("the project's label is not the start's model's")
                .isNull();
    }

    @Test
    void aTaskIsDescribedBeforeItsContainerRuns(@TempDir Path dir) throws IOException {

        // A listing asked while the start was still placing files read a running task with no
        // record and said it ran on the agent's own default model, though the start had chosen one.
        final PoreloContext context = modelContext(dir, true);
        final List<org.fuin.porelo.wire.TaskProfile> atStart = new ArrayList<>();
        ((StoppingCommandRunner) runner)
                .beforeStart(
                        command ->
                                atStart.add(
                                        org.fuin.porelo.wire.TaskProfile.readFrom(
                                                shellState(context))));

        final int code = echoingStart(context, dir, WITH_MODEL, "--model", "model-b");

        assertThat(code).as("started and run: %s", err).isZero();
        assertThat(atStart).as("the container was started").isNotEmpty();
        assertThat(atStart.getFirst())
                .as("what the task is stands recorded when its container starts")
                .isNotNull();
        assertThat(atStart.getFirst().model())
                .as("a listing then reads the model the start chose")
                .isEqualTo("model-b");
        assertThat(atStart.getFirst().modelFrom()).isEqualTo("start");
    }

    @Test
    void aStartedTasksRecordSaysItsModelAndHowItsRunEnded(@TempDir Path dir) throws IOException {

        // The record is the start's, not a test's own: started, run and ended by the command.
        final PoreloContext context = modelContext(dir, true);

        final int code = echoingStart(context, dir, WITH_MODEL, "--model", "model-b");

        assertThat(code).as("started and run: %s", err).isZero();
        final List<java.util.Map<String, Object>> records =
                new TaskRunRecords(context).since("uc", java.time.Instant.EPOCH);
        assertThat(records).as("one record of the task").hasSize(1);
        assertThat(records.getFirst())
                .containsEntry("model", "model-b")
                .containsEntry("modelFrom", "start")
                .containsEntry("end", TaskRunRecords.DONE);
        assertThat(records.getFirst().get("startedAt")).isNotNull();
        assertThat(records.getFirst().get("endedAt")).isNotNull();
    }

    @Test
    void anAttendedStartHandsItsAgentTheProjectsModel(@TempDir Path dir) throws IOException {

        // Attended, the agent is started by the session: without the model it ran on its default.
        final PoreloContext context = modelContext(dir, true);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_MODEL),
                        "--agent",
                        "preview",
                        "--attach",
                        "agent",
                        "--no-gate");

        assertThat(code).as("started: %s", err).isZero();
        assertThat(execCalls).as("the session it went into").hasSize(1);
        assertThat(String.join(" ", execCalls.get(0)))
                .as("the session starts the agent on the project's model")
                .contains("'--model' 'model-a'");
    }

    /** How the effort-taking agent of these tests takes an effort, and which. */
    private static final String EFFORTS =
            "effort:\n"
                    + "  arguments: [\"-c\", \"model_reasoning_effort={effort}\"]\n"
                    + "  values: [low, medium, high]\n";

    /** A machine with the preview agent declaring how it takes an effort, and its hooks. */
    private PoreloContext effortContext(Path dir) throws IOException {
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview", EFFORTS);
        return context;
    }

    @Test
    void aStartWithAnEffortRunsItsAgentWithTheArgumentsItsDefinitionDeclares(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = effortContext(dir);

        final int code = echoingStart(context, dir, MINIMAL, "--effort", "high");

        assertThat(code).as("started and run: %s", err).isZero();
        assertThat(taskLog(context))
                .as("the agent's command carries the effort as its definition spells it")
                .contains("-c model_reasoning_effort=high");
        assertThat(recorded(context).effort()).as("the task records its effort").isEqualTo("high");
        assertThat(new TaskRunRecords(context).since("uc", java.time.Instant.EPOCH))
                .as("the task's record says it")
                .singleElement()
                .satisfies(record -> assertThat(record).containsEntry("effort", "high"));
    }

    @Test
    void aStartWithoutAnEffortHandsItsAgentNone(@TempDir Path dir) throws IOException {
        final PoreloContext context = effortContext(dir);

        final int code = echoingStart(context, dir, MINIMAL);

        assertThat(code).as("started and run: %s", err).isZero();
        assertThat(taskLog(context))
                .as("no effort is passed, and the agent runs on its own")
                .doesNotContain("model_reasoning_effort")
                // Among the agent's own words: the shell it is started through has a -c.
                .doesNotContainPattern("/preview.* -c ");
        assertThat(recorded(context).effort()).as("none recorded").isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anEffortTheAgentDoesNotListIsRefusedBeforeAnythingIsMade(boolean dryRun, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = effortContext(dir);

        final int code =
                dryRun
                        ? echoingStart(context, dir, MINIMAL, "--effort", "max", "--dry-run")
                        : echoingStart(context, dir, MINIMAL, "--effort", "max");

        assertThat(code).as("refused: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the values the agent takes")
                .contains("takes no effort 'max'")
                .contains("low, medium, high");
        assertThat(runner.lines())
                .as("a refused effort leaves no image or container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @Test
    void anEffortForAnAgentThatTakesNoneIsRefusedBeforeAnythingIsMade(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = modelContext(dir, true);

        final int code = echoingStart(context, dir, MINIMAL, "--effort", "high");

        assertThat(code).as("refused: %s", err).isEqualTo(64);
        assertThat(err.toString()).contains("takes no effort");
    }

    @Test
    void anAttendedStartHandsItsAgentItsEffort(@TempDir Path dir) throws IOException {
        final PoreloContext context = effortContext(dir);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--effort",
                        "medium",
                        "--attach",
                        "agent",
                        "--no-gate");

        assertThat(code).as("started: %s", err).isZero();
        assertThat(execCalls).as("the session it went into").hasSize(1);
        assertThat(String.join(" ", execCalls.get(0)))
                .as("the session starts the agent with its effort")
                .contains("'-c' 'model_reasoning_effort=medium'");
    }

    @Test
    void canStartRefusesAnEffortTheAgentDoesNotListAsStartRefusesIt(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = effortContext(dir);
        projectFile(dir, MINIMAL);

        final StartCheck.Result refused = canStart(context, dir, "max");

        assertThat(refused.outcome())
                .as("CanStart says it cannot start: %s", refused.detail())
                .isEqualTo(StartCheck.Outcome.EFFORT_REFUSED);
        assertThat(refused.detail()).contains("takes no effort 'max'");
        assertThat(canStart(context, dir, "low").outcome())
                .as("an effort the agent lists stands in the way of nothing")
                .isEqualTo(StartCheck.Outcome.READY);
    }

    private StartCheck.Result canStart(PoreloContext context, Path dir, String effort) {
        return StartCheck.check(
                context,
                StartCheckRequest.builder()
                        .projectFile(dir.resolve("project.yml"))
                        .taskName("shell")
                        .agentName("preview")
                        .providerName(null)
                        .credentialType(null)
                        .repository("uc")
                        .effort(effort)
                        .build());
    }

    /** The preview agent, updated to take only a low effort, and its attended task started high. */
    private PoreloContext taskWhoseEffortItsAgentNoLongerTakes(Path dir, String state)
            throws IOException {
        final PoreloContext context = countingContext(dir);
        final Path definition = context.paths().xdg().data().resolve("adapters/preview.yaml");
        Files.writeString(
                definition,
                Files.readString(definition)
                        + "effort:\n  arguments: [\"--effort\", \"{effort}\"]\n  values: [low]\n");
        existing(state);
        runner.failing("has-session", 1, "");
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "preview",
                        org.fuin.porelo.wire.TaskMode.AGENT,
                        "do the work",
                        null,
                        "2026-11-14T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        org.fuin.porelo.wire.TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        "high")
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().containerState("porelo-uc-shell")));
        return context;
    }

    @Test
    void aStoppedTaskWhoseAgentNoLongerTakesItsEffortIsNotBroughtBack(@TempDir Path dir)
            throws IOException {
        final PoreloContext context =
                taskWhoseEffortItsAgentNoLongerTakes(
                        dir,
                        "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        final int code =
                execute(context, "task", "start", "shell", "-p", projectFile(dir, MINIMAL));

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString())
                .as("names the recorded effort, what the agent takes now and the way on")
                .contains("was started with effort 'high'")
                .contains("it takes low now")
                .contains("start a new task");
        assertThat(runner.lines())
                .as("nothing is brought back")
                .noneMatch(line -> line.contains("podman start"));
        assertThat(execCalls).as("nothing runs in it").isEmpty();
    }

    @Test
    void aTaskWhoseAgentNoLongerTakesItsEffortIsNotGoneIntoWithItsAgent(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = taskWhoseEffortItsAgentNoLongerTakes(dir, RUNNING_SHELL);

        final int started = startAt(context, true, "-p", projectFile(dir, MINIMAL));
        final String said = err.toString();
        final int attached = execute(context, "task", "attach", "porelo-uc-shell");

        assertThat(started).as("start at a terminal: %s", said).isEqualTo(64);
        assertThat(attached).as("attach: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .contains("was started with effort 'high'")
                .contains("it takes low now");
        assertThat(execCalls).as("no session is entered").isEmpty();
    }

    @Test
    void aLaterRunOfATaskWhoseAgentNoLongerTakesItsEffortRunsNothing(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = taskWhoseEffortItsAgentNoLongerTakes(dir, RUNNING_SHELL);
        final StringWriter said = new StringWriter();

        final int code =
                new TaskLaunch(
                                context,
                                LaunchRequest.builder()
                                        .task("shell")
                                        .projectFile(Path.of(projectFile(dir, MINIMAL)))
                                        .agentName(null)
                                        .providerName(null)
                                        .credentialType(null)
                                        .tokenHours(8)
                                        .upstream(null)
                                        .noGate(true)
                                        .dryRun(false)
                                        .clearance("deny")
                                        .keep(true)
                                        .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                                        .prompt("do the work")
                                        .build())
                        .runAgentInExisting(
                                "porelo-uc-shell",
                                null,
                                new PrintedNotices(new PrintWriter(said), new PrintWriter(said)))
                        .exitCode();

        assertThat(code).as("%s", said).isEqualTo(TaskLaunch.EFFORT_GONE);
        assertThat(said.toString()).contains("was started with effort 'high'");
        assertThat(runner.lines())
                .as("the agent is not run")
                .noneMatch(line -> line.contains("podman exec") && line.contains("preview"));
    }

    @Test
    void aStoppedTaskBroughtBackKeepsItsEffortAndRefusesAnother(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = effortContext(dir);
        existing(
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "preview",
                        org.fuin.porelo.wire.TaskMode.UNATTENDED,
                        "do the work",
                        null,
                        "2026-10-31T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        org.fuin.porelo.wire.TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        "high")
                .writeTo(state);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--effort",
                        "low");

        assertThat(code).as(err.toString()).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the effort it keeps")
                .contains("was started with effort 'high'");
        assertThat(runner.lines())
                .as("nothing is resumed for an effort it would not take")
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aProjectsModelForAnAgentWithoutAModelFlagIsRefusedBeforeAnythingIsMade(@TempDir Path dir)
            throws IOException {

        // Dropped on the way in, the agent would answer on its own default while the file said
        // otherwise.
        final PoreloContext context = modelContext(dir, false);

        final int code = echoingStart(context, dir, WITH_MODEL);

        assertThat(code).as("refused: %s", err).isEqualTo(2);
        assertThat(runner.lines())
                .as("a refused model leaves no image or container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-x", "two words", "line\nbreak", ""})
    void aModelThatIsNotOneWordIsRefusedBeforeAnythingIsMade(String model, @TempDir Path dir)
            throws IOException {

        // It goes on the agent's command line, where it would be read as an option or as two.
        final PoreloContext context = modelContext(dir, true);

        final int code = echoingStart(context, dir, MINIMAL, "--model=" + model);

        assertThat(code).as("refused: %s", err).isEqualTo(2);
        assertThat(runner.lines())
                .as("a refused model leaves no image or container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @Test
    void aProviderTheFileNamesThatThisMachineDoesNotKnowIsRefusedBeforeAnythingIsMade(
            @TempDir Path dir) throws IOException {

        // A typo in the provider's name would otherwise run every task on the agent's own default.
        final PoreloContext context = modelContext(dir, true);

        final int code =
                echoingStart(
                        context,
                        dir,
                        MINIMAL + "providers:\n  previews:\n    model: \"model-a\"\n");

        assertThat(code).as("refused: %s", err).isEqualTo(2);
        assertThat(runner.lines())
                .as("a refused file leaves no image or container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    private int startedThroughAnEndpoint(PoreloContext context, Path dir, String project)
            throws IOException {
        projectFile(dir, project);
        final PrintWriter said = new PrintWriter(err, true);
        return new TaskLaunch(
                        context,
                        LaunchRequest.builder()
                                .task("shell")
                                .projectFile(dir.resolve("project.yml"))
                                .agentName("preview")
                                .providerName(null)
                                .credentialType(null)
                                .tokenHours(8)
                                .upstream(null)
                                .noGate(true)
                                .dryRun(false)
                                .clearance("prompt")
                                .keep(true)
                                .minutes(60)
                                .parent("porelo-uc-lead")
                                .build(),
                        new StartSteps(step -> {}, said))
                .launch(new PrintedNotices(new PrintWriter(out, true), said), running -> 0)
                .exitCode();
    }

    @ParameterizedTest
    @ValueSource(strings = {"model-a", "model-b"})
    void aStartThroughAnEndpointRunsOnlyOnAModelItsListAllowsWhicheverFileNamedIt(
            String named, @TempDir Path dir) throws IOException {

        // The list holds for the model the start ends up with, not only for one the caller named.
        final PoreloContext context = modelContext(dir, true);

        final int code =
                startedThroughAnEndpoint(
                        context,
                        dir,
                        MINIMAL
                                + "providers:\n  preview:\n    model: \""
                                + named
                                + "\"\nmcp:\n  methods: [\"Start\"]\n  agents:\n"
                                + "    preview: [\"model-a\"]\n");

        if ("model-a".equals(named)) {
            // Here past the model, a start in this process stops at the endpoint only porelod
            // gives.
            assertThat(code)
                    .as("a model the list allows is not refused for its model: %s", err)
                    .isNotEqualTo(2);
        } else {
            assertThat(code).as("a model the list does not allow is refused: %s", err).isEqualTo(2);
            assertThat(runner.lines())
                    .as("a refused model leaves no container")
                    .noneMatch(line -> line.contains("podman create"));
        }
    }

    private StartCheck.Result canStart(PoreloContext context, Path dir) {
        return StartCheck.check(
                context,
                StartCheckRequest.builder()
                        .projectFile(dir.resolve("project.yml"))
                        .taskName("shell")
                        .agentName("preview")
                        .providerName(null)
                        .credentialType(null)
                        .repository("uc")
                        .build());
    }

    @Test
    void aProviderUnknownToTheAgentIsATypedStartRefusalAndLeavesNothingBehind(
            @TempDir final Path dir) throws IOException {
        // An interface must not offer a start that the agent will reject after a container is made.
        final PoreloContext context = modelContext(dir, true);
        final Path definition = context.paths().xdg().data().resolve("adapters/preview.yaml");
        Files.writeString(
                definition,
                Files.readString(definition)
                        .replace("dialect: preview", "dialect: native\n  knows: [preview]"));
        Files.writeString(
                context.paths().xdg().data().resolve("providers/elsewhere.yaml"),
                """
                name: elsewhere
                upstream: https://provider.example.org
                dialects: { preview: "" }
                """);
        final String project = projectFile(dir, MINIMAL);

        final StartCheck.Result checked =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile(dir.resolve("project.yml"))
                                .agentName("preview")
                                .providerName("elsewhere")
                                .credentialType(null)
                                .build());

        assertThat(checked.outcome())
                .as("CanStart preserves the provider's specific refusal")
                .isEqualTo(StartCheck.Outcome.UNKNOWN_TO_AGENT);
        assertThat(checked.ready()).as("the client must not offer this start").isFalse();
        assertThat(checked.agent()).as("the refusal names what was chosen").isEqualTo("preview");
        assertThat(checked.provider()).isEqualTo("elsewhere");
        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                "-p",
                                project,
                                "--agent",
                                "preview",
                                "--provider",
                                "elsewhere",
                                "--dry-run"))
                .as("a dry run refuses the same choice: %s", err)
                .isEqualTo(2);
        assertThat(echoingStart(context, dir, MINIMAL, "--provider", "elsewhere"))
                .as("the actual start refuses before creating anything: %s", err)
                .isEqualTo(2);
        assertThat(runner.lines())
                .as("neither start builds an image or creates a container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @Test
    void canStartRefusesAProjectsModelForAnAgentWithoutAModelFlagAsStartRefusesIt(@TempDir Path dir)
            throws IOException {

        // An interface told READY would offer a start that Start then refuses.
        final PoreloContext context = modelContext(dir, false);
        final String project = projectFile(dir, WITH_MODEL);

        final StartCheck.Result checked = canStart(context, dir);
        final int started =
                execute(context, "task", "start", "-p", project, "--agent", "preview", "--dry-run");

        assertThat(checked.outcome())
                .as("CanStart says it cannot start: %s", checked.detail())
                .isEqualTo(StartCheck.Outcome.MODEL_REFUSED);
        assertThat(started).as("and a dry run refuses it as Start does: %s", err).isEqualTo(2);
    }

    @Test
    void canStartRefusesAProviderTheFileNamesThatThisMachineDoesNotKnow(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = modelContext(dir, true);
        projectFile(dir, MINIMAL + "providers:\n  previews:\n    model: \"model-a\"\n");

        assertThat(canStart(context, dir).outcome())
                .as("the start refuses the file, so CanStart may not answer READY")
                .isEqualTo(StartCheck.Outcome.UNKNOWN_PROVIDER);
    }

    @Test
    void canStartAnswersReadyForAProjectsModelTheAgentTakes(@TempDir Path dir) throws IOException {
        final PoreloContext context = modelContext(dir, true);
        projectFile(dir, WITH_MODEL);

        assertThat(canStart(context, dir).outcome())
                .as("a model the agent takes stands in the way of nothing")
                .isEqualTo(StartCheck.Outcome.READY);
    }

    @Test
    void theModelsShownBeforeAStartAreTheOnesTheStartSettles(@TempDir Path dir) throws IOException {

        // New work shows the model before the start: one the start would not use misleads.
        final PoreloContext context = modelContext(dir, true);
        projectFile(dir, WITH_MODEL);

        assertThat(ModelChoice.defaults(context, dir.resolve("project.yml"), null))
                .as("each provider this machine knows, with the project's model for it")
                .containsExactly(
                        new ModelChoice.ProviderModel("preview", "model-a", "Model A", "project"));

        projectFile(dir, MINIMAL);
        assertThat(ModelChoice.defaults(context, dir.resolve("project.yml"), "uc"))
                .as("a provider nothing names a model for runs on the agent's own")
                .containsExactly(new ModelChoice.ProviderModel("preview", "", "", "agent"));

        projectFile(dir, MINIMAL + "providers:\n  previews:\n    model: \"model-a\"\n");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> ModelChoice.defaults(context, dir.resolve("project.yml"), null))
                .as("a file the start refuses is refused here too")
                .isInstanceOf(org.fuin.porelo.core.project.ProjectException.class);
    }

    @Test
    void aStoppedTaskContinuedWithAPromptRunsOnItsRecordedModelNotTheFilesNow(@TempDir Path dir)
            throws IOException {

        // A task's model was settled when it was made; a file changed since must not move it.
        final PoreloContext context = modelContext(dir, true);
        projectFile(dir, MINIMAL + "providers:\n  preview:\n    model: \"model-b\"\n");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "preview",
                        org.fuin.porelo.wire.TaskMode.UNATTENDED,
                        "do the work",
                        null,
                        "2026-10-31T00:00:00Z",
                        "deny",
                        null,
                        "preview",
                        "model-a",
                        null,
                        0,
                        null,
                        "project",
                        null)
                .writeTo(state);
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final int code;
        try {
            code =
                    new TaskLaunch(
                                    context,
                                    LaunchRequest.builder()
                                            .task("shell")
                                            .projectFile(dir.resolve("project.yml"))
                                            .agentName(null)
                                            .providerName(null)
                                            .credentialType(null)
                                            .tokenHours(8)
                                            .upstream(null)
                                            .noGate(true)
                                            .dryRun(false)
                                            .clearance("deny")
                                            .keep(true)
                                            .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                                            .prompt("go on")
                                            .minutes(1)
                                            .repository("uc")
                                            .build())
                            .runAgentInExisting(
                                    "porelo-uc-shell",
                                    null,
                                    new PrintedNotices(new PrintWriter(out), new PrintWriter(err)))
                            .exitCode();
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }

        assertThat(code).as("the run went ahead: %s", err).isZero();
        assertThat(taskLog(context))
                .as("the agent is asked for its run on the model it was made with")
                .contains("--model model-a")
                .doesNotContain("model-b");
    }

    @Test
    void aTaskIsGivenItsValuesInItsEnvironmentAndRecordsWhereEachCameFrom(@TempDir Path dir)
            throws IOException {

        // The declaration's variable carries the value in; the record keeps the origin, so a branch
        // named from a value can be traced back after the shell that gave it is gone.
        final PoreloContext context = context(dir, true);
        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "--detach",
                "-p",
                projectFile(dir, WITH_PARAMETERS),
                "--set",
                "ticket=AB-12");

        assertThat(runner.only("create").environment())
                .containsEntry("TASK_TICKET", "AB-12")
                .containsEntry("PORELO_PARAM_TYPE", "feature")
                .doesNotContainKey("PORELO_PARAM_LABEL");
        final String recorded =
                Files.readString(
                        dir.resolve("state/porelo/tasks/porelo-uc_shell")
                                .resolve(TaskInventory.PARAMETERS_FILE));
        assertThat(recorded).contains("AB-12").contains("command line").contains("default");
        // And its agent is told, after the text every task shares.
        final String guide =
                Files.readString(new TaskGuide(context.paths(), "porelo-uc_shell").file());
        assertThat(guide)
                .startsWith(TaskGuideText.text(false).substring(0, 40))
                .contains("- `ticket`: `AB-12`, in `$TASK_TICKET`")
                .contains("- `type`: `feature`, in `$PORELO_PARAM_TYPE`");
    }

    /** Harm: the log outlives the task and is exported, so what it holds leaves the machine. */
    @Test
    void aStartedTasksLinesHoldNeitherItsValuesNorItsPrompt(@TempDir Path dir) throws IOException {
        final PoreloContext context = modelContext(dir, true);

        final int code = echoingStart(context, dir, WITH_PARAMETERS, "--set", "ticket=MARKER-12");

        assertThat(code).as("started and run: %s", err).isZero();
        assertThat(EventLog.of(context).entries(null))
                .extracting(line -> line.get("kind"))
                .containsExactly("task-created", "run-started", "run-ended", "run-numbers");
        assertThat(Files.readString(context.paths().eventLog()))
                .doesNotContain("MARKER-12")
                .as("its prompt")
                .doesNotContain("do the work");
    }

    @Test
    void aStartedTasksLinesHoldNoCredential(@TempDir Path dir) throws Exception {
        startWithBuilds(dir, "guarded", true, true, "");

        assertThat(Files.readString(made.eventLog()))
                .contains("run-started")
                .doesNotContain("fixture-forge-value");
    }

    @Test
    void nothingIsTakenFromTheShellUnasked(@TempDir Path dir) throws IOException {

        // A variable left in a shell from yesterday must not name today's task.
        final int code =
                execute(
                        context(dir, true, name -> "TASK_TICKET".equals(name) ? "ENV-1" : null),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, WITH_PARAMETERS),
                        "--dry-run");

        assertThat(code).isZero();
        assertThat(out.toString()).doesNotContain("ticket=");
    }

    @Test
    void aDryRunNamesAHostTheProjectRefusesAsRefusedAndNotAsReachable(@TempDir Path dir)
            throws IOException {
        // A plan that promises a refused dependency sends a build down an unusable path.
        final int code =
                execute(
                        context(dir, false),
                        "task",
                        "start",
                        "-p",
                        projectFile(
                                dir,
                                MINIMAL
                                        + "egress:\n  domains: [example.com]\n  refused: [example.com]\n"),
                        "--dry-run");

        assertThat(code).as("a preview needs neither hooks nor a container runtime").isZero();
        assertThat(out.toString().lines().map(line -> line.replaceAll("\\s+", " ").strip()))
                .as("the project's refusal wins over its grant")
                .contains("reachable example.com refused on purpose by project")
                .doesNotContain("reachable example.com project", "example.com project");
        assertThat(runner.invocations()).as("a dry run must touch nothing").isEmpty();
        assertThat(execCalls).as("a preview must not attach a session").isEmpty();
    }

    @Test
    void aDryRunIncludesTheChosenAgentsRefusalsAndItsProvidersHosts(@TempDir Path dir)
            throws IOException {
        // Selecting another installed agent must not silently preview the wrong network policy.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview");
        previewAgent(context, "other");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(
                                dir, MINIMAL + "egress:\n  domains: [raw.githubusercontent.com]\n"),
                        "--agent",
                        "preview",
                        "--dry-run");

        assertThat(code)
                .as("the named agent can be previewed without hooks or credentials: %s", err)
                .isZero();
        assertThat(out.toString().lines().map(line -> line.replaceAll("\\s+", " ").strip()))
                .as("the preview includes the selected agent, provider and overriding refusal")
                .contains(
                        "reachable agent.example.com agent preview",
                        "provider.example.com provider preview",
                        "raw.githubusercontent.com refused on purpose by agent preview")
                .doesNotContain("raw.githubusercontent.com project");
        assertThat(runner.invocations()).as("a dry run must touch no container runtime").isEmpty();
        assertThat(execCalls).as("a preview must not start a session").isEmpty();
        try (var sockets = Files.list(context.paths().xdg().runtime())) {
            assertThat(sockets).as("the metadata adapters leave no socket behind").isEmpty();
        }
    }

    @Test
    void aDryRunRefusesAProviderTheAgentCannotUseAsTheStartDoes(@TempDir Path dir)
            throws IOException {
        // A refusal the caller can fix is one line and 2, never a defect with a stack trace.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--provider",
                        "nosuch",
                        "--dry-run");

        assertThat(code).as("refused, not failed: %s", err).isEqualTo(2);
        assertThat(err.toString()).as("in one line naming the provider").contains("nosuch");
        assertThat(err.toString()).as("not a defect").doesNotContain("Exception");
        assertThat(runner.invocations()).as("a dry run must touch no container runtime").isEmpty();
    }

    @Test
    void anAgentThatSaysNothingOfSubagentsIsRefusedATaskAskingForOneBeforeAnythingIsMade(
            @TempDir Path dir) throws IOException {
        // Started anyway, its agent would run as many subagents as it likes while the task said
        // two: less enforced than was asked, and nobody told.
        final PoreloContext context = refusingProviderContext(dir, true);

        final int code = unattendedStart(context, dir, "--subagents", "2");

        assertThat(code).as("wrong use of this agent: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the agent, what it can enforce, and what was asked")
                .contains("preview can only switch its subagents off, so it can enforce 0")
                .contains("--subagents 2");
        assertThat(runner.lines())
                .as("nothing is built or created for a task its agent cannot hold")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
        assertThat(execCalls).as("a refused start enters no task").isEmpty();
    }

    @Test
    void anAgentThatCanOnlySwitchThemOffIsRefusedTheProjectFilesNumber(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: off\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL + "limits:\n  subagents: 1\n"),
                        "--agent",
                        "preview",
                        "--dry-run");

        assertThat(code).as("refused as wrong use: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names where the number came from")
                .contains("preview can only switch its subagents off")
                .contains("limits.subagents 1");
        assertThat(runner.invocations()).as("a dry run touches no container runtime").isEmpty();
    }

    @Test
    void canStartRefusesTheProjectFilesNumberAsStartRefusesIt(@TempDir Path dir)
            throws IOException {

        // An interface offered a start by CanStart would see Start refuse it, for a reason it was
        // never told.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: off\n");
        final String project =
                projectFile(
                        dir, MINIMAL + "limits:\n  subagents: 2\n" + "repositories:\n  backend:\n");

        final StartCheck.Result checked =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile(dir.resolve("project.yml"))
                                .taskName("shell")
                                .agentName("preview")
                                .providerName(null)
                                .credentialType(null)
                                .repository("backend")
                                .build());
        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        project,
                        "--repository",
                        "backend",
                        "--agent",
                        "preview",
                        "--dry-run");

        assertThat(started).as("Start refuses it: %s", err).isEqualTo(64);
        assertThat(checked.outcome())
                .as("CanStart says it cannot start: %s", checked.detail())
                .isEqualTo(StartCheck.Outcome.SUBAGENTS_REFUSED);
        assertThat(checked.ready()).isFalse();
        assertThat(checked.detail())
                .as("in the words Start refuses with, naming the project's key")
                .contains("limits.subagents 2");
        assertThat(err.toString()).contains("porelo: " + checked.detail());
    }

    @Test
    void canStartRefusesTheOwnRepositoryOfAProjectWithOthersAsStartRefusesIt(@TempDir Path dir)
            throws IOException {

        // Answered for its number, an interface showed a refusal of subagents where Start refuses
        // the repository, and the person changed the number to no avail.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: off\n");
        final String project =
                projectFile(
                        dir, MINIMAL + "limits:\n  subagents: 1\n" + "repositories:\n  backend:\n");

        final StartCheck.Result checked =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile(dir.resolve("project.yml"))
                                .taskName("shell")
                                .agentName("preview")
                                .providerName(null)
                                .credentialType(null)
                                .repository("uc")
                                .build());
        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        project,
                        "--repository",
                        "uc",
                        "--agent",
                        "preview",
                        "--dry-run");

        assertThat(started).as("Start refuses it: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("for its repository: %s", err)
                .doesNotContain("subagents off");
        assertThat(checked.outcome())
                .as("CanStart refuses the repository as Start does: %s", checked.detail())
                .isEqualTo(StartCheck.Outcome.UNKNOWN_REPOSITORY);
        assertThat(err.toString()).contains(checked.detail());
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "repository {0}")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"nosuch", "uc"})
    void canStartRefusesARepositoryStartRefusesWithoutAGateToo(String named, @TempDir Path dir)
            throws IOException {

        // Answered ready, an interface offered a start that Start then refused for its repository;
        // its host services, which Start says only after the repository, were said instead.
        final PoreloContext context = countingContext(dir);
        final String project =
                projectFile(
                        dir,
                        MINIMAL
                                + "egress:\n  host_services: [\"forge.internal.example\"]\n"
                                + "repositories:\n  backend:\n    agent: preview\n");

        final StartCheck.Result checked =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile(dir.resolve("project.yml"))
                                .taskName("shell")
                                .agentName("preview")
                                .providerName(null)
                                .credentialType(null)
                                .repository(named)
                                .needsRepository(false)
                                .build());
        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        project,
                        "--repository",
                        named,
                        "--agent",
                        "preview",
                        "--no-gate",
                        "--dry-run");

        assertThat(started).as("Start refuses it: %s", err).isEqualTo(64);
        assertThat(checked.outcome())
                .as("CanStart refuses it as Start does: %s", checked.detail())
                .isEqualTo(StartCheck.Outcome.UNKNOWN_REPOSITORY);
    }

    @Test
    void canStartRefusesARepositoryBeforeItAsksWhichAgentAsStartDoes(@TempDir Path dir)
            throws IOException {

        // Told to choose an agent, a person chose one and was then refused for the repository,
        // which Start had named first.
        final PoreloContext context = countingContext(dir);
        previewAgent(context, "other");
        final String project = projectFile(dir, MINIMAL);

        final StartCheck.Result checked =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile(dir.resolve("project.yml"))
                                .taskName("shell")
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .repository("nosuch")
                                .build());
        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        project,
                        "--repository",
                        "nosuch",
                        "--dry-run");

        assertThat(started).as("Start refuses it: %s", err).isEqualTo(64);
        assertThat(err.toString()).as("for its repository").contains("has no repository");
        assertThat(checked.outcome())
                .as("CanStart refuses the repository first, as Start does: %s", checked.detail())
                .isEqualTo(StartCheck.Outcome.UNKNOWN_REPOSITORY);
    }

    @Test
    void canStartTakesTheAgentANamedRepositoryNamesWithoutAGateAsStartTakesIt(@TempDir Path dir)
            throws IOException {

        // Asked without the repository, CanStart said several agents are installed while Start
        // took the repository's own and its number.
        final PoreloContext context = countingContext(dir);
        previewAgent(context, "other", "subagents: off\n");
        final Path other = context.paths().xdg().data().resolve("adapters/other.yaml");
        final String declared = Files.readString(other);
        Files.writeString(
                other,
                declared.substring(0, declared.indexOf("provider:"))
                        + declared.substring(declared.indexOf("subagents:")));
        final String project =
                projectFile(
                        dir,
                        MINIMAL
                                + "limits:\n  subagents: 2\n"
                                + "repositories:\n  backend:\n    agent: preview\n");

        final StartCheck.Result checked =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile(dir.resolve("project.yml"))
                                .taskName("shell")
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .repository("backend")
                                .needsRepository(false)
                                .build());
        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        project,
                        "--repository",
                        "backend",
                        "--no-gate",
                        "--dry-run");

        assertThat(started).as("Start takes it: %s", err).isZero();
        assertThat(checked.outcome())
                .as("CanStart takes it too: %s", checked.detail())
                .isEqualTo(StartCheck.Outcome.READY);
        assertThat(checked.agent()).as("the repository's agent").isEqualTo("preview");
    }

    @Test
    void theStartsNumberWinsOverTheProjectFiles(@TempDir Path dir) throws IOException {
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: off\n");
        final String project = projectFile(dir, MINIMAL + "limits:\n  subagents: 3\n");

        final int none =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        project,
                        "--agent",
                        "preview",
                        "--subagents",
                        "0",
                        "--dry-run");

        assertThat(none)
                .as("--subagents 0 over the file's 3 is what the agent can hold: %s", err)
                .isZero();

        final int more =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--subagents",
                        "2",
                        "--dry-run");

        assertThat(more).as("--subagents 2 over the file's none is refused").isEqualTo(64);
        assertThat(err.toString()).contains("--subagents 2");
    }

    @Test
    void anAgentThatDeclaresACountIsStartedForTheNumberAsked(@TempDir Path dir) throws IOException {
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: count\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--subagents",
                        "3",
                        "--dry-run");

        assertThat(code).as("its adapter holds the task to three: %s", err).isZero();
        assertThat(err.toString()).as("nothing refused").doesNotContain("subagents");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "-1, 64, --subagents takes 0 or more",
        "two, 64, --subagents",
        "1.5, 64, --subagents"
    })
    void aNumberOfSubagentsBelowNoneOrNotWholeIsWrongUse(
            String value, int refused, String said, @TempDir Path dir) throws IOException {
        // Below none is refused by the start, as the daemon's is; what is no number at all is
        // refused by the parser, as every option's is; both are wrong use, 64.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: count\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--subagents=" + value,
                        "--dry-run");

        assertThat(code).as("refused as wrong use: %s", err).isEqualTo(refused);
        assertThat(err.toString()).as("naming the option").contains(said);
        assertThat(runner.invocations()).as("nothing touched").isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"0", "-5", "2.5", "2147483648", "'abc'"})
    void aTimeLimitOfNoMinutesOrFewerIsWrongUse(String value, @TempDir Path dir)
            throws IOException {
        // Zero or less ended the run at once; the call Start refuses it in the same words.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--agent",
                        "preview",
                        "--prompt",
                        "go",
                        "--minutes=" + value.replace("'", ""),
                        "--dry-run");

        assertThat(code)
                .as("refused as wrong use, as the call Start refuses it: %s", err)
                .isEqualTo(64);
        assertThat(err.toString())
                .contains(
                        "porelo: --minutes takes a whole number of minutes from 1 to 2147483647,"
                                + " not "
                                + value);
        assertThat(runner.invocations()).as("nothing touched").isEmpty();
    }

    @Test
    void aDryRunWithSeveralAgentsAsksForAnAgentOptionWithoutPrompting(@TempDir Path dir)
            throws IOException {
        // A preview must not make a network-policy choice the operator never made.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview");
        previewAgent(context, "other");

        final int code = startAt(context, true, "-p", projectFile(dir, MINIMAL), "--dry-run");

        assertThat(code).as("ambiguity still permits a project-only preview").isZero();
        assertThat(out.toString().lines().filter(line -> line.contains("--agent")))
                .as("one line explains how to include an agent: %s %s", out, err)
                .hasSize(1);
        assertThat(out.toString())
                .as("no agent or provider is guessed")
                .doesNotContain("agent.example.com", "provider.example.com");
        assertThat(err.toString()).as("no interactive selection is offered").isEmpty();
        assertThat(runner.invocations()).as("a dry run must touch no container runtime").isEmpty();
    }

    @Test
    void reportsTheResolvedProject(@TempDir Path dir) throws IOException {

        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--dry-run");

        assertThat(code).isZero();
        assertThat(out.toString())
                .contains("project        uc")
                .contains("security class guarded")
                .contains("task image     porelo/uc");
        assertThat(runner.invocations()).as("a dry run must touch nothing").isEmpty();
    }

    @Test
    void aMissingInitIsRefusedBeforeResolvingAProject(@TempDir Path dir) throws IOException {
        // Project resolution can fetch and write organization state before the launch is called.
        final PoreloContext context = context(dir, false);
        runner.failing("porelo-init-check", 1, "");

        final int code = execute(context, "task", "start", "-p", "not-taken", "--no-input");

        assertThat(err.toString())
                .as("the init check must come before taking a project")
                .contains("catatonit");
        assertThat(code)
                .as("a missing init refuses even before a project has been taken")
                .isEqualTo(69);
        assertThat(runner.lines())
                .as("only the init may be checked")
                .allMatch(line -> line.contains("porelo-init-check"));
        assertThat(dir.resolve("data")).as("no project record is written").doesNotExist();
        assertThat(dir.resolve("state")).as("no task record is written").doesNotExist();
    }

    @Test
    void aStartOverARuntimeWithoutTheProcessRoleTakesNoProjectAndAsksNoHost(@TempDir Path dir)
            throws IOException {
        // Harm: an organization's project is cloned, fetched and recorded, and its host's key
        // asked, for a start the launch then refuses because it cannot enter its task.
        final List<String> asked = new ArrayList<>();
        startSet =
                start ->
                        start.starting =
                                context ->
                                        new TaskStarting(
                                                new TaskStarting.Parts() {
                                                    @Override
                                                    public void take(final String project) {
                                                        asked.add("take " + project);
                                                    }

                                                    @Override
                                                    public String unknownHost(
                                                            final Path projectFile,
                                                            final String repository,
                                                            final String upstream) {
                                                        asked.add("host " + upstream);
                                                        return null;
                                                    }

                                                    @Override
                                                    public String undeclared(
                                                            final Path projectFile,
                                                            final java.util.Map<String, String>
                                                                    credentials) {
                                                        asked.add("credentials");
                                                        return null;
                                                    }
                                                });
        final PoreloContext context =
                context(dir, true)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.withoutProcesses());

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--no-input",
                        "--upstream",
                        "git@given-host.example.org:uc/uc.git",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("refused: %s", err).isEqualTo(69);
        assertThat(refusedWith).containsExactly(StartRefusal.MACHINE_UNSUPPORTED);
        assertThat(err.toString())
                .contains(
                        "a task's start needs the container runtime's process role, which this"
                                + " machine's runtime does not have");
        assertThat(asked).as("no project taken, no host or credential asked").isEmpty();
        assertThat(runner.lines())
                .as("nothing cloned, fetched or scanned")
                .noneMatch(line -> line.startsWith("git") || line.contains("ssh-keyscan"));
        assertThat(context.vault().path()).as("no vault opened or made").doesNotExist();
        assertThat(context.paths().projects().organizationProjects())
                .as("nothing recorded")
                .doesNotExist();
    }

    @Test
    void aMissingInitMakesNothing(@TempDir Path dir) throws IOException {
        // Discovering a missing init after preparation leaves unusable task state behind.
        final PoreloContext context = context(dir, false);
        runner.failing("porelo-init-check", 1, "");

        final int code = execute(context, "task", "start", "-p", projectFile(dir, MINIMAL));

        assertThat(err.toString()).as("the missing init must be the reason").contains("catatonit");
        assertThat(code).as("a missing program refuses the start").isEqualTo(69);
        assertThat(runner.lines())
                .as("no image or container may be made")
                .noneMatch(line -> line.matches("podman (build|pull|create|run|start) .+"));
        assertThat(context.paths().hooksDirectory())
                .as("not even hooks are registered")
                .doesNotExist();
        assertThat(dir.resolve("state")).as("no task record is written").doesNotExist();
    }

    @Test
    void refusesToRunWhenTheHookBinariesAreNotInstalled(@TempDir Path dir) throws IOException {

        // A container started without its firewall looks completely normal, which is why this must
        // stop rather than warn. Writing descriptors would not help: they would name binaries that
        // are not there, which is a broken installation rather than a missing step.
        final int code =
                execute(context(dir, false), "task", "start", "-p", projectFile(dir, MINIMAL));

        assertThat(code).isEqualTo(69);
        assertThat(err.toString()).contains("binaries that are not installed");
        // Asking podman and ssh their versions comes first and reads nothing else; what must not
        // happen is a container existing without the hooks that give it a firewall.
        // Finding which checkout the start was run in, and whether the task exists, only reads.
        assertThat(runner.lines())
                .allMatch(
                        line ->
                                line.startsWith("podman version")
                                        || line.contains("porelo-init-check")
                                        || line.equals("ssh -V")
                                        || line.startsWith("podman ps ")
                                        || line.equals("git -C . rev-parse --show-toplevel")
                                        // Asking pasta which options it knows reads only.
                                        || line.endsWith("pasta --help")
                                        // How a container is connected, asked with a throwaway.
                                        || line.startsWith("podman info ")
                                        || line.startsWith("podman image exists ")
                                        || line.startsWith(
                                                "podman image inspect --format {{.Architecture}} ")
                                        || line.startsWith("podman run --rm ")
                                                && line.endsWith(" cat /etc/hosts"));
    }

    @Test
    void registersTheHooksItselfRatherThanAskingForACommand(@TempDir Path dir) throws IOException {

        // Being told to run 'porelo setup' is a thing people forget, which is how a machine ends up
        // with an installation nobody completed. The binaries are there and the descriptors are
        // not, which is the state after 'apt install' - the package deliberately does not write
        // them, because podman reads them per user and root does not know whose.
        hookBinaries(dir);

        final int code =
                execute(
                        context(dir, false),
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "--detach",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).isZero();
        // Said out loud: this writes into the operator's own podman configuration.
        assertThat(out.toString()).contains("hooks").contains("registered with podman");
        assertThat(dir.resolve("config/containers/oci/hooks.d/porelo-hook-nft-createRuntime.json"))
                .exists();
    }

    @Test
    void bringsDescriptorsAnUpgradeLeftBehindUpToDate(@TempDir Path dir) throws IOException {

        // The other repairable state. A package replaces the binaries and never touches these
        // files, so a release that changes what a descriptor says leaves the old one in place.
        final PoreloContext context = context(dir, true);
        final Path descriptor =
                dir.resolve("config/containers/oci/hooks.d/porelo-hook-nft-poststop.json");
        Files.writeString(descriptor, "{\"version\":\"1.0.0\",\"hook\":{}}");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "--detach",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).isZero();
        assertThat(out.toString()).contains("brought up to date");
        assertThat(Files.readString(descriptor)).contains("porelo-hook-nft");
    }

    @Test
    void writesThePolicyBeforeCreatingTheContainer(@TempDir Path dir) throws IOException {

        // The nft hook reads both files while the container is being created. Writing them
        // afterwards would leave a window with a container and no firewall.
        execute(
                context(dir, true),
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL));

        final Path state = root.resolve("run/porelo").resolve(containerName());
        assertThat(state.resolve("ruleset.nft")).exists();
        assertThat(state.resolve("sidecar.json")).exists();
        assertThat(Files.readString(state.resolve("ruleset.nft"))).contains("policy drop;");
    }

    /**
     * The host key a person confirmed: without it a start over ssh stops before anything is
     * created.
     */
    private static void trustForge(final PoreloContext context) throws IOException {
        final Path known = HostKeys.knownHostsFile(context.paths().xdg());
        Files.createDirectories(known.getParent());
        Files.writeString(known, "forge.example ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample\n");
    }

    /** Runs git, or fails the test with what it said. */
    private static String git(final Path in, final String... arguments) throws IOException {
        final java.util.List<String> command =
                new java.util.ArrayList<>(
                        java.util.List.of(
                                "git",
                                "-c",
                                "user.name=T",
                                "-c",
                                "user.email=t@example.org",
                                "-c",
                                "init.defaultBranch=main"));
        command.addAll(java.util.List.of(arguments));
        final ProcessBuilder builder =
                new ProcessBuilder(command).directory(in.toFile()).redirectErrorStream(true);
        builder.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        final Process process = builder.start();
        final String said = new String(process.getInputStream().readAllBytes()).strip();
        try {
            assertThat(process.waitFor()).as(said).isZero();
        } catch (InterruptedException ex) {
            throw new IOException(ex);
        }
        return said;
    }

    /** Keeps an earlier file in the mirror while the upstream has moved on. */
    private String changedRepositoryImage(Path dir, String before, String after)
            throws IOException {
        final Path upstream = Files.createDirectories(dir.resolve("upstream"));
        git(upstream, "init", "-q");
        Files.writeString(upstream.resolve("porelo.yml"), before);
        git(upstream, "add", "porelo.yml");
        git(upstream, "commit", "-q", "-m", "before");
        final Path mirror = dir.resolve("data/porelo/mirrors/uc.git");
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", upstream.toString(), mirror.toString());
        Files.writeString(upstream.resolve("porelo.yml"), after);
        git(upstream, "commit", "-q", "-am", "after");
        final String file =
                projectFile(
                        dir,
                        MINIMAL.replace(
                                "  security_class: \"guarded\"",
                                "  security_class: \"guarded\"\n  upstream: \"file://%s\""
                                        .formatted(upstream)));
        // These starts are about what the files say, not about this machine's yes to their lines.
        final PoreloContext context = context(dir, true);
        allowRepositoryImage(
                context, ProjectSource.resolve(context, file).file(), "uc", before, after);
        return file;
    }

    @Test
    void aWindowAllowsAnImageLineNamingTheRepositoryByItsFullName(@TempDir Path dir)
            throws Exception {
        // CanStart takes the full name a person reads in the window; the yes takes it too.
        final String file = unallowedRepositoryImage(dir, "image:\n  run: \"RUN echo one\"\n");
        final PoreloContext context = context(dir, true);
        final var project = ProjectReader.plain().read(ProjectSource.resolve(context, file).file());
        String shown = "";
        try {
            ImageChoice.preview(context, project, project.repository("uc"));
        } catch (ImageChoice.NotAllowed ex) {
            shown = ex.hash();
        }
        assertThat(shown).as("the file asks first").isNotEmpty();

        assertThat(ImageChoice.allowIfUnchanged(context, file, "upstream", shown)).isTrue();
        assertThat(
                        ImageChoice.preview(context, project, project.repository("uc"))
                                .choice()
                                .snippet())
                .isEqualTo("RUN echo one");
    }

    /** A hand-written project whose repository's file, in its mirror, nobody allowed yet. */
    private String unallowedRepositoryImage(final Path dir, final String text) throws IOException {
        final Path upstream = Files.createDirectories(dir.resolve("upstream"));
        git(upstream, "init", "-q");
        Files.writeString(upstream.resolve("porelo.yml"), text);
        git(upstream, "add", "porelo.yml");
        git(upstream, "commit", "-q", "-m", "upstream");
        final Path mirror = dir.resolve("data/porelo/mirrors/uc.git");
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", upstream.toString(), mirror.toString());
        return projectFile(
                dir,
                MINIMAL.replace(
                        "  security_class: \"guarded\"",
                        "  security_class: \"guarded\"\n  upstream: \"file://%s\""
                                .formatted(upstream)));
    }

    @Test
    void aHandWrittenProjectsUnsignedImageLineIsBuiltOnlyOnceThisMachineAllowedIt(@TempDir Path dir)
            throws Exception {
        // Nobody signs it, and its lines run as root while the image is built.
        final String file =
                unallowedRepositoryImage(
                        dir, "image:\n  from: ubuntu:24.04\n  run: RUN echo upstream-line\n");
        final PoreloContext context = repositoryImageContext(dir);

        final int refused =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "--detach",
                        "--no-gate",
                        "-p",
                        file);

        assertThat(refused).as("nobody answered: %s", out).isNotZero();
        assertThat(err.toString())
                .contains("has not allowed", "+ image.run[1] = RUN echo upstream-line");
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));

        out.getBuffer().setLength(0);
        assertThat(execute(context, "task", "start", "--no-gate", "--dry-run", "-p", file))
                .as("a dry run shows what a start would ask: %s", err)
                .isZero();
        assertThat(out.toString())
                .contains(
                        "setting        + image.run[1] = RUN echo upstream-line",
                        "image settings not allowed on this machine yet; a start asks first");

        final Path projectFile = ProjectSource.resolve(context, file).file();
        final var project = ProjectReader.plain().read(projectFile);
        final StartCheck.Result asked =
                StartCheck.withSettings(
                        context,
                        new StartCheck.Result(StartCheck.Outcome.READY, "", "", "", ""),
                        projectFile,
                        "uc");
        assertThat(asked.outcome())
                .as("CanStart refuses it as Start does")
                .isEqualTo(StartCheck.Outcome.SETTINGS_NOT_ALLOWED);
        assertThat(asked.settingsToAllow())
                .extracting(each -> each.get("key") + " = " + each.get("value"))
                .contains("image.run[1] = RUN echo upstream-line");
        assertThat(
                        ImageChoice.allowIfUnchanged(
                                context, project, project.repository("uc"), "0".repeat(64)))
                .as("a hash nobody was shown allows nothing")
                .isFalse();
        assertThat(
                        ImageChoice.allowIfUnchanged(
                                context, project, project.repository("uc"), asked.settingsHash()))
                .isTrue();
        assertThat(
                        StartCheck.withSettings(
                                        context,
                                        new StartCheck.Result(
                                                StartCheck.Outcome.READY, "", "", "", ""),
                                        projectFile,
                                        "uc")
                                .outcome())
                .isEqualTo(StartCheck.Outcome.READY);

        err.getBuffer().setLength(0);
        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                "--attach",
                                "shell",
                                "--detach",
                                "--no-gate",
                                "-p",
                                file))
                .as("allowed, it starts unasked: %s", err)
                .isZero();
        assertThat(err.toString()).doesNotContain("has not allowed");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"y,true", "n,false"})
    void aPersonAtATerminalIsAskedForAnUnsignedImageLineOnce(
            final String answer, final boolean started, @TempDir Path dir) throws Exception {
        final String file =
                unallowedRepositoryImage(
                        dir, "image:\n  from: ubuntu:24.04\n  run: RUN echo upstream-line\n");
        final PoreloContext context = repositoryImageContext(dir);
        final Path projectFile = ProjectSource.resolve(context, file).file();
        final PrintWriter said = new PrintWriter(err, true);
        final List<String> questions = new ArrayList<>();

        final LaunchRequest launchRequest =
                LaunchRequest.builder()
                        .task("shell")
                        .projectFile(projectFile)
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(true)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .minutes(60)
                        .repository("uc")
                        .build();
        final int code =
                new TaskLaunch(
                                context,
                                launchRequest,
                                new StartSteps(step -> {}, said),
                                LaunchOptions.builder(launchRequest)
                                        .offering(
                                                new Offer(
                                                        question -> {
                                                            questions.add(question);
                                                            return answer;
                                                        },
                                                        false,
                                                        false,
                                                        said))
                                        .build())
                        .launch(new PrintedNotices(new PrintWriter(out, true), said), running -> 0)
                        .exitCode();

        assertThat(questions)
                .as("asked once, naming the line")
                .singleElement()
                .asString()
                .contains("+ image.run[1] = RUN echo upstream-line");
        assertThat(code == 0).as("%s%s", out, err).isEqualTo(started);
        final var project = ProjectReader.plain().read(projectFile);
        assertThat(
                        new RepositoryAllowance(context, project.name())
                                .notAllowed(
                                        "uc",
                                        List.of(
                                                new org.fuin.porelo.core.project.file
                                                        .RepositorySettings.Asked(
                                                        "image.run[1]",
                                                        "RUN echo upstream-line",
                                                        "",
                                                        false))))
                .as("a yes is kept, a No keeps nothing")
                .hasSize(started ? 0 : 1);
    }

    @Test
    void aFileTheFirstFetchBringsIsAskedForAfterTheFetch(@TempDir Path dir) throws Exception {
        // A new repository has no mirror before its first fetch: the question comes after it.
        final String file =
                unallowedRepositoryImage(
                        dir, "image:\n  from: ubuntu:24.04\n  run: RUN echo upstream-line\n");
        final Path mirror = dir.resolve("data/porelo/mirrors/uc.git");
        try (var all = Files.walk(mirror)) {
            all.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
        final PoreloContext context = repositoryImageContext(dir);
        final Path projectFile = ProjectSource.resolve(context, file).file();
        final PrintWriter said = new PrintWriter(err, true);
        final List<String> questions = new ArrayList<>();

        final LaunchRequest launchRequest =
                LaunchRequest.builder()
                        .task("shell")
                        .projectFile(projectFile)
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .minutes(60)
                        .repository("uc")
                        .build();
        final int code =
                new TaskLaunch(
                                context,
                                launchRequest,
                                new StartSteps(step -> {}, said),
                                LaunchOptions.builder(launchRequest)
                                        .offering(
                                                new Offer(
                                                        question -> {
                                                            questions.add(question);
                                                            return "y";
                                                        },
                                                        false,
                                                        false,
                                                        said))
                                        .build())
                        .launch(new PrintedNotices(new PrintWriter(out, true), said), running -> 0)
                        .exitCode();

        assertThat(mirror).as("the start fetched it").exists();
        assertThat(questions)
                .as("asked once, after the fetch")
                .singleElement()
                .asString()
                .contains("+ image.run[1] = RUN echo upstream-line");
        assertThat(code).as("%s%s", out, err).isZero();
        assertThat(out.toString())
                .as("shown as before a fetch, line by line")
                .contains("setting        + image.run[1] = RUN echo upstream-line")
                .contains("settings       image allowed for uc");
    }

    /** Allows the image lines each text gives the project's repository, as a person's yes does. */
    private static void allowRepositoryImage(
            final PoreloContext context,
            final Path projectFile,
            final String repository,
            final String... texts) {
        final var project = ProjectReader.plain().read(projectFile);
        final List<org.fuin.porelo.core.project.file.RepositorySettings.Asked> asked =
                new ArrayList<>();
        for (final String text : texts) {
            try {
                asked.addAll(
                        RepositoryOwnSettings.image(
                                project,
                                null,
                                List.of(
                                        org.fuin.porelo.core.project.file.RepositoryImageReader
                                                .read(
                                                        text,
                                                        "porelo.yml",
                                                        org.fuin.porelo.core.project.SnippetFiles
                                                                .beside(projectFile))),
                                new java.util.LinkedHashMap<>()));
            } catch (org.fuin.porelo.core.project.ProjectException ex) {
                // A file the start refuses is refused before anything is allowed.
            }
        }
        new RepositoryAllowance(context, project.name()).allow(repository, asked);
    }

    @Test
    void aStartRecordsItsChosenBranchForReviewAfterItReturns(@TempDir Path dir) throws Exception {
        // Without a durable choice, the next review silently falls back to main.
        final String file =
                changedRepositoryImage(
                        dir,
                        "image:\n  from: ubuntu:24.04\n",
                        "image:\n  from: ubuntu:24.04\n  run: RUN true\n");
        final Path mirror = dir.resolve("data/porelo/mirrors/uc.git");
        git(dir.resolve("upstream"), "branch", "develop", "main");
        final PoreloContext context = repositoryImageContext(dir);
        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "--detach",
                        "-p",
                        file,
                        "--from",
                        "develop");
        assertThat(code).as("the selected branch exists: %s", err).isZero();
        assertThat(TaskBase.recorded(context, containerName()))
                .as("review retains the actual starting branch after launch")
                .isEqualTo(new TaskBase("develop", "FROM"));
        Files.delete(
                context.paths().tasks().containerState(containerName()).resolve(TaskBase.FILE));
        new TaskState(context).forget(containerName());
        final var project = GateSupport.byName(context, "uc");
        assertThat(
                        TaskBase.waiting(
                                GateSupport.mirror(context, project, project.ownRepository()),
                                "shell"))
                .as(
                        "pending work keeps its starting branch for review after the task's state is removed")
                .isEqualTo(new TaskBase("develop", "FROM"));
        assertThat(out.toString())
                .as("the person sees the choice before work starts")
                .contains("starts from    develop (named with --from)");
    }

    @Test
    void aWorkspaceThatCannotCheckOutItsStartingBranchDoesNotStartWork(@TempDir Path dir)
            throws Exception {
        // A failed checkout must not start an agent with the wrong files or an empty workspace.
        final String file =
                changedRepositoryImage(
                        dir,
                        "image:\n  from: ubuntu:24.04\n",
                        "image:\n  from: ubuntu:24.04\n  run: RUN true\n");
        final PoreloContext context = repositoryImageContext(dir);
        PlantedLog.store(context);
        PlantedLog.open(context);
        final Path workspace = Files.createDirectories(dir.resolve("workspace"));
        Files.writeString(workspace.resolve("porelo.yml"), "a file supplied by the image\n");
        final Path script = dir.resolve("checkout.sh");
        Files.writeString(
                script,
                TaskWorkspace.cloneScript()
                        .replace(
                                "cd " + TaskWorkspace.MOUNT + ";",
                                "cd " + shellArgument(workspace.toString()) + ";"));
        final Path refused = dir.resolve("refused-podman");
        Files.writeString(
                refused,
                "#!/bin/sh\nexport PORELO_REMOTE_URL="
                        + shellArgument(dir.resolve("data/porelo/mirrors/uc.git").toString())
                        + "\nsh "
                        + shellArgument(script.toString())
                        + "\ncode=$?\n"
                        + PlantedLog.shell()
                        + "\nexit $code\n");
        refused.toFile().setExecutable(true);
        final String earlier = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, refused.toString());
        try {
            final int code =
                    execute(
                            context,
                            "task",
                            "start",
                            "--attach",
                            "shell",
                            "--detach",
                            "-p",
                            file,
                            "--from",
                            "main");
            assertThat(
                            Files.readString(
                                    context.paths()
                                            .tasks()
                                            .containerState(containerName())
                                            .resolve("workspace.log")))
                    // git's own words follow the machine's language; the file it names does not.
                    .as("the real checkout failed on an image file it would overwrite")
                    .contains("porelo.yml");
            assertThat(code)
                    .as("a selected branch that could not be checked out ends the start")
                    .isNotZero();
            PlantedLog.assertSaidWithoutVaultValues(err.toString());
            assertThat(execCalls).as("no session begins in a failed checkout").isEmpty();
        } finally {
            if (earlier == null) System.clearProperty(org.fuin.porelo.runtime.Podman.NAMED);
            else System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, earlier);
        }
    }

    @Test
    void anExistingTaskDoesNotTakeItsBranchFromADetachedCaller(@TempDir Path dir) throws Exception {
        // Bringing back existing work must not be changed or refused by the caller's current
        // branch.
        final PoreloContext context = context(dir, true);
        final Path checkout = Files.createDirectories(dir.resolve("checkout"));
        Files.writeString(checkout.resolve("project.yml"), MINIMAL);
        runner.answering("--show-toplevel", checkout.toString());
        runner.failing("symbolic-ref --quiet --short HEAD", 1, "detached");
        existing(RUNNING_SHELL);
        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--detach");
        assertThat(code).as("the existing task answers as already running: %s", err).isEqualTo(65);
        assertThat(err.toString())
                .as("the caller's detached branch is irrelevant to existing work")
                .doesNotContain("checkout is detached");
    }

    /** Uses real local git for image reads and the fake runtime for containers. */
    private PoreloContext repositoryImageContext(Path dir) throws IOException {
        return context(dir, true);
    }

    @Test
    void aFirstStartNeverClaimsToKeepSettingsFromAnEarlierStart(@TempDir Path dir)
            throws Exception {
        // A first start claiming earlier settings misleads the person about what the task holds.
        final PoreloContext context = repositoryImageContext(dir);
        final String file = changedSignedSettings(context, dir);
        final Path projectFile = dir.resolve("project.yml");
        final var project = ProjectReader.plain().read(projectFile);
        final var launch =
                new TaskLaunch(
                        context,
                        LaunchRequest.builder()
                                .task("shell")
                                .projectFile(projectFile)
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .tokenHours(8)
                                .upstream(null)
                                .noGate(false)
                                .dryRun(false)
                                .clearance("deny")
                                .keep(true)
                                .minutes(60)
                                .repository("uc")
                                .build());
        final var moved =
                TaskLaunch.class.getDeclaredMethod(
                        "settingsMovedOn",
                        Path.class,
                        String.class,
                        org.fuin.porelo.core.project.Repository.class,
                        StartNotices.class);
        moved.setAccessible(true);
        moved.invoke(
                launch,
                projectFile,
                "uc",
                project.repository("uc"),
                new PrintedNotices(new PrintWriter(out, true), new PrintWriter(out, true)));

        assertThat(out.toString())
                .as("new settings found with no earlier task record")
                .doesNotContain("settings it held before");

        assertThat(execute(context, "task", "start", "--attach", "shell", "--detach", "-p", file))
                .as("a first start succeeds: %s", err)
                .isZero();
        assertThat(out.toString())
                .as("no earlier task held settings")
                .doesNotContain("settings it held before");
    }

    @Test
    void aStartKeepsItsSettingsHashInTheDurableTaskRecord(@TempDir Path dir) throws Exception {
        // Without a durable hash a later start invents what settings the earlier task held.
        final PoreloContext context = repositoryImageContext(dir);
        final String file = changedSignedSettings(context, dir);
        final Path projectFile = dir.resolve("project.yml");
        final var project = ProjectReader.plain().read(projectFile);
        final var before =
                RepositoryOwnSettings.ofOrganization(
                        context, projectFile, project.name(), project.repository("uc"));
        assertThat(before).as("settings exist before this start fetches").isNotNull();

        assertThat(execute(context, "task", "start", "--attach", "shell", "--detach", "-p", file))
                .as("the task starts: %s", err)
                .isZero();
        final var record =
                (java.util.Map<?, ?>)
                        org.fuin.porelo.contracts.base.Json.parse(
                                Files.readString(
                                        context.paths()
                                                .tasks()
                                                .taskRecord(containerName())
                                                .resolve("task.json")));
        assertThat(record.get("settingsHash"))
                .as("the settings actually taken before the fetch")
                .isEqualTo(before.hash());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "different,true",
        "same,false",
        "absent,false",
        "empty,false"
    })
    void aStoppedTasksSettingsNoticeNeedsADifferentHashFromItsEarlierStart(
            String hash, boolean notice, @TempDir Path dir) throws Exception {
        // A notice without a saved hash invents history, while hiding a change misleads a restart.
        final PoreloContext context = repositoryImageContext(dir);
        final String file = changedSignedSettings(context, dir);
        final Path projectFile = dir.resolve("project.yml");
        final var project = ProjectReader.plain().read(projectFile);
        final String current =
                RepositoryOwnSettings.ofOrganization(
                                context, projectFile, "uc", project.repository("uc"))
                        .hash();
        final Path durable =
                Files.createDirectories(context.paths().tasks().taskRecord("porelo-uc-shell"));
        final var record = new java.util.LinkedHashMap<String, Object>();
        record.put("version", org.fuin.porelo.wire.TaskProfile.VERSION);
        record.put("mode", "shell");
        if (!hash.equals("absent"))
            record.put(
                    "settingsHash",
                    hash.equals("same") ? current : hash.equals("empty") ? "" : "earlier-hash");
        Files.writeString(
                durable.resolve("task.json"), org.fuin.porelo.contracts.base.Json.write(record));
        Files.writeString(
                durable.resolve(org.fuin.porelo.wire.Sidecar.RECORDED_ID), "0123456789abcdef");
        runner.answering("{{.Id}}", "0123456789abcdef");
        existing("porelo-uc-shell\tExited (0)\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        assertThat(execute(context, "task", "start", "shell", "--detach", "-p", file))
                .as("the stopped task resumes: %s", err)
                .isZero();

        assertThat(out.toString().contains("settings it held before"))
                .as("only a changed recorded hash justifies the notice: %s %s", out, err)
                .isEqualTo(notice);
        if (notice)
            assertThat(out.toString())
                    .as("only a new task takes changed settings")
                    .contains("a new task")
                    .doesNotContain("changed with the fetch", "the next start takes");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void aLegacyTaskStillStartsWhenItsRepositoryWasRemovedFromTheCurrentProject(
            boolean recordedHash, @TempDir Path dir) throws Exception {
        // A diagnostic must not prevent an existing task from resuming its saved workspace.
        final PoreloContext context = context(dir, true);
        projectFile(dir, MINIMAL + "repositories:\n  other: {}\n");
        final Path durable =
                Files.createDirectories(context.paths().tasks().taskRecord("porelo-uc-shell"));
        Files.writeString(
                durable.resolve("task.json"),
                recordedHash
                        ? "{\"version\":10,\"mode\":\"shell\",\"settingsHash\":\"earlier-hash\"}"
                        : "{\"version\":9,\"mode\":\"shell\"}");
        Files.writeString(
                durable.resolve(org.fuin.porelo.wire.Sidecar.RECORDED_ID), "0123456789abcdef");
        runner.answering("{{.Id}}", "0123456789abcdef");
        existing("porelo-uc-shell\tExited (0)\t1700000000\t1700000100\tuc\tguarded\told\t\n");

        recordedTasks(context);
        final var launch =
                new TaskLaunch(
                        context,
                        LaunchRequest.builder()
                                .task("shell")
                                .projectFile(dir.resolve("project.yml"))
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .tokenHours(8)
                                .upstream(null)
                                .noGate(false)
                                .dryRun(false)
                                .clearance("deny")
                                .keep(true)
                                .minutes(60)
                                .build());
        final var result =
                launch.startExisting(
                        new PrintedNotices(new PrintWriter(out, true), new PrintWriter(err, true)),
                        false);
        assertThat(result).as("the saved task was found").isNotNull();
        assertThat(result.code()).as("a legacy task still starts: %s", err).isZero();
        assertThat(out.toString())
                .as("no earlier settings were recorded")
                .doesNotContain("settings it held before");
        assertThat(err.toString().contains("cannot compare"))
                .as("only a recorded hash calls for a comparison diagnostic")
                .isEqualTo(recordedHash);
    }

    private String changedSignedSettings(PoreloContext context, Path dir) throws Exception {
        final Path key = dir.resolve("settings-key");
        final Process generated =
                new ProcessBuilder(
                                "ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key.toString())
                        .start();
        assertThat(generated.waitFor()).as("a signing key for this fixture only").isZero();
        final String[] named =
                Files.readString(key.resolveSibling("settings-key.pub")).strip().split(" ");
        // As a card holds it, which takes no comment.
        final String publicKey = named[0] + " " + named[1];
        OrganizationProjects.of(context)
                .write(
                        new OrganizationProjects.Placed(
                                "uc",
                                "0".repeat(40),
                                "https://repo.example.org/uc/settings",
                                null,
                                List.of(
                                        new OrganizationProjects.Key(
                                                "developer",
                                                "developer",
                                                publicKey,
                                                java.time.LocalDate.of(2000, 1, 1),
                                                java.time.LocalDate.of(2999, 1, 1),
                                                null)),
                                null));
        final Path upstream = Files.createDirectories(dir.resolve("upstream"));
        git(upstream, "init", "-q");
        Files.writeString(
                upstream.resolve("porelo.yml"), "egress:\n  domains: [before.example.org]\n");
        git(upstream, "add", "porelo.yml");
        git(
                upstream,
                "-c",
                "gpg.format=ssh",
                "-c",
                "user.signingkey=" + key,
                "commit",
                "-q",
                "-S",
                "-m",
                "before");
        final Path mirror = GateSupport.mirror(context, "uc", "uc");
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", upstream.toString(), mirror.toString());
        Files.writeString(
                upstream.resolve("porelo.yml"), "egress:\n  domains: [after.example.org]\n");
        git(
                upstream,
                "-c",
                "gpg.format=ssh",
                "-c",
                "user.signingkey=" + key,
                "commit",
                "-q",
                "-S",
                "-am",
                "after");
        final String name =
                projectFile(
                        dir,
                        MINIMAL.replace(
                                "  security_class: \"guarded\"",
                                "  security_class: \"guarded\"\n  upstream: \"file://%s\""
                                        .formatted(upstream)));
        final Path placed = context.paths().projects().organizationClone("uc");
        Files.createDirectories(placed);
        Files.copy(dir.resolve("project.yml"), placed.resolve("project.yml"));
        return name;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"", "--no-gate", "--dry-run"})
    void aRefusedLocalOverrideStopsBeforeHostSidePreparation(String option, @TempDir Path dir)
            throws IOException {
        // A fetch cannot repair a local file, so its refusal must precede host-side changes.
        final PoreloContext context = context(dir, false);
        hookBinaries(dir);
        final Path override = dir.resolve("config/porelo/projects/uc/uc/.porelo.yml");
        Files.createDirectories(override.getParent());
        Files.writeString(override, "egress: {}\n");
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "--attach",
                                "shell",
                                "-p",
                                projectFile(dir, MINIMAL)));
        if (!option.isEmpty()) {
            arguments.add(option);
        }

        final int exit = execute(context, arguments.toArray(String[]::new));

        assertThat(exit).as("a refused local source stops the start: %s", err).isEqualTo(64);
        assertThat(context.paths().hooksDirectory())
                .as("local refusal must not install hooks")
                .doesNotExist();
        assertThat(runner.lines())
                .as("local refusal must not clone or fetch a repository")
                .noneMatch(
                        line ->
                                line.startsWith("git ")
                                        && (line.contains("clone") || line.contains("fetch")));
        assertThat(err.toString())
                .as("a local refusal must name its own source")
                .contains("egress")
                .contains("(local override)")
                .contains("porelo: nothing was created")
                .doesNotContain("mirror");
    }

    @Test
    void aStartWhoseTransportBorrowsFromAShutVaultExits77AndMakesNothing(@TempDir Path dir)
            throws IOException {
        // Read as "she holds no token", the transport would refuse for the wrong reason, with the
        // one instruction that cannot help: 'vault unlock' is what it needs.
        final PoreloContext context = countingContext(dir);
        Files.createDirectories(context.vault().path().getParent());
        ProviderRecords.write(context, java.util.Map.of(), "test-passphrase".toCharArray());
        final Path adapters =
                TransportDirectory.of(context.paths().messaging()).locations().getFirst();
        Files.createDirectories(adapters);
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"secrets\":\"input\",\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\"],"
                        + "\"credentials\":[{\"name\":\"PORELO_ROOM_TOKEN\",\"lent\":[\"setup\"]}]}");

        final int started =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(
                                dir,
                                MINIMAL
                                        + "mail:\n  transports:\n    room: {}\n"
                                        + "  peers:\n    reviewer: { address: 'room:',"
                                        + " trust: vouched }\n"),
                        "--agent",
                        "preview",
                        "--conversation",
                        "plan-1",
                        "--no-gate");

        assertThat(started).as("the vault is shut, and says so: %s", err).isEqualTo(77);
        assertThat(err.toString()).contains("vault unlock", "nothing was created");
        assertThat(runner.lines())
                .as("the transport was not run: %s", runner.lines())
                .noneMatch(line -> line.contains(" setup ") || line.contains(" enroll "));
    }

    @Test
    void aStartWithoutAGateRefusesDeclaredHostServicesBeforeAnythingIsMade(@TempDir Path dir)
            throws IOException {
        // A host service is answered with the gate's address, which a start without a gate has
        // none of: it failed late, at the image, after the task had joined its conversation.
        final PoreloContext context = context(dir, false);
        hookBinaries(dir);
        final String file =
                projectFile(
                        dir,
                        MINIMAL
                                + """
                                egress:
                                  host_services: ["forge.internal.example"]
                                """);

        final int exit =
                execute(context, "task", "start", "--attach", "shell", "--no-gate", "-p", file);

        assertThat(exit).as("the combination is refused as a usage error: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the host service and that nothing exists")
                .contains("forge.internal.example")
                .contains("--no-gate")
                .contains("porelo: nothing was created")
                .doesNotContain("NullPointerException");
        assertThat(runner.lines())
                .as("a refused start must leave no image or container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
        assertThat(context.paths().tasks().containerState("porelo-uc-shell"))
                .as("nor its state, made when it joins its conversation")
                .doesNotExist();
    }

    @Test
    void aStartFetchesBeforeRefusingTheRepositorysImage(@TempDir Path dir) throws IOException {
        // A stale refusal must not prevent the fetch that can repair it.
        final String file = changedRepositoryImage(dir, "egress: {}\n", "limits: {}\n");
        final int exit =
                execute(
                        repositoryImageContext(dir),
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        file);

        assertThat(exit).as("the fetched file still names a forbidden key").isEqualTo(64);
        assertThat(err.toString())
                .as("the fetched file decides, not the stale mirror")
                .contains("limits")
                .doesNotContain("egress");
        assertThat(runner.invocations().stream().map(command -> command.arguments()))
                .as("a refused image must never be built")
                .noneMatch(arguments -> arguments.contains("build"));
    }

    @Test
    void aStartRecoversWhenTheFetchedRepositoryImageIsValid(@TempDir Path dir) throws IOException {
        final String file =
                changedRepositoryImage(
                        dir, "egress: {}\n", "image:\n  from: ubuntu:24.04\n  run: RUN true\n");
        final int exit =
                execute(
                        repositoryImageContext(dir),
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        file);

        assertThat(exit).as("the repaired upstream permits a start: %s", err).isZero();
        assertThat(out.toString())
                .as("the deferred choice must be reported even after a refused preview")
                .contains("read after the fetch")
                .contains("image lines    from porelo.yml at refs/heads/main of uc");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"--dry-run", "--no-gate"})
    void aStartWithoutAFetchRefusesAndNamesTheMirrorsFile(String option, @TempDir Path dir)
            throws IOException {
        final String file = changedRepositoryImage(dir, "egress: {}\n", "limits: {}\n");
        final int exit =
                execute(
                        repositoryImageContext(dir),
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        option,
                        "-p",
                        file);

        assertThat(exit).as("without a fetch the mirror's refusal stands").isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal must identify how current its source is")
                .contains("egress")
                .contains("mirror")
                .contains("last fetch")
                .contains("porelo: nothing was created")
                .doesNotContain("limits");
        assertThat(
                        git(
                                dir,
                                "--git-dir",
                                dir.resolve("data/porelo/mirrors/uc.git").toString(),
                                "show",
                                "HEAD:porelo.yml"))
                .as("a preview or an ungated start must not fetch")
                .isEqualTo("egress: {}");
    }

    @Test
    void aStartsSnippetLineNamesTheRepositoryFile(@TempDir Path dir) throws IOException {
        final String file =
                changedRepositoryImage(
                        dir,
                        "image:\n  from: ubuntu:24.04\n  run: RUN true\n",
                        "image:\n  from: ubuntu:24.04\n  run: RUN true\n  env: {FROM_UPSTREAM: yes}\n");
        final int exit =
                execute(
                        repositoryImageContext(dir),
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "--no-gate",
                        "-p",
                        file);

        assertThat(exit).as("a valid repository image starts: %s", err).isZero();
        assertThat(out.toString())
                .as("the build must attribute its snippet to the file that supplied it: %s", err)
                .contains("snippet   1 lines from porelo.yml at refs/heads/main of uc");
    }

    /**
     * A project of the given class on a repository of this machine, whose gate holds what a removed
     * 'second' left.
     */
    private String leftByARemovedTask(final Path dir, final String securityClass)
            throws IOException {
        final Path upstream = dir.resolve("upstream.git");
        git(dir, "init", "-q", "--bare", upstream.toString());
        final Path seed = java.nio.file.Files.createDirectories(dir.resolve("seed"));
        git(seed, "init", "-q");
        git(seed, "commit", "-q", "--allow-empty", "-m", "first");
        git(seed, "push", "-q", upstream.toString(), "HEAD:refs/heads/main");
        final String file =
                projectFile(
                        dir,
                        """
                project:
                  name: "uc"
                  security_class: "%s"
                  upstream: "file://%s"
                image:
                  from: "ubuntu:24.04"
                """
                                .formatted(securityClass, upstream));
        // A first task makes the gate, and a task called 'second' worked there before it was
        // removed.
        assertThat(execute(context(dir, true), "task", "start", "--attach", "shell", "-p", file))
                .as("the start said:%n%s%n%s", out, err)
                .isZero();
        git(seed, "commit", "-q", "--allow-empty", "-m", "the removed task's work");
        git(
                seed,
                "push",
                "-q",
                root.resolve("data/porelo/mirrors/uc.git").toString(),
                "HEAD:refs/porelo/incoming/second");
        return file;
    }

    @Test
    void aNewGuardedTaskIsRefusedWhileWorkOfAnEarlierOneOfItsNameWaitsAtTheGate(@TempDir Path dir)
            throws IOException {
        // A removed task's work waited at the gate; a new task of the same name was refused its
        // plain push with "fetch first", and an agent that followed git's hint would have pulled
        // that work into its own.
        final String file = leftByARemovedTask(dir, "guarded");

        final int exit =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "second",
                        "--attach",
                        "shell",
                        "-p",
                        file);

        assertThat(exit).as("the start said:%n%s%n%s", out, err).isEqualTo(65);
        assertThat(err.toString())
                .contains("work of an earlier task called second waits at the gate")
                .contains("the removed task's work")
                .contains("nothing was created");
        assertThat(runner.invocations().stream().map(command -> command.describe()))
                .noneMatch(line -> line.contains("create") && line.contains("porelo-uc-second"));
    }

    @Test
    void aNewOnlineTaskStartsCleanSinceWhatAnEarlierOneOfItsNameLeftWentOnLongAgo(@TempDir Path dir)
            throws IOException {
        final String file = leftByARemovedTask(dir, "online");

        final int exit =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "second",
                        "--attach",
                        "shell",
                        "-p",
                        file);

        assertThat(exit).as("the start said:%n%s%n%s", out, err).isZero();
        assertThat(
                        git(
                                dir,
                                "--git-dir",
                                root.resolve("data/porelo/mirrors/uc.git").toString(),
                                "for-each-ref",
                                "refs/porelo/incoming/"))
                .as("what the removed task left")
                .doesNotContain("incoming/second");
    }

    @Test
    void anOnlineTaskReachesItsUpstreamOnlyThroughItsGateAndHoldsNoKeyOrSocketOfOne(
            @TempDir Path dir) throws IOException {

        // Its remote was the upstream, over ssh, with an ssh-agent socket that answered the forge
        // with the real key: the agent could push wherever that key reached. Now its gate passes
        // its own branch on, from the host. A repository on this machine: the host fills the gate
        // from it, which no container could reach.
        final Path upstream = dir.resolve("upstream.git");
        git(dir, "init", "-q", "--bare", "--initial-branch=main", upstream.toString());
        final PoreloContext context = context(dir, true);
        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(
                        dir,
                        """
                project:
                  name: "uc"
                  security_class: "online"
                  upstream: "file://%s"
                image:
                  from: "ubuntu:24.04"
                """
                                .formatted(upstream)));

        final Path state = root.resolve("run/porelo").resolve(containerName());
        assertThat(state.resolve("ruleset.nft")).as("the start said:%n%s%n%s", out, err).exists();
        assertThat(err.toString()).as("the start said:%n%s", out).doesNotContain("no git gate");
        assertThat(Files.readString(state.resolve("ruleset.nft")))
                .doesNotContain("upstream_v4")
                .doesNotContain("dport 22");
        assertThat(runner.only("create").describe())
                .as("the start said:%n%s%n%s", out, err)
                .doesNotContain("ssh-agent.sock")
                .doesNotContain("SSH_AUTH_SOCK")
                .doesNotContain("GIT_SSH_COMMAND")
                .contains("--env PORELO_TASK_REF");
        // That its gate passes the push on is GateServingTest's: the record of it exists only where
        // a 'porelo' started.
    }

    @Test
    void aGuardedTaskReachesNoUpstreamOverSshSinceItsWorkLeavesThroughTheGate(@TempDir Path dir)
            throws IOException {

        final PoreloContext context = context(dir, true);
        trustForge(context);
        final int exit =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(
                                dir,
                                """
                project:
                  name: "uc"
                  security_class: "guarded"
                  upstream: "git@forge.example:example/uc.git"
                image:
                  from: "ubuntu:24.04"
                """));

        assertThat(exit).as("the start said:%n%s%n%s", out, err).isZero();
        final Path state = root.resolve("run/porelo").resolve(containerName());
        assertThat(Files.readString(state.resolve("ruleset.nft")))
                .doesNotContain("upstream_v4")
                .doesNotContain("dport 22");
    }

    @Test
    void annotatesTheContainerSoTheHooksFire(@TempDir Path dir) throws IOException {

        execute(
                context(dir, true),
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL));

        assertThat(runner.only("create").describe())
                .contains("--annotation org.fuin.porelo.sidecar=")
                .contains("--security-opt no-new-privileges");
    }

    @Test
    void handsTheTerminalToTheShell(@TempDir Path dir) throws IOException {

        execute(
                context(dir, true),
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL),
                "--shell",
                "/bin/sh");

        // Through the task's ONE session, not beside it. A plain exec ran the agent as a child of
        // this terminal: closing the window took it with it, and attaching from anywhere else
        // created a second, empty session and showed a bare shell in the workspace.
        assertThat(execCalls).hasSize(1);
        assertThat(execCalls.getFirst())
                .startsWith(
                        "podman",
                        "exec",
                        "--user",
                        "root",
                        "--interactive",
                        "--tty",
                        "--env",
                        "BASH_ENV=",
                        "--env",
                        "ENV=",
                        containerName())
                .containsSequence(
                        "sh",
                        "-c",
                        org.fuin.porelo.runtime.PodmanSessions.SESSION_START,
                        "porelo-session");
        // One argument, because tmux joins several into one string with spaces and would take the
        // script apart at its quoting. The shell is a child, not an exec: the marker that says the
        // work ended is written after it returns, and 'exec' would leave nothing to write it.
        assertThat(execCalls.getFirst().getLast())
                .contains("/bin/sh -l; : > ")
                .doesNotContain("exec /bin/sh");
    }

    @Test
    void tellsTheContainerWhichTerminalTheOperatorIsAt(@TempDir Path dir) throws IOException {

        // End to end through the wiring, because the parts were right and the thread between them
        // was not: the context builds the runner, the runner builds podman, and each of them used
        // to fall back to this process's own environment. What that cost was not production - it
        // was a test that read the terminal of whoever ran it and asserted something different in
        // CI, which is the same class of defect as the one this feature fixes.
        final PoreloContext context =
                context(dir, true, name -> "TERM".equals(name) ? "xterm-256color" : null);
        runner.answering("podman exec " + containerName() + " infocmp xterm-256color", "");

        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL),
                "--shell",
                "/bin/sh");

        assertThat(execCalls.getFirst())
                .containsSubsequence("--env", "TERM=xterm-256color", containerName());
    }

    @Test
    void aTestContextReadsNoEnvironmentAtAll() {

        // The seam that keeps the test above honest. A context built the three-argument way - which
        // is how every test builds one - must read nothing from this process, or a suite passes on
        // a developer's machine and asserts something else where there is no terminal.
        assertThat(
                        new PoreloContext(runner, NoAccount.context().paths(), arguments -> 0)
                                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                                .withEnforcement(
                                        org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of)
                                .environment()
                                .apply("TERM"))
                .isNull();
    }

    @Test
    void askingForTheAgentsSessionWithNoAgentIsRefusedBeforeAnythingIsCreated(@TempDir Path dir)
            throws IOException {

        // It used to attach a plain shell and record the mode as AGENT, so a task said it was
        // something it was not - and the person who asked for an agent got a bare prompt with
        // nothing explaining why. CanStart already answered NO_AGENT for this, so the check and the
        // launch disagreed about the same machine.
        final int code =
                execute(context(dir, true), "task", "start", "-p", projectFile(dir, MINIMAL));

        assertThat(code).isEqualTo(69);
        assertThat(err.toString()).contains("no agent to attach");
        assertThat(execCalls).as("refused before a container exists to attach to").isEmpty();
    }

    @Test
    void aShellTaskNeedsNoAgentAtAll(@TempDir Path dir) throws IOException {

        // Working inside the container by hand is exactly what a shell task is for, so refusing it
        // for want of an agent would take away the case the refusal above points people at.
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).isZero();
        assertThat(execCalls).hasSize(1);
    }

    @Test
    void aShellTaskWithAModelButNoAgentIsRefusedBeforeAnythingIsMade(@TempDir Path dir)
            throws IOException {

        // No agent would run on it, yet its row would say the task runs on that model.
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--model",
                        "model-a");

        assertThat(code).as("refused: %s", err).isEqualTo(2);
        assertThat(runner.lines())
                .as("before a container is made: %s", runner.lines())
                .noneMatch(line -> line.contains("podman create"));
    }

    @Test
    void aPromptWithNoAgentIsRefusedRatherThanReportedAsDone(@TempDir Path dir) throws IOException {

        // The difference between "started" and "ran". A prompt asks for work to be performed, and a
        // run that answers success without an agent having done anything leaves somebody waiting
        // for output that was never going to come.
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "-P",
                        "fix the parser");

        assertThat(code).isEqualTo(69);
        assertThat(err.toString()).contains("a prompt needs an agent");
    }

    @Test
    void removesAContainerThatWasNeverCreated(@TempDir Path dir) throws IOException {

        // Nothing exists to hold, so the tidy-up runs as it always did.
        runner.failing("start", 125, "hook failed");
        runner.failing("{{.State.Status}}", 125, "no such container 0123456789abcdef");

        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--rm",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).isEqualTo(70);
        assertThat(err.toString()).contains("hook failed");
        assertThat(runner.lines()).anyMatch(line -> line.contains("rm --force"));
        assertThat(execCalls)
                .as("no shell is attached to a container that never started")
                .isEmpty();
    }

    @Test
    void holdsAFailedTaskInsteadOfRemovingIt(@TempDir Path dir) throws IOException {

        // --keep has to be decided before the run, and the run worth looking at is the one that
        // went wrong, which is known only afterwards. So a failure is held rather than swept up.
        // Built BEFORE the broad answers below: the fake takes the first key that matches, and
        // 'exec' would otherwise swallow the session check the fixture registers - reading a
        // container with no session as one somebody had detached from, so nothing would ever be
        // torn down.
        final PoreloContext prepared = context(dir, true);
        runner.answering("container inspect", "c0ffee\n");
        runner.failing("start", 125, "hook failed");

        final int code =
                execute(
                        prepared,
                        "task",
                        "start",
                        "--rm",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).isEqualTo(70);
        assertThat(runner.lines()).noneMatch(line -> line.contains("rm --force"));
        // The advice has to name commands the CLI still has. It named 'task resume' and 'task stop
        // --purge' - both removed at the lifecycle cut - so somebody following a failure report was
        // sent to two commands that refuse.
        assertThat(out.toString())
                .contains("kept")
                .contains("it failed, so nothing was removed")
                .contains("task attach")
                .contains("task remove")
                .doesNotContain("task resume")
                .doesNotContain("--purge");
        // Held, not abandoned: a task nobody is watching that still holds a firewall, a gate and a
        // credential proxy is not kept.
        assertThat(runner.lines()).anyMatch(line -> line.contains("podman stop"));
    }

    @Test
    void keepsTheContainerWhenAskedTo(@TempDir Path dir) throws IOException {

        runner.failing("start", 125, "hook failed");

        execute(context(dir, true), "task", "start", "-p", projectFile(dir, MINIMAL));

        assertThat(runner.lines()).noneMatch(line -> line.contains("rm --force"));
    }

    @Test
    void failsWithoutASubcommand(@TempDir Path dir) throws IOException {

        assertThat(execute(context(dir, true))).isEqualTo(2);
        assertThat(err.toString()).contains("Usage: porelo");
    }

    @Test
    void failsOnAProjectThisMachineDoesNotHave(@TempDir Path dir) throws IOException {

        // A name, not a path - so the answer is no longer "no file there" but "this machine has no
        // such project", which is the question a person actually asked. It names what there is,
        // because which projects a machine has is something only the machine can answer.
        projectFile(dir, MINIMAL);

        assertThat(execute(context(dir, true), "task", "start", "-p", "nowhere", "--dry-run"))
                .isEqualTo(2);
        assertThat(err.toString()).contains("no project 'nowhere'").contains("uc");
    }

    @Test
    void failsOnAnUnreadableProjectFile(@TempDir Path dir) throws IOException {

        final String name = projectFile(dir, "project:\n  name: uc\n");

        assertThat(execute(context(dir, true), "task", "start", "-p", name, "--dry-run"))
                .isEqualTo(2);
        assertThat(err.toString()).contains("'image' is required");
    }

    @Test
    void rejectsAnUnknownOption(@TempDir Path dir) throws IOException {

        assertThat(
                        execute(
                                context(dir, true),
                                "task",
                                "start",
                                "-p",
                                projectFile(dir, MINIMAL),
                                "--nope"))
                .as("an unknown option is wrong use, 64 as on every other command")
                .isEqualTo(64);
    }

    @Test
    void printsTheTwoLinesOtherRepositoriesReadFromIt(@TempDir Path dir) throws IOException {

        // These two lines are a contract, not decoration. The three agent repositories parse them
        // out of a start: all three take 'container' to know what to act on, and the third agent's
        // broker-check.sh takes 'sidecar' to find the state directory. Nothing guarded them, so a
        // tidy-up of this output would have gone out green here and turned six acceptance legs red
        // somewhere else. Asked for by name on the agent channel on 2026-09-11.
        execute(
                context(dir, true),
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL));

        assertThat(out.toString())
                .containsPattern("(?m)^container " + containerName() + "$")
                .containsPattern("(?m)^sidecar   \\S+sidecar\\.json$");
    }

    /**
     * Reserves the task's name for an attempt whose holder has ended: helpers written before the
     * start stand for ones its own reservation launched, never for another's leftovers.
     */
    private static void anEarlierAttemptOfTheTask(PoreloContext context) throws IOException {
        try (var earlier = new TaskReservations(context).start("uc", "shell", "porelo-uc_shell")) {
            assertThat(earlier.attempt()).isNotBlank();
        }
    }

    private String containerName() {
        // One container per project and task, with nothing unique appended. It used to carry the
        // launching process's pid, which is why a task could never be found again by its name.
        // A new task joins project and task with an underscore, which no project or task holds.
        return "porelo-uc_shell";
    }

    @Test
    void stopsTheHelpersWhenTheContainerNeverStarts(@TempDir Path dir) throws Exception {

        // A container that ran is reaped by the poststop hook. One that never started fires no
        // hook, and the vault proxy, gate and watcher launched before it then outlive the run:
        // measured on both test machines, where each failed run stranded three processes holding
        // their sockets, and the next run failed for a reason unrelated to what changed.
        final PoreloContext context = context(dir, true);
        runner.failing("start", 125, "OCI runtime error");
        anEarlierAttemptOfTheTask(context);

        final Path state = dir.resolve("run/porelo").resolve(containerName());
        Files.createDirectories(state);
        final Process helper = new ProcessBuilder("sleep", "120").start();
        // Id and start time, as a helper writes them: a bare id is refused, because by the time
        // anything reads a leftover file that number may belong to something else entirely.
        org.fuin.porelo.wire.HelperPid.record(state.resolve("vault.pid"), helper.toHandle());

        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL),
                "--detach");

        assertThat(helper.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
                .as("the helper must be stopped, not left holding its socket")
                .isTrue();
        assertThat(state.resolve("vault.pid")).doesNotExist();
    }

    @Test
    void leavesTheHelpersAloneWhileTheContainerRuns(@TempDir Path dir) throws Exception {

        // The mirror of the above: a running container owns its helpers, and reaping them here
        // would break every task that is working normally.
        final PoreloContext context = context(dir, true);
        runner.answering("container inspect", "4711");

        final Path state = dir.resolve("run/porelo").resolve(containerName());
        Files.createDirectories(state);
        Files.writeString(state.resolve("vault.pid"), "4711");

        execute(context, "task", "start", "-p", projectFile(dir, MINIMAL), "--detach");

        assertThat(state.resolve("vault.pid")).exists();
    }

    private org.fuin.porelo.runtime.ImageSettings recordedFor(
            final PoreloContext context, final String image) throws IOException {
        assertThat(context.paths().tasks().buildContext(image).resolve("Containerfile"))
                .as("what the start said: %s", err)
                .exists();
        final String line =
                Files.readAllLines(
                                context.paths()
                                        .tasks()
                                        .buildContext(image)
                                        .resolve("Containerfile"))
                        .stream()
                        .filter(each -> each.startsWith("LABEL org.fuin.porelo.settings="))
                        .findFirst()
                        .orElseThrow(
                                () -> new AssertionError("no record in what was built: " + err));
        return org.fuin.porelo.runtime.ImageSettings.parse(
                        line.substring(line.indexOf('"') + 1, line.length() - 1)
                                .replaceAll("\\\\(.)", "$1"))
                .orElseThrow();
    }

    @Test
    void theImageAStartBuildsRecordsItsSettings(@TempDir Path dir) throws IOException {
        // The route every task takes: a record only a prepare wrote would leave them all unknown.
        final PoreloContext context = context(dir, true);

        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL),
                "--no-gate");

        final var settings = recordedFor(context, "uc");
        assertThat(settings.baseImage()).isEqualTo("ubuntu:24.04");
        assertThat(settings.baseImageSource()).isEqualTo("project.yml");
        assertThat(settings.securityClass()).isEqualTo("guarded");
    }

    @Test
    void theImageAStartBuildsRecordsTheAgentItCarries(@TempDir Path dir) throws IOException {
        final char[] passphrase = "test-passphrase".toCharArray();
        final PoreloContext context = countingContext(dir).asking(shown -> passphrase.clone());
        Files.createDirectories(context.vault().path().getParent());
        ProviderRecords.write(context, java.util.Map.of(), passphrase.clone());
        context.openerAsking(false, new PrintWriter(new StringWriter()));

        execute(
                context,
                "task",
                "start",
                "-p",
                projectFile(dir, MINIMAL),
                "--agent",
                "preview",
                "--no-gate");

        assertThat(recordedFor(context, "uc").agent()).isEqualTo("preview");
    }

    @Test
    void removesTheContainerWhenTheShellExits(@TempDir Path dir) throws IOException {

        // The bug this exists for: attaching used to replace this process, so nothing was left to
        // remove the container. Every interactive task leaked one while printing the opposite.
        execute(context(dir, true), "task", "start", "--rm", "-p", projectFile(dir, MINIMAL));

        assertThat(runner.invocations())
                .anySatisfy(command -> assertThat(command.describe()).contains("rm"));
    }

    @Test
    void removesTheContainerWhenTheShellsLastCommandFailed(@TempDir Path dir) throws IOException {

        // A shell exits with its last command's status, which says nothing about the task. Reported
        // from a machine where a typo at the prompt - 'bash: /exit: No such file or directory' -
        // made leaving the session print "it failed, so nothing was removed" and keep the
        // container, its firewall and its resolver running.
        execExit = 127;
        // Without this the container does not exist as far as the fake runtime is concerned, the
        // keep branch is unreachable, and the test would pass however the verdict is computed.
        // It is read before the container goes: an answer nobody can read keeps the task.
        final PoreloContext prepared = context(dir, true);
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        runner.answering("git status --porcelain", "0 0\n");

        final int code =
                execute(
                        prepared,
                        "task",
                        "start",
                        "--rm",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(out.toString()).doesNotContain("it failed");
        assertThat(runner.lines()).anyMatch(line -> line.contains("rm --force"));
        // The code still reaches the caller, the way ssh reports a remote command's status.
        assertThat(code).isEqualTo(127);
    }

    @Test
    void doesNotDiscardWorkThatNeverReachedTheGate(@TempDir Path dir) throws IOException {

        // A workspace is in the container's own writable layer, so removing the container destroys
        // it. 'task stop --purge' refuses to do that and offers --rescue; walking out of a shell
        // did it without asking, which is the same destruction by a different route. idOf and pidOf
        // both run 'container inspect' and the fake takes the first match in insertion order, so
        // the more specific key goes first - otherwise the pid query answers 'c0ffee', parses as no
        // pid, and the work check never runs. Built BEFORE the broad answers below: the fake takes
        // the first key that matches, and 'exec' would otherwise swallow the session check the
        // fixture registers - reading a container with no session as one somebody had detached
        // from, so nothing would ever be torn down.
        final PoreloContext prepared = context(dir, true);
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        // What the container answers when asked: one changed file, two commits nobody pushed.
        runner.answering("exec", "1 2\n");

        execute(
                prepared,
                "task",
                "start",
                "--rm",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL));

        assertThat(runner.lines())
                .as("work that exists nowhere else must not be removed")
                .noneMatch(line -> line.contains("rm --force"));
        assertThat(out.toString())
                .contains("kept")
                .contains("never reached the gate")
                .contains("--rescue");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "--repository=uc",
                "--branch=porelo/reading",
                "--from=main",
                "--no-gate",
                "--upstream=https://forge.example/acme/shop.git"
            })
    void readingEveryRepositoryRefusesWhatNamesOne(String option, @TempDir Path dir)
            throws IOException {

        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--all-repositories",
                        option,
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("a usage error: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .contains("--all-repositories reads every repository of the project")
                .contains(option.split("=")[0]);
        assertThat(runner.lines())
                .as("refused before anything is made")
                .noneMatch(line -> line.contains(" create "));
    }

    @Test
    void aTaskThatReadsItsWholeProjectIsStoppedAndKeptAtItsEndWhateverItHolds(@TempDir Path dir)
            throws Exception {

        final PoreloContext prepared = context(dir, true);
        // The project's own repository, with a main for the reader to be given.
        final String project = projectFile(dir, MINIMAL);
        final Path upstream = Files.createDirectories(dir.resolve("upstream"));
        final java.util.Map<String, String> git =
                java.util.Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1");
        final var real = new org.fuin.porelo.core.process.ProcessCommandRunner();
        real.runOrFail(
                org.fuin.porelo.core.process.Command.of(
                                "git", "init", "-q", "-b", "main", upstream.toString())
                        .withEnvironment(git));
        Files.writeString(upstream.resolve("README.md"), "the project\n");
        real.runOrFail(
                org.fuin.porelo.core.process.Command.of(
                                "git",
                                "-C",
                                upstream.toString(),
                                "-c",
                                "user.name=T",
                                "-c",
                                "user.email=t@example.com",
                                "commit",
                                "-q",
                                "--allow-empty",
                                "-m",
                                "initial")
                        .withEnvironment(git));
        final Path mirror =
                GateSupport.mirror(
                        prepared,
                        ProjectReader.plain().read(dir.resolve("project.yml")),
                        ProjectReader.plain().read(dir.resolve("project.yml")).ownRepository());
        real.runOrFail(
                org.fuin.porelo.core.process.Command.of(
                                "git",
                                "clone",
                                "-q",
                                "--bare",
                                upstream.toString(),
                                mirror.toString())
                        .withEnvironment(git));
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        // What the census says of a workspace holding work: a task that only read holds none.
        runner.answering("exec", "1 2\n");

        execute(
                prepared,
                "task",
                "start",
                "--all-repositories",
                "--attach",
                "shell",
                "-p",
                project);

        assertThat(runner.lines())
                .as("its repositories are its workspace, read only: %s", err)
                .anyMatch(line -> line.contains(":/workspace:ro,Z"));
        assertThat(runner.lines())
                .as("stopped and kept at its end, since nobody asked for --rm: %s", out)
                .anyMatch(line -> line.contains("stop --time"))
                .noneMatch(line -> line.contains("rm --force"));
        assertThat(out.toString()).doesNotContain("never reached the gate");
        assertThat(out.toString())
                .as("told so when it is attached")
                .contains("The container is kept when you leave")
                .doesNotContain("Leaving the shell removes the container");
        final Path read = prepared.paths().tasks().repositories("any").getParent();
        assertThat(read).as("it was given what it read").exists();
        try (java.util.stream.Stream<Path> left = Files.list(read)) {
            assertThat(left.toList()).as("what it read stays until it is removed").isNotEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "--all-repositories",
                "--branch=porelo/reading",
                "--from=main",
                "--no-gate",
                "--upstream=https://forge.example/acme/shop.git"
            })
    void readingOneRepositoryRefusesWhatCannotGoWithIt(String option, @TempDir Path dir)
            throws IOException {

        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--read-only",
                        option,
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("a usage error: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .contains("--read-only works on one repository read only and with no gate")
                .contains(option.split("=")[0]);
        assertThat(runner.lines())
                .as("refused before anything is made")
                .noneMatch(line -> line.contains(" create "));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "--agent=stub",
                "--provider=stub",
                "--credential-type=token",
                "--prompt=do it",
                "--model=small",
                "--effort=low",
                "--subagents=1",
                "--max-turns=3",
                "--result=out.txt",
                "--token-hours=2",
                "--end-with-agent",
                "--right=push",
                "--credential=entry=https://forge.example",
                "--attach=agent"
            })
    void aStartWithoutAnAgentRefusesWhatOnlyAnAgentOrARightUses(String option, @TempDir Path dir)
            throws IOException {

        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--no-agent",
                        option,
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("a usage error: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .contains("--no-agent starts no agent and holds no right, so it takes no")
                .contains(option.split("=")[0]);
        assertThat(runner.lines())
                .as("refused before anything is made")
                .noneMatch(line -> line.contains(" create "));
    }

    @Test
    void aJsonAnswerIsOnlyForADetachedStart(@TempDir Path dir) throws IOException {
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--no-agent",
                        "--json",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("a usage error: %s", err).isEqualTo(64);
        assertThat(err.toString()).contains("--json answers a detached start only");
    }

    @Test
    void aDetachedJsonAnswerNamesTheContainerThatAttachAndStopTake(@TempDir Path dir)
            throws IOException {
        final int code =
                execute(
                        countingContext(dir),
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--no-gate",
                        "--no-agent",
                        "--detach",
                        "--json");

        assertThat(code).as("started: %s", err).isZero();
        assertThat(out.toString().strip())
                .as("standard output holds the one answer alone")
                .startsWith("{\"task\":\"porelo-")
                .doesNotContain("\n")
                .contains("\"mode\":\"SHELL\"", "\"noAgent\":true");
    }

    /** The one JSON object a start answered on standard output, failing when there is more. */
    private java.util.Map<?, ?> jsonAnswer() {
        final String answered = out.toString();
        assertThat(answered.lines().toList())
                .as("one line alone on standard output; error: %s", err)
                .hasSize(1);
        return (java.util.Map<?, ?>)
                org.fuin.porelo.contracts.base.Json.parseExact(answered.strip());
    }

    /** Checks a refusal object: its name, its exit code and its first line without the prefix. */
    private void refusalAnswered(
            final StartRefusal reason, final int code, final int exit, final String firstLine) {
        assertThat(code).as("the exit code without --json: %s", err).isEqualTo(exit);
        final java.util.Map<?, ?> answer = jsonAnswer();
        assertThat(answer.get("refused")).as("refused").isEqualTo(reason.name());
        assertThat(answer.get("exit")).as("exit").isEqualTo((long) exit);
        assertThat(answer.get("detail")).as("detail").isInstanceOf(List.class);
        final List<?> detail = (List<?>) answer.get("detail");
        assertThat(detail).as("detail").isNotEmpty();
        assertThat(String.valueOf(detail.getFirst()))
                .as("detail, without the prefix")
                .startsWith(firstLine);
        assertThat(err.toString())
                .as("the person still reads the refusal")
                .contains("porelo: " + firstLine);
    }

    @Test
    void aDetachedJsonAnswerNamesTheSidecarFileThePrintedLineNames(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = countingContext(dir);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--no-gate",
                        "--no-agent",
                        "--detach",
                        "--json");

        assertThat(code).as("started: %s", err).isZero();
        final java.util.Map<?, ?> answer = jsonAnswer();
        final String container = String.valueOf(answer.get("task"));
        final String sidecar =
                context.paths()
                        .tasks()
                        .containerState(container)
                        .resolve("sidecar.json")
                        .toString();
        assertThat(answer.get("sidecar")).as("sidecar").isEqualTo(sidecar);
        assertThat(err.toString())
                .as("the printed line, on standard error under --json, names the same")
                .contains("sidecar   " + sidecar);
    }

    @Test
    void aRefusedDetachedStartUnderJsonAnswersOneRefusalObjectAlone(@TempDir Path dir)
            throws IOException {
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--no-agent",
                        "--agent=stub",
                        "--detach",
                        "--json",
                        "-p",
                        projectFile(dir, MINIMAL));

        refusalAnswered(StartRefusal.WRONG_USE, code, 64, "--no-agent starts no agent");
        assertThat(jsonAnswer().containsKey("provider"))
                .as("provider only for AGENT_REFUSED")
                .isFalse();
    }

    @Test
    void theOptionsCheckRefusesUnderJsonWithTheSameObject(@TempDir Path dir) throws IOException {
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--no-agent",
                        "--json",
                        "-p",
                        projectFile(dir, MINIMAL));

        refusalAnswered(
                StartRefusal.WRONG_USE,
                code,
                64,
                "--json answers a detached start only; add --detach");
    }

    @ParameterizedTest
    @ValueSource(strings = {"--restarted", "--dry-run"})
    void jsonIsRefusedWithAStartThatMakesNoTask(String option, @TempDir Path dir)
            throws IOException {
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--no-agent",
                        "--detach",
                        "--json",
                        option);

        refusalAnswered(
                StartRefusal.WRONG_USE, code, 64, "--json answers the start of one task, which");
    }

    @Test
    void aModelTheLaunchRefusesIsAnsweredAsAgentRefusedWithoutAProvider(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = modelContext(dir, true);

        final int code =
                echoingStart(context, dir, MINIMAL, "--model=two words", "--detach", "--json");

        assertThat(code).as("refused: %s", err).isEqualTo(2);
        final java.util.Map<?, ?> answer = jsonAnswer();
        assertThat(answer.get("refused")).as("refused").isEqualTo("AGENT_REFUSED");
        assertThat(answer.get("exit")).as("exit").isEqualTo(2L);
        assertThat((List<?>) answer.get("detail")).as("detail").isNotEmpty();
        assertThat(answer.containsKey("provider")).as("no provider named").isFalse();
    }

    @Test
    void aProviderTheAgentRefusesIsAnsweredNamingIt(@TempDir Path dir) throws IOException {
        final PoreloContext context = modelContext(dir, true);
        final Path definition = context.paths().xdg().data().resolve("adapters/preview.yaml");
        Files.writeString(
                definition,
                Files.readString(definition)
                        .replace("dialect: preview", "dialect: native\n  knows: [preview]"));
        Files.writeString(
                context.paths().xdg().data().resolve("providers/elsewhere.yaml"),
                """
                name: elsewhere
                upstream: https://provider.example.org
                dialects: { preview: "" }
                """);

        final int code =
                echoingStart(
                        context, dir, MINIMAL, "--provider", "elsewhere", "--detach", "--json");

        assertThat(code).as("refused: %s", err).isEqualTo(2);
        final java.util.Map<?, ?> answer = jsonAnswer();
        assertThat(answer.get("refused")).as("refused").isEqualTo("AGENT_REFUSED");
        assertThat(answer.get("exit")).as("exit").isEqualTo(2L);
        assertThat(answer.get("provider")).as("provider").isEqualTo("elsewhere");
    }

    @Test
    void anOrganizationsRefusalToTakeTheProjectIsAnsweredWithItsOwnCode(@TempDir Path dir)
            throws IOException {
        startSet =
                start ->
                        start.starting =
                                context ->
                                        new TaskStarting(
                                                new TaskStarting.Parts() {
                                                    @Override
                                                    public void take(final String project)
                                                            throws ProjectTaking.Refused {
                                                        throw new ProjectTaking.Refused(
                                                                78,
                                                                "no-conversation",
                                                                "uc is not started: no conversation");
                                                    }

                                                    @Override
                                                    public String unknownHost(
                                                            final Path projectFile,
                                                            final String repository,
                                                            final String upstream) {
                                                        return null;
                                                    }

                                                    @Override
                                                    public String undeclared(
                                                            final Path projectFile,
                                                            final java.util.Map<String, String>
                                                                    credentials) {
                                                        return null;
                                                    }
                                                });

        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--no-agent",
                        "--detach",
                        "--json",
                        "-p",
                        projectFile(dir, MINIMAL));

        refusalAnswered(
                StartRefusal.ORGANIZATION_REFUSED,
                code,
                78,
                "no-conversation: uc is not started: no conversation");
    }

    @Test
    void aCheckoutTaskNobodyChoseIsAnsweredUnderJson(@TempDir Path dir) throws IOException {
        firstStartOrigin = null;
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        firstStartAt(context(dir, true), checkout, true, "y", "--attach", "shell", "--detach");
        out.getBuffer().setLength(0);
        err.getBuffer().setLength(0);
        runner.answering("ps", SHOP_TASK);

        final int code =
                firstStartAt(
                        context(dir, true),
                        checkout,
                        false,
                        "y",
                        "--attach",
                        "shell",
                        "--detach",
                        "--json");

        refusalAnswered(
                StartRefusal.TASK_NOT_CHOSEN,
                code,
                75,
                "nothing started: this checkout has a task already");
        assertThat(String.valueOf(jsonAnswer().get("detail")))
                .as("detail names the way in")
                .contains("  porelo task start shop");
    }

    /** A start on a host under --json, with an agent named, as the person's own machine has. */
    private int onAHostAnswering(Path dir, String... args) throws IOException {
        final PoreloContext context =
                context(
                        dir,
                        false,
                        name ->
                                "SSH_AUTH_SOCK".equals(name)
                                        ? dir.resolve("agent.sock").toString()
                                        : null);
        final CommandLine cmd = PoreloCli.commandLine(context);
        startSet.accept(
                (TaskRunCommand)
                        cmd.getSubcommands()
                                .get("task")
                                .getSubcommands()
                                .get("start")
                                .getCommand());
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        final List<String> all = new ArrayList<>(List.of("task", "start"));
        all.addAll(List.of(args));
        return cmd.execute(all.toArray(new String[0]));
    }

    @Test
    void aHostStartRefusedHereIsAnsweredUnderJson(@TempDir Path dir) throws IOException {
        final int code =
                onAHostAnswering(
                        dir,
                        "fix",
                        "-p",
                        "uc",
                        "--host=a@h",
                        "--set",
                        "TOKEN",
                        "--detach",
                        "--json");

        refusalAnswered(StartRefusal.WRONG_USE, code, 64, "--host takes --set NAME=VALUE only");
        assertThat(runner.lines()).as("nothing ran").isEmpty();
    }

    @Test
    void aHostStartWithoutAnAgentIsAnsweredUnderJson(@TempDir Path dir) throws IOException {
        final CommandLine cmd = PoreloCli.commandLine(context(dir, false));
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        final int code =
                cmd.execute("task", "start", "fix", "-p", "uc", "--host=a@h", "--detach", "--json");

        refusalAnswered(
                StartRefusal.WRONG_USE,
                code,
                64,
                "--host certifies the task's key with your agent");
    }

    @Test
    void aHostTheOrganizationRefusesIsAnsweredWithItsCode(@TempDir Path dir) throws IOException {
        startSet =
                start ->
                        start.organization =
                                context -> {
                                    throw new OrganizationHostPin.Refused(
                                            65, "your organization lists more than one host");
                                };

        final int code =
                onAHostAnswering(dir, "fix", "-p", "uc", "--host=a@h", "--detach", "--json");

        refusalAnswered(
                StartRefusal.ORGANIZATION_REFUSED,
                code,
                65,
                "your organization lists more than one host");
    }

    @Test
    void anOrganizationThatCannotBeReadForAHostIsAnsweredUnderJson(@TempDir Path dir)
            throws IOException {
        startSet =
                start ->
                        start.organization =
                                context -> {
                                    throw new IOException("unreadable");
                                };

        final int code =
                onAHostAnswering(dir, "fix", "-p", "uc", "--host=a@h", "--detach", "--json");

        refusalAnswered(
                StartRefusal.ORGANIZATION_REFUSED, code, 69, "your organization could not be read");
    }

    /** The start command of a command line parsed with the arguments given. */
    private TaskRunCommand parsedStart(Path dir, String... args) throws IOException {
        final CommandLine cmd = PoreloCli.commandLine(context(dir, true));
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        final List<String> all = new ArrayList<>(List.of("task", "start"));
        all.addAll(List.of(args));
        cmd.parseArgs(all.toArray(new String[0]));
        return (TaskRunCommand)
                cmd.getSubcommands().get("task").getSubcommands().get("start").getCommand();
    }

    @Test
    void aTryUnderJsonIsNeverAnsweredWithTheRefusalOfAnEarlierTry(@TempDir Path dir)
            throws IOException {
        final TaskRunCommand start = parsedStart(dir, "--detach", "--json");

        start.oneTry(
                () -> {
                    start.lastRefusal = StartRefusal.NAME_TAKEN;
                    return TaskLaunch.RETRY;
                });
        final int code = start.oneTry(() -> StartRefusal.START_FAILED.exitCode());

        assertThat(code).isEqualTo(70);
        assertThat(jsonAnswer().get("refused"))
                .as("refused, by this try alone")
                .isEqualTo("START_FAILED");
    }

    @Test
    void aRunThatEndedBadlyUnderJsonNamesTheTaskThatStands(@TempDir Path dir) throws IOException {
        final TaskRunCommand start = parsedStart(dir, "--detach", "--json");

        final int code =
                start.ranUnderJson("porelo-uc_fix", StartRefusal.COMMAND_FAILED.exitCode());

        assertThat(code).isEqualTo(70);
        final java.util.Map<?, ?> answer = jsonAnswer();
        assertThat(answer.get("refused")).as("refused").isEqualTo("COMMAND_FAILED");
        assertThat(answer.get("task")).as("task").isEqualTo("porelo-uc_fix");
    }

    @Test
    void theHiddenCertifyStdinOptionSaysItsRequestsShareStandardOutputUnderJson(@TempDir Path dir)
            throws IOException {
        final String said =
                String.join(
                        " ",
                        PoreloCli.commandLine(context(dir, true))
                                .getSubcommands()
                                .get("task")
                                .getSubcommands()
                                .get("start")
                                .getCommandSpec()
                                .findOption("--certify-stdin")
                                .description());

        assertThat(said).contains("--json").contains("standard output");
    }

    @Test
    void aCertifyStdinStartUnderJsonPutsItsRequestAheadOfItsAnswerOnStandardOutput(
            @TempDir Path dir) throws Exception {
        final PoreloContext context = recordedHost(context(dir, true));
        final Path person = dir.resolve("person");
        assertThat(
                        new ProcessBuilder(
                                        "ssh-keygen",
                                        "-q",
                                        "-t",
                                        "ed25519",
                                        "-N",
                                        "",
                                        "-f",
                                        person.toString())
                                .start()
                                .waitFor())
                .isZero();
        final String[] key = Files.readString(dir.resolve("person.pub")).strip().split(" ");
        org.fuin.porelo.app.PlacedFixture.place(
                context,
                "uc",
                MINIMAL,
                org.fuin.porelo.app.PlacedFixture.key("alice", key[0] + " " + key[1]));
        final String project = "uc";
        final java.io.InputStream standardInput = System.in;
        // The person's machine answers with no certificate: the start is refused after it asked.
        System.setIn(
                new java.io.ByteArrayInputStream(
                        "\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        final int code;
        try {
            code =
                    execute(
                            context,
                            "task",
                            "start",
                            "shell",
                            "-p",
                            project,
                            "--attach",
                            "shell",
                            "--certify-stdin",
                            "--detach",
                            "--json");
        } finally {
            System.setIn(standardInput);
        }

        final List<String> lines = out.toString().lines().toList();
        assertThat(lines)
                .as("the request, then the one answer: exit %d, error %s", code, err)
                .hasSize(2);
        assertThat(lines.getFirst())
                .as("the request RemoteStart reads")
                .startsWith("{\"certify\":");
        assertThat(lines.getLast()).as("the answer").startsWith("{\"refused\":");
        assertThat(code).isNotZero();
    }

    @Test
    void aPushPinnedToAnAbbreviatedCommitIsRefused(@TempDir Path dir) throws IOException {
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "--no-agent",
                        "--place",
                        "push:other@abc1234",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("a usage error: %s", err).isEqualTo(64);
        assertThat(err.toString()).contains("names the commit whole");
        assertThat(runner.lines()).noneMatch(line -> line.contains(" create "));
    }

    /** A project with a second repository, whose main a read-only task on it is given. */
    private static final String WITH_BACKEND = MINIMAL + "repositories:\n  backend:\n";

    /** Gives the repository {@code backend} a mirror whose main holds one file. */
    private static void backendMain(PoreloContext context, Path dir) throws IOException {
        final Path upstream = Files.createDirectories(dir.resolve("backend-upstream"));
        git(upstream, "init", "-q", "-b", "main");
        Files.writeString(upstream.resolve("Backend.java"), "class Backend {}\n");
        git(upstream, "add", "Backend.java");
        git(upstream, "commit", "-q", "-m", "initial");
        final var project = ProjectReader.plain().read(dir.resolve("project.yml"));
        final Path mirror =
                GateSupport.mirror(context, project, GateSupport.repository(project, "backend"));
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", upstream.toString(), mirror.toString());
    }

    @Test
    void aReadOnlyStartOnAnotherRepositoryReadsItsMainAloneWithNoGate(@TempDir Path dir)
            throws Exception {

        final PoreloContext context = context(dir, true);
        final String project = projectFile(dir, WITH_BACKEND);
        backendMain(context, dir);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        runner.answering("exec", "1 2\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "analysis",
                        "--read-only",
                        "--repository",
                        "backend",
                        "--attach",
                        "shell",
                        "-p",
                        project);

        final String container = "porelo-uc_analysis";
        assertThat(code).as("said: %s / %s", err, out).isZero();
        final Path read = context.paths().tasks().readOnly(container);
        assertThat(runner.lines())
                .as("its one repository is its workspace, read only: %s", err)
                .anyMatch(line -> line.contains(read + ":/workspace:ro,Z"))
                .anyMatch(line -> line.contains("porelo.repository=backend"));
        try (java.util.stream.Stream<Path> left = Files.list(read)) {
            assertThat(left.map(each -> each.getFileName().toString()).toList())
                    .as("that repository alone")
                    .containsExactly("backend");
        }
        assertThat(out.toString())
                .as("its main, which GitGate.readMain writes without .git")
                .contains("read      backend at ")
                .doesNotContain("read      uc ");
        assertThat(context.paths().tasks().repositories(container))
                .as("not a task that reads the whole project")
                .doesNotExist();
        assertThat(String.join("\n", runner.lines()))
                .as("no gate and no push target")
                .doesNotContain("PORELO_TASK_REF")
                .doesNotContain("refs/porelo/incoming");
        final Path state = context.paths().tasks().containerState(container);
        assertThat(state.resolve(TaskHelpers.FILE)).exists();
        assertThat(TaskLaunch.recordedGate(TaskHelpers.readFrom(state)).gated()).isFalse();
        assertThat(state.resolve("gate.pid")).doesNotExist();
        assertThat(out.toString()).doesNotContain("branch         ");
    }

    @Test
    void aTaskMadeReadOnlyIsNotBroughtBackToReadThemAll(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        Files.createDirectories(context.paths().tasks().readOnly("porelo-uc-shell").resolve("uc"));
        existing(STOPPED_SHELL);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "--all-repositories",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("a usage error: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .contains("porelo-uc-shell was made to read one repository and stays so");
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman start") || line.contains("podman create"));
    }

    @Test
    void aTaskOnOneRepositoryWithItsGateIsNotBroughtBackReadOnly(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        existing(STOPPED_SHELL);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "--read-only",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("a usage error: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .contains("porelo-uc-shell was made to work on one repository and stays so")
                .contains("--read-only");
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman start") || line.contains("podman create"));
    }

    private int startGiving(final Path dir, final String... more) throws Exception {
        final PoreloContext context = context(dir, true);
        final String project = projectFile(dir, WITH_BACKEND);
        backendMain(context, dir);
        final Path file = Files.writeString(dir.resolve("note.md"), "echo marker\n");
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        runner.answering("exec", "1 2\n");
        final java.util.List<String> all =
                new java.util.ArrayList<>(
                        java.util.List.of(
                                "task",
                                "start",
                                "analysis",
                                "--read-only",
                                "--repository",
                                "backend",
                                "--given",
                                "note.md=" + file,
                                "--attach",
                                "shell",
                                "-p",
                                project));
        all.addAll(java.util.List.of(more));
        return execute(context, all.toArray(new String[0]));
    }

    @Test
    void aGivenFileTheFilterWithholdsStopsTheStartNamingTheFileAlone(@TempDir Path dir)
            throws Exception {
        givenFilter = (peer, text) -> java.util.Optional.of("rule");

        final int code = startGiving(dir);

        assertThat(saidBy(dir, code))
                .isEqualTo(
                        """
                exit 65
                err:
                porelo: --given: note.md was withheld by the message filter
                porelo: nothing was created
                out:
                step      Reading the project and its source
                failed    Reading the project and its source: porelo: --given: note.md was withheld by the message filter
                """);
        assertThat(runner.lines()).noneMatch(line -> line.contains(" create "));
    }

    @Test
    void aGivenFileTheFilterCannotJudgeStopsTheStartAsUnscreened(@TempDir Path dir)
            throws Exception {
        givenFilter =
                (peer, text) -> {
                    throw new IOException("no filter");
                };

        final int code = startGiving(dir);

        assertThat(saidBy(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: --given: note.md could not be screened: the message filter could not judge it or could not be reached
                porelo: nothing was created
                out:
                step      Reading the project and its source
                failed    Reading the project and its source: porelo: --given: note.md could not be screened: the message filter could not judge it or could not be reached
                """);
        assertThat(runner.lines()).noneMatch(line -> line.contains(" create "));
    }

    @Test
    void noScreenGivenGivesTheFileWithoutAskingTheFilter(@TempDir Path dir) throws Exception {
        givenFilter =
                (peer, text) -> {
                    throw new AssertionError("asked");
                };

        final int code = startGiving(dir, "--no-screen-given");

        assertThat(code).as("said: %s / %s", err, out).isZero();
        assertThat(refusedWith).isEmpty();
    }

    @Test
    void givenFilesAreMountedReadOnlyWhereTheTaskReadsThem(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir, true);
        final String project = projectFile(dir, WITH_BACKEND);
        backendMain(context, dir);
        final Path item = Files.writeString(dir.resolve("item.md"), "# The item as planned now\n");
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        runner.answering("exec", "1 2\n");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "analysis",
                        "--read-only",
                        "--repository",
                        "backend",
                        "--given",
                        "the-item.md=" + item,
                        "--result",
                        "analysis.json",
                        "--attach",
                        "shell",
                        "-p",
                        project);

        final String container = "porelo-uc_analysis";
        assertThat(code).as("said: %s / %s", err, out).isZero();
        final TaskGiven given = new TaskGiven(context.paths());
        assertThat(runner.lines())
                .as("mounted read only: %s", err)
                .anyMatch(line -> line.contains(given.files(container) + ":/run/porelo/given:ro"));
        assertThat(given.files(container).resolve("the-item.md"))
                .hasContent("# The item as planned now");
        assertThat(new TaskGuide(context.paths(), container).file())
                .content()
                .contains("`/run/porelo/given/the-item.md`")
                .contains("Your whole work is `analysis.json`");
    }

    @Test
    void givenFilesThatLeaveNoRoomForStartAreRefusedWithUsageCode(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        final java.util.List<String> arguments = new java.util.ArrayList<>();
        arguments.addAll(java.util.List.of("task", "start", "analysis", "--read-only"));
        for (int i = 0; i < 4; i++) {
            final String name = "f" + i + ".md";
            final Path file = Files.writeString(dir.resolve(name), "x".repeat(TaskGiven.MOST - 16));
            arguments.addAll(java.util.List.of("--given", name + "=" + file));
        }
        arguments.addAll(java.util.List.of("--attach", "shell", "-p", projectFile(dir, MINIMAL)));

        final int code = execute(context, arguments.toArray(String[]::new));

        assertThat(code).as("refused before launch: %s", err).isEqualTo(64);
        assertThat(err.toString()).contains("--given", "4 MiB", "rest of the start");
        assertThat(runner.lines()).noneMatch(line -> line.contains(" create "));
        assertThat(context.paths().tasks().given("porelo-uc_analysis")).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {"../the-item.md", "the-item.md"})
    void aGivenFileStartRefusesMakesNothing(String name, @TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir, true);
        // Valid text under a bad name, or a valid name over text that is no UTF-8.
        final Path file = dir.resolve("item.md");
        if (name.startsWith("..")) {
            Files.writeString(file, "text\n");
        } else {
            Files.write(file, new byte[] {'a', (byte) 0xC3, (byte) 0x28, '\n'});
        }

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--read-only",
                        "--given",
                        name + "=" + file,
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("a usage error: %s", err).isEqualTo(64);
        assertThat(err.toString()).contains("--given");
        assertThat(context.paths().tasks().containerState("porelo-uc-shell")).doesNotExist();
        assertThat(context.paths().tasks().given("porelo-uc-shell")).doesNotExist();
        assertThat(runner.lines()).noneMatch(line -> line.contains(" create "));
    }

    @Test
    void aStartOnAHostTakesNoGivenFile(@TempDir Path dir) throws Exception {
        final Path file = Files.writeString(dir.resolve("item.md"), "text\n");

        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "fix",
                        "--host",
                        "alice@build.example",
                        "--project",
                        "uc",
                        "--given",
                        "the-item.md=" + file);

        assertThat(code).as("a usage error: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .contains("--host does not take --given")
                .contains("never as arguments");
    }

    /** Gives the project's own repository a mirror whose main a reading task is given. */
    private static void ownMain(PoreloContext context, Path dir) throws IOException {
        final Path upstream = Files.createDirectories(dir.resolve("upstream"));
        git(upstream, "init", "-q", "-b", "main");
        Files.writeString(upstream.resolve("README.md"), "the project\n");
        git(upstream, "add", "README.md");
        git(
                upstream,
                "-c",
                "user.name=T",
                "-c",
                "user.email=t@example.com",
                "commit",
                "-q",
                "-m",
                "initial");
        final var project = ProjectReader.plain().read(dir.resolve("project.yml"));
        final Path mirror = GateSupport.mirror(context, project, project.ownRepository());
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", upstream.toString(), mirror.toString());
    }

    /** Starts at a terminal or not, naming no repository, as a person brings a task back. */
    private int startNamingNoRepository(PoreloContext context, boolean terminal, String... args) {
        recordedTasks(context);
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        ((TaskRunCommand)
                                cmd.getSubcommands()
                                        .get("task")
                                        .getSubcommands()
                                        .get("start")
                                        .getCommand())
                        .terminal =
                () -> terminal;
        final List<String> all = new ArrayList<>(List.of("task", "start", "shell"));
        all.addAll(List.of(args));
        return cmd.execute(all.toArray(new String[0]));
    }

    private static final String STOPPED_SHELL =
            RUNNING_SHELL.replace("Up 4 minutes", "Exited (0) 4 minutes ago");

    @Test
    void aTaskOnOneRepositoryIsNotBroughtBackToReadThemAll(@TempDir Path dir) throws IOException {
        // Brought back, it would read with its gate, its token and its certificate still in it.
        final PoreloContext context = context(dir, true);
        existing(STOPPED_SHELL);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "--all-repositories",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("a usage error: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .contains("porelo-uc-shell was made to work on one repository and stays so");
        assertThat(runner.lines())
                .as("nothing is brought back or made")
                .noneMatch(line -> line.contains("podman start") || line.contains("podman create"));
    }

    @Test
    void aTaskThatReadsItsProjectIsNotBroughtBackForOneRepository(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        Files.createDirectories(
                context.paths().tasks().repositories("porelo-uc-shell").resolve("uc"));
        existing(STOPPED_SHELL);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "--repository",
                        "uc",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("a usage error: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .contains("porelo-uc-shell was made to read every repository and stays so")
                .contains("without --repository");
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman start") || line.contains("podman create"));
    }

    @Test
    void aRunningTaskThatReadsItsProjectIsNotGoneIntoWithTheOptionThatMadeIt(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        Files.createDirectories(
                context.paths().tasks().repositories("porelo-uc-shell").resolve("uc"));
        existing(RUNNING_SHELL);

        assertThat(
                        startNamingNoRepository(
                                context,
                                true,
                                "--all-repositories",
                                "-p",
                                projectFile(dir, MINIMAL)))
                .as("said: %s", err)
                .isEqualTo(64);
        assertThat(err.toString())
                .contains(
                        "porelo-uc-shell is already running; --all-repositories takes effect only");
        assertThat(execCalls).as("nothing gone into").isEmpty();
    }

    @Test
    void aTaskThatReadsItsProjectGoneIntoAgainIsStoppedAndKeptWhenThePersonLeaves(@TempDir Path dir)
            throws IOException {
        // Left running after its second session ended, it held a whole project's trees until
        // somebody removed it by hand; removed instead, a discussion's idea went with it.
        final PoreloContext context = context(dir, true);
        Files.createDirectories(
                context.paths().tasks().repositories("porelo-uc-shell").resolve("uc"));
        existing(RUNNING_SHELL);
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");

        final int code = startNamingNoRepository(context, true, "-p", projectFile(dir, MINIMAL));

        assertThat(code).as("said: %s / %s", err, out).isZero();
        assertThat(execCalls).as("gone into").hasSize(1);
        assertThat(runner.lines())
                .as("stopped once its session ended: %s", err)
                .anyMatch(line -> line.contains("stop --time"))
                .noneMatch(line -> line.contains("rm --force"));
        assertThat(out.toString()).contains("kept      porelo-uc-shell");
        assertThat(context.paths().tasks().repositories("porelo-uc-shell"))
                .as("what it read stays with it until it is removed")
                .exists();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 3})
    void aTaskThatReadsItsProjectIsStoppedAndKeptAtTheEndOfItsPromptRunHoweverItEnded(
            int exit, @TempDir Path dir) throws IOException {
        // Removed at its end, its Result went with it, and a discussion's idea never reached the
        // service; left running, it held its trees with nobody watching.
        final PoreloContext context = modelContext(dir, false);
        final String project = projectFile(dir, MINIMAL);
        ownMain(context, dir);
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\nexit " + exit + "\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final int code;
        try {
            code =
                    execute(
                            context,
                            "task",
                            "start",
                            "--all-repositories",
                            "--agent",
                            "preview",
                            "--prompt",
                            "read it",
                            "-p",
                            project);
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }

        assertThat(code).as("the run's own verdict: %s", err).isEqualTo(exit == 0 ? 0 : 70);
        assertThat(runner.lines())
                .as("stopped and kept at the end of its run: %s", out)
                .anyMatch(line -> line.contains("stop --time"))
                .noneMatch(line -> line.contains("rm --force"));
        final Path read = context.paths().tasks().repositories("any").getParent();
        try (java.util.stream.Stream<Path> left = Files.list(read)) {
            assertThat(left.toList()).as("what it read stays until it is removed").isNotEmpty();
        }
    }

    @Test
    void aTaskThatReadsItsProjectStartedWithRmIsRemovedAtTheEndOfItsPromptRun(@TempDir Path dir)
            throws IOException {
        // As any task started with --rm: nothing of it stays.
        final PoreloContext context = modelContext(dir, false);
        final String project = projectFile(dir, MINIMAL);
        ownMain(context, dir);
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\nexit 0\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final int code;
        try {
            code =
                    execute(
                            context,
                            "task",
                            "start",
                            "--all-repositories",
                            "--rm",
                            "--agent",
                            "preview",
                            "--prompt",
                            "read it",
                            "-p",
                            project);
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }

        assertThat(code).as("the run's own verdict: %s", err).isZero();
        assertThat(runner.lines())
                .as("removed at the end of its run: %s", out)
                .anyMatch(line -> line.contains("rm --force"));
        final Path read = context.paths().tasks().repositories("any").getParent();
        try (java.util.stream.Stream<Path> left = Files.list(read)) {
            assertThat(left.toList()).as("what it read goes with it").isEmpty();
        }
    }

    @Test
    void anAgentsFileForTheWorkspaceIsNotWrittenIntoWhatATaskReads(@TempDir Path dir)
            throws IOException {
        // Copied into a workspace mounted read only, it failed, and an attended agent's start
        // with it.
        final PoreloContext context = countingContext(dir);
        Files.writeString(context.paths().xdg().data().resolve("adapters/preview.yaml.places"), "");
        final String project = projectFile(dir, MINIMAL);
        ownMain(context, dir);
        final Path said = dir.resolve("podman.said");
        final Path podman = dir.resolve("logging-podman");
        Files.writeString(
                podman,
                "#!/bin/sh\nprintf '%s\\n' \"$*\" >> " + shellArgument(said.toString()) + "\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final Path helpers = dir.resolve("helpers-porelo");
        Files.writeString(
                helpers,
                "#!/bin/sh\n"
                        + org.fuin.porelo.app.testsupport.NetworkServicesStandIn.serves()
                        + "exit 0\n");
        Files.setPosixFilePermissions(
                helpers, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        final int started;
        try {
            started =
                    execute(
                            context,
                            "task",
                            "start",
                            "--all-repositories",
                            "--attach",
                            "agent",
                            "-p",
                            project,
                            "--agent",
                            "preview");
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
        }

        assertThat(started).as("started: %s", err).isZero();
        assertThat(out.toString())
                .as("said once")
                .containsOnlyOnce("skipped   1 file(s) the agent wants in /workspace");
        final List<String> lines = Files.exists(said) ? Files.readAllLines(said) : List.of();
        assertThat(indexOf(lines, "tee " + TaskWorkspace.MOUNT + "/.preview/settings.json"))
                .as("nothing is written into what it reads: %s", lines)
                .isNegative();
        assertThat(indexOf(lines, "tee /home/agent/.preview.json"))
                .as("the agent's own file still is: %s", lines)
                .isNotNegative();
    }

    @Test
    void aStartThatReadsItsProjectIsCheckedForItsOwnRepositorysSettingsAsItsStartIs(
            @TempDir Path dir) throws Exception {
        // Asked with no repository, the check skipped what the start then refused.
        final String file =
                unallowedRepositoryImage(
                        dir, "image:\n  from: ubuntu:24.04\n  run: RUN echo upstream-line\n");
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");
        final Path projectFile = ProjectSource.resolve(context, file).file();

        final StartCheck.Result asked =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile(projectFile)
                                .taskName("all")
                                .agentName("preview")
                                .providerName(null)
                                .credentialType(null)
                                .allRepositories(true)
                                .build());

        assertThat(asked.outcome())
                .as("CanStart refuses it as Start does: %s", asked.detail())
                .isEqualTo(StartCheck.Outcome.SETTINGS_NOT_ALLOWED);
        assertThat(asked.settingsToAllow())
                .extracting(each -> each.get("key") + " = " + each.get("value"))
                .contains("image.run[1] = RUN echo upstream-line");
    }

    @Test
    void anAttachedEndingNamesASurvivorAndFails(@TempDir Path dir) throws IOException {

        final PoreloContext prepared = context(dir, true).recognizingTasks();
        runner.answering("{{.State.Status}}", "running");
        runner.failing("podman stop", 125, "runtime refused");
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        // What the container answers when asked: one changed file, two commits nobody pushed.
        runner.answering("exec", "1 2\n");

        final int exit =
                execute(
                        prepared,
                        "task",
                        "start",
                        "--rm",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(exit).as("an attached ending fails when its container survives").isEqualTo(70);
        assertThat(err.toString())
                .as("the attached caller names the survivor")
                .contains("porelo: still running: container ");
    }

    @Test
    void anAttachedEndingWithAFailedIdentityLookupVerifiesTheRecordedId(@TempDir Path dir)
            throws IOException {
        final PoreloContext prepared = context(dir, true).recognizingTasks();
        runner.failing("{{.Id}}", 125, "inspect failed");
        runner.answering("{{.State.Status}}", "running");
        runner.failing("podman stop", 125, "runtime refused");
        runner.failing("podman rm", 125, "runtime refused");
        final int exit =
                execute(
                        prepared,
                        "task",
                        "start",
                        "--rm",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));
        assertThat(exit)
                .as("a failed lookup cannot turn a surviving container into success")
                .isEqualTo(70);
        assertThat(err.toString())
                .as("cleanup names the unconfirmed recorded identity")
                .contains("porelo: still running: container ");
        assertThat(runner.lines())
                .as("cleanup verifies the identity recorded at creation")
                .contains("podman container inspect --format {{.State.Status}} 0123456789abcdef");
    }

    @Test
    void anAttachedEndingFailsWhenCleanupThrows(@TempDir Path dir) throws IOException {
        final PoreloContext prepared = context(dir, true).recognizingTasks();
        final PoreloContext session =
                new PoreloContext(
                                prepared.runner(),
                                prepared.paths(),
                                arguments -> {
                                    runner.failing("podman ps", 125, "inventory unavailable");
                                    return 0;
                                },
                                prepared.environment())
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of)
                        .recognizingTasks();
        // podman names no process, as for a container that is not running.
        runner.answering("{{.State.Pid}}", "0 0123456789abcdef");
        runner.answering("container inspect", "0123456789abcdef");
        final int exit =
                execute(
                        session,
                        "task",
                        "start",
                        "--rm",
                        "--attach",
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL));
        assertThat(exit)
                .as("a cleanup exception replaces a successful attached status")
                .isEqualTo(70);
        assertThat(err.toString())
                .as("cleanup exceptions are reported on stderr")
                .contains("cleaning up after it failed")
                .contains("inventory unavailable");
    }

    @Test
    void removesATaskThatHandedEverythingBack(@TempDir Path dir) throws IOException {

        // The negative case, and the common one: nothing uncommitted and nothing unpushed, so there
        // is nothing to protect and the container goes. Keeping it would bring back the pile of
        // dead containers this is meant to avoid. Built BEFORE the broad answers below: the fake
        // takes the first key that matches, and 'exec' would otherwise swallow the session check
        // the fixture registers - reading a container with no session as one somebody had detached
        // from, so nothing would ever be torn down.
        final PoreloContext prepared = context(dir, true);
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        runner.answering("exec", "0 0\n");

        execute(
                prepared,
                "task",
                "start",
                "--rm",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL));

        assertThat(runner.lines()).anyMatch(line -> line.contains("rm --force"));
        assertThat(out.toString()).doesNotContain("never reached the gate");
    }

    @Test
    void keepsATaskWhoseSessionNeverFinished(@TempDir Path dir) throws IOException {

        // The other half of the same decision. Somebody who walked out of a shell ended the task;
        // somebody whose terminal died did not, and the workspace may hold commits that never
        // reached the gate. So this one is stopped and held rather than removed.
        execDies = true;
        runner.answering("container inspect", "c0ffee\n");

        execute(
                context(dir, true),
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL));

        assertThat(runner.lines())
                .as("an interrupted run must not be swept up")
                .noneMatch(line -> line.contains("rm --force"));
    }

    /** Every way out of a new task's attach resets before the detached-task message. */
    @ParameterizedTest
    @ValueSource(strings = {"normal", "nonzero", "exception"})
    void resetsBeforeSayingThatTheDetachedTaskIsStillRunning(String ending, @TempDir Path dir)
            throws IOException {
        final PoreloContext prepared = context(dir, true);
        runner.failing("test -f", 1, "the session has not ended");
        runner.answering("stty -g", "saved-settings\n");
        execExit = "nonzero".equals(ending) ? 125 : 0;
        execDies = "exception".equals(ending);

        final int code =
                startAt(prepared, true, "--attach", "shell", "-p", projectFile(dir, MINIMAL));

        assertThat(code)
                .as("cleanup preserves a returned podman exit status")
                .isEqualTo(execDies ? 70 : execExit);
        assertThat(execCalls).as("the new task's session was attached").hasSize(1);
        assertThat(runner.only("stty \"$1\"").arguments())
                .as("start restores the saved settings")
                .endsWith("saved-settings");
        assertThat(out.toString())
                .as("terminal cleanup finishes before teardown reports the detached task")
                .contains(
                        TerminalAttachTest.RESETS
                                + System.lineSeparator()
                                + "detached  "
                                + containerName()
                                + " is still running");
    }

    @Test
    void labelsTheContainerWithItsProjectAndClass(@TempDir Path dir) throws IOException {

        // So a listing can still say what a task belongs to after a reboot. The sidecar holding the
        // same facts is in $XDG_RUNTIME_DIR and does not survive one.
        execute(
                context(dir, true),
                "task",
                "start",
                "--attach",
                "shell",
                "--detach",
                "-p",
                projectFile(dir, MINIMAL));

        assertThat(runner.lines())
                .anyMatch(
                        line ->
                                line.contains("create")
                                        && line.contains("--label org.fuin.porelo.project=uc")
                                        && line.contains("--label org.fuin.porelo.class=guarded"));
    }

    /**
     * A project with a second repository, so a label can be wrong in a visible way.
     *
     * <p><strong>No upstream on it, deliberately.</strong> The gate is built with a real command
     * runner even here, so a repository that named one would have this test cloning from that
     * address - and an unreachable host does not fail, it waits. Measured: the run hung until it
     * was killed. A repository with no upstream is a legitimate one whose work stays on this
     * machine, and it exercises the label exactly as well.
     */
    private static final String TWO_REPOSITORIES =
            MINIMAL
                    + """
            repositories:
              backend:
            """;

    @ParameterizedTest
    @ValueSource(strings = {"backend", "porelo-backend"})
    void aStartByKeyOrFullNameRecordsTheSameRepository(String named, @TempDir Path dir)
            throws IOException {
        final int code =
                execute(
                        context(dir, true),
                        "task",
                        "start",
                        "shell",
                        "--attach",
                        "shell",
                        "--detach",
                        "-p",
                        projectFile(
                                dir,
                                TWO_REPOSITORIES
                                        + "    central:"
                                        + " https://forge.example.org/o/porelo-backend.git\n"),
                        "-r",
                        named);

        assertThat(code).as("either name must start the same task: %s", err).isZero();
        assertThat(runner.lines())
                .as("the durable label must use the repository key whichever name was given")
                .anyMatch(
                        line ->
                                line.contains("create")
                                        && line.contains(
                                                "--label org.fuin.porelo.repository=backend"));
    }

    @Test
    void labelsTheContainerWithTheRepositoryTheTaskWorksOn(@TempDir Path dir) throws IOException {

        // A task works on exactly one repository and that is fixed when it is created, so a listing
        // has to be able to say which one after a reboot - and bringing a stopped task back has to
        // carry it over. The sidecar cannot answer: it predates repositories.
        execute(
                context(dir, true),
                "task",
                "start",
                "--attach",
                "shell",
                "--detach",
                "-p",
                projectFile(dir, TWO_REPOSITORIES),
                "--repository",
                "backend");

        assertThat(runner.lines())
                .anyMatch(
                        line ->
                                line.contains("create")
                                        && line.contains(
                                                "--label org.fuin.porelo.repository=backend"));
    }

    @Test
    void aTaskIsNotToldWhereReadingsGo(@TempDir Path dir) throws IOException {
        execute(
                context(dir, true),
                "task",
                "start",
                "--attach",
                "shell",
                "--detach",
                "-p",
                projectFile(dir, MINIMAL));

        assertThat(runner.only("create").environment().keySet())
                .as("the environment podman copies from")
                .noneMatch(name -> name.startsWith("PORELO_READINGS"));
        assertThat(runner.lines())
                .as("the command line")
                .noneMatch(line -> line.contains("PORELO_READINGS"));
    }

    @Test
    void refusesTheOwnRepositoryOfAProjectThatNamesOthers(@TempDir Path dir) throws IOException {

        // It holds project.yml, which decides what every task of the project may reach.
        final CommandLine cmd = PoreloCli.commandLine(context(dir, true));
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        final int code =
                cmd.execute(
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "--detach",
                        "-p",
                        projectFile(dir, TWO_REPOSITORIES),
                        "--repository",
                        "uc");

        assertThat(code).isNotZero();
        assertThat(err.toString())
                .contains("'uc' is the project's own repository")
                .contains("works in:");
        assertThat(runner.lines()).noneMatch(line -> line.contains(" create "));
    }

    @Test
    void leavesTheContainerAloneWithKeep(@TempDir Path dir) throws IOException {

        // The negative case: --keep has to mean something, and today it did not.
        execute(context(dir, true), "task", "start", "-p", projectFile(dir, MINIMAL));

        // 'rm --force', which is how a task container is removed - not any argument containing
        // "rm". A throwaway container elsewhere in the run legitimately passes --rm, and matching
        // that made this fail for the wrong reason.
        assertThat(runner.invocations())
                .noneSatisfy(command -> assertThat(command.describe()).contains("rm --force"));
    }

    @Test
    void attachesAPlainShellWhenAsked(@TempDir Path dir) throws IOException {

        // The negative case: --attach shell must not wrap anything around the shell.
        execute(
                context(dir, true),
                "task",
                "start",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL));

        // No agent runs, so there is no full-screen interface to clean up after.
        assertThat(String.join(" ", execCalls.getLast())).doesNotContain("stty sane");
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "--stop-on-exit", "--end-with-agent"})
    void sessionEndOptionsReachTheTaskProfile(String option, @TempDir Path dir) throws IOException {
        // Ending with the agent needs an agent session; the others are asked of a shell.
        final boolean agentSession = "--end-with-agent".equals(option);
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "--attach",
                                agentSession ? "agent" : "shell",
                                "--detach",
                                "-p",
                                projectFile(dir, MINIMAL)));
        if (!"none".equals(option)) arguments.add(option);

        assertThat(execute(context, arguments.toArray(String[]::new))).as("%s", err).isZero();
        final var profile =
                org.fuin.porelo.wire.TaskProfile.readFrom(
                        context.paths().tasks().containerState(containerName()));
        assertThat(profile).isNotNull();
        assertThat(profile.stopOnExit()).isEqualTo(!"none".equals(option));
        assertThat(profile.endWithAgent()).isEqualTo("--end-with-agent".equals(option));
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "--stop-on-exit", "--end-with-agent"})
    void aChosenSessionEndThatCannotBeRecordedRefusesTheStart(String option, @TempDir Path dir)
            throws IOException {
        // Ending with the agent needs an agent session; the others are asked of a shell.
        final boolean agentSession = "--end-with-agent".equals(option);
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");
        // Once the start has made the task's state directory, a directory stands where its
        // profile goes, so writing the profile fails; made earlier, the name reads as taken.
        final Path state = context.paths().tasks().containerState(containerName());
        beforeEachCommand =
                command -> {
                    try {
                        if (Files.isDirectory(state)) {
                            Files.createDirectories(
                                    state.resolve(org.fuin.porelo.wire.TaskProfile.FILE));
                        }
                    } catch (IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                };
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "--attach",
                                agentSession ? "agent" : "shell",
                                "--detach",
                                "-p",
                                projectFile(dir, MINIMAL)));
        if (!"none".equals(option)) arguments.add(option);

        final int code = execute(context, arguments.toArray(String[]::new));

        assertThat(err.toString())
                .as("the failure to record is said either way")
                .contains("could not record what this task is");
        if ("none".equals(option)) {
            assertThat(code).as("without a choice the start goes on: %s", err).isZero();
            return;
        }
        assertThat(code).as("a choice that cannot be kept is no start: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .as("the refusal names the choice")
                .contains(option + " could not be kept");
        assertThat(runner.lines())
                .as("no container is made or started")
                .noneMatch(line -> line.contains(" create ") || line.contains("podman start"));
        assertThat(context.paths().tasks().containerState(containerName()))
                .as("the start's state is cleaned up")
                .doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anAgentRestartedOnAttachKeepsItsRecordedSessionEndChoice(
            boolean endWithAgent, @TempDir Path dir) throws IOException {
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview");
        final String container = "porelo-uc-shell";
        LegacyTaskFixture.record(context, container, "uc", "0123456789abcdef");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState(container));
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "preview",
                        org.fuin.porelo.wire.TaskMode.AGENT,
                        null,
                        null,
                        "",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        org.fuin.porelo.wire.TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        endWithAgent)
                .writeTo(state);
        runner.failing("has-session", 1, "");

        final String command =
                new TaskSession(context).attachedAgent(container, new PrintWriter(out));

        assertThat(command).isNotNull().contains("'/usr/local/bin/preview'");
        if (endWithAgent) {
            assertThat(command)
                    .endsWith("exit \"$porelo_agent_exit\"")
                    .contains(org.fuin.porelo.runtime.Containerfile.SESSION_ENDED);
        } else {
            assertThat(command).doesNotContain("exit \"$porelo_agent_exit\"");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 125})
    void anAgentIsNotStartedAgainWhereTmuxDoesNotSayItsSessionIsGone(int answer, @TempDir Path dir)
            throws IOException {
        // Alive, or a session that cannot be asked about, may still hold its agent: a second one
        // started beside it would share the screen.
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview");
        final String container = "porelo-uc-shell";
        LegacyTaskFixture.record(context, container, "uc", "0123456789abcdef");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState(container));
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "preview",
                        org.fuin.porelo.wire.TaskMode.AGENT,
                        null,
                        null,
                        "",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        org.fuin.porelo.wire.TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false)
                .writeTo(state);
        if (answer == 0) {
            runner.answering("has-session", "");
        } else {
            runner.failing("has-session", answer, "");
        }

        assertThat(new TaskSession(context).attachedAgent(container, new PrintWriter(out)))
                .as("has-session exit %d starts no agent", answer)
                .isNull();
    }

    /** The opening an attended task asked for its session at once keeps. */
    private static final String OPENING = "Let us discuss the idea.";

    /** A new attended task of the preview agent, its opening kept, its session not yet there. */
    private PoreloContext attendedTask(
            final Path dir,
            final String container,
            final @org.jspecify.annotations.Nullable String effort)
            throws IOException {
        final PoreloContext context = previewContext(dir);
        // Its session takes an opening text after a flag of its own.
        previewAgent(context, "preview", "session:\n  opening_flag: \"--open\"\n");
        LegacyTaskFixture.record(context, container, "uc", "0123456789abcdef");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState(container));
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "preview",
                        org.fuin.porelo.wire.TaskMode.AGENT,
                        OPENING,
                        null,
                        "",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        org.fuin.porelo.wire.TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        effort,
                        false,
                        false)
                .writeTo(state);
        new TaskSession(context).open(container, OPENING);
        return context;
    }

    /** Keeps what a start says, and how it ended. */
    private static final class Said implements StartNotices {
        final List<String> lines = new ArrayList<>();

        @Override
        public void notice(final Notice notice) {
            lines.add(notice.text());
        }

        @Override
        public void ended(final StartResult result) {
            lines.add(String.valueOf(result));
        }
    }

    // Harm: a session asked for at once that waits for a person, runs its opening twice, or runs
    // under a terminal that ends it when the start's call returns.
    @Test
    void aSessionAskedForAtOnceStartsDetachedOnItsOpeningOnceAndALaterAttachJoinsIt(
            @TempDir Path dir) throws IOException {
        final String container = "porelo-uc-shell";
        final PoreloContext context = attendedTask(dir, container, null);
        detachedStartExit = 0;

        final StartResult.Failed refused =
                AttendedSessionStart.start(context, container, "uc", OPENING, new Said());

        assertThat(refused).as("the session stands").isNull();
        assertThat(detachedStarts).as("one session started").hasSize(1);
        final List<String> started = detachedStarts.getFirst();
        assertThat(started)
                .as("as the container's root, with no terminal")
                .containsSubsequence("exec", "--user", "root")
                .doesNotContain("--interactive", "--tty");
        assertThat(String.join(" ", started))
                .as("the agent on its opening, in the window an attach makes")
                .contains("'/usr/local/bin/preview'", OPENING, "PORELO_PROMPT=");
        assertThat(context.paths().tasks().containerState(container).resolve("opening"))
                .as("taken by this session alone")
                .doesNotExist();
        runner.answering("has-session", "");
        assertThat(new TaskSession(context).attachedAgent(container, new PrintWriter(out)))
                .as("a later attach joins the session that stands, with no second first turn")
                .isNull();
    }

    @Test
    void aSessionAskedForAtOnceWhoseBinaryIsRefusedFailsNamingWhyAndKeepsTheOpening(
            @TempDir Path dir) throws IOException {
        final String container = "porelo-uc-shell";
        final PoreloContext context = attendedTask(dir, container, null);
        runner.failing(
                org.fuin.porelo.runtime.PinnedBinary.CHECKED_BY + " preview",
                3,
                "changeable\t/usr/local/bin/preview",
                "");
        detachedStartExit = 0;

        final StartResult.Failed refused =
                AttendedSessionStart.start(context, container, "uc", OPENING, new Said());

        assertThat(refused).isNotNull();
        assertThat(refused.reason()).isEqualTo(StartRefusal.BINARY_REFUSED);
        assertThat(String.join("\n", refused.detail())).contains("/usr/local/bin/preview");
        assertThat(detachedStarts).as("no session started").isEmpty();
        assertThat(context.paths().tasks().containerState(container).resolve("opening"))
                .as("kept for the next attach")
                .hasContent(OPENING);
    }

    @Test
    void aSessionAskedForAtOnceWhoseEffortIsGoneFailsNamingWhyAndKeepsTheOpening(@TempDir Path dir)
            throws IOException {
        final String container = "porelo-uc-shell";
        final PoreloContext context = attendedTask(dir, container, "high");
        detachedStartExit = 0;

        final StartResult.Failed refused =
                AttendedSessionStart.start(context, container, "uc", OPENING, new Said());

        assertThat(refused).isNotNull();
        assertThat(refused.reason()).isEqualTo(StartRefusal.EFFORT_GONE);
        assertThat(String.join("\n", refused.detail())).contains("effort 'high'");
        assertThat(detachedStarts).as("no session started").isEmpty();
        assertThat(context.paths().tasks().containerState(container).resolve("opening"))
                .hasContent(OPENING);
    }

    @Test
    void aSessionAskedForAtOnceThatTheScreenDoesNotStartFailsAndKeepsTheOpening(@TempDir Path dir)
            throws IOException {
        final String container = "porelo-uc-shell";
        final PoreloContext context = attendedTask(dir, container, null);
        detachedStartExit = 1;

        final StartResult.Failed refused =
                AttendedSessionStart.start(context, container, "uc", OPENING, new Said());

        assertThat(refused).isNotNull();
        assertThat(refused.reason()).isEqualTo(StartRefusal.START_FAILED);
        assertThat(String.join("\n", refused.detail())).contains("exit 1");
        assertThat(context.paths().tasks().containerState(container).resolve("opening"))
                .as("kept for the next attach")
                .hasContent(OPENING);
    }

    // Harm: a start that lost the race for the opening starts a second session without it, or
    // answers a failure for a session that stands.
    @Test
    void aSessionAskedForAtOnceWhoseOpeningAnotherCallerTookStartsNoneAndAnswersStarted(
            @TempDir Path dir) throws IOException {
        final String container = "porelo-uc-shell";
        final PoreloContext context = attendedTask(dir, container, null);
        // Taken by an attach that came first: it runs the first turn.
        Files.delete(context.paths().tasks().containerState(container).resolve("opening"));
        detachedStartExit = 0;

        final StartResult.Failed refused =
                AttendedSessionStart.start(context, container, "uc", OPENING, new Said());

        assertThat(refused).as("the session is the other caller's, and stands").isNull();
        assertThat(detachedStarts).as("no session without the opening").isEmpty();
    }

    @Test
    void aSessionAskedForAtOnceThatAlreadyStandsAnswersStarted(@TempDir Path dir)
            throws IOException {
        final String container = "porelo-uc-shell";
        final PoreloContext context = attendedTask(dir, container, null);
        runner.answering("has-session", "");
        detachedStartExit = 0;

        final StartResult.Failed refused =
                AttendedSessionStart.start(context, container, "uc", OPENING, new Said());

        assertThat(refused).as("it stands").isNull();
        assertThat(detachedStarts).isEmpty();
    }

    // Harm: a start whose screen answered badly after its session began writes the opening back,
    // and the next attach runs the first turn a second time.
    @Test
    void aDetachedStartThatFailsWhileItsSessionStandsKeepsNoOpeningAndAnswersStarted(
            @TempDir Path dir) throws IOException {
        final String container = "porelo-uc-shell";
        final PoreloContext context = attendedTask(dir, container, null);
        detachedStartExit = 1;
        beforeEachCommand =
                command -> {
                    if (command.describe().contains("new-session -d -A")) {
                        runner.answering("has-session", "");
                    }
                };

        final StartResult.Failed refused =
                AttendedSessionStart.start(context, container, "uc", OPENING, new Said());

        assertThat(refused).as("the session stands, its first turn ran").isNull();
        assertThat(context.paths().tasks().containerState(container).resolve("opening"))
                .as("not written back")
                .doesNotExist();
    }

    @Test
    void anOpeningThatCannotBeWrittenBackAnswersFailedNamingIt(@TempDir Path dir)
            throws IOException {
        final String container = "porelo-uc-shell";
        final PoreloContext context = attendedTask(dir, container, null);
        final Path opening = context.paths().tasks().containerState(container).resolve("opening");
        detachedStartExit = 1;
        beforeEachCommand =
                command -> {
                    if (command.describe().contains("new-session -d -A")) {
                        try {
                            // Where the opening would go back, something it cannot replace.
                            Files.createDirectories(opening.resolve("held"));
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                    }
                };

        final StartResult.Failed refused =
                AttendedSessionStart.start(context, container, "uc", OPENING, new Said());

        assertThat(refused).isNotNull();
        assertThat(refused.reason()).isEqualTo(StartRefusal.START_FAILED);
        assertThat(String.join("\n", refused.detail()))
                .contains("exit 1")
                .contains("its prompt could not be kept");
    }

    // Harm: two callers that both find no session both take the opening, and run two first turns
    // or fail on the second's read.
    @Test
    void anAttachWaitsWhileAnotherCallerDecidesAndStartsTheSession(@TempDir Path dir)
            throws Exception {
        final String container = "porelo-uc-shell";
        final PoreloContext context = attendedTask(dir, container, null);
        final java.util.concurrent.CountDownLatch asked =
                new java.util.concurrent.CountDownLatch(1);
        beforeEachCommand =
                command -> {
                    if (command.describe().contains("has-session")) {
                        asked.countDown();
                    }
                };
        final java.util.concurrent.atomic.AtomicReference<String> second =
                new java.util.concurrent.atomic.AtomicReference<>("not asked");
        final Thread[] other = new Thread[1];

        final boolean askedWhileHeld =
                new TaskSession(context)
                        .holding(
                                container,
                                () -> {
                                    other[0] =
                                            Thread.ofPlatform()
                                                    .start(
                                                            () ->
                                                                    second.set(
                                                                            String.valueOf(
                                                                                    new TaskSession(
                                                                                                    context)
                                                                                            .attachedAgent(
                                                                                                    container,
                                                                                                    new PrintWriter(
                                                                                                            new StringWriter())))));
                                    try {
                                        return asked.await(
                                                2, java.util.concurrent.TimeUnit.SECONDS);
                                    } catch (InterruptedException ex) {
                                        Thread.currentThread().interrupt();
                                        return true;
                                    } finally {
                                        // As the session this caller starts under the lock does.
                                        runner.answering("has-session", "");
                                    }
                                });
        other[0].join(java.time.Duration.ofSeconds(60));

        assertThat(askedWhileHeld)
                .as("no second caller asks about the session while one decides and starts it")
                .isFalse();
        assertThat(second.get())
                .as("it joins the session that then stands, starting none")
                .isEqualTo("null");
        assertThat(context.paths().tasks().containerState(container).resolve("opening"))
                .as("so it took no opening")
                .hasContent(OPENING);
    }

    @Test
    void aFirstAgentSessionUsesTheChosenEndWithAgentCommand(@TempDir Path dir) throws IOException {
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");

        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                "--agent",
                                "preview",
                                "--end-with-agent",
                                "-p",
                                projectFile(dir, MINIMAL)))
                .as("%s", err)
                .isZero();

        assertThat(execCalls).hasSize(1);
        assertThat(execCalls.getFirst().getLast())
                .contains("exit \"$porelo_agent_exit\"; ")
                .contains("'/usr/local/bin/preview'");
        assertThat(out.toString()).contains("session ends when it exits", "session   ended");
        assertThat(runner.lines())
                .as("the agent's normal end stops the task and keeps it")
                .anyMatch(line -> line.startsWith("podman stop "))
                .noneMatch(line -> line.startsWith("podman rm "));
        assertThat(context.paths().tasks().containerState(containerName()))
                .as("its state is kept")
                .isDirectory();
    }

    @ParameterizedTest
    @ValueSource(strings = {"--stop-on-exit"})
    void aNormalSessionEndStopsAndKeepsTheTaskWhenChosen(String option, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);

        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                option,
                                "--attach",
                                "shell",
                                "-p",
                                projectFile(dir, MINIMAL)))
                .as("%s", err)
                .isZero();

        assertThat(runner.lines()).anyMatch(line -> line.startsWith("podman stop "));
        assertThat(context.containers().stateOf(context.recordedId(containerName())))
                .isEqualTo(org.fuin.porelo.runtime.container.ContainerState.TERMINAL);
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman rm "));
        assertThat(out.toString()).contains("session   ended", "stopped   " + containerName());
        assertThat(context.paths().tasks().containerState(containerName())).isDirectory();
    }

    @ParameterizedTest
    @ValueSource(strings = {"--stop-on-exit", "--end-with-agent"})
    void aSessionEndChoiceBesideRmIsRefusedBeforeAnythingStarts(String option, @TempDir Path dir)
            throws IOException {
        // An agent session, so that the agent's ending is possible and --rm is what is refused.
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");

        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                option,
                                "--rm",
                                "--agent",
                                "preview",
                                "-p",
                                projectFile(dir, MINIMAL)))
                .as("%s", err)
                .isEqualTo(64);

        assertThat(err.toString()).contains("--rm removes the task", option);
        assertThat(execCalls).isEmpty();
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman create "));
    }

    @ParameterizedTest
    @ValueSource(strings = {"--stop-on-exit", "--end-with-agent", "--rm"})
    void aWindowOfTheSessionThatLivesOnKeepsTheTaskRunning(String option, @TempDir Path dir)
            throws IOException {

        // A second window: the first one's shell wrote the marker, but tmux still has the session.
        // Ending with the agent needs an agent session; the others are asked of a shell.
        final boolean agentSession = "--end-with-agent".equals(option);
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");
        runner.answering("has-session", "");

        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                option,
                                "--attach",
                                agentSession ? "agent" : "shell",
                                "-p",
                                projectFile(dir, MINIMAL)))
                .as("%s", err)
                .isZero();

        assertThat(runner.lines())
                .as("nothing stops it")
                .noneMatch(line -> line.startsWith("podman stop "));
        assertThat(runner.lines())
                .as("nothing removes it, %s or not", option)
                .noneMatch(line -> line.contains("rm --force"))
                .noneMatch(line -> line.startsWith("podman rm "));
        assertThat(out.toString())
                .as("it says the task runs on")
                .contains("detached  " + containerName() + " is still running")
                .doesNotContain("session   ended");
    }

    @Test
    void aNormalSessionEndWithoutEitherChoiceKeepsTheTaskRunning(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);

        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                "--attach",
                                "shell",
                                "-p",
                                projectFile(dir, MINIMAL)))
                .as("%s", err)
                .isZero();

        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman stop "));
        assertThat(context.containers().stateOf(context.recordedId(containerName())))
                .isEqualTo(org.fuin.porelo.runtime.container.ContainerState.UNCONFIRMED);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "--stop-on-exit,detach", "--end-with-agent,detach",
        "--stop-on-exit,signal", "--end-with-agent,signal",
        "--stop-on-exit,exception", "--end-with-agent,exception"
    })
    void anInterruptedSessionKeepsTheTaskWithEitherChoice(
            String option, String ending, @TempDir Path dir) throws IOException {
        final boolean agentSession = "--end-with-agent".equals(option);
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");
        if ("detach".equals(ending)) runner.failing("test -f", 1, "");
        execExit = "signal".equals(ending) ? 130 : 0;
        execDies = "exception".equals(ending);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        option,
                        "--attach",
                        agentSession ? "agent" : "shell",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).isEqualTo(execDies ? 70 : execExit);
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman stop "));
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman rm "));
        if ("detach".equals(ending)) {
            assertThat(out.toString())
                    .as("a detach signalled nobody, so it is a detach")
                    .contains("detached", "still running")
                    .doesNotContain("interrupted");
        } else {
            assertThat(out.toString())
                    .as("a signal is an interruption, said as one, with the task still running")
                    .contains("interrupted", "was interrupted", "still running")
                    .doesNotContain("detached");
        }
        if (agentSession && !"detach".equals(ending)) {
            assertThat(out.toString()).as("the agent is named").contains("preview was interrupted");
        }
    }

    @Test
    void endWithAgentWithAShellAttachIsRefused(@TempDir Path dir) throws IOException {
        // No agent is installed, which is where the offered shell retry lands: --attach shell.
        final PoreloContext context = context(dir, true);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "x",
                        "--attach",
                        "shell",
                        "--end-with-agent",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("%s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("the refusal names the option and the agent it needs")
                .contains("--end-with-agent", "agent");
        assertThat(runner.lines())
                .as("nothing is created for a start that was refused")
                .noneMatch(line -> line.contains(" create "));
        assertThat(execCalls).as("and nothing is attached").isEmpty();
    }

    @Test
    void endWithAgentWithAPromptIsRefused(@TempDir Path dir) throws IOException {
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "x",
                        "--prompt",
                        "do it",
                        "--end-with-agent",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("%s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("an unattended run has no session to end")
                .contains("--end-with-agent", "agent");
        assertThat(runner.lines())
                .as("nothing is created for a start that was refused")
                .noneMatch(line -> line.contains(" create "));
    }

    @Test
    void noticesTheVaultCopyHasFallenBehind() {

        // An agent that refreshes its own token leaves the imported copy behind, and the task then
        // fails as an authentication error with no hint that a refresh would fix it.
        assertThat(
                        CredentialChoice.staleCredential(
                                new org.fuin.porelo.vault.VaultEntry("old-token", "oauth"),
                                org.fuin.porelo.agent.api.Credential.of("oauth", "new-token")))
                .isTrue();
    }

    @Test
    void saysNothingWhenTheCopyIsCurrentOrDeliberatelyDifferent() {

        // Three negatives, and the middle one matters most: storing a different kind on purpose is
        // not staleness, and warning about it every run would teach the operator to ignore it.
        assertThat(
                        CredentialChoice.staleCredential(
                                new org.fuin.porelo.vault.VaultEntry("same", "oauth"),
                                org.fuin.porelo.agent.api.Credential.of("oauth", "same")))
                .isFalse();
        assertThat(
                        CredentialChoice.staleCredential(
                                new org.fuin.porelo.vault.VaultEntry("a-key", "api-key"),
                                org.fuin.porelo.agent.api.Credential.of("oauth", "a-token")))
                .isFalse();
        assertThat(
                        CredentialChoice.staleCredential(
                                null, org.fuin.porelo.agent.api.Credential.of("oauth", "a-token")))
                .isFalse();
        assertThat(
                        CredentialChoice.staleCredential(
                                new org.fuin.porelo.vault.VaultEntry("a-key", "api-key"), null))
                .isFalse();
    }

    @Test
    void detachingLeavesTheTaskRunningAndTearsDownNothing(@TempDir Path dir) throws IOException {

        // The dangerous half of running in a session. Leaving the window ends the command this
        // terminal was attached to, exactly as finishing does - and until the session could be
        // asked, both read as "the work is over". Tearing down on a detach would stop the gate, the
        // credential broker and the clearance watcher under a running agent, which is the state the
        // contract warns about: a container that is up with no helpers.
        final PoreloContext prepared = context(dir, true);
        // No marker: the shell never returned, so nobody finished.
        runner.failing("test -f", 1, "");

        execute(
                prepared,
                "task",
                "start",
                "--rm",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL));

        assertThat(runner.lines())
                .as("the container stays, --rm or not: it is still running")
                .noneMatch(line -> line.contains("rm --force"));
        assertThat(runner.lines())
                .as("and nothing stops it either")
                .noneMatch(line -> line.contains("podman stop"));
        assertThat(out.toString())
                .contains("detached")
                .contains("still running")
                .contains("task attach");
    }

    @Test
    void aMarkerFromTheWindowsShellIsTheWorkBeingOver(@TempDir Path dir) throws IOException {

        // The other half: the window's shell returned and wrote the marker, and the fixture's tmux
        // has no session left, which together say the work is over.
        final PoreloContext prepared = context(dir, true);
        runner.answering("test -f", "");
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        runner.answering("exec", "0 0\n");

        execute(
                prepared,
                "task",
                "start",
                "--rm",
                "--attach",
                "shell",
                "-p",
                projectFile(dir, MINIMAL));

        assertThat(runner.lines()).anyMatch(line -> line.contains("rm --force"));
        assertThat(out.toString()).doesNotContain("detached");
    }

    @Test
    void aPlacedProjectsJudgedFileWinsOverTheOneInTheDirectory(@TempDir Path dir)
            throws IOException {

        // The measurement that matters: start a task from a directory holding a DIFFERENT
        // project.yml and show that the directory's file had no effect. A start judges a
        // commit's signature against the organization's keys, and reading anything else afterwards
        // throws that judging away.
        final PoreloContext context = context(dir, true);
        PlacedFixture.record(context, "uc");
        final Path clone = context.paths().projects().organizationClone("uc");
        Files.createDirectories(clone);
        Files.writeString(
                clone.resolve("project.yml"),
                MINIMAL.replace("from: \"ubuntu:24.04\"", "from: \"ubuntu:22.04\""));

        // The directory says 24.04; the verified clone says 22.04.
        execute(context, "task", "start", "-p", projectFile(dir, MINIMAL), "--dry-run");

        assertThat(out.toString()).contains("base image     ubuntu:22.04");
        // And it says where that came from, so nobody wonders why the file they are looking at is
        // not the one being used.
        assertThat(out.toString()).contains("c0").contains("the organization's, judged");
    }

    @Test
    void aPlacedProjectWithNoFileRefusesRatherThanUsingTheLocalFile(@TempDir Path dir)
            throws IOException {

        final PoreloContext context = context(dir, true);
        // Placed, and its clone gone.
        PlacedFixture.record(context, "uc");

        final int code =
                execute(context, "task", "start", "-p", projectFile(dir, MINIMAL), "--dry-run");

        // Falling back would run the very thing the machine declined to apply, and would make a
        // refusal look as though it had no effect.
        assertThat(code).isEqualTo(2);
        assertThat(err.toString()).contains("no project 'uc' here");
    }

    @Test
    void labelsTheContainerWithTheCommitItsConfigurationWasVerifiedAt(@TempDir Path dir)
            throws IOException {

        final PoreloContext context = context(dir, true);
        PlacedFixture.record(context, "uc");
        final Path clone = context.paths().projects().organizationClone("uc");
        Files.createDirectories(clone);
        Files.writeString(clone.resolve("project.yml"), MINIMAL);

        execute(
                context,
                "task",
                "start",
                "--attach",
                "shell",
                "--detach",
                "-p",
                projectFile(dir, MINIMAL));

        // The project moves on; this must not. "What was this task running under" is asked after
        // something has gone wrong, by which time the clone holds something newer.
        assertThat(runner.lines())
                .anyMatch(
                        line ->
                                line.contains("create")
                                        && line.contains("--label org.fuin.porelo.commit=c0"));
    }

    @Test
    void aTaskNamedByItsContainerKeepsTheCredentialsItsRunNamed() {

        // A start given the container's name goes on as the task's own name, and the run's
        // credentials were dropped on the way: the task started without them, and a destination
        // nobody declared was never refused.
        final LaunchRequest asked =
                LaunchRequest.builder()
                        .task("porelo-uc-t")
                        .projectFile(Path.of("project.yml"))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("prompt")
                        .keep(true)
                        .repository("app")
                        .credentials(java.util.Map.of("search", "brave-search"))
                        .build();

        assertThat(asked.withTask("t").credentials())
                .containsExactly(java.util.Map.entry("search", "brave-search"));
    }

    @Test
    void anAgentsOutputReachesTheTerminalWithItsControlsWrittenOut(@TempDir Path dir)
            throws IOException {

        // What the agent wrote is the task's, which anything it read can steer: an escape sequence
        // printed raw rewrites what the person reads, sets their window's title or writes their
        // clipboard.
        final Path log =
                Files.writeString(
                        dir.resolve("task.log"),
                        "done\u001b[1A\u001b[2K\n\u001b]52;c;ZWNobyBwd25lZA==\u0007all well\n");
        final StringWriter shown = new StringWriter();

        TaskRunCommand.render(
                null, log, true, new PrintWriter(shown), new PrintWriter(new StringWriter()));

        assertThat(shown.toString())
                .as("no terminal control reaches the terminal")
                .doesNotContain("\u001b")
                .doesNotContain("\u0007")
                .contains("done")
                .contains("all well");
    }

    // Harm: a run's final message cannot be read, or its text acts on the terminal.
    @Test
    void anAgentsMessageOfSeveralLinesKeepsThemAndWritesItsControlsOut(@TempDir final Path dir)
            throws IOException {
        final Path log = Files.writeString(dir.resolve("task.log"), "{}\n");
        final StringWriter shown = new StringWriter();

        TaskRunCommand.render(
                (read, line) -> line.accept("a\nb\u001b[2J"),
                log,
                false,
                new PrintWriter(shown),
                new PrintWriter(new StringWriter()));

        assertThat(shown.toString().lines()).containsSequence("a", "b\\x1b[2J");
        assertThat(shown.toString()).doesNotContain("\u001b");
    }

    /** What a start with these arguments would have the host run. */
    private List<String> hostArguments(Path dir, String... args) throws IOException {
        final CommandLine cmd = PoreloCli.commandLine(context(dir, false));
        cmd.parseArgs(args);
        return TaskRunCommand.hostArguments(
                cmd.getSubcommands().get("task").getSubcommands().get("start").getCommandSpec());
    }

    @Test
    void aStartOnAHostRunsTheSameStartThereLessTheHost(@TempDir Path dir) throws IOException {

        // The host runs what it is given: a word of the command path repeated, an argument dropped
        // or the host kept would start another task there, or none.
        assertThat(
                        hostArguments(
                                dir,
                                "task",
                                "start",
                                "fix",
                                "-p",
                                "uc",
                                "--host",
                                "alice@build.example",
                                "--shell=/bin/zsh",
                                "--set",
                                "NOTE=it's a b",
                                "--repository",
                                "uc"))
                .containsExactly(
                        "task",
                        "start",
                        "--project=uc",
                        "--shell=/bin/zsh",
                        "--set=NOTE=it's a b",
                        "--repository=uc",
                        "--certify-stdin",
                        "--detach",
                        "--no-input",
                        "--",
                        "fix");

        // An option given twice goes once with both values, and a flag keeps its value:
        // "--rm=false"
        // passed on as "--rm" would remove the task on the host.
        assertThat(
                        hostArguments(
                                dir,
                                "task",
                                "start",
                                "fix",
                                "--set",
                                "A=1",
                                "--host",
                                "a@h",
                                "--set",
                                "B=2",
                                "--rm=false",
                                "--yes"))
                .containsExactly(
                        "task",
                        "start",
                        "--set=A=1",
                        "--set=B=2",
                        "--rm=false",
                        "--yes=true",
                        "--certify-stdin",
                        "--detach",
                        "--no-input",
                        "--",
                        "fix");

        // The task's name stays behind a "--" the host's flags never follow.
        assertThat(hostArguments(dir, "task", "start", "-p", "uc", "--host", "a@h", "--", "fix"))
                .containsExactly(
                        "task",
                        "start",
                        "--project=uc",
                        "--certify-stdin",
                        "--detach",
                        "--no-input",
                        "--",
                        "fix");
    }

    /** What a start on a host with these arguments answers, with its exit code first. */
    private String onAHost(Path dir, String... args) throws IOException {
        final CommandLine cmd = PoreloCli.commandLine(context(dir, false));
        cmd.setOut(new PrintWriter(out));
        final StringWriter said = new StringWriter();
        cmd.setErr(new PrintWriter(said));
        final List<String> all = new ArrayList<>(List.of("task", "start"));
        all.addAll(List.of(args));
        return cmd.execute(all.toArray(new String[0])) + " " + said.toString().strip();
    }

    @Test
    void aStartOnAHostIsRefusedWhenTheHostWouldRunSomethingElse(@TempDir Path dir)
            throws IOException {

        // ssh reads a word that starts with a dash as its own option: "-oProxyCommand" as the login
        // or the host is ssh's, which can run a command on this machine.
        assertThat(onAHost(dir, "fix", "-p", "uc", "--host=-oProxyCommand@h"))
                .isEqualTo("64 porelo: --host takes <login>@<host>");
        assertThat(onAHost(dir, "fix", "-p", "uc", "--host=a@-oProxyCommand"))
                .isEqualTo("64 porelo: --host takes <login>@<host>");
        // ssh takes brackets on its command line as part of the name, and a shell its glob.
        assertThat(onAHost(dir, "fix", "-p", "uc", "--host=a@h[0-9]"))
                .isEqualTo("64 porelo: --host takes <login>@<host>");

        // A restart there would restart the host's tasks, not start this one.
        assertThat(onAHost(dir, "fix", "-p", "uc", "--host=a@h", "--restarted"))
                .isEqualTo("64 porelo: --host does not take --restarted");

        // The host picks its own name for an unnamed task, and reads "@file" as its own file.
        assertThat(onAHost(dir, "-p", "uc", "--host=a@h"))
                .isEqualTo("64 porelo: --host needs the task's name, which its certificate names");
        assertThat(onAHost(dir, "-p", "uc", "--host=a@h", "--", "@fix"))
                .isEqualTo("64 porelo: --host needs the task's name, which its certificate names");
        assertThat(onAHost(dir, "-p", "uc", "--host=a@h", "--", "-fix"))
                .isEqualTo("64 porelo: --host needs the task's name, which its certificate names");
        // The host would start "fix" for its container's name, and the certificate name the other.
        assertThat(onAHost(dir, "porelo-uc-fix", "-p", "uc", "--host=a@h"))
                .isEqualTo("64 porelo: --host needs the task's own name, not its container's");
        assertThat(onAHost(dir, "porelo-uc_fix", "-p", "uc", "--host=a@h"))
                .isEqualTo("64 porelo: --host needs the task's own name, not its container's");
        assertThat(onAHost(dir, "porelo_fix", "-p", "porelo", "--host=a@h"))
                .isEqualTo("64 porelo: --host needs the task's own name, not its container's");
        assertThat(onAHost(dir, "Fix", "-p", "uc", "--host=a@h"))
                .startsWith("64 porelo: 'Fix' is not");

        // The host has no checkout to find the project in.
        final String noProject =
                "64 porelo: --host needs --project: the host has no checkout to take it from";
        assertThat(onAHost(dir, "fix", "--host=a@h")).isEqualTo(noProject);
        assertThat(onAHost(dir, "fix", "--project=", "--host=a@h")).isEqualTo(noProject);
        // ssh-keygen reads "a,root" as two principals, the second root.
        assertThat(onAHost(dir, "fix", "--project=a,root", "--host=a@h"))
                .isEqualTo("64 porelo: --host needs a project's name, [a-z0-9][a-z0-9-]{0,62}");

        // The host reads a file named there from its own files.
        assertThat(onAHost(dir, "fix", "-p", "uc", "--host=a@h", "--set-file", "values.yml"))
                .isEqualTo(
                        "64 porelo: --host does not take --set-file: the host would read it from its"
                                + " own files");

        // A value taken from this shell's environment would be taken there from the host's.
        final String setOnly =
                "64 porelo: --host takes --set NAME=VALUE only: the host's environment is not this"
                        + " shell's";
        assertThat(onAHost(dir, "fix", "-p", "uc", "--host=a@h", "--set", "TOKEN"))
                .isEqualTo(setOnly);
        assertThat(onAHost(dir, "fix", "-p", "uc", "--host=a@h", "--set-env")).isEqualTo(setOnly);
        assertThat(runner.lines()).as("nothing ran").isEmpty();
    }

    @Test
    void aStartOnAHostIsQuotedSoTheHostsShellKeepsEachArgument(@TempDir Path dir)
            throws IOException {

        // ssh hands the host's shell one line: an unquoted value with a space or a quote would
        // split or run there.
        assertThat(
                        RemoteStart.remoteCommand(
                                hostArguments(
                                        dir,
                                        "tasks",
                                        "start",
                                        "fix",
                                        "--host=alice@build.example",
                                        "--set",
                                        "NOTE=it's a b")))
                .isEqualTo(
                        "porelo 'task' 'start' '--set=NOTE=it'\\''s a b'"
                                + " '--certify-stdin' '--detach' '--no-input' '--' 'fix'");
    }

    /** A project whose build tool reaches one repository, kept for its adapter as written. */
    private static final String WITH_TOOL_REPOSITORY =
            """
            project:
              name: "uc"
              security_class: "guarded"
            image:
              from: "ubuntu:24.04"
            egress:
              domains: ["repo.example.org"]
            tool_repositories:
              - ecosystem: maven
                name: corp
                url: "https://repo.example.org/maven/"
            extensions:
              maven:
                mirrorOf:
                  corp: "*"
            """;

    /** Installs an adapter that describes itself, which the detector given answers for. */
    private static void installedAdapter(final PoreloContext context, final String name)
            throws IOException {
        final Path adapter =
                org.fuin.porelo.testing.Adapters.file(
                        context.paths().adapterRoots().getFirst(), name);
        Files.writeString(
                adapter, "#!/bin/sh\nprintf \'" + EcosystemFixture.describe(name) + "'\n");
        adapter.toFile().setExecutable(true);
    }

    /** Starts the task {@code shell} of {@code uc} with the build-tool adapters answered so. */
    private int startWithAdapters(
            final PoreloContext context, final EcosystemDetector adapters, final String... args) {
        recordedTasks(context);
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        ((TaskRunCommand)
                                cmd.getSubcommands()
                                        .get("task")
                                        .getSubcommands()
                                        .get("start")
                                        .getCommand())
                        .detector =
                adapters;
        final List<String> all = new ArrayList<>(List.of("task", "start", "shell"));
        all.addAll(List.of(args));
        all.addAll(List.of("--repository", "uc"));
        return cmd.execute(all.toArray(new String[0]));
    }

    @Test
    void aStartPlacesTheSettingsTheToolsAdapterWritesInTheTaskUsersHome(@TempDir Path dir)
            throws IOException {

        // The adapter is asked with the project's repository and the block it keeps for it, and
        // what it answers lands in the task user's home, owner-only where it says so.
        final PoreloContext context = countingContext(dir);
        installedAdapter(context, "maven");
        final List<String> asked = new ArrayList<>();
        final EcosystemDetector adapters =
                new EcosystemDetector() {
                    @Override
                    public org.fuin.porelo.ecosystem.api.Detection detect(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    plugin,
                            final Path checkout,
                            final Path home) {
                        throw new AssertionError("a start with a project file detects nothing");
                    }

                    @Override
                    public List<org.fuin.porelo.ecosystem.api.File> configure(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    plugin,
                            final List<org.fuin.porelo.ecosystem.api.Repository> repositories,
                            final org.fuin.porelo.ecosystem.api.Extension extension,
                            final org.fuin.porelo.wire.LimitFactors limits) {
                        asked.add(plugin.name() + " " + repositories + " " + extension.values());
                        return List.of(
                                new org.fuin.porelo.ecosystem.api.File(
                                        ".m2/settings.xml", "<settings/>", true));
                    }
                };
        final Path said = dir.resolve("podman.said");
        final Path podman = dir.resolve("logging-podman");
        Files.writeString(
                podman,
                "#!/bin/sh\nprintf '%s\\n' \"$*\" >> " + shellArgument(said.toString()) + "\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        // A start waits for its gate: the stand-in records its pid as the gate does.
        final Path helpers = HelperStandIn.write(dir.resolve("helpers"), true);
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        final int started;
        try {
            projectFile(dir, WITH_TOOL_REPOSITORY);
            started = startWithAdapters(context, adapters, "-p", "uc", "--agent", "preview");
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers.getParent());
        }

        assertThat(started).as("started: %s", err).isZero();
        assertThat(asked)
                .as("the adapter is asked once, with the URL as written and its block")
                .containsExactly(
                        "maven [Repository[name=corp, url=https://repo.example.org/maven/]]"
                                + " {mirrorOf={corp=*}}");
        final List<String> lines = Files.readAllLines(said);
        assertThat(lines)
                .as("its file is written in the task user's home: %s", lines)
                .anyMatch(line -> line.endsWith(" tee /home/agent/.m2/settings.xml"));
        assertThat(lines)
                .as("for that user alone: %s", lines)
                .anyMatch(line -> line.endsWith(" chmod 600 /home/agent/.m2/settings.xml"));
    }

    @Test
    void anAdapterThatRefusesStopsTheStartBeforeAnythingIsMadeInPorelosOwnWords(@TempDir Path dir)
            throws IOException {

        // Its words are a stranger's: the refusal names the adapter and what to do instead.
        final PoreloContext context = countingContext(dir);
        installedAdapter(context, "maven");
        final EcosystemDetector adapters =
                new EcosystemDetector() {
                    @Override
                    public org.fuin.porelo.ecosystem.api.Detection detect(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    plugin,
                            final Path checkout,
                            final Path home) {
                        throw new AssertionError("a start with a project file detects nothing");
                    }

                    @Override
                    public List<org.fuin.porelo.ecosystem.api.File> configure(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    plugin,
                            final List<org.fuin.porelo.ecosystem.api.Repository> repositories,
                            final org.fuin.porelo.ecosystem.api.Extension extension,
                            final org.fuin.porelo.wire.LimitFactors limits) {
                        throw new org.fuin.porelo.ecosystem.api.EcosystemRefused(
                                org.fuin.porelo.ecosystem.api.EcosystemRefused.Reason.UNREADABLE,
                                "the adapter's own words");
                    }
                };
        projectFile(dir, WITH_TOOL_REPOSITORY);

        final int started = startWithAdapters(context, adapters, "-p", "uc", "--agent", "preview");

        assertThat(started).as("refused: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .as("the refusal names the adapter and what to do, never its words")
                .contains("'maven'", "extensions.maven", "nothing was created")
                .doesNotContain("the adapter's own words");
        assertThat(runner.lines())
                .as("no container is made for it")
                .noneMatch(line -> line.contains(" create ") || line.contains(" build "));
        assertThat(context.paths().messaging().mailbox("porelo-uc-shell"))
                .as("nor is its conversation enrolled")
                .doesNotExist();
    }

    /** A private key's header, built here so this file is no finding of any scanner. */
    private static final String KEY_HEADER = "-----BEGIN " + "OPENSSH PRIVATE KEY-----";

    /** The digest the scan keeps for the key at deploy/key:1: its file's blob and the match. */
    private static String keyDigest(Path dir) throws IOException {
        final String blob = git(dir.resolve("upstream"), "rev-parse", "HEAD:deploy/key").strip();
        return org.fuin.porelo.gate.SecretScan.digest(blob + "\0" + KEY_HEADER);
    }

    /**
     * Starts the shell of a project whose mirror's tree holds a private key at deploy/key:1, under
     * the project's {@code secrets}.
     */
    private int startWithAKeyInTheTree(Path dir, String secrets, boolean acknowledged)
            throws IOException {
        final String file =
                changedRepositoryImage(
                        dir,
                        "image:\n  from: ubuntu:24.04\n",
                        "image:\n  from: ubuntu:24.04\n  run: RUN true\n");
        final PoreloContext context = repositoryImageContext(dir);
        final Path projectFile = ProjectSource.resolve(context, file).file();
        Files.writeString(
                projectFile,
                Files.readString(projectFile)
                        .replace(
                                "  security_class: \"guarded\"",
                                "  security_class: \"guarded\"\n  secrets: \"" + secrets + "\""));
        // Committed at the upstream: the start's fetch brings it into the mirror the task reads.
        final Path upstream = dir.resolve("upstream");
        Files.createDirectories(upstream.resolve("deploy"));
        Files.writeString(upstream.resolve("deploy/key"), KEY_HEADER + "\nb3BlbnNzaC1rZXkt\n");
        git(upstream, "add", "deploy/key");
        git(upstream, "commit", "-q", "-m", "a key");
        if (acknowledged) {
            SecretsKnown.of(context, "uc")
                    .add(
                            "uc",
                            new org.fuin.porelo.gate.SecretScan.Finding(
                                    "deploy/key", 1, "private key", keyDigest(dir)));
        }
        return execute(context, "task", "start", "--attach", "shell", "--detach", "-p", file);
    }

    @Test
    void aProjectThatRefusesSecretsCreatesNoContainerForAWorkspaceHoldingOne(@TempDir Path dir)
            throws Exception {
        final int code = startWithAKeyInTheTree(dir, "refuse", false);

        assertThat(saidBy(dir, code))
                .isEqualTo(
                        """
                exit 65
                err:
                porelo: nothing was created: project 'uc' refuses a start whose workspace holds what looks like a credential (secrets: refuse)
                out:
                step      Reading the project and its source
                step      Checking the machine, the egress and the upstream
                task           shell
                project        uc
                repository     uc (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from porelo.yml at refs/heads/main of uc, as it stands before the fetch)
                task image     porelo/uc_uc
                subagents      none
                branch         porelo/shell
                step      Opening the vault and the task's credentials
                step      Bringing the gate's mirror up to its upstream
                starts from    main (the repository's default branch)
                secret         deploy/key:1  looks like a private key; the agent can read it
                               if it is none: porelo project secret-known uc deploy/key:1 --from main
                failed    Bringing the gate's mirror up to its upstream: porelo: nothing was created: project 'uc' refuses a start whose workspace holds what looks like a credential (secrets: refuse)
                """);
        assertThat(runner.lines())
                .as("no container for a refused workspace")
                .noneMatch(line -> line.contains("podman create"));
    }

    @Test
    void aStartRefusedAfterItKeptItsBaseTakesThatBaseAway(@TempDir Path dir) throws Exception {
        // Harm: a later task of the name is judged and reviewed against a base it never had.
        startWithAKeyInTheTree(dir, "refuse", false);
        final PoreloContext context = repositoryImageContext(dir);
        final Path projectFile = ProjectSource.resolve(context, "uc").file();
        final var project = ProjectReader.plain().read(projectFile);
        final org.fuin.porelo.gate.GitGate gate =
                GateSupport.gate(context, project, project.ownRepository(), null, null);
        gate.recordLanded(
                "earlier",
                "porelo/earlier",
                git(dir.resolve("upstream"), "rev-parse", "HEAD").strip());
        err.getBuffer().setLength(0);
        out.getBuffer().setLength(0);

        final StartResult ended =
                new TaskLaunch(
                                context,
                                LaunchRequest.builder()
                                        .task("next")
                                        .projectFile(projectFile)
                                        .agentName(null)
                                        .providerName(null)
                                        .credentialType(null)
                                        .tokenHours(8)
                                        .upstream(null)
                                        .noGate(false)
                                        .dryRun(false)
                                        .clearance("deny")
                                        .keep(false)
                                        .minutes(60)
                                        .repository("uc")
                                        .fromLanded(new LandedBase("earlier", null, null))
                                        .build(),
                                new StartSteps(step -> {}),
                                new HostPerson(context),
                                null)
                        .launch(
                                new PrintedNotices(
                                        new PrintWriter(out, true), new PrintWriter(err, true)),
                                running -> {
                                    throw new AssertionError("a refused launch must never start");
                                });

        assertThat(out.toString())
                .as("the start kept its base first: %s", err)
                .contains("starts from    porelo/earlier");
        assertThat(ended)
                .as("refused for the key: %s", err)
                .isInstanceOfSatisfying(
                        StartResult.Refused.class,
                        refused ->
                                assertThat(refused.reason()).isEqualTo(StartRefusal.SECRETS_FOUND));
        assertThat(gate.baseRef("next")).isNull();
    }

    @Test
    void aStartInAPullRequestRefusedAfterItKeptItsBaseTakesEverythingAway(@TempDir Path dir)
            throws Exception {
        // Harm: a later task of the name may replace commits on a branch it never went on in.
        startWithAKeyInTheTree(dir, "refuse", false);
        final PoreloContext context = repositoryImageContext(dir);
        final Path projectFile = ProjectSource.resolve(context, "uc").file();
        final var project = ProjectReader.plain().read(projectFile);
        final org.fuin.porelo.gate.GitGate gate =
                GateSupport.gate(context, project, project.ownRepository(), null, null);
        final Path upstream = dir.resolve("upstream");
        git(upstream, "branch", "porelo/old");
        final String head = git(upstream, "rev-parse", "HEAD").strip();
        final String before = git(gate.mirror(), "for-each-ref");

        assertThat(goingOn(context, projectFile, head, "porelo/old"))
                .as("refused for the key: %s", err)
                .isEqualTo(StartRefusal.SECRETS_FOUND);
        assertThat(out.toString())
                .as("the start kept its base first")
                .contains("starts from    porelo/old (the pull request it goes on in)");
        assertThat(git(gate.mirror(), "for-each-ref")).isEqualTo(before);

        assertThat(goingOn(context, projectFile, "a".repeat(40), "porelo/old"))
                .as("the branch moved since its forge answered: %s", err)
                .isEqualTo(StartRefusal.PULL_REQUEST_MOVED);
        assertThat(git(gate.mirror(), "for-each-ref")).isEqualTo(before);

        // Only the fetched branch shows that the repository is made of subtrees.
        git(upstream, "checkout", "-q", "porelo/old");
        final Path lib = Files.createDirectories(dir.resolve("lib"));
        git(lib, "init", "-q");
        git(lib, "commit", "--allow-empty", "-q", "-m", "Begin");
        Files.writeString(lib.resolve("lib.txt"), "lib");
        git(lib, "add", "lib.txt");
        git(lib, "commit", "-q", "-m", "Add a file");
        git(upstream, "subtree", "add", "-q", "--squash", "--prefix=lib", lib.toString(), "main");
        final String withLib = git(upstream, "rev-parse", "HEAD").strip();
        git(upstream, "checkout", "-q", "-");
        assertThat(goingOn(context, projectFile, withLib, "porelo/old"))
                .as("made of subtrees: %s", err)
                .isEqualTo(StartRefusal.WRONG_USE);
        assertThat(git(gate.mirror(), "for-each-ref")).isEqualTo(before);
        assertThat(runner.lines()).noneMatch(line -> line.contains("podman create"));
    }

    private StartRefusal goingOn(
            final PoreloContext context,
            final Path projectFile,
            final String head,
            final String branch) {
        err.getBuffer().setLength(0);
        out.getBuffer().setLength(0);
        final LaunchRequest asked =
                LaunchRequest.builder()
                        .task("next")
                        .projectFile(projectFile)
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(false)
                        .minutes(60)
                        .repository("uc")
                        .goesOnIn("https://forge.example/uc/uc/pull/7")
                        .build();
        final StartResult ended =
                new TaskLaunch(
                                context,
                                asked,
                                new StartSteps(step -> {}),
                                LaunchOptions.builder(asked)
                                        .readingPullRequests(
                                                (of, at, address) ->
                                                        new org.fuin.porelo.app.model.GoesOnIn(
                                                                branch, head))
                                        .build())
                        .launch(
                                new PrintedNotices(
                                        new PrintWriter(out, true), new PrintWriter(err, true)),
                                running -> {
                                    throw new AssertionError("a refused launch must never start");
                                });
        return ((StartResult.Refused) ended).reason();
    }

    @Test
    void aProjectThatWarnsSaysTheFindingAndStarts(@TempDir Path dir) throws Exception {
        final int code = startWithAKeyInTheTree(dir, "warn", false);

        assertThat(code).as("started: %s", err).isZero();
        assertThat(out.toString())
                .contains("secret         deploy/key:1  looks like a private key")
                .doesNotContain("PRIVATE KEY");
        assertThat(runner.lines()).anyMatch(line -> line.contains("podman create"));

        // The command the line named takes the place the scan finds, and no other.
        out.getBuffer().setLength(0);
        assertThat(
                        execute(
                                repositoryImageContext(dir),
                                "project",
                                "secret-known",
                                "uc",
                                "deploy/key:2"))
                .as("nothing there: %s", err)
                .isEqualTo(65);
        assertThat(
                        execute(
                                repositoryImageContext(dir),
                                "project",
                                "secret-known",
                                "uc",
                                "deploy/key:1"))
                .as("acknowledged: %s", err)
                .isZero();
        assertThat(out.toString()).contains("known     uc deploy/key:1 (private key)");
        assertThat(
                        SecretsKnown.of(repositoryImageContext(dir), "uc")
                                .unknown(
                                        "uc",
                                        List.of(
                                                new org.fuin.porelo.gate.SecretScan.Finding(
                                                        "deploy/key",
                                                        1,
                                                        "private key",
                                                        keyDigest(dir)))))
                .isEmpty();
    }

    @Test
    void aFindingAcknowledgedOnTheHostIsNotSaidAndDoesNotRefuse(@TempDir Path dir)
            throws Exception {
        final int code = startWithAKeyInTheTree(dir, "refuse", true);

        assertThat(code).as("acknowledged: %s", err).isZero();
        assertThat(out.toString()).doesNotContain("deploy/key");
    }

    private static final String PULL_REQUEST = "https://forge.example.org/uc/web/pull/7";

    @Test
    void aStartAtAPullRequestOfAForgeThisMachineDoesNotKnowIsRefusedByNameBeforeAnythingIsMade(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--right",
                        "reply",
                        "--place",
                        PULL_REQUEST,
                        "--detach",
                        "-p",
                        projectFile(
                                dir,
                                MINIMAL.replace(
                                        "  security_class: \"guarded\"\n",
                                        "  security_class: \"guarded\"\n"
                                                + "  upstream: \"https://forge.example.org/uc/web.git\"\n")));

        assertThat(code).as("an unknown forge is unavailable here: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .as("the refusal's name and the host")
                .contains("UnknownForge")
                .contains("forge.example.org");
        assertThat(runner.lines())
                .as("a refused place makes no image or container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @Test
    void theTasksOwnPullRequestWhenNoneIsOpenFromItsBranchIsRefusedByName(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--place",
                        "own",
                        "--detach",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("no pull request of its own: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .as("the refusal's name and the task's branch")
                .contains("NoPullRequest")
                .contains("porelo/shell");
        assertThat(runner.lines())
                .as("nothing is made")
                .noneMatch(line -> line.contains("podman create"));
    }

    /** Makes the task {@code shell} and leaves it stopped, as the runtime lists it. */
    private void stoppedTask(PoreloContext context, String project) {
        execute(context, "task", "start", "--attach", "shell", "--detach", "-p", project);
        runner.answering(
                "ps",
                "porelo-uc_shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordedTasks(context);
        runner.answering("{{.Id}}", String.valueOf(context.recordedId("porelo-uc_shell")));
        err.getBuffer().setLength(0);
    }

    /** Starts the stopped task {@code shell} at its own pull request, naming {@code more}. */
    private int startAtOwnPullRequest(PoreloContext context, String project, String... more) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "shell",
                                "--project",
                                project,
                                "--place",
                                "own",
                                "--detach",
                                "--prompt",
                                "x"));
        arguments.addAll(List.of(more));
        return cmd.execute(arguments.toArray(String[]::new));
    }

    @ParameterizedTest(name = "repository named: \"{0}\"")
    @ValueSource(strings = {"", "uc"})
    void aStartOfAnExistingTaskAtItsOwnPullRequestIsRefusedWhenNoneIsOpenWhateverItNames(
            String named, @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        final String project = projectFile(dir, MINIMAL);
        stoppedTask(context, project);
        final int before = runner.lines().size();

        final int code =
                named.isEmpty()
                        ? startAtOwnPullRequest(context, project)
                        : startAtOwnPullRequest(context, project, "-r", named);

        assertThat(code).as("no pull request of its own: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .as("the refusal's name and the task's branch")
                .contains("NoPullRequest")
                .contains("porelo/shell");
        assertThat(runner.lines().subList(before, runner.lines().size()))
                .as("the agent does not run at a place that does not exist")
                .noneMatch(line -> line.contains("podman start") || line.contains("podman exec"));
    }

    @Test
    void aStartOfAnExistingTaskWhoseRuntimeListingFailsIsNeverCheckedAsIfItWereNew(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        final String project = projectFile(dir, MINIMAL);
        stoppedTask(context, project);
        runner.failing("ps", 125, "podman is down");
        final int before = runner.lines().size();

        assertThatThrownBy(() -> TaskBranch.recorded(context, dir.resolve("project.yml"), "shell"))
                .as("the lookup refuses rather than answering 'no such task'")
                .isInstanceOf(TaskBranch.Unreadable.class)
                .hasMessageContaining("could not be looked up");
        final int code = startAtOwnPullRequest(context, project);

        assertThat(code).as("the start ends loudly: %s", err).isNotZero();
        assertThat(runner.lines().subList(before, runner.lines().size()))
                .as("nothing is started")
                .noneMatch(line -> line.contains("podman start") || line.contains("podman exec"));
    }

    @Test
    void aRightOrPlaceOfAnotherShapeIsRefusedAsTypedBeforeAnythingIsMade(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        final String project = projectFile(dir, MINIMAL);
        for (final List<String> typed :
                List.of(
                        List.of("--right", "owner"),
                        List.of("--place", "elsewhere"),
                        List.of("--place", "push:"),
                        List.of("--place", "push:Not A Name"),
                        List.of("--place", "http://forge.example.org/uc/web/pull/7"),
                        List.of("--place", PULL_REQUEST + "?x=1"),
                        List.of("--place", PULL_REQUEST, "--no-gate"))) {
            final List<String> args =
                    new ArrayList<>(List.of("task", "start", "--detach", "-p", project));
            args.addAll(typed);

            assertThat(execute(context, args.toArray(new String[0])))
                    .as("%s is refused as typed: %s", typed, err)
                    .isEqualTo(64);
        }
        assertThat(err.toString())
                .as("each names its option, the gone ones as unknown")
                .contains("--right", "--place");
        assertThat(runner.lines())
                .as("nothing is made")
                .noneMatch(line -> line.contains("podman create"));
    }

    @Test
    void roleReadsAndWriteAsAreOptionsTaskStartDoesNotHave(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        final String project = projectFile(dir, MINIMAL);
        for (final List<String> typed :
                List.of(
                        List.of("--role", "author"),
                        List.of("--reads", "other"),
                        List.of("--write-as", "review"),
                        List.of("--write-as", "author", "--place", PULL_REQUEST))) {
            final List<String> args =
                    new ArrayList<>(List.of("task", "start", "--detach", "-p", project));
            args.addAll(typed);

            assertThat(execute(context, args.toArray(new String[0])))
                    .as("%s is an unknown option: %s", typed, err)
                    .isEqualTo(64);
        }
        assertThat(err.toString())
                .as("each named as no option of the command")
                .contains("'--role' is not an option of 'porelo task start'")
                .contains("'--reads' is not an option of 'porelo task start'")
                .contains("'--write-as' is not an option of 'porelo task start'");
        assertThat(runner.lines())
                .as("nothing is made")
                .noneMatch(line -> line.contains("podman create"));
    }

    @Test
    void aJudgmentOverItsOwnPushIsAStartRuleBrokenAndNothingIsCreated(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--right",
                        "reject",
                        "--place",
                        "push:shell",
                        "--detach",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("a judgment over its own work: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("the rule and the part, in the item's words")
                .contains("porelo: StartRuleBroken: rejectOverOwnWork (own)")
                .contains("nothing was created");
        assertThat(runner.lines())
                .as("nothing is made")
                .noneMatch(line -> line.contains("podman create"));
    }

    @Test
    void anotherTasksPushNamingNoRightIsRefusedByTheRuleBeforeAnythingIsMade(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--place",
                        "push:other",
                        "--detach",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("another task's work, no right named: %s", err).isEqualTo(64);
        assertThat(err.toString())
                .as("the rule, in the item's words")
                .contains("porelo: StartRuleBroken: foreignWorkNamesNoRights (rights)")
                .contains("nothing was created");
        assertThat(runner.lines())
                .as("nothing is made")
                .noneMatch(line -> line.contains("podman create"));
    }

    @Test
    void aTaskNamingItsOwnPushStartsThereAndRecordsTheDefaultParts(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--place",
                        "push:shell",
                        "--attach",
                        "shell",
                        "--detach",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("an author at its own push starts: %s", err).isZero();
        final RunPlace recorded =
                RunPlace.readFrom(context.paths().tasks().containerState("porelo-uc_shell"));
        assertThat(recorded).as("the recorded place").isNotNull();
        assertThat(recorded.parts()).as("its parts").isEqualTo(TaskParts.ownWork());
        assertThat(recorded.name()).as("its own push").isEqualTo("shell");
    }

    @Test
    void aStartWhoseTaskCannotBeLookedUpAtAPlaceIsRefusedAsItsRecordUnreadable(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        // A record whose sidecar cannot be read: the task's identity is refused as invalid.
        final Path record =
                Files.createDirectories(context.paths().tasks().taskRecord("porelo-uc_shell"));
        Files.writeString(record.resolve("sidecar.json"), "not json");

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "shell",
                        "--place",
                        "push:shell",
                        "--detach",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(code).as("said: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .startsWith(
                        "porelo: PlaceUnreadable: Unreachable, its identity record cannot be read: ")
                .contains("porelo-uc_shell/sidecar.json cannot be read");
        assertThat(refusedWith).containsExactly(StartRefusal.RECORD_UNREADABLE);
        assertThat(runner.lines())
                .as("nothing is made")
                .noneMatch(line -> line.contains("podman create") || line.contains("podman build"));
    }

    // Harm: a person starts a task of their own while the host is taken down.
    @Test
    void anAttendedCommandIsHeldForDownBeforeReadingAProject(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        new StartsHolds(context).changeHost(java.util.Set.of(StartsHolds.DOWN), java.util.Set.of());

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "-p",
                        dir.resolve("missing-project.yml").toString());

        assertThat(code).as(err.toString()).isEqualTo(75);
        assertThat(refusedWith).containsExactly(StartRefusal.STARTS_HELD);
        assertThat(err.toString())
                .contains("the host is being taken down", "starts go on after its up");
        assertThat(runner.lines()).noneMatch(line -> line.contains("podman create"));
    }

    // Harm: a lock alone, or a down already released, keeps a person's own start back.
    @Test
    void anAttendedCommandRunsWithLockAloneAndAfterDownIsReleased(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        final StartsHolds holds = new StartsHolds(context);
        holds.changeHost(java.util.Set.of(StartsHolds.LOCK), java.util.Set.of());
        final String project = projectFile(dir, MINIMAL);

        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                "first",
                                "--attach",
                                "shell",
                                "--detach",
                                "-p",
                                project))
                .as(err.toString())
                .isZero();
        holds.changeHost(java.util.Set.of(StartsHolds.DOWN), java.util.Set.of());
        holds.changeHost(java.util.Set.of(), java.util.Set.of(StartsHolds.DOWN));
        assertThat(
                        execute(
                                context,
                                "task",
                                "start",
                                "second",
                                "--attach",
                                "shell",
                                "--detach",
                                "-p",
                                project))
                .as(err.toString())
                .isZero();
        assertThat(runner.lines().stream().filter(line -> line.contains("podman create")))
                .hasSize(2);
    }

    // Harm: a person brings a stopped task back while the host is taken down.
    @Test
    void anAttendedStoppedTaskRunsAfterTheDownIsReleased(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        final String id = "a".repeat(64);
        TaskIdentityFixture.record(context.paths(), "porelo-uc_shell", "uc", "shell", id);
        LegacyTaskFixture.resolverAndProxy(
                context.paths().tasks().containerState("porelo-uc_shell"),
                context.paths().tasks().taskRecord("porelo-uc_shell"));
        existing("porelo-uc_shell\tExited (0)\t\t\tuc\tguarded\tuc\t\t" + id + "\tshell\n");
        runner.answering("{{.Id}}", id);
        final StartsHolds holds = new StartsHolds(context);
        holds.changeHost(java.util.Set.of(StartsHolds.LOCK, StartsHolds.DOWN), java.util.Set.of());
        final String project = projectFile(dir, MINIMAL);

        assertThat(startAt(context, true, "-p", project)).as(err.toString()).isEqualTo(75);
        assertThat(execCalls).isEmpty();
        holds.changeHost(java.util.Set.of(), java.util.Set.of(StartsHolds.DOWN));
        assertThat(startAt(context, true, "-p", project)).as(err.toString()).isZero();
        assertThat(execCalls).hasSize(1);
        assertThat(runner.lines()).noneMatch(line -> line.contains("podman create"));
    }

    // A hold arriving during a long image build must be checked at the last creation gate.
    @ParameterizedTest
    @ValueSource(strings = {"build", "create"})
    void anAttendedStartChecksDownAgainAtItsContainerGate(String during, @TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        final Path hold = context.paths().tasks().startsHost();
        final var written = new java.util.concurrent.atomic.AtomicBoolean();
        beforeEachCommand =
                command -> {
                    if (command.arguments().contains(during)
                            && written.compareAndSet(false, true)) {
                        try {
                            // Direct file replacement also exercises a hold rewritten past the
                            // gate's lock.
                            Files.createDirectories(hold.getParent());
                            Files.writeString(
                                    hold,
                                    "{\"id\":\"host-test\",\"since\":\"\",\"by\":\"host:porelo-host\",\"reasons\":[\"down\"]}");
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                    }
                };

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "--attach",
                        "shell",
                        "--detach",
                        "-p",
                        projectFile(dir, MINIMAL));

        assertThat(written).as("the image/container boundary was reached").isTrue();
        assertThat(code).as(err.toString()).isEqualTo(75);
        assertThat(refusedWith).containsExactly(StartRefusal.STARTS_HELD);
        assertThat(err.toString()).contains("the host is being taken down");
        assertThat(runner.lines()).noneMatch(line -> line.contains("podman start"));
        if (during.equals("build")) {
            assertThat(runner.lines()).noneMatch(line -> line.contains("podman create"));
        } else {
            assertThat(runner.lines()).anyMatch(line -> line.contains("rm --force"));
        }
    }

    @Test
    void anAgentAttachedThroughPipesIsHeldLikeAnUnattendedStart(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        new TaskPanic(context).panic(false, "cli");
        final TaskRunCommand start = new TaskRunCommand().refusingTo(refusedWith::add);
        start.setContext(context);
        start.terminal = () -> false;
        final CommandLine cmd = new CommandLine(start);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        final int code =
                cmd.execute("piped", "-p", projectFile(dir, MINIMAL), "--repository", "uc");

        assertThat(code).as("said: %s", err).isEqualTo(75);
        assertThat(err.toString()).contains("'porelo lift emergency' lets them go on");
        assertThat(refusedWith).containsExactly(StartRefusal.STARTS_HELD);
        assertThat(runner.lines())
                .as("nothing is made")
                .noneMatch(line -> line.contains("podman create") || line.contains("podman build"));
    }

    @Test
    void aBuildThatChecksNoStartsPartsRefusesEveryStartAsFailed(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        final TaskRunCommand start = new TaskRunCommand().refusingTo(refusedWith::add);
        start.setContext(context);
        start.terminal = () -> false;
        final CommandLine cmd = new CommandLine(start);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        final int code =
                cmd.execute(
                        "shell",
                        "-p",
                        projectFile(dir, MINIMAL),
                        "--repository",
                        "uc",
                        "--detach",
                        "--no-input");

        assertThat(code).as("said: %s", err).isEqualTo(70);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: this build checks no start's parts and place; nothing was created\n");
        assertThat(refusedWith).containsExactly(StartRefusal.START_FAILED);
        assertThat(runner.lines())
                .as("nothing is made")
                .noneMatch(line -> line.contains("podman create") || line.contains("podman build"));
    }

    @Test
    void aTaskBroughtBackAtAPlaceWhoseRunTheDaemonCannotBeginIsRefusedAsNotReached(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        // The stand-in runtime confirms it has no container for it, so its bring-back goes on
        // to its resume.
        runner.failing("{{.Id}}", 125, "Error: no such container");
        RunPlace.ownPush("uc", null, "shell")
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().containerState("porelo-uc-shell")));

        final int code = broughtBackAt(context, dir, "author");

        assertThat(code).as("said: %s", err).isEqualTo(69);
        assertThat(err.toString()).contains("porelod does not answer");
        assertThat(refusedWith).containsExactly(StartRefusal.RUN_PLACE_NOT_REACHED);
    }

    @Test
    void aNewTasksAgentThatEndsWith69IsShownAsItsRunAndEndsTheStartWith70(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = modelContext(dir, false);
        final String project = projectFile(dir, MINIMAL);
        ownMain(context, dir);
        final Path podman = dir.resolve("echoing-podman");
        // Only the agent's run ends with it; whatever else the start asks podman to run succeeds.
        Files.writeString(
                podman,
                "#!/bin/sh\necho \"$@\"\ncase \"$*\" in *\"/usr/local/bin/preview work\"*) exit 69 ;; esac\nexit 0\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final int code;
        try {
            code =
                    execute(
                            context,
                            "task",
                            "start",
                            "--agent",
                            "preview",
                            "--prompt",
                            "work",
                            "-p",
                            project);
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }

        assertThat(code)
                .as("a failed command, never the 69 of a start that was refused: %s", err)
                .isEqualTo(70);
        assertThat(out.toString())
                .contains("running   preview")
                .contains("failed    Running the agent")
                .contains("/usr/local/bin/preview work")
                .contains("output kept at ");
        assertThat(err.toString()).doesNotContain("nothing was created");
        assertThat(refusedWith).as("not refused").isEmpty();
    }

    /** The exit code, then what the error stream and the output said, the test's folder named. */
    private String saidBy(final Path dir, final int code) {
        return ("exit " + code + "\nerr:\n" + err + "out:\n" + out)
                .replace(dir.toString(), "<dir>")
                .replaceAll("\\b[0-9a-f]{12,40}\\b", "<commit>");
    }

    /** The reason a start was refused for. */
    private static StartRefusal reasonOf(final StartResult ended) {
        return ((StartResult.Refused) ended).reason();
    }

    /** Records {@code branch} as the forge branch of the task {@code container} already holds. */
    static void holdingBranch(
            final PoreloContext context, final String container, final String branch)
            throws IOException {
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        null,
                        org.fuin.porelo.wire.TaskMode.SHELL,
                        null,
                        null,
                        "2026-10-31T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        branch,
                        0,
                        null,
                        "",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false)
                .writeTo(
                        Files.createDirectories(context.paths().tasks().containerState(container)));
    }

    @Test
    void aBranchAnotherTaskOfTheProjectHoldsRefusesTheStartBeforeItsWorkspaceOpens(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        final String file = projectFile(dir, MINIMAL);
        runner.answering(
                "ps", "porelo-uc_other\tUp 4 minutes\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        holdingBranch(context, "porelo-uc_other", "porelo/shell");

        final int code =
                execute(context, "task", "start", "--attach", "shell", "--detach", "-p", file);

        assertThat(saidBy(dir, code))
                .isEqualTo(
                        """
                exit 64
                err:
                porelo: the task's branch 'porelo/shell' is porelo-uc_other's already, and two tasks would pass their work on onto one; name another with --branch or other values
                porelo: nothing was created
                out:
                step      Reading the project and its source
                step      Checking the machine, the egress and the upstream
                task           shell
                project        uc
                repository     uc (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (uc))
                task image     porelo/uc
                subagents      none
                branch         porelo/shell
                step      Opening the vault and the task's credentials
                step      Bringing the gate's mirror up to its upstream
                failed    Bringing the gate's mirror up to its upstream: porelo: the task's branch 'porelo/shell' is porelo-uc_other's already, and two tasks would pass their work on onto one; name another with --branch or other values
                """);
        assertThat(runner.lines())
                .as("nothing is built or made for it")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @Test
    void earlierWorkOfTheTasksNameWaitingAtItsGateRefusesTheStart(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir, true);
        final Path upstream = Files.createDirectories(dir.resolve("upstream"));
        git(upstream, "init", "-q", "-b", "main");
        Files.writeString(upstream.resolve("README.md"), "the project\n");
        git(upstream, "add", "README.md");
        git(upstream, "commit", "-q", "-m", "initial");
        final String file =
                projectFile(
                        dir,
                        MINIMAL.replace(
                                "  security_class: \"guarded\"",
                                "  security_class: \"guarded\"\n  upstream: \"file://%s\""
                                        .formatted(upstream)));
        final var project = ProjectReader.plain().read(dir.resolve("project.yml"));
        final var own = project.ownRepository();
        final org.fuin.porelo.gate.GitGate gate =
                GateSupport.gate(context, project, own, null, null);
        gate.initialize();
        final String commit = git(upstream, "rev-parse", "HEAD");
        gate.recordLanded("shell", "porelo/shell", commit);
        final Path work = dir.resolve("agent-work");
        git(dir, "clone", "-q", upstream.toString(), work.toString());
        git(work, "commit", "--allow-empty", "-q", "-m", "unreviewed");
        git(
                work,
                "push",
                "-q",
                GateSupport.mirror(context, project, own).toString(),
                "HEAD:refs/porelo/incoming/shell");

        final int code =
                execute(context, "task", "start", "--attach", "shell", "--detach", "-p", file);

        assertThat(saidBy(dir, code))
                .isEqualTo(
                        """
                exit 65
                err:
                porelo: work of an earlier task called shell waits at the gate (<commit> unreviewed): review it, then approve with 'porelo gate approve --project uc --repository uc --commit <commit> shell' or reject with 'porelo gate reject', or start under another name
                porelo: nothing was created
                out:
                step      Reading the project and its source
                step      Checking the machine, the egress and the upstream
                task           shell
                project        uc
                repository     uc (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (uc), as it stands before the fetch)
                task image     porelo/uc
                subagents      none
                branch         porelo/shell
                step      Opening the vault and the task's credentials
                step      Bringing the gate's mirror up to its upstream
                failed    Bringing the gate's mirror up to its upstream: porelo: work of an earlier task called shell waits at the gate (<commit> unreviewed): review it, then approve with 'porelo gate approve --project uc --repository uc --commit <commit> shell' or reject with 'porelo gate reject', or start
                """);
        assertThat(runner.lines())
                .as("nothing is built or made for it")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @Test
    void aReadOnlyStartOfARepositoryNothingReadsIsRefusedForHavingNothingToRead(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        final String project = projectFile(dir, WITH_BACKEND);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "analysis",
                        "--read-only",
                        "--repository",
                        "backend",
                        "--attach",
                        "shell",
                        "-p",
                        project);

        assertThat(saidBy(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: repository 'backend' is not read, and the task starts without it: the mirror's main holds no commit yet, and it has no main
                porelo: repository 'backend' could not be read here, so this task would have nothing to read; fix what is said above and start again
                porelo: nothing was created
                out:
                step      Reading the project and its source
                step      Checking the machine, the egress and the upstream
                task           analysis
                project        uc
                repository     backend
                security class guarded
                base image     ubuntu:24.04  (from the project's image (uc))
                task image     porelo/uc
                subagents      none
                step      Opening the vault and the task's credentials
                step      No conversation: the start named none, so the task works on its own
                step      Bringing the gate's mirror up to its upstream
                failed    Bringing the gate's mirror up to its upstream: porelo: repository 'backend' is not read, and the task starts without it: the mirror's main holds no commit yet, and it has no main
                """);
    }

    @Test
    void aStartReadingEveryRepositoryWhenNoneCanBeReadIsRefusedForHavingNothingToRead(
            @TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        final String project = projectFile(dir, WITH_BACKEND);

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "analysis",
                        "--all-repositories",
                        "--attach",
                        "shell",
                        "-p",
                        project);

        assertThat(saidBy(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: repository 'uc' is not read, and the task starts without it: the mirror's main holds no commit yet, and it has no main
                porelo: repository 'backend' is not read, and the task starts without it: the mirror's main holds no commit yet, and it has no main
                porelo: no repository of 'uc' could be read here, so this task would have nothing to read; fix what is said above and start again
                porelo: nothing was created
                out:
                step      Reading the project and its source
                step      Checking the machine, the egress and the upstream
                task           analysis
                project        uc
                repository     uc (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (uc))
                task image     porelo/uc
                subagents      none
                step      Opening the vault and the task's credentials
                step      No conversation: the start named none, so the task works on its own
                step      Bringing the gate's mirror up to its upstream
                failed    Bringing the gate's mirror up to its upstream: porelo: repository 'uc' is not read, and the task starts without it: the mirror's main holds no commit yet, and it has no main
                """);
    }

    @Test
    void aReadOnlyStartOfARepositoryHoldingAKeyIsRefusedForTheSecret(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        final String project =
                projectFile(
                        dir,
                        MINIMAL.replace(
                                "  security_class: \"guarded\"",
                                "  security_class: \"guarded\"\n  secrets: \"refuse\""));
        final Path upstream = Files.createDirectories(dir.resolve("upstream"));
        git(upstream, "init", "-q", "-b", "main");
        Files.createDirectories(upstream.resolve("deploy"));
        Files.writeString(upstream.resolve("deploy/key"), KEY_HEADER + "\nb3BlbnNzaC1rZXkt\n");
        git(upstream, "add", "deploy/key");
        git(upstream, "commit", "-q", "-m", "a key");
        final var read = ProjectReader.plain().read(dir.resolve("project.yml"));
        final Path mirror = GateSupport.mirror(context, read, read.ownRepository());
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", upstream.toString(), mirror.toString());

        final int code =
                execute(
                        context,
                        "task",
                        "start",
                        "analysis",
                        "--read-only",
                        "--attach",
                        "shell",
                        "-p",
                        project);

        assertThat(saidBy(dir, code))
                .isEqualTo(
                        """
                exit 65
                err:
                porelo: nothing was created: project 'uc' refuses a start whose workspace holds what looks like a credential (secrets: refuse)
                out:
                step      Reading the project and its source
                step      Checking the machine, the egress and the upstream
                task           analysis
                project        uc
                repository     uc (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (uc))
                task image     porelo/uc
                subagents      none
                step      Opening the vault and the task's credentials
                step      No conversation: the start named none, so the task works on its own
                step      Bringing the gate's mirror up to its upstream
                read      uc at <commit> into /workspace/uc
                secret         deploy/key:1  looks like a private key; the agent can read it
                               if it is none: porelo project secret-known uc deploy/key:1
                failed    Bringing the gate's mirror up to its upstream: porelo: nothing was created: project 'uc' refuses a start whose workspace holds what looks like a credential (secrets: refuse)
                """);
    }

    @Test
    void anImageTheFetchBroughtThatNobodyAllowedRefusesTheStartAfterNamingItsLines(
            @TempDir Path dir) throws Exception {
        final PoreloContext context = repositoryImageContext(dir);
        final Path upstream = Files.createDirectories(dir.resolve("upstream"));
        git(upstream, "init", "-q", "-b", "main");
        Files.writeString(
                upstream.resolve("porelo.yml"),
                "image:\n  from: ubuntu:24.04\n  run: RUN echo upstream-line\n");
        git(upstream, "add", "porelo.yml");
        git(upstream, "commit", "-q", "-m", "an image");
        final String file =
                projectFile(
                        dir,
                        MINIMAL.replace(
                                "  security_class: \"guarded\"",
                                "  security_class: \"guarded\"\n  upstream: \"file://%s\""
                                        .formatted(upstream)));

        final int code =
                execute(context, "task", "start", "--attach", "shell", "--detach", "-p", file);

        assertThat(saidBy(dir, code))
                .isEqualTo(
                        """
                exit 64
                err:
                porelo: the porelo.yml at refs/heads/main of uc adds to the image of uc what this machine has not allowed: + image.run[1] = RUN echo upstream-line. Run 'porelo task start' at a terminal to be asked, or allow them in the window
                porelo: nothing was created
                out:
                step      Reading the project and its source
                step      Checking the machine, the egress and the upstream
                task           shell
                project        uc
                repository     uc (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (uc), as it stands before the fetch)
                task image     porelo/uc
                subagents      none
                branch         porelo/shell
                step      Opening the vault and the task's credentials
                step      Bringing the gate's mirror up to its upstream
                starts from    main (the repository's default branch)
                setting        + image.run[1] = RUN echo upstream-line
                failed    Bringing the gate's mirror up to its upstream: the porelo.yml at refs/heads/main of uc adds to the image of uc what this machine has not allowed: + image.run[1] = RUN echo upstream-line. Run 'porelo task start' at a terminal to be asked, or allow them in the window
                """);
        assertThat(runner.lines())
                .as("nothing is built or made for it")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }

    @Test
    void anImageFileTheFetchBroughtThatTheProjectCannotTakeRefusesTheStart(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = repositoryImageContext(dir);
        final Path upstream = Files.createDirectories(dir.resolve("upstream"));
        git(upstream, "init", "-q", "-b", "main");
        Files.writeString(upstream.resolve("porelo.yml"), "egress: {}\n");
        git(upstream, "add", "porelo.yml");
        git(upstream, "commit", "-q", "-m", "a file");
        final String file =
                projectFile(
                        dir,
                        MINIMAL.replace(
                                "  security_class: \"guarded\"",
                                "  security_class: \"guarded\"\n  upstream: \"file://%s\""
                                        .formatted(upstream)));

        final int code =
                execute(context, "task", "start", "--attach", "shell", "--detach", "-p", file);

        assertThat(saidBy(dir, code))
                .isEqualTo(
                        """
                exit 64
                err:
                porelo: porelo.yml at refs/heads/main of uc:1: 'egress' cannot be set here; only image may be set here
                porelo: nothing was created
                out:
                step      Reading the project and its source
                step      Checking the machine, the egress and the upstream
                task           shell
                project        uc
                repository     uc (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (uc), as it stands before the fetch)
                task image     porelo/uc
                subagents      none
                branch         porelo/shell
                step      Opening the vault and the task's credentials
                step      Bringing the gate's mirror up to its upstream
                starts from    main (the repository's default branch)
                failed    Bringing the gate's mirror up to its upstream: porelo: porelo.yml at refs/heads/main of uc:1: 'egress' cannot be set here; only image may be set here
                """);
        assertThat(runner.lines())
                .as("nothing is built or made for it")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }
}
