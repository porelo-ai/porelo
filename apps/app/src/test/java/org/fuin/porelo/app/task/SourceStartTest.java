package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.DefaultProject;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.project.DefaultAddition;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** How long the question before a start stands on what the sources said. */
class SourceStartTest {

    @TempDir Path dir;

    private PoreloContext context;

    private final AtomicLong now = new AtomicLong();
    private final AtomicInteger asked = new AtomicInteger();
    private final SourceStart.ReadyAnswers answers = new SourceStart.ReadyAnswers(now::get);

    @BeforeEach
    void machine() {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir.resolve("home"));
        context =
                new PoreloContext(
                        new ProcessCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0);
    }

    @Test
    void readySourcesAreAskedOnceWithinTheTime() {
        ask("one", SourceChecks.Outcome.READY);
        now.addAndGet(SourceStart.REMEMBERED.toNanos() - 1);
        ask("one", SourceChecks.Outcome.READY);
        assertThat(asked).hasValue(1);

        now.incrementAndGet();
        ask("one", SourceChecks.Outcome.READY);
        assertThat(asked).hasValue(2);
    }

    @Test
    void aRefusalAndAnotherQuestionAreAskedAnew() {
        ask("one", SourceChecks.Outcome.CREDENTIAL_MISSING);
        ask("one", SourceChecks.Outcome.READY);
        ask("two", SourceChecks.Outcome.READY);

        assertThat(asked).hasValue(3);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "file://"})
    void aRepositoryOnThisMachineIsReadWhereItLies(final String form) throws IOException {
        final Path checkout = checkoutWithLib();

        assertThat(before(form + checkout, "guarded").checks())
                .singleElement()
                .satisfies(
                        check -> {
                            assertThat(check.directory()).isEqualTo("lib");
                            assertThat(check.outcome())
                                    .isEqualTo(SourceChecks.Outcome.ADDRESS_UNKNOWN);
                        });
    }

    @Test
    void aConfirmedAddressIsAskedAndReady() throws IOException {
        final Path checkout = checkoutWithLib();
        new SubtreeSources(context)
                .keep(
                        checkout,
                        new SubtreeSources.Kept(
                                "lib", dir.resolve("lib").toString(), "main", false, null));

        assertThat(before(checkout.toString(), "guarded").checks())
                .extracting(SourceChecks.Check::outcome)
                .containsExactly(SourceChecks.Outcome.READY);
    }

    // Harm: a person confirms the same address a second time, for the repository new in 'default'.
    @Test
    void aRepositoryNewInDefaultAsksOnlyWithoutItsConfirmedCheckout() throws Exception {
        final Path checkout = checkoutWithLib();
        final String upstream = "https://forge.example/you/app.git";
        git(checkout, "remote", "add", "origin", upstream);
        new SubtreeSources(context)
                .keep(
                        checkout,
                        new SubtreeSources.Kept(
                                "lib", dir.resolve("lib").toString(), "main", false, null));
        final DefaultAddition adding = new DefaultAddition(DefaultAddition.Parts.of(context));

        final DefaultProject.Entry entry = adding.add(upstream, null, null);
        final Path mirror = SubtreeSources.place(context, entry);
        Files.createDirectories(mirror.getParent());
        git(checkout, "clone", "-q", "--mirror", checkout.toString(), mirror.toString());
        assertThat(inDefault(entry))
                .as("without the checkout named")
                .doesNotContain(SourceChecks.Outcome.READY)
                .hasSize(1);

        adding.add(upstream, null, checkout);
        assertThat(inDefault(entry)).containsExactly(SourceChecks.Outcome.READY);
    }

    private List<SourceChecks.Outcome> inDefault(final DefaultProject.Entry entry) {
        final Project project = ProjectReader.plain().read(new DefaultProject(context).file());
        return SourceStart.before(
                        context,
                        project,
                        GateSupport.repository(project, entry.name()),
                        "main",
                        null,
                        "porelo/t")
                .checks()
                .stream()
                .map(SourceChecks.Check::outcome)
                .toList();
    }

    @Test
    void aStartAsksAnewWhatTheQuestionBeforeItRemembers() throws IOException {
        final Path checkout = checkoutWithLib();
        new SubtreeSources(context)
                .keep(
                        checkout,
                        new SubtreeSources.Kept(
                                "lib", dir.resolve("lib").toString(), "main", false, null));
        assertThat(SourceChecks.ready(before(checkout.toString(), "guarded").checks())).isTrue();
        Files.move(dir.resolve("lib"), dir.resolve("gone"));

        assertThat(SourceChecks.ready(before(checkout.toString(), "guarded").checks()))
                .as("a window's question, a moment later")
                .isTrue();
        final Project project = project(checkout.toString(), "guarded");
        assertThat(
                        SourceStart.of(
                                        context,
                                        project,
                                        GateSupport.repository(project, "app"),
                                        checkout,
                                        new TaskBase("main", "FROM"),
                                        "refs/heads/main",
                                        "porelo/t")
                                .checks())
                .extracting(SourceChecks.Check::outcome)
                .containsExactly(SourceChecks.Outcome.UNREADABLE);
    }

    // Harm: a start shows its repositories' questions beside the step that holds them already.
    @Test
    void theCheckBeforeAStartWritesItsQuestionsAndTheStartItselfNone() throws IOException {
        final Path checkout = checkoutWithLib();
        new SubtreeSources(context)
                .keep(
                        checkout,
                        new SubtreeSources.Kept(
                                "lib", dir.resolve("lib").toString(), "main", false, null));
        final Project project = project(checkout.toString(), "guarded");
        final java.util.List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();

        try (org.fuin.porelo.core.process.StepLog.Installed _ =
                org.fuin.porelo.core.process.StepLog.install(
                        org.fuin.porelo.core.process.StepLog.of("porelod", lines::add))) {
            before(checkout.toString(), "guarded");
            assertThat(lines)
                    .extracting(line -> line.split(" ")[4] + " " + line.split(" ")[5])
                    .containsExactly(
                            "check-source-branches start",
                            "check-source-branches end",
                            "check-source-history start",
                            "check-source-history end");

            lines.clear();
            assertThat(
                            SourceStart.of(
                                            context,
                                            project,
                                            GateSupport.repository(project, "app"),
                                            checkout,
                                            new TaskBase("main", "FROM"),
                                            "refs/heads/main",
                                            "porelo/t")
                                    .checks())
                    .hasSize(1);
            assertThat(lines).isEmpty();
        }
    }

    @Test
    void anOfflineProjectAsksNoSource() throws IOException {
        assertThat(before(checkoutWithLib().toString(), "offline").checks()).isEmpty();
    }

    // Harm: a source is asked for a branch of the scheme's, which the task would never work on.
    @Test
    void aRepositoryOfSubtreesTakesNoStartThatGoesOnInAPullRequest() throws IOException {
        final String address = "https://forge.example/uc/app/pull/7";
        final Path made = checkoutWithLib();
        final Path plain = dir.resolve("lib").toRealPath();

        assertThat(preflight(made, address).outcome())
                .isEqualTo(StartCheck.Outcome.PULL_REQUEST_REFUSED);
        assertThat(preflight(made, address).detail()).isEqualTo(TaskBranch.OF_SUBTREES);
        assertThat(preflight(plain, address).outcome())
                .as("a repository of none")
                .isEqualTo(StartCheck.Outcome.READY);

        final StartResult.Refused refused = launched(made, address);
        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail()).containsExactly(TaskBranch.OF_SUBTREES);
        assertThat(refused.nothingCreated()).isTrue();
    }

    private StartCheck.Result preflight(final Path upstream, final String address)
            throws IOException {
        return StartCheck.withSources(
                withoutPodman(),
                new StartCheck.Result(StartCheck.Outcome.READY, "a", "p", "key", ""),
                StartCheckRequest.builder()
                        .projectFile(projectFile(upstream))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .repository("app")
                        .goesOnIn(address)
                        .build());
    }

    /** This machine with its real git, every other program answered by a fake. */
    private PoreloContext withoutPodman() {
        final FakeCommandRunner others = new FakeCommandRunner();
        return new PoreloContext(
                        command ->
                                command.arguments().getFirst().equals("git")
                                        ? context.runner().run(command)
                                        : others.run(command),
                        context.paths(),
                        arguments -> 0)
                .withRuntimes(settings -> new org.fuin.porelo.runtime.recording.RecordingRuntime());
    }

    private StartResult.Refused launched(final Path upstream, final String address)
            throws IOException {
        final LaunchRequest request =
                LaunchRequest.builder()
                        .task("t1")
                        .projectFile(projectFile(upstream))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(true)
                        .clearance("deny")
                        .keep(false)
                        .repository("app")
                        .goesOnIn(address)
                        .build();
        final PrintWriter said = new PrintWriter(new StringWriter());
        return (StartResult.Refused)
                new TaskLaunch(
                                withoutPodman(),
                                request,
                                new StartSteps(step -> {}, said),
                                LaunchOptions.builder(request)
                                        .readingPullRequests(
                                                (project, repository, asking) -> {
                                                    throw new AssertionError("read");
                                                })
                                        .build())
                        .launch(
                                new PrintedNotices(said, said),
                                running -> {
                                    throw new AssertionError("a refused launch never starts");
                                });
    }

    private Path projectFile(final Path upstream) throws IOException {
        return Files.writeString(
                dir.resolve("project.yml"), written(upstream.toString(), "guarded"));
    }

    private SourceStart.Found before(final String upstream, final String securityClass) {
        final Project project = project(upstream, securityClass);
        return SourceStart.before(
                context, project, GateSupport.repository(project, "app"), "main", null, "porelo/t");
    }

    private static Project project(final String upstream, final String securityClass) {
        return ProjectReader.read(
                new java.io.StringReader(written(upstream, securityClass)), "project.yml");
    }

    private static String written(final String upstream, final String securityClass) {
        return """
                project:
                  name: shop
                  security_class: %s
                image:
                  from: ubuntu:24.04
                repositories:
                  app:
                    %s
                """
                .formatted(
                        securityClass,
                        // An offline project takes no address at all.
                        securityClass.equals("offline")
                                ? "nickname: App"
                                : "upstream: \"" + upstream + "\"");
    }

    private Path checkoutWithLib() throws IOException {
        final Path lib = repository("lib");
        final Path app = repository("app");
        git(app, "subtree", "add", "-q", "--squash", "--prefix=lib", lib.toString(), "main");
        return app.toRealPath();
    }

    private Path repository(final String name) throws IOException {
        final Path made = Files.createDirectories(dir.resolve(name));
        git(made, "init", "-q", "-b", "main");
        git(made, "config", "user.name", "Test");
        git(made, "config", "user.email", "test@example.org");
        git(made, "config", "commit.gpgsign", "false");
        Files.writeString(made.resolve(name + ".txt"), name);
        git(made, "add", name + ".txt");
        git(made, "commit", "-q", "-m", "Begin");
        return made;
    }

    private void git(final Path in, final String... arguments) {
        final List<String> line = new ArrayList<>(List.of("git", "-C", in.toString()));
        line.addAll(List.of(arguments));
        context.runner().runOrFail(Command.of(line));
    }

    private void ask(final String question, final SourceChecks.Outcome outcome) {
        final List<SourceChecks.Check> checks =
                answers.of(
                        question,
                        () -> {
                            asked.incrementAndGet();
                            return List.of(
                                    new SourceChecks.Check(
                                            "lib",
                                            "/srv/lib.git",
                                            null,
                                            outcome,
                                            true,
                                            "",
                                            null,
                                            null,
                                            "",
                                            ""));
                        });
        assertThat(checks).hasSize(1);
    }
}
