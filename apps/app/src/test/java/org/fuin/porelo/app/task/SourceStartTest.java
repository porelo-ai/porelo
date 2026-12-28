package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.project.DefaultAddition;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.runtime.TestRuntimes;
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

    /** How often git listed the branches of a source at the forge. */
    private final AtomicInteger asked = new AtomicInteger();

    /** What the forge's address stands for, or {@code null} while it takes nobody. */
    private Path atTheForge;

    private final KeptAnswers kept = new KeptAnswers();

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

        final DefaultProject.Entry entry = adding.add(upstream, null);
        final Path mirror = SubtreeSources.place(context, entry);
        Files.createDirectories(mirror.getParent());
        git(checkout, "clone", "-q", "--mirror", checkout.toString(), mirror.toString());
        assertThat(inDefault(entry))
                .as("without the checkout named")
                .doesNotContain(SourceChecks.Outcome.READY)
                .hasSize(1);

        final DefaultProject.Entry own = adding.addCheckout(checkout, null);
        assertThat(own.name()).as("an entry of its own").isNotEqualTo(entry.name());
        assertThat(inDefault(own))
                .as("a start in a checkout asks none: its work comes back into the checkout")
                .isEmpty();
    }

    // Harm: a window refuses a start that works.
    @Test
    void theCheckTakesACheckoutOnATasksBranch() throws Exception {
        final Path checkout = checkoutWithLib();
        final DefaultProject.Entry own =
                new DefaultAddition(DefaultAddition.Parts.of(context)).addCheckout(checkout, null);
        git(checkout, "switch", "-q", "-c", "porelo/earlier");

        assertThat(canStart(own).outcome()).isNotEqualTo(StartCheck.Outcome.BRANCH_REFUSED);
    }

    // Harm: a start is refused over what was committed after the commit it took.
    @Test
    void aTasksBranchIsJudgedByTheCommitTheGateKeptAlone() throws IOException {
        final Path checkout = checkoutWithLib();
        git(checkout, "update-ref", "refs/porelo/base/next", "main^1");
        git(checkout, "switch", "-q", "-c", "porelo/earlier");
        final Project project = project(checkout.toString(), "guarded");

        assertThat(
                        SourceStart.of(
                                        context,
                                        project,
                                        GateSupport.repository(project, "app"),
                                        checkout,
                                        new TaskBase("porelo/earlier", "CHECKOUT", checkout),
                                        "refs/porelo/base/next",
                                        "porelo/next",
                                        false)
                                .checks())
                .isEmpty();
    }

    private StartCheck.Result canStart(final DefaultProject.Entry entry) {
        final ProcessCommandRunner real = new ProcessCommandRunner();
        // Only git runs here: no container is there to ask about.
        final PoreloContext withoutContainers =
                new PoreloContext(
                                command ->
                                        "git".equals(command.arguments().getFirst())
                                                ? real.run(command)
                                                : new CommandResult(command, 0, "", ""),
                                context.paths(),
                                arguments -> 0)
                        .withRuntimes(TestRuntimes.PODMAN);
        return StartCheck.check(
                withoutContainers,
                StartCheckRequest.builder()
                        .projectFile(new DefaultProject(context).file())
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .repository(entry.name())
                        .taskName("next")
                        .build());
    }

    private List<SourceChecks.Outcome> inDefault(final DefaultProject.Entry entry) {
        final Project project = ProjectReader.plain().read(new DefaultProject(context).file());
        return SourceStart.before(
                        context,
                        project,
                        GateSupport.repository(project, entry.name()),
                        "main",
                        null,
                        "porelo/t",
                        KeptAnswers.Reading.NONE)
                .checks()
                .stream()
                .map(SourceChecks.Check::outcome)
                .toList();
    }

    // Harm: a start goes on with an access that was taken away since the check.
    @Test
    void aStartAsksAnewWhatTheCheckBeforeItHeard() throws IOException {
        final Path checkout = checkoutWithLib();
        atTheForge = dir.resolve("lib");
        context = answeringForTheForge();
        new SubtreeSources(context)
                .keep(checkout, new SubtreeSources.Kept("lib", FORGE, "main", false, null));
        assertThat(SourceChecks.ready(before(checkout.toString(), "guarded").checks())).isTrue();
        final int first = asked.get();
        assertThat(first).isPositive();

        // Nothing here changes: the forge alone says no from now on.
        atTheForge = null;
        assertThat(SourceChecks.ready(before(checkout.toString(), "guarded").checks()))
                .as("the next check, a moment later")
                .isTrue();
        assertThat(asked).as("which asked nobody").hasValue(first);

        final Project project = project(checkout.toString(), "guarded");
        assertThat(
                        SourceStart.of(
                                        context,
                                        project,
                                        GateSupport.repository(project, "app"),
                                        checkout,
                                        new TaskBase("main", "FROM"),
                                        "refs/heads/main",
                                        "porelo/t",
                                        false)
                                .checks())
                .extracting(SourceChecks.Check::outcome)
                .hasSize(1)
                .doesNotContain(SourceChecks.Outcome.READY);
        assertThat(asked.get()).as("the start asked").isGreaterThan(first);
    }

    // Harm: an address the person took back a moment ago is still taken for ready.
    @Test
    void aChangeOfTheAddressesKeptEndsWhatACheckHeard() throws IOException {
        final Path checkout = checkoutWithLib();
        atTheForge = dir.resolve("lib");
        context = answeringForTheForge();
        final SubtreeSources sources = new SubtreeSources(context);
        sources.keep(checkout, new SubtreeSources.Kept("lib", FORGE, "main", false, null));
        before(checkout.toString(), "guarded");
        final int first = asked.get();

        sources.keep(
                checkout,
                new SubtreeSources.Kept(
                        "other", "https://forge.example/x.git", "main", false, null));

        assertThat(SourceChecks.ready(before(checkout.toString(), "guarded").checks())).isTrue();
        assertThat(asked.get()).isGreaterThan(first);
    }

    private static final String FORGE = "https://forge.example/acme/lib.git";

    /** The real git, for which the forge's address is a repository on this machine. */
    private PoreloContext answeringForTheForge() {
        final CommandRunner real = context.runner();
        return new PoreloContext(
                command -> {
                    if (!command.arguments().contains(FORGE)) {
                        return real.run(command);
                    }
                    if (command.arguments().contains("ls-remote")) {
                        asked.incrementAndGet();
                    }
                    final Path at = atTheForge;
                    if (at == null) {
                        return new CommandResult(
                                command, 128, "", "fatal: the requested URL returned error: 403");
                    }
                    final Map<String, String> variables = new HashMap<>(command.environment());
                    variables.put("GIT_ALLOW_PROTOCOL", "file");
                    return real.run(
                            new Command(
                                    command.arguments().stream()
                                            .map(each -> each.equals(FORGE) ? at.toString() : each)
                                            .toList(),
                                    command.workingDirectory(),
                                    variables,
                                    command.input(),
                                    command.inheritsEnvironment()));
                },
                context.paths(),
                arguments -> 0);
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
                                            "porelo/t",
                                            false)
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
                context,
                project,
                GateSupport.repository(project, "app"),
                "main",
                null,
                "porelo/t",
                kept.reading(
                        () ->
                                AccessStamp.of(
                                        AccessStamp.Parts.of(context),
                                        project.name(),
                                        dir.resolve("project.yml")),
                        context.limits()));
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
}
