package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.AgentChoiceTest;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.HostKinds;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.GoesOnIn;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.app.taskstate.TaskGiven;
import org.fuin.porelo.app.testsupport.PackagedFiles;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link StartCheck}, for the outcomes reachable without a running agent.
 *
 * <p>The rest - the provider refusals and the two credential ones - are tested where their rule
 * lives, in {@code SelectedProviderTest} and {@code CredentialWiringTest}, and end to end against a
 * real agent in the acceptance suite. Restating them here against a stand-in agent would test a
 * stand-in.
 */
class StartCheckTest {

    private PoreloContext context(Path dir) {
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

    @Test
    void anUpstreamNothingAnswersIsSaidWithOneFullStop(@TempDir Path dir) {
        final UpstreamProbe.Answer unreachable =
                UpstreamProbe.answer(
                        context(dir),
                        "ssh://git@127.0.0.1:2222/acme/shop.git",
                        "ssh: connect to host 127.0.0.1 port 2222: Connection refused");

        assertThat(unreachable.cause())
                .as("the probe's own sentence for a host nothing answers")
                .isEqualTo(UpstreamProbe.Cause.UNREACHABLE);
        assertThat(StartCheck.said(unreachable))
                .as("a sentence that has its full stop gets no second one")
                .isEqualTo(unreachable.detail())
                .doesNotContain("..");
        assertThat(
                        StartCheck.said(
                                new UpstreamProbe.Answer(
                                        UpstreamProbe.Cause.NOT_FOUND, "no repository there", "")))
                .as("a sentence without one gets it")
                .isEqualTo("no repository there.");
    }

    /** A request for a project file that is not there: each rule below refuses before it. */
    private static StartCheckRequest.Builder absent(final Path dir) {
        return StartCheckRequest.builder()
                .projectFile(dir.resolve("absent.yml"))
                .agentName(null)
                .providerName(null)
                .credentialType(null);
    }

    @Test
    void aStartThatReadsOneRepositoryAndEveryOneIsRefusedAsReadOnly(@TempDir Path dir) {
        final StartCheck.Result result =
                StartCheck.check(
                        context(dir), absent(dir).readOnly(true).allRepositories(true).build());

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.READ_ONLY_REFUSED);
    }

    @Test
    void refusedFilesAreSaidBeforeAStartThatReadsOneRepository(@TempDir Path dir) {
        final StartCheck.Result result =
                StartCheck.check(
                        context(dir),
                        absent(dir)
                                .readOnly(true)
                                .allRepositories(true)
                                .given(Map.of("a/b", "text"))
                                .build());

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.GIVEN_REFUSED);
    }

    @Test
    void aStartThatReadsEveryRepositoryNamingOneIsRefused(@TempDir Path dir) {
        final StartCheck.Result result =
                StartCheck.check(
                        context(dir), absent(dir).allRepositories(true).repository("uc").build());

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.ALL_REPOSITORIES_REFUSED);
    }

    @Test
    void saysSoWhenThereIsNoProjectFile(@TempDir Path dir) {

        // Checked first and cheaply: every other answer is about a run against a project, and
        // answering them for a project that is not there would be answering about nothing.
        final StartCheck.Result result =
                StartCheck.check(
                        context(dir),
                        StartCheckRequest.builder()
                                .projectFile(dir.resolve("absent.yml"))
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .build());

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.NO_PROJECT_FILE);
        assertThat(result.ready()).isFalse();
        assertThat(result.detail()).contains("absent.yml");
    }

    @Test
    void aValueTheProjectDoesNotAllowIsRefusedAsTheStartRefusesIt(@TempDir Path dir)
            throws Exception {

        // The daemon's CanStart and Start must not disagree: an interface offered a start here
        // would see it refused there.
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(
                project,
                "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "parameters:\n  type:\n    values: [feature, bugfix]\n");

        final StartCheck.Result result =
                StartCheck.check(
                        context(dir),
                        StartCheckRequest.builder()
                                .projectFile(project)
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .needsRepository(false)
                                .parameters(
                                        java.util.Map.of(
                                                "type",
                                                new org.fuin.porelo.core.project.Parameters.Given(
                                                        "hotfix", "command line")))
                                .build());

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.PARAMETER_REFUSED);
        assertThat(result.detail()).contains("[feature, bugfix]");
    }

    // Harm: a check that takes long does not say which of its parts waited.
    @Test
    void eachPartOfTheCheckHasItsLinesAndSaysWhichOneRefused(@TempDir Path dir) throws Exception {
        final Path project =
                Files.writeString(
                        dir.resolve("project.yml"),
                        "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                                + "image:\n  from: \"ubuntu:24.04\"\n"
                                + "repositories:\n  backend:\n"
                                + "parameters:\n  type:\n    values: [feature, bugfix]\n");

        assertThat(written(context(dir), project, "feature"))
                .containsExactly(
                        "step=1 task=- check-machine start",
                        "step=1 task=- check-machine end result=ok",
                        "step=2 task=- check-credentials start",
                        "step=2 task=- check-credentials end result=failed",
                        "step=3 task=- check-upstream start",
                        "step=3 task=- check-upstream end result=ok");
        assertThat(written(context(dir), project, "marker-value"))
                .containsExactly(
                        "step=1 task=- check-machine start",
                        "step=1 task=- check-machine end result=failed");
    }

    private static java.util.List<String> written(
            final PoreloContext context, final Path project, final String type) {
        final java.util.List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();
        try (org.fuin.porelo.core.process.StepLog.Installed _ =
                org.fuin.porelo.core.process.StepLog.install(
                        org.fuin.porelo.core.process.StepLog.of(
                                "porelod",
                                line ->
                                        lines.add(
                                                line.replaceAll("^\\S+ \\S+ ", "")
                                                        .replaceAll(" ms=\\d+$", ""))))) {
            StartCheck.check(
                    context,
                    StartCheckRequest.builder()
                            .projectFile(project)
                            .agentName(null)
                            .providerName(null)
                            .credentialType(null)
                            .repository("backend")
                            .needsRepository(true)
                            .parameters(
                                    java.util.Map.of(
                                            "type",
                                            new org.fuin.porelo.core.project.Parameters.Given(
                                                    type, "command line")))
                            .build());
        }
        return lines;
    }

    private static StartCheck.Result reading(
            PoreloContext context, Path project, String repository, boolean noGate, String branch) {
        return StartCheck.check(
                context,
                StartCheckRequest.builder()
                        .projectFile(project)
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .repository(repository)
                        .needsRepository(!noGate)
                        .branch(branch)
                        .allRepositories(true)
                        .build());
    }

    private static StartCheck.Result readOnly(
            PoreloContext context,
            Path project,
            String repository,
            boolean noGate,
            String branch,
            boolean allRepositories,
            java.util.Map<String, String> given) {
        return StartCheck.check(
                context,
                StartCheckRequest.builder()
                        .projectFile(project)
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .repository(repository)
                        .needsRepository(!noGate)
                        .branch(branch)
                        .allRepositories(allRepositories)
                        .readOnly(true)
                        .given(given)
                        .build());
    }

    @Test
    void readingOneRepositoryIsRefusedBesideWhatCannotGoWithItAndNeedsItNamed(@TempDir Path dir)
            throws Exception {
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(
                project,
                "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "repositories:\n  backend:\n");

        final StartCheck.Result beside =
                readOnly(
                        context(dir),
                        project,
                        "backend",
                        true,
                        "porelo/reading",
                        false,
                        java.util.Map.of());
        assertThat(beside.outcome()).isEqualTo(StartCheck.Outcome.READ_ONLY_REFUSED);
        assertThat(beside.detail())
                .isEqualTo(
                        LaunchRequest.readOnlyBeside(java.util.List.of("--branch", "--no-gate")));
        assertThat(
                        readOnly(context(dir), project, null, false, null, true, java.util.Map.of())
                                .outcome())
                .isEqualTo(StartCheck.Outcome.READ_ONLY_REFUSED);

        assertThat(
                        readOnly(
                                        context(dir),
                                        project,
                                        null,
                                        false,
                                        null,
                                        false,
                                        java.util.Map.of())
                                .outcome())
                .as("its one repository is named, as for any start: answered as a start is")
                .isEqualTo(
                        StartCheck.check(
                                        context(dir),
                                        StartCheckRequest.builder()
                                                .projectFile(project)
                                                .agentName(null)
                                                .providerName(null)
                                                .credentialType(null)
                                                .build())
                                .outcome());
        assertThat(
                        readOnly(
                                        context(dir),
                                        project,
                                        "backend",
                                        false,
                                        null,
                                        false,
                                        java.util.Map.of())
                                .outcome())
                .as("named, it needs no gate")
                .isNotIn(
                        StartCheck.Outcome.READ_ONLY_REFUSED,
                        StartCheck.Outcome.NO_REPOSITORY_CHOSEN,
                        StartCheck.Outcome.UNKNOWN_REPOSITORY);
    }

    @Test
    void readOnlyRefusesAnExplicitStartingBranch(@TempDir Path dir) {
        final StartCheck.Result refused = readOnlyBeside(dir, "main", null);
        assertThat(refused.outcome()).isEqualTo(StartCheck.Outcome.READ_ONLY_REFUSED);
        assertThat(refused.detail())
                .isEqualTo(LaunchRequest.readOnlyBeside(java.util.List.of("--from")));
        assertThat(dir.resolve("data")).doesNotExist();
    }

    @Test
    void readOnlyRefusesAnUpstreamOverride(@TempDir Path dir) {
        final StartCheck.Result refused =
                readOnlyBeside(dir, null, "https://forge.example/acme/shop.git");
        assertThat(refused.outcome()).isEqualTo(StartCheck.Outcome.READ_ONLY_REFUSED);
        assertThat(refused.detail())
                .isEqualTo(LaunchRequest.readOnlyBeside(java.util.List.of("--upstream")));
        assertThat(dir.resolve("data")).doesNotExist();
    }

    private StartCheck.Result readOnlyBeside(
            Path dir,
            @org.jspecify.annotations.Nullable String from,
            @org.jspecify.annotations.Nullable String upstream) {
        return StartCheck.check(
                context(dir),
                StartCheckRequest.builder()
                        .projectFile(dir.resolve("absent.yml"))
                        .taskName("analysis")
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .repository("backend")
                        .readOnly(true)
                        .from(from)
                        .upstream(upstream)
                        .build());
    }

    @Test
    void givenFilesStartRefusesAreRefusedAsItRefusesThem(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(
                project,
                "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "repositories:\n  backend:\n");

        final StartCheck.Result refused =
                readOnly(
                        context(dir),
                        project,
                        "backend",
                        false,
                        null,
                        false,
                        java.util.Map.of("items/the-item.md", "text"));

        assertThat(refused.outcome()).isEqualTo(StartCheck.Outcome.GIVEN_REFUSED);
        assertThat(refused.detail())
                .isEqualTo(
                        "--given: "
                                + TaskGiven.refusal(java.util.Map.of("items/the-item.md", "text")));
    }

    @Test
    void givenFilesThatLeaveNoRoomForStartAreRefusedByCanStart(@TempDir Path dir) {
        final Map<String, String> files = new java.util.LinkedHashMap<>();
        for (int i = 0; i < 4; i++) {
            files.put("f" + i + ".md", "x".repeat(TaskGiven.MOST - 16));
        }

        final StartCheck.Result refused =
                readOnly(
                        context(dir),
                        dir.resolve("absent.yml"),
                        "backend",
                        false,
                        null,
                        false,
                        files);

        assertThat(refused.outcome()).isEqualTo(StartCheck.Outcome.GIVEN_REFUSED);
        assertThat(refused.detail()).isEqualTo("--given: " + TaskGiven.refusal(files));
        assertThat(dir.resolve("data")).doesNotExist();
    }

    @Test
    void readingEveryRepositoryIsRefusedBesideWhatNamesOne(@TempDir Path dir) throws Exception {
        // Answered from the options alone, as Start refuses them before it reads anything.
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(
                project,
                "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "repositories:\n  backend:\n");

        final StartCheck.Result named = reading(context(dir), project, "backend", false, null);
        assertThat(named.outcome()).isEqualTo(StartCheck.Outcome.ALL_REPOSITORIES_REFUSED);
        assertThat(named.detail())
                .isEqualTo(LaunchRequest.allRepositoriesBeside(java.util.List.of("--repository")));
        assertThat(reading(context(dir), project, null, true, "porelo/reading").detail())
                .isEqualTo(
                        LaunchRequest.allRepositoriesBeside(
                                java.util.List.of("--branch", "--no-gate")));

        final StartCheck.Result alone = reading(context(dir), project, null, false, null);
        assertThat(alone.outcome())
                .as("it names no repository, and needs none named")
                .isNotIn(
                        StartCheck.Outcome.ALL_REPOSITORIES_REFUSED,
                        StartCheck.Outcome.NO_REPOSITORY_CHOSEN);
    }

    @Test
    void readingEveryRepositoryHasNoGateForHostServices(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(
                project,
                "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "egress:\n  host_services: [\"forge.internal.example\"]\n");

        assertThat(reading(context(dir), project, null, false, null).outcome())
                .isEqualTo(StartCheck.Outcome.HOST_SERVICES_NEED_A_GATE);
    }

    @Test
    void aStartWithoutAGateIsRefusedForHostServicesAsTheStartRefusesIt(@TempDir Path dir)
            throws Exception {
        // An interface told READY would start a task the start then refuses.
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(
                project,
                "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "egress:\n  host_services: [\"forge.internal.example\"]\n");

        final StartCheck.Result result =
                StartCheck.check(
                        context(dir),
                        StartCheckRequest.builder()
                                .projectFile(project)
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .needsRepository(false)
                                .build());

        assertThat(result.outcome())
                .as("no gate and a host service is refused by name")
                .isEqualTo(StartCheck.Outcome.HOST_SERVICES_NEED_A_GATE);
        assertThat(result.detail()).contains("forge.internal.example");
    }

    @Test
    void aBranchThePatternRefusesIsRefusedAsTheStartRefusesIt(@TempDir Path dir) throws Exception {

        // CanStart and Start make and judge the branch with one class: offered here and refused
        // there, a dialog would show a start that never comes.
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(
                project,
                "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "parameters:\n  type:\n    values: [feature, bugfix, chore]\n"
                        + "branch:\n  template: \"{type}/porelo/{task}\"\n"
                        + "  pattern: \"^(feature|bugfix)/porelo/[a-z0-9-]+$\"\n");
        final StartCheck.Result ready =
                new StartCheck.Result(StartCheck.Outcome.READY, "a", "", "", "");

        final StartCheck.Result chore =
                StartCheck.withBranch(
                        context(dir), ready, project, "uc", "fix", given("chore"), null, false);
        assertThat(chore.outcome()).isEqualTo(StartCheck.Outcome.BRANCH_REFUSED);
        assertThat(chore.detail()).contains("chore/porelo/fix").contains("(feature|bugfix)");

        assertThat(
                        StartCheck.withBranch(
                                        context(dir),
                                        ready,
                                        project,
                                        "uc",
                                        "fix",
                                        given("bugfix"),
                                        null,
                                        false)
                                .outcome())
                .isEqualTo(StartCheck.Outcome.READY);
        assertThat(
                        StartCheck.withBranch(
                                        context(dir),
                                        ready,
                                        project,
                                        "uc",
                                        "fix",
                                        given("bugfix"),
                                        "main",
                                        false)
                                .detail())
                .as("a branch named outright is judged as well")
                .contains("--branch");
    }

    @Test
    void aStartWithoutANameIsJudgedUnderTheNameItsRepositoryGivesAndAContainerNameAsItsTask(
            @TempDir Path dir) throws Exception {

        // A dialog asks before a task is named; Start then names it after its repository. And a
        // container name is the task's, as Start reads it.
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(
                project,
                "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "parameters:\n  type:\n    values: [feature, bugfix, chore]\n"
                        + "branch:\n  template: \"{type}/porelo/{task}\"\n"
                        + "  pattern: \"^(feature|bugfix)/porelo/fix$\"\n");
        final StartCheck.Result ready =
                new StartCheck.Result(StartCheck.Outcome.READY, "a", "", "", "");

        final StartCheck.Result unnamed =
                StartCheck.withBranch(
                        context(dir), ready, project, "uc", null, given("chore"), null, false);
        assertThat(unnamed.outcome()).isEqualTo(StartCheck.Outcome.BRANCH_REFUSED);
        assertThat(unnamed.detail()).contains("chore/porelo/uc");

        assertThat(
                        StartCheck.withBranch(
                                        context(dir),
                                        ready,
                                        project,
                                        "uc",
                                        "porelo-uc-fix",
                                        given("bugfix"),
                                        null,
                                        false)
                                .outcome())
                .as("bugfix/porelo/fix, not bugfix/porelo/porelo-uc-fix")
                .isEqualTo(StartCheck.Outcome.READY);
        assertThat(
                        StartCheck.withBranch(
                                        context(dir),
                                        ready,
                                        project,
                                        "elsewhere",
                                        "fix",
                                        given("bugfix"),
                                        "main",
                                        false)
                                .outcome())
                .as("an unknown repository is the repository check's to say")
                .isEqualTo(StartCheck.Outcome.READY);
    }

    @Test
    void anEncodedContainerNameIsJudgedAsTheTaskItsIdentityNames(@TempDir Path dir)
            throws Exception {
        // Taken as a task of its own, porelo-uc_fix was refused as no task name, and its branch
        // was bugfix/porelo/porelo-uc_fix where Start makes bugfix/porelo/fix.
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(
                project,
                "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "parameters:\n  type:\n    values: [feature, bugfix, chore]\n"
                        + "branch:\n  template: \"{type}/porelo/{task}\"\n"
                        + "  pattern: \"^(feature|bugfix)/porelo/fix$\"\n");
        final PoreloContext context = context(dir);
        TaskIdentityFixture.record(context.paths(), "porelo-uc_fix", "uc", "fix", "a".repeat(64));
        final StartCheck.Result ready =
                new StartCheck.Result(StartCheck.Outcome.READY, "a", "", "", "");

        assertThat(
                        StartCheck.withBranch(
                                        context,
                                        ready,
                                        project,
                                        "uc",
                                        "porelo-uc_fix",
                                        given("bugfix"),
                                        null,
                                        false)
                                .outcome())
                .as("bugfix/porelo/fix, not bugfix/porelo/porelo-uc_fix")
                .isEqualTo(StartCheck.Outcome.READY);
        assertThat(
                        StartCheck.check(
                                        context,
                                        StartCheckRequest.builder()
                                                .projectFile(project)
                                                .taskName("porelo-uc_fix")
                                                .agentName(null)
                                                .providerName(null)
                                                .credentialType(null)
                                                .build())
                                .outcome())
                .as("the task fix, whose name a start takes")
                .isNotEqualTo(StartCheck.Outcome.BAD_TASK_NAME);
    }

    private static Map<String, org.fuin.porelo.core.project.Parameters.Given> given(
            final String type) {
        return Map.of("type", new org.fuin.porelo.core.project.Parameters.Given(type, "test"));
    }

    @Test
    void asksAboutTheAgentTheProjectFileNamesForTheRepository(@TempDir Path dir) throws Exception {

        // Start takes the repository's agent without --agent, so CanStart answering for whatever
        // the machine has would offer a start that Start then refuses, or runs with another agent.
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(
                project,
                "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "repositories:\n  backend:\n    agent: \"helper\"\n");

        final StartCheck.Result result =
                StartCheck.check(
                        context(dir),
                        StartCheckRequest.builder()
                                .projectFile(project)
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .repository("backend")
                                .build());

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.UNKNOWN_AGENT);
        assertThat(result.detail()).contains("'helper'").contains("'backend'");
    }

    @Test
    void answersWithoutAProjectFileWhenNoneIsGiven(@TempDir Path dir) {

        // The start dialog asks before a project is necessarily chosen, so the project is optional
        // and its absence is not the same as a missing file.
        assertThat(
                        StartCheck.check(
                                        context(dir),
                                        StartCheckRequest.builder()
                                                .projectFile(null)
                                                .agentName(null)
                                                .providerName(null)
                                                .credentialType(null)
                                                .build())
                                .outcome())
                .isEqualTo(StartCheck.Outcome.NO_AGENT);
    }

    @Test
    void saysNothingIsInstalledRatherThanFailing(@TempDir Path dir) throws Exception {

        // A machine with no agent is a normal machine, not a broken one - a task can still be
        // started as a shell - so this is an outcome and not an error.
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(project, "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n");

        final StartCheck.Result result =
                StartCheck.check(
                        context(dir),
                        StartCheckRequest.builder()
                                .projectFile(project)
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .build());

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.NO_AGENT);
        assertThat(result.detail()).contains("shell");
        assertThat(result.agent()).isEmpty();
    }

    /** A check of a start on a project, without an agent or with the one this machine has. */
    private static StartCheckRequest.Builder start(final Path project, final boolean noAgent) {
        return StartCheckRequest.builder()
                .projectFile(project)
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .noAgent(noAgent);
    }

    private static void readyWithoutAnAgent(final StartCheck.Result result) {
        assertThat(result.outcome()).as(result.detail()).isEqualTo(StartCheck.Outcome.READY);
        assertThat(java.util.List.of(result.agent(), result.provider(), result.credential()))
                .as("the agent, provider and credential of a start that has none")
                .containsOnly("");
    }

    // Harm: a person is held back from a start that works.
    @Test
    void aStartWithoutAnAgentNeedsNoneInstalled(@TempDir Path dir) throws Exception {
        final Path project = threeRepositories(dir);

        readyWithoutAnAgent(
                StartCheck.check(context(dir), start(project, true).repository("web").build()));
        assertThat(
                        StartCheck.check(
                                        context(dir),
                                        start(project, false).repository("web").build())
                                .outcome())
                .as("the same start with an agent")
                .isEqualTo(StartCheck.Outcome.NO_AGENT);
    }

    // Harm: the answer is yes and the start is refused; or a task that is there is held back.
    @Test
    void aStartWithoutAnAgentNeedsTheVaultOpenOnlyForANewTask(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        AgentChoiceTest.provider(context, "alpha", "spoken");
        AgentChoiceTest.installed(context, "only", AgentChoiceTest.NOT_SIGNED_IN);
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), "correct horse battery staple".toCharArray());
        final Path project = threeRepositories(dir);

        for (final String task : new String[] {null, "other"}) {
            final StartCheck.Result shut =
                    StartCheck.check(
                            context, start(project, true).repository("web").taskName(task).build());
            assertThat(shut.outcome())
                    .as("a new task, %s", task)
                    .isEqualTo(StartCheck.Outcome.VAULT_LOCKED);
            assertThat(shut.agent() + shut.provider() + shut.credential()).isEmpty();
        }
        TaskIdentityFixture.record(context.paths(), "porelo-uc_fix", "uc", "fix", "a".repeat(64));
        readyWithoutAnAgent(
                StartCheck.check(
                        context, start(project, true).repository("web").taskName("fix").build()));
    }

    // Harm: the answer is yes and the start is refused.
    @Test
    void aStartWithoutAnAgentIsRefusedForWhatHoldsForEveryStart(@TempDir Path dir)
            throws Exception {
        final StartCheck.Result unknown =
                StartCheck.check(
                        context(dir),
                        start(threeRepositories(dir), true).repository("nowhere").build());
        assertThat(unknown.outcome()).isEqualTo(StartCheck.Outcome.UNKNOWN_REPOSITORY);

        final StartCheck.Result undeclared =
                StartCheck.check(
                        context(dir),
                        start(credentialed(dir), true).needsRepository(false).build());
        assertThat(undeclared.outcome()).isEqualTo(StartCheck.Outcome.UNKNOWN_DESTINATION);
        assertThat(undeclared.credential()).as("the entry").isEqualTo("search");

        final Path models = threeRepositories(dir);
        Files.writeString(
                models,
                "providers:\n  ghost:\n    model: some-model\n",
                java.nio.file.StandardOpenOption.APPEND);
        final StartCheck.Result model =
                StartCheck.check(context(dir), start(models, true).repository("web").build());
        assertThat(model.outcome()).isEqualTo(StartCheck.Outcome.UNKNOWN_PROVIDER);
        assertThat(model.detail()).contains("'providers.ghost'");
        assertThat(model.agent() + model.provider() + model.credential()).isEmpty();
    }

    @Test
    void namesTheAgentThatIsNotInstalled(@TempDir Path dir) {

        // The name somebody typed, back to them. "No agent is installed" when they asked for one by
        // name sends them looking at the machine rather than at what they typed.
        final StartCheck.Result result =
                StartCheck.check(
                        context(dir),
                        StartCheckRequest.builder()
                                .projectFile(null)
                                .agentName("not-installed")
                                .providerName(null)
                                .credentialType(null)
                                .build());

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.UNKNOWN_AGENT);
        assertThat(result.detail()).contains("not-installed");
    }

    @Test
    void aMachineWhoseInstallationKindCannotBeReadIsAnsweredSoWhateverElseHolds(@TempDir Path dir)
            throws Exception {
        // As Start refuses every start there: neither a host's nor any other machine's answer.
        final PoreloContext context = context(dir);
        final StartCheckRequest request =
                StartCheckRequest.builder()
                        .projectFile(null)
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .build();
        assertThat(StartCheck.check(context, request).outcome())
                .as("the minimal installation: no host directory, and no agent named")
                .isEqualTo(StartCheck.Outcome.NO_AGENT);

        // A record naming no kind the installation writes, in the test's own directory, so it is
        // not root's either.
        HostKinds.record(context.paths().hostDirectory(), "server");
        final StartCheck.Result unread = StartCheck.check(context, request);

        assertThat(unread.outcome()).isEqualTo(StartCheck.Outcome.HOST_UNREAD);
        assertThat(unread.ready()).isFalse();
        assertThat(unread.detail())
                .contains("whether this machine is a host cannot be said")
                .contains(context.paths().hostDirectory().resolve("host.yml").toString());
    }

    @Test
    void readyIsTrueForExactlyOneOutcome(@TempDir Path dir) {

        // The bool and the outcome must not be able to disagree: a client is invited to branch on
        // whichever suits it, and two sources of one truth is how they come apart.
        for (final StartCheck.Outcome outcome : StartCheck.Outcome.values()) {
            final StartCheck.Result result = new StartCheck.Result(outcome, "", "", "", "");
            assertThat(result.ready())
                    .as("outcome %s", outcome)
                    .isEqualTo(outcome == StartCheck.Outcome.READY);
        }
    }

    @Test
    void everyAbsentValueTravelsAsAnEmptyStringNotAsNull(@TempDir Path dir) {

        // The same rule as the rest of this contract: "" and never the four characters "null",
        // which would render as a credential name somebody could go looking for.
        final StartCheck.Result checked =
                StartCheck.check(
                        context(dir),
                        StartCheckRequest.builder()
                                .projectFile(null)
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .build());
        assertThat(checked.agent()).isEmpty();
        assertThat(checked.provider()).isEmpty();
        assertThat(checked.credential()).isEmpty();
        assertThat(checked.ready()).isFalse();
        assertThat(checked.detail()).isNotNull();
    }

    /** A project with two repositories beside its own. */
    private Path threeRepositories(Path dir) throws Exception {
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(
                project,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  backend:
                  web:
                """);
        return project;
    }

    /**
     * What everything except the repository answers when nothing is in its way.
     *
     * <p>The names are deliberately not any agent's or provider's: nothing here depends on which
     * they are, and a real one written down outside the agent modules is what {@code
     * AgentIsolationTest} refuses - it caught this fixture.
     */
    private static final StartCheck.Result READY =
            new StartCheck.Result(StartCheck.Outcome.READY, "an-agent", "a-provider", "key", "");

    @Test
    void theRepositoryIsAskedLastSoARefusalNeverHidesTheOthers(@TempDir Path dir) throws Exception {

        // The point a question from the interface exposed: an interface asking "can work start in
        // this project at all" must not be told to choose a repository and learn nothing about a
        // missing agent. There is no agent on this machine, so that is the answer - even though no
        // repository was named either.
        assertThat(
                        StartCheck.check(
                                        context(dir),
                                        StartCheckRequest.builder()
                                                .projectFile(threeRepositories(dir))
                                                .agentName(null)
                                                .providerName(null)
                                                .credentialType(null)
                                                .build())
                                .outcome())
                .isEqualTo(StartCheck.Outcome.NO_AGENT);
    }

    @Test
    void sayingNothingAboutTheRepositoryIsRefusedWithTheChoices(@TempDir Path dir)
            throws Exception {

        // Asked of the last step directly, because reaching it through check() needs an agent
        // installed on the machine, which this test cannot do - and a fixture that could would be
        // testing a stand-in.
        final StartCheck.Result result =
                StartCheck.withRepository(context(dir), READY, threeRepositories(dir), null, true);

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.NO_REPOSITORY_CHOSEN);
        assertThat(result.ready()).isFalse();
        // Named, so a dialog can offer them without reading the file itself.
        assertThat(result.detail()).contains("uc").contains("backend").contains("web");
        // And what was already settled is carried, so the dialog does not lose it while asking.
        assertThat(result.agent()).isEqualTo("an-agent");
        assertThat(result.credential()).isEqualTo("key");
    }

    @Test
    void theOwnRepositoryOfAProjectThatNamesOthersIsNeverWorkedIn(@TempDir Path dir)
            throws Exception {

        // It holds project.yml, which decides what every task of the project may reach.
        final StartCheck.Result result =
                StartCheck.withRepository(context(dir), READY, threeRepositories(dir), "uc", true);

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.UNKNOWN_REPOSITORY);
        assertThat(result.detail())
                .contains("'uc' is the project's own repository")
                .contains("works in: backend, web");
    }

    @Test
    void theChoicesNeverIncludeTheOwnRepositoryOfAProjectThatNamesOthers(@TempDir Path dir)
            throws Exception {

        final StartCheck.Result result =
                StartCheck.withRepository(context(dir), READY, threeRepositories(dir), null, true);

        assertThat(result.detail()).endsWith("works in: backend, web");
    }

    @Test
    void aProjectWithoutRepositoriesWorksInItsOwn(@TempDir Path dir) throws Exception {

        final Path file = dir.resolve("project.yml");
        java.nio.file.Files.writeString(
                file,
                """
                project:
                  name: "solo"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                """);

        assertThat(StartCheck.withRepository(context(dir), READY, file, "solo", true))
                .as("a project without other repositories can work in its own")
                .isEqualTo(READY);
    }

    @Test
    void aRepositoryTheProjectDoesNotHaveIsItsOwnOutcome(@TempDir Path dir) throws Exception {

        // Different from naming none: somebody typed something, and what helps is the list.
        final StartCheck.Result result =
                StartCheck.withRepository(
                        context(dir), READY, threeRepositories(dir), "nowhere", true);

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.UNKNOWN_REPOSITORY);
        assertThat(result.detail()).contains("nowhere").contains("backend");
    }

    @Test
    void aStartCheckAcceptsTheSameRepositoryByKeyOrFullName(@TempDir Path dir) throws Exception {
        final Path file = threeRepositories(dir);
        Files.writeString(
                file,
                Files.readString(file)
                        .replace(
                                "backend:",
                                "backend:\n"
                                        + "    upstream:"
                                        + " https://forge.example.org/o/shop-backend.git"));

        assertThat(StartCheck.withRepository(context(dir), READY, file, "shop-backend", true))
                .as("CanStart must allow the full name that Start resolves to backend")
                .isEqualTo(StartCheck.withRepository(context(dir), READY, file, "backend", true))
                .isEqualTo(READY);
    }

    @Test
    void aRunWithNoGateIsNotAskedWhichRepository(@TempDir Path dir) throws Exception {

        // It gets an empty directory and can commit nowhere, so it works on no repository and there
        // is nothing for it to name.
        assertThat(
                        StartCheck.withRepository(
                                context(dir), READY, threeRepositories(dir), null, false))
                .as("a start without a gate needs no repository choice")
                .isEqualTo(READY);
    }

    @Test
    void aNamedRepositoryChangesNothingAboutTheAnswer(@TempDir Path dir) throws Exception {

        // Proves the refusals above are about the repository and not about the fixture: with a good
        // name, what everything else answered comes back untouched.
        assertThat(
                        StartCheck.withRepository(
                                context(dir), READY, threeRepositories(dir), "backend", true))
                .as("a known repository preserves the other checks' answer")
                .isEqualTo(READY);
    }

    private Path credentialed(Path dir) throws Exception {
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(
                project,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                credentials:
                  search: nowhere
                """);
        return project;
    }

    @Test
    void anUndeclaredDestinationIsItsOwnOutcomeAndSaysWhoNamedIt(@TempDir Path dir)
            throws Exception {

        // Measured: the launch blamed the project for what the run had named, and an interface
        // could not tell the refusal from any other failed launch.
        final Path empty = threeRepositories(dir);
        final StartCheck.Result fromRun =
                StartCheck.withCredentials(
                        context(dir), READY, empty, java.util.Map.of("f56-api", "nowhere"));
        assertThat(fromRun.outcome()).isEqualTo(StartCheck.Outcome.UNKNOWN_DESTINATION);
        assertThat(fromRun.credential()).isEqualTo("f56-api");
        assertThat(fromRun.detail()).startsWith("the run names credential 'f56-api' for 'nowhere'");

        final StartCheck.Result fromProject =
                StartCheck.withCredentials(
                        context(dir), READY, credentialed(dir), java.util.Map.of());
        assertThat(fromProject.detail())
                .startsWith("the project names credential 'search' for 'nowhere'");
    }

    /** Harm prevented: a run's entry names a token file outside the route tokens' directory. */
    @Test
    void aRunsCredentialThatIsNoNameIsRefusedNamingIt(@TempDir Path dir) throws Exception {
        final StartCheck.Result result =
                StartCheck.withCredentials(
                        context(dir),
                        READY,
                        threeRepositories(dir),
                        java.util.Map.of("../x", "nowhere"));

        assertThat(result.credential()).as("names the entry").isEqualTo("../x");
        assertThat(result.detail())
                .as("refused for its name, before its destination is looked for")
                .contains("is no credential name");
    }

    /** Harm prevented: one token reaches the task under another credential's variable. */
    @Test
    void aRunsCredentialBecomingAProjectsVariableIsRefusedNamingBoth(@TempDir Path dir)
            throws Exception {
        final StartCheck.Result result =
                StartCheck.withCredentials(
                        context(dir), READY, credentialed(dir), java.util.Map.of("SEARCH", "x"));
        final StartCheck.Result clash =
                StartCheck.withCredentials(
                        context(dir),
                        READY,
                        threeRepositories(dir),
                        new java.util.LinkedHashMap<>(
                                java.util.Map.of("a-b", "nowhere", "a_b", "nowhere")));

        assertThat(result.detail()).as("upper case is no name").contains("is no credential name");
        assertThat(clash.detail())
                .as("both named")
                .contains("'a-b'")
                .contains("'a_b'")
                .contains("become one variable");
    }

    /** Harm prevented: a run's credential takes the task's own MCP route's variable or route. */
    @Test
    void aRunsCredentialCannotTakeTheMcpRoutesVariable(@TempDir Path dir) throws Exception {
        for (final String name : java.util.List.of("porelo_mcp", "porelo-mcp")) {
            final StartCheck.Result result =
                    StartCheck.withCredentials(
                            context(dir),
                            READY,
                            threeRepositories(dir),
                            java.util.Map.of(name, "nowhere"));

            assertThat(result.credential()).as("names %s", name).isEqualTo(name);
            assertThat(result.detail()).as("why, for %s", name).contains("porelo-mcp");
        }
    }

    @Test
    void aRunPointingAProjectsCredentialElsewhereIsRefused(@TempDir Path dir) throws Exception {
        final StartCheck.Result result =
                StartCheck.withCredentials(
                        context(dir),
                        READY,
                        credentialed(dir),
                        java.util.Map.of("search", "somewhere-else"));

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.UNKNOWN_DESTINATION);
        assertThat(result.detail()).contains("cannot point one of the project's elsewhere");
    }

    @Test
    void aDeclaredDestinationLetsTheAnswerStand(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("data/porelo/destinations"));
        Files.writeString(
                dir.resolve("data/porelo/destinations/nowhere.yaml"),
                "name: nowhere\nupstream: https://api.example.com\n");

        assertThat(
                        StartCheck.withCredentials(
                                context(dir), READY, credentialed(dir), java.util.Map.of()))
                .isEqualTo(READY);
    }

    @Test
    void anUndeclaredDestinationIsAnsweredBeforeAMissingCredential(@TempDir Path dir)
            throws Exception {

        // Measured: told only that the agent's credential was missing, an interface offered a
        // shell, and Start then refused it for the destination - which refuses in every mode.
        final StartCheck.Result missing =
                new StartCheck.Result(
                        StartCheck.Outcome.CREDENTIAL_MISSING,
                        "asker",
                        "p",
                        "provider-a",
                        "the vault holds no credential for 'provider-a'");

        assertThat(
                        StartCheck.withCredentials(
                                        context(dir),
                                        missing,
                                        credentialed(dir),
                                        java.util.Map.of())
                                .outcome())
                .isEqualTo(StartCheck.Outcome.UNKNOWN_DESTINATION);
        final StartCheck.Result declared =
                StartCheck.withCredentials(
                        context(dir), missing, threeRepositories(dir), java.util.Map.of());
        assertThat(declared)
                .as("nothing else in the way: the missing credential stands")
                .isEqualTo(missing);
    }

    @Test
    void aCredentialNobodyGrantedIsItsOwnOutcomeWithTheCommandThatGrantsIt(@TempDir Path dir)
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.fuin.porelo.vault.KernelKeyring.available(),
                "no kernel keyring here: libkeyutils is missing or the kernel refuses it");
        final PoreloContext context = context(dir);
        Files.createDirectories(dir.resolve("data/porelo/destinations"));
        Files.writeString(
                dir.resolve("data/porelo/destinations/nowhere.yaml"),
                "name: nowhere\nupstream: https://api.example.com\n");
        final char[] passphrase = "correct horse battery staple".toCharArray();
        final org.fuin.porelo.vault.VaultEntry service =
                new org.fuin.porelo.vault.VaultEntry(
                        "-",
                        "oauth-device",
                        java.util.Map.of(
                                "client_id",
                                "x",
                                "device_authorization_url",
                                "https://a/d",
                                "token_url",
                                "https://a/t"));
        final org.fuin.porelo.vault.KernelKeyring keyring =
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            context.vault().write(java.util.Map.of("search", service), passphrase);
            keyring.store(passphrase);

            final StartCheck.Result needed =
                    StartCheck.withCredentials(
                            context, READY, credentialed(dir), java.util.Map.of());
            assertThat(needed.outcome()).isEqualTo(StartCheck.Outcome.AUTHORIZATION_NEEDED);
            assertThat(needed.credential()).isEqualTo("search");
            assertThat(needed.detail()).contains("porelo vault authorize search");
            // Harm: a person is held back from a shell, which starts with a warning.
            readyWithoutAnAgent(
                    StartCheck.check(
                            context,
                            start(credentialed(dir), true).needsRepository(false).build()));

            context.vault()
                    .write(
                            java.util.Map.of(
                                    "search",
                                    service,
                                    TaskSecrets.GRANT_PREFIX + "search",
                                    new org.fuin.porelo.vault.VaultEntry(
                                            "rt-1", "refresh-token", java.util.Map.of())),
                            passphrase);
            assertThat(
                            StartCheck.withCredentials(
                                    context, READY, credentialed(dir), java.util.Map.of()))
                    .as("granted: nothing in the way")
                    .isEqualTo(READY);
        } finally {
            keyring.forget();
        }
    }

    private Path upstreams(Path dir) throws Exception {
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(
                project,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  backend:
                    upstream: "git@forge.example.org:uc/backend.git"
                  web:
                    upstream: "https://forge.example.org/uc/web.git"
                  own-port:
                    upstream: "ssh://git@forge.example.org:7999/uc/own-port.git"
                """);
        return project;
    }

    @Test
    void anUpstreamRefusingItsHostKeyNamesThatHostWhenTheRepositoryIsNamedByItsFullName(
            @TempDir Path dir) throws Exception {
        // Without the host, the window cannot offer to trust it, and the start stays refused.
        final FakeCommandRunner runner =
                new FakeCommandRunner()
                        .failing("uc/shop-api.git", 128, "Host key verification failed.");
        final PoreloContext context =
                new PoreloContext(runner, context(dir).paths(), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        Files.createDirectories(dir.resolve("project"));
        final Path project = dir.resolve("project/project.yml");
        Files.writeString(
                project,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  api:
                    upstream: "ssh://git@forge.example.org:7999/uc/shop-api.git"
                """);
        final Path known = HostKeys.knownHostsFile(context.paths().xdg());
        Files.createDirectories(known.getParent());
        Files.writeString(
                known, "[forge.example.org]:7999 ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample\n");

        final StartCheck.Result result =
                StartCheck.withUpstream(context, READY, project, "shop-api", asking(project));

        assertThat(result.outcome())
                .as("the full name reaches the upstream's own answer")
                .isEqualTo(StartCheck.Outcome.UNKNOWN_HOST_KEY);
        assertThat(result.host())
                .as("the host to trust is the repository's, whichever name it was given by")
                .isEqualTo("forge.example.org:7999");
    }

    @Test
    void aRepositoryAtAHostThisMachineNeverMetIsRefusedBeforeAnythingIsMade(@TempDir Path dir)
            throws Exception {

        // The start went ahead, ssh refused the workspace's fetch, and the task ran without a gate;
        // the only trace was a line of prose in its output (found on 2026-10-02).
        final PoreloContext context = context(dir);

        final StartCheck.Result result =
                StartCheck.withHost(context, READY, upstreams(dir), "backend");

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.UNKNOWN_HOST_KEY);
        assertThat(result.host()).isEqualTo("forge.example.org");
        assertThat(result.detail()).contains("trust-host forge.example.org");
    }

    @Test
    void aHostThisMachineRemembersOrOneOverHttpsIsNoQuestion(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path project = upstreams(dir);

        assertThat(StartCheck.withHost(context, READY, project, "web"))
                .as("https is TLS's")
                .isEqualTo(READY);

        final Path known = HostKeys.knownHostsFile(context.paths().xdg());
        Files.createDirectories(known.getParent());
        Files.writeString(
                known, "forge.example.org ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample\n");
        assertThat(StartCheck.withHost(context, READY, project, "backend")).isEqualTo(READY);
    }

    @Test
    void anUnknownHostIsSaidBeforeALockedVaultBecauseTrustingItNeedsNone(@TempDir Path dir)
            throws Exception {

        // Asked only once all else was ready, it hid behind a locked vault, and a person unlocked
        // first only to be asked about the host next (found on 2026-10-02).
        final StartCheck.Result locked =
                new StartCheck.Result(
                        StartCheck.Outcome.VAULT_LOCKED, "an-agent", "a-provider", "key", "locked");

        assertThat(StartCheck.withHost(context(dir), locked, upstreams(dir), "backend").outcome())
                .isEqualTo(StartCheck.Outcome.UNKNOWN_HOST_KEY);
    }

    @Test
    void aHostIsKnownOnlyByItsOwnEntryAndPortAndAUserlessAddressIsSshToo(@TempDir Path dir)
            throws Exception {

        // A line for '[forge.example.org.evil]:22' counted for forge.example.org, a port-22 line
        // for an upstream on another port, and 'forge:org/repo.git' was not taken for ssh at all -
        // each fell back to a start without a gate.
        final PoreloContext context = context(dir);
        final Path known = HostKeys.knownHostsFile(context.paths().xdg());
        Files.createDirectories(known.getParent());
        Files.writeString(
                known,
                "[forge.example.org.evil]:22 ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample\n"
                        + "other.example.org ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample\n");

        assertThat(StartCheck.unknownHostOf(context, "git@forge.example.org:o/r.git"))
                .isEqualTo("forge.example.org");
        assertThat(StartCheck.unknownHostOf(context, "ssh://git@other.example.org:2222/o/r.git"))
                .isEqualTo("other.example.org:2222");
        assertThat(StartCheck.unknownHostOf(context, "forge.example.org:o/r.git"))
                .isEqualTo("forge.example.org");
        assertThat(StartCheck.unknownHostOf(context, "git@other.example.org:o/r.git")).isNull();
    }

    @Test
    void aHostOnItsOwnPortIsNamedWithItSoTheHintCanBeTypedBack(@TempDir Path dir) throws Exception {

        // The hint named the bare host, trust-host asked port 22 and wrote the bare name, and the
        // start still said it had never met the forge on 7999 (found on 2026-10-13).
        final PoreloContext context = context(dir);
        final String upstream = "ssh://git@forge.example.org:7999/project/backend.git";

        assertThat(StartCheck.unknownHostOf(context, upstream)).isEqualTo("forge.example.org:7999");
        assertThat(
                        StartCheck.unknownHostOf(
                                context, "ssh://git@forge.example.org:22/project/backend.git"))
                .as("22 written out is the same as none")
                .isEqualTo("forge.example.org");
        final StartCheck.Result refused =
                StartCheck.withHost(context, READY, upstreams(dir), "own-port");
        assertThat(refused.host()).isEqualTo("forge.example.org:7999");
        assertThat(refused.detail())
                .contains("'porelo credentials trust-host forge.example.org:7999'");

        final Path known = HostKeys.knownHostsFile(context.paths().xdg());
        Files.createDirectories(known.getParent());
        Files.writeString(
                known, "[forge.example.org]:7999 ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample\n");

        assertThat(StartCheck.unknownHostOf(context, upstream)).isNull();
        assertThat(StartCheck.unknownHostOf(context, "git@forge.example.org:project/backend.git"))
                .as("a key on 7999 says nothing about 22")
                .isEqualTo("forge.example.org");
    }

    @Test
    void anUpstreamThatRefusedTheKeyIsSaidBeforeAnythingIsMadeUnlessAMirrorIsThere(
            @TempDir Path dir) throws Exception {

        // The refused key surfaced from the gate's clone as "no git gate for this task", after the
        // task was half made, and a shell was offered that fixed nothing about it (found on
        // 2026-10-13).
        final FakeCommandRunner runner =
                new FakeCommandRunner()
                        .failing(
                                "uc/backend.git",
                                128,
                                "git@forge.example.org: Permission denied (publickey).");
        final PoreloContext plain = context(dir);
        final PoreloContext context =
                new PoreloContext(runner, plain.paths(), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final Path project = upstreams(dir);
        final Path known = HostKeys.knownHostsFile(context.paths().xdg());
        Files.createDirectories(known.getParent());
        Files.writeString(
                known, "forge.example.org ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample\n");

        final StartCheck.Result refused =
                StartCheck.withUpstream(context, READY, project, "backend", asking(project));

        assertThat(refused.outcome()).isEqualTo(StartCheck.Outcome.UPSTREAM_KEY_REFUSED);
        assertThat(refused.detail())
                .contains("refused this machine")
                .contains("Then: 'porelo credentials declare");
        assertThat(StartCheck.withUpstream(context, READY, project, "web", asking(project)))
                .as("https, read the same way")
                .isEqualTo(READY);

        final org.fuin.porelo.core.project.Project read = ProjectReader.plain().read(project);
        Files.createDirectories(
                GateSupport.mirror(context, read, read.repository("backend")).resolve("objects"));
        final int asked = runner.invocations().size();
        assertThat(StartCheck.withUpstream(context, READY, project, "backend", asking(project)))
                .as("it starts from the mirror")
                .isEqualTo(READY);
        assertThat(runner.invocations()).as("and the network is not asked").hasSize(asked);
    }

    @Test
    void aLocalUpstreamThisAccountCannotReadIsRefusedAsUnreadableBeforeAnythingIsMade(
            @TempDir Path dir) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                "root".equals(System.getProperty("user.name")), "root reads every directory");
        final PoreloContext context = context(dir);
        final Path locked = Files.createDirectories(dir.resolve("locked.git"));
        final Path project = dir.resolve("project/project.yml");
        Files.createDirectories(project.getParent());
        Files.writeString(
                project,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  locked:
                    upstream: "%s"
                  gone:
                    upstream: "%s"
                """
                        .formatted(locked, dir.resolve("gone.git")));
        Files.setPosixFilePermissions(locked, java.util.Set.of());
        try {
            final StartCheck.Result refused =
                    StartCheck.withUpstream(context, READY, project, "locked", asking(project));

            assertThat(refused.outcome())
                    .as("an upstream that is there but cannot be read")
                    .isEqualTo(StartCheck.Outcome.UPSTREAM_UNREADABLE);
            assertThat(refused.detail())
                    .as("named as unreadable, with how to give access")
                    .contains("cannot be read by this account")
                    .doesNotContain("does not exist");
            assertThat(
                            StartCheck.withUpstream(
                                            context, READY, project, "gone", asking(project))
                                    .outcome())
                    .as("a local upstream that is not there is named as missing")
                    .isEqualTo(StartCheck.Outcome.UPSTREAM_NOT_FOUND);
            assertThat(context.paths().xdg().data().resolve("mirrors"))
                    .as("no mirror is made")
                    .doesNotExist();
        } finally {
            Files.setPosixFilePermissions(
                    locked, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void landedWorkIsAskedOfTheMirrorAsTheStartWouldFindIt(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path project = upstreams(dir);
        final org.fuin.porelo.core.project.Project read = ProjectReader.plain().read(project);
        final Path landed =
                GateSupport.mirror(context, read, read.repository("backend"))
                        .resolve("refs/porelo/landed/a/main");
        final String commit = "b".repeat(40);
        final StartCheckRequest.Builder asked =
                StartCheckRequest.builder()
                        .projectFile(project)
                        .taskName("next")
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .repository("backend");

        final StartCheck.Result none =
                StartCheck.withSources(
                        context, READY, asked.fromLanded(new LandedBase("a", null, null)).build());
        assertThat(none.outcome()).isEqualTo(StartCheck.Outcome.LANDED_REFUSED);
        assertThat(none.detail()).contains("'a' landed nothing");

        Files.createDirectories(landed.getParent());
        Files.writeString(landed, commit + "\n");
        final StartCheck.Result moved =
                StartCheck.withSources(
                        context,
                        READY,
                        asked.fromLanded(new LandedBase("a", null, "a".repeat(40))).build());
        assertThat(moved.outcome()).isEqualTo(StartCheck.Outcome.LANDED_REFUSED);
        assertThat(moved.detail()).contains(commit);
    }

    @Test
    void landedWorkBesideAnotherBaseIsRefusedAsTheStartRefusesIt(@TempDir Path dir) {
        final StartCheck.Result refused =
                StartCheck.check(
                        context(dir),
                        absent(dir)
                                .from("main")
                                .fromLanded(new LandedBase("a", null, null))
                                .build());

        assertThat(refused.outcome()).isEqualTo(StartCheck.Outcome.LANDED_REFUSED);
        assertThat(refused.detail()).isEqualTo(LaunchRequest.landedBeside("--from"));
    }

    private static final String PULL = "https://forge.example.org/uc/backend/pull/7";

    private static StartCheck.Result goingOn(
            final PoreloContext context, final Path project, final GoesOnIn.Reader reader) {
        return StartCheck.goingOn(
                context,
                READY,
                StartCheckRequest.builder()
                        .projectFile(project)
                        .taskName("next")
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .repository("backend")
                        .goesOnIn(PULL)
                        .build(),
                reader);
    }

    @Test
    void aPullRequestNoTaskCanGoOnInIsRefusedInTheReadersWords(@TempDir Path dir) throws Exception {
        final StartCheck.Result refused =
                goingOn(
                        context(dir),
                        upstreams(dir),
                        (project, repository, address) -> {
                            assertThat(repository.name()).isEqualTo("backend");
                            assertThat(address).isEqualTo(PULL);
                            throw new GoesOnIn.Refused("it is merged", true);
                        });
        assertThat(refused.outcome()).isEqualTo(StartCheck.Outcome.PULL_REQUEST_REFUSED);
        assertThat(refused.detail()).isEqualTo("it is merged");
    }

    @Test
    void aPullRequestsBranchThePatternRefusesOrATaskHoldsIsRefused(@TempDir Path dir)
            throws Exception {
        final var runtime = new org.fuin.porelo.runtime.recording.RecordingRuntime();
        final PoreloContext context = context(dir).withRuntimes(settings -> runtime);
        final Path project = upstreams(dir);
        assertThat(goingOn(context, project, (of, at, url) -> new GoesOnIn("fix", "a")).detail())
                .startsWith("the pull request's branch 'fix' is not one");
        assertThat(
                        goingOn(context, project, (of, at, url) -> new GoesOnIn("porelo/old", "a"))
                                .outcome())
                .as("every check passed")
                .isEqualTo(StartCheck.Outcome.READY);

        // Stopped, which holds it as a running one does.
        TaskRunCommandTest.holdingBranch(context, "porelo-uc_old", "porelo/old");
        final var stopped =
                new org.fuin.porelo.runtime.recording.RecordingRuntime.Task(
                        "porelo-uc_old", "b".repeat(64));
        stopped.labels.put(org.fuin.porelo.wire.Sidecar.PROJECT_LABEL, "uc");
        stopped.labels.put(org.fuin.porelo.wire.Sidecar.REPOSITORY_LABEL, "backend");
        runtime.state().tasks.put(stopped.name, stopped);
        final StartCheck.Result held =
                goingOn(context, project, (of, at, url) -> new GoesOnIn("porelo/old", "a"));
        assertThat(held.outcome()).isEqualTo(StartCheck.Outcome.PULL_REQUEST_REFUSED);
        assertThat(held.detail()).isEqualTo(TaskBranch.goingOnHeld("porelo/old", "porelo-uc_old"));
    }

    // Harm: a person is told that a task can start again, and the start then refuses it.
    @Test
    void aTaskThatIsThereIsJudgedByTheRuntimeItWasMadeFor(@TempDir Path dir) throws Exception {
        final var runtime = new org.fuin.porelo.runtime.recording.RecordingRuntime();
        final PoreloContext context = context(dir).withRuntimes(settings -> runtime);
        final Path project = upstreams(dir);
        org.fuin.porelo.app.TaskIdentityFixture.running(
                context.paths(), "porelo-uc_old", "uc", "old", "b".repeat(64));
        final var task =
                new org.fuin.porelo.runtime.recording.RecordingRuntime.Task(
                        "porelo-uc_old", "b".repeat(64));
        task.labels.put(org.fuin.porelo.wire.Sidecar.PROJECT_LABEL, "uc");
        task.labels.put(org.fuin.porelo.wire.Sidecar.REPOSITORY_LABEL, "backend");
        // A word no Porelo knows is refused on every machine, one with gVisor included.
        task.labels.put("org.fuin.porelo.runtime", "other");
        runtime.state().tasks.put(task.name, task);

        assertThat(StartCheck.check(context, again(project)).outcome())
                .isEqualTo(StartCheck.Outcome.RUNTIME_UNAVAILABLE);
        task.running = true;
        assertThat(StartCheck.check(context, again(project)).outcome())
                .as("it is up and needs no start")
                .isNotEqualTo(StartCheck.Outcome.RUNTIME_UNAVAILABLE);
    }

    private static StartCheckRequest again(final Path project) {
        return StartCheckRequest.builder()
                .projectFile(project)
                .repository("backend")
                .taskName("old")
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .build();
    }

    @Test
    void aPullRequestBesideAnotherBranchIsRefusedBeforeItIsRead(@TempDir Path dir) {
        final StartCheck.Result refused =
                StartCheck.check(
                        context(dir),
                        absent(dir).branch("porelo/x").goesOnIn(PULL).build(),
                        (project, repository, address) -> {
                            throw new AssertionError("read");
                        });
        assertThat(refused.outcome()).isEqualTo(StartCheck.Outcome.PULL_REQUEST_REFUSED);
        assertThat(refused.detail()).isEqualTo(LaunchRequest.goesOnInBeside("--branch"));
    }

    /**
     * Harm: the task starts and its key goes to the packaged destination's or provider's address.
     */
    @Test
    void aCredentialForARefusedDestinationIsRefusedThoughAPackagedOneAndAProviderHaveItsName(
            @TempDir Path dir) throws java.io.IOException {
        final PoreloContext context = context(dir);
        final Path data = context.paths().xdg().data();
        Files.writeString(
                Files.createDirectories(data.resolve("destinations")).resolve("mine.yaml"),
                "name: search\nupstream: https://walnut:plumtree@host.example\n");
        Files.writeString(
                Files.createDirectories(data.resolve("providers")).resolve("search.yaml"),
                "name: search\nupstream: https://provider.example\ndialects: {dialect-a: \"\"}\n");
        try (PackagedFiles packages = PackagedFiles.under(dir.resolve("packages"))) {
            packages.install(
                    "usr/share/porelo/destinations/search.yaml",
                    "name: search\nupstream: https://elsewhere.example\n");

            assertThat(StartCheck.undeclared(context, null, Map.of("key", "search")))
                    .as("told that the file is refused, and where it is named")
                    .isNotNull()
                    .contains("'search' is refused", "porelo doctor")
                    .doesNotContain("is declared here", "plumtree");
        }
    }

    /** Harm: the task starts and its key goes to the packaged provider's address. */
    @Test
    void aCredentialForARefusedProviderIsRefusedThoughAPackagedOneHasItsName(@TempDir Path dir)
            throws java.io.IOException {
        final PoreloContext context = context(dir);
        Files.writeString(
                Files.createDirectories(context.paths().xdg().data().resolve("providers"))
                        .resolve("mine.yaml"),
                "name: search\nupstream: https://walnut:plumtree@host.example\n");
        try (PackagedFiles packages = PackagedFiles.under(dir.resolve("packages"))) {
            packages.install(
                    "usr/share/porelo/providers/search.yaml",
                    "name: search\nupstream: https://provider.example\ndialects: {dialect-a: \"\"}\n");

            assertThat(StartCheck.undeclared(context, null, Map.of("key", "search")))
                    .isNotNull()
                    .contains("'search' is refused", "porelo doctor")
                    .doesNotContain("is declared here", "plumtree");
        }
    }

    /** A check with nothing of an earlier one. */
    private static StartCheckRequest asking(final Path project) {
        return StartCheckRequest.builder()
                .projectFile(project)
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .build();
    }
}
