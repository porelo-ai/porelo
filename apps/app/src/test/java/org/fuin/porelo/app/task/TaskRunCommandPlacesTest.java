package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.HelperStandIn;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.PlacedFixture;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.certify.OrganizationHostPin;
import org.fuin.porelo.app.certify.RemoteStart;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.SecretsKnown;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.taskstate.TaskGiven;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.vault.CredentialChoice;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.TaskParts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/** Scenarios sharing the same command fixture. */
@org.junit.jupiter.api.extension.ExtendWith({OwnPorelo.class, NoPodman.class})
class TaskRunCommandPlacesTest extends TaskRunCommandSupport {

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

        // A key replaced in the agent's own program leaves the imported copy behind, and the task
        // then fails as an authentication error with no hint that an import would fix it.
        assertThat(
                        CredentialChoice.staleCredential(
                                new org.fuin.porelo.vault.VaultEntry("old-key", "api-key"),
                                org.fuin.porelo.agent.api.Credential.of("api-key", "new-key")))
                .isTrue();
    }

    @Test
    void offersNoRefreshOfASubscriptionSignIn() {

        // The agent's own program renews its token every few hours, and the import is refused.
        assertThat(
                        CredentialChoice.staleCredential(
                                new org.fuin.porelo.vault.VaultEntry("old-token", "oauth"),
                                org.fuin.porelo.agent.api.Credential.of("oauth", "new-token")))
                .isFalse();
    }

    @Test
    void saysNothingWhenTheCopyIsCurrentOrDeliberatelyDifferent() {

        // Three negatives, and the middle one matters most: storing a different kind on purpose is
        // not staleness, and warning about it every run would teach the operator to ignore it.
        assertThat(
                        CredentialChoice.staleCredential(
                                new org.fuin.porelo.vault.VaultEntry("same", "api-key"),
                                org.fuin.porelo.agent.api.Credential.of("api-key", "same")))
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
                porelo: the porelo.yml at refs/heads/main of uc asks for what this machine has not allowed for uc: + image.run[1] = RUN echo upstream-line. Run 'porelo task start' at a terminal to be asked, or allow them in the window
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
                failed    Bringing the gate's mirror up to its upstream: the porelo.yml at refs/heads/main of uc asks for what this machine has not allowed for uc: + image.run[1] = RUN echo upstream-line. Run 'porelo task start' at a terminal to be asked, or allow them in the window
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
                porelo: porelo.yml at refs/heads/main of uc:1: 'egress' cannot be set here; only image and view may be set here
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
                failed    Bringing the gate's mirror up to its upstream: porelo: porelo.yml at refs/heads/main of uc:1: 'egress' cannot be set here; only image and view may be set here
                """);
        assertThat(runner.lines())
                .as("nothing is built or made for it")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
    }
}
