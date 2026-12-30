package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.PlacedFixture;
import org.fuin.porelo.app.ProviderRecords;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.TestAgent;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.AgentWake;
import org.fuin.porelo.app.messaging.HostKinds;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.messaging.MessageRecord;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.taskstate.TaskDone;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/** Scenarios sharing the same command fixture. */
@org.junit.jupiter.api.extension.ExtendWith({OwnPorelo.class, NoPodman.class})
public class TaskRunCommandTest extends TaskRunCommandSupport {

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
        assertThat(
                        out.toString()
                                .lines()
                                .filter(line -> line.contains("not allowed on this machine yet")))
                .as("%s", out)
                .hasSize(1);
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
}
