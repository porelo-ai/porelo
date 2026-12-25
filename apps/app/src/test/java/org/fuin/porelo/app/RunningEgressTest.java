package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.egress.RunningEgress;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.shield.NamePolicy;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.GrantedNames;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link RunningEgress}: giving a task that is already running somewhere new to reach,
 * instead of throwing away an hour of work to change a line in a file.
 */
class RunningEgressTest {

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private Path root;

    private PoreloContext context(Path dir) {
        root = dir;
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    /** The task's process: this one. */
    private static final long PROCESS = ProcessHandle.current().pid();

    /** A running task. */
    private Path task(String container, String securityClass) throws IOException {
        runner.answering("ps", container + "\tUp 4 minutes\t1788500000\t0\n");
        // As podman answers for a running container: its id, and its process, a live one here.
        runner.answering("{{.Id}}", ID + "\n");
        runner.answering("{{.State.Pid}}", PROCESS + " " + ID + "\n");
        final Path state = root.resolve("run/porelo").resolve(container);
        Files.createDirectories(state);
        new Sidecar(
                        Sidecar.VERSION,
                        "uc",
                        securityClass,
                        state.resolve("r.nft").toString(),
                        "/usr/bin/porelo",
                        state.toString())
                .writeTo(state.resolve("sidecar.json"));
        LegacyTaskFixture.resolverAndProxy(state, state);
        return state;
    }

    @Test
    void aTaskWithoutAResolverAndProxyIsNeitherWidenedNorNarrowedAndSaysWhy(@TempDir Path dir)
            throws IOException {
        // Harm: a success for a change nothing of the running task reads.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        new org.fuin.porelo.app.taskstate.TaskHelpers(List.of()).writeTo(state);
        GrantedNames.add(state, "granted.example.test");

        for (final boolean dryRun : new boolean[] {true, false}) {
            final RunningEgress.Effect widened =
                    new RunningEgress(context)
                            .widen(
                                    "porelo-uc-shell-1",
                                    List.of("docs.example.test"),
                                    RunningEgress.Scope.RUN,
                                    dryRun);
            final RunningEgress.Withdrawal narrowed =
                    new RunningEgress(context)
                            .narrow(
                                    "porelo-uc-shell-1",
                                    List.of("granted.example.test"),
                                    RunningEgress.Scope.RUN,
                                    dryRun);

            assertThat(widened.outcome()).isEqualTo(RunningEgress.Outcome.FAILED);
            assertThat(widened.detail()).contains("made by an earlier Porelo", "start a new task");
            assertThat(narrowed.outcome()).isEqualTo(RunningEgress.Outcome.FAILED);
            assertThat(narrowed.detail()).contains("made by an earlier Porelo", "start a new task");
        }
        assertThat(GrantedNames.all(state)).containsExactly("granted.example.test");
    }

    private RunningEgress.Effect widen(PoreloContext context, String... names) {
        return new RunningEgress(context)
                .widen("porelo-uc-shell-1", List.of(names), RunningEgress.Scope.RUN, false);
    }

    @Test
    void aWidenedNameIsLetThroughAtItsFirstConnection(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        assertThat(reached(state, "docs.example.test")).isEqualTo(NamePolicy.Answer.REFUSED);

        assertThat(widen(context, "docs.example.test").outcome())
                .isEqualTo(RunningEgress.Outcome.WIDENED);

        assertThat(reached(state, "docs.example.test"))
                .as("what the task's resolver and proxy decide right after")
                .isEqualTo(NamePolicy.Answer.REACHED);
        assertThat(runner.lines())
                .as("nothing has to be told: the program reads the task's state at each decision")
                .noneMatch(line -> line.startsWith("kill") || line.contains("nft"));
    }

    /** What the task's resolver and proxy decide on a name, from the state a widening writes. */
    private static NamePolicy.Answer reached(final Path state, final String name) {
        return new NamePolicy(
                        List.of("declared.test"),
                        List.of("telemetry.example"),
                        List.of(),
                        () -> {
                            try {
                                return new NamePolicy.Changes(
                                        GrantedNames.all(state), GrantedNames.withdrawn(state));
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        })
                .of(name);
    }

    @Test
    void refusesATaskThatIsNotRunning(@TempDir Path dir) {

        // Nothing can be changed in a container that is gone, and saying so beats writing files
        // nobody will read.
        final PoreloContext context = context(dir);

        assertThat(
                        new RunningEgress(context)
                                .widen(
                                        "porelo-uc-shell-1",
                                        List.of("docs.example.test"),
                                        RunningEgress.Scope.RUN,
                                        false)
                                .outcome())
                .isEqualTo(RunningEgress.Outcome.NOT_RUNNING);
    }

    @Test
    void refusesAnOfflineProjectAndChangesNothing(@TempDir Path dir) throws IOException {

        // The class is the project's promise that its tasks reach nothing. A run that could step
        // around it at will would make the promise worth nothing.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "offline");

        final RunningEgress.Effect effect = widen(context, "docs.example.test");

        assertThat(effect.outcome()).isEqualTo(RunningEgress.Outcome.REFUSED_BY_CLASS);
        assertThat(effect.detail()).contains("offline");
        assertThat(GrantedNames.all(state)).isEmpty();
    }

    @Test
    void aPreviewChangesNothingAtAll(@TempDir Path dir) throws IOException {

        // The most consequential edit in the product, and more so against a task that is running
        // than against a file.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");

        final RunningEgress.Effect effect =
                new RunningEgress(context)
                        .widen(
                                "porelo-uc-shell-1",
                                List.of("docs.example.test"),
                                RunningEgress.Scope.RUN,
                                true);

        assertThat(effect.outcome()).isEqualTo(RunningEgress.Outcome.PREVIEWED);
        assertThat(effect.opens()).containsExactly("docs.example.test");
        assertThat(GrantedNames.all(state)).isEmpty();
    }

    @Test
    void sayingWhatIsAlreadyGrantedChangesNothing(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        widen(context, "docs.example.test");

        assertThat(widen(context, "docs.example.test").outcome())
                .isEqualTo(RunningEgress.Outcome.NO_CHANGE);
        assertThat(GrantedNames.all(state)).containsExactly("docs.example.test");
    }

    @Test
    void changesNoProjectFileAndSaysTheSectionToWriteWhenAskedTo(@TempDir Path dir)
            throws IOException {

        final PoreloContext context = context(dir);
        task("porelo-uc-shell-1", "guarded");
        final Path projectFile = project(dir);
        final String before = Files.readString(projectFile);

        final RunningEgress.Effect effect =
                new RunningEgress(context)
                        .widen(
                                "porelo-uc-shell-1",
                                List.of("docs.example.test"),
                                RunningEgress.Scope.RUN_AND_PROJECT,
                                false);

        assertThat(effect.outcome()).isEqualTo(RunningEgress.Outcome.WIDENED);
        assertThat(effect.persisted()).isFalse();
        assertThat(Files.readString(projectFile)).as("the file is the person's").isEqualTo(before);
        assertThat(effect.detail())
                .contains("Porelo does not change " + projectFile)
                .endsWith("egress:\n  domains:\n    - docs.example.test");
        // What the command prints: with --task nobody named the project, so the file comes from
        // here.
        assertThat(effect.file()).as("the file to write into").isNotNull();
        assertThat(Path.of(effect.file())).isEqualTo(projectFile);
    }

    @Test
    void saysTheRunWasWidenedEvenWhenTheFileCouldNotBe(@TempDir Path dir) throws IOException {

        // The lie in the more dangerous direction would be reporting a failure: somebody would
        // believe nothing had changed, while the running task can now reach the host.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");

        final RunningEgress.Effect effect =
                new RunningEgress(context)
                        .widen(
                                "porelo-uc-shell-1",
                                List.of("docs.example.test"),
                                RunningEgress.Scope.RUN_AND_PROJECT,
                                false);

        assertThat(effect.outcome()).isEqualTo(RunningEgress.Outcome.NO_PROJECT_FILE);
        assertThat(effect.persisted()).isFalse();
        assertThat(effect.detail()).contains("the run was widened");
        assertThat(GrantedNames.all(state)).containsExactly("docs.example.test");
    }

    /** A project file, and the registry entry that lets the daemon find it by project name. */
    private Path project(Path dir) throws IOException {
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                """,
                StandardCharsets.UTF_8);
        final Path entry = dir.resolve("data/porelo/projects/uc");
        Files.createDirectories(entry.getParent());
        Files.writeString(entry, file + "\n", StandardCharsets.UTF_8);
        return file;
    }

    private RunningEgress.Withdrawal narrow(PoreloContext context, String... names) {
        return new RunningEgress(context)
                .narrow("porelo-uc-shell-1", List.of(names), RunningEgress.Scope.RUN, false);
    }

    @Test
    void aNarrowedNameIsRefusedFromTheNextConnectionOn(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        widen(context, "example.test");

        final RunningEgress.Withdrawal taken = narrow(context, "example.test");

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(taken.closes()).containsExactly("example.test");
        assertThat(reached(state, "example.test")).isEqualTo(NamePolicy.Answer.REFUSED);
        assertThat(reached(state, "declared.test"))
                .as("a name nobody withdrew is untouched")
                .isEqualTo(NamePolicy.Answer.REACHED);
        assertThat(runner.lines())
                .as("the firewall holds no address of a name")
                .noneMatch(line -> line.contains("nft"));
    }

    @Test
    void withdrawingAParentKeepsASubdomainGrantedOnItsOwn(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        // The subdomain first: once example.test is granted, it covers api.example.test, and
        // widening that changes nothing.
        widen(context, "api.example.test");
        widen(context, "example.test");

        narrow(context, "example.test");

        assertThat(reached(state, "cdn.example.test")).isEqualTo(NamePolicy.Answer.REFUSED);
        assertThat(reached(state, "api.example.test"))
                .as("still granted on its own")
                .isEqualTo(NamePolicy.Answer.REACHED);
    }

    @Test
    void aNameNobodyGrantedIsNotAnError(@TempDir Path dir) throws IOException {

        // Asking to close what was never open is the outcome asked for. Two withdrawals of the same
        // name land here as well.
        final PoreloContext context = context(dir);
        task("porelo-uc-shell-1", "guarded");

        final RunningEgress.Withdrawal taken = narrow(context, "never-granted.test");

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NO_CHANGE);
    }

    @Test
    void aPreviewOfNarrowingChangesNothingAtAll(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        widen(context, "example.test");
        final java.util.Map<Path, String> before = files(state);

        final RunningEgress.Withdrawal taken =
                new RunningEgress(context)
                        .narrow(
                                "porelo-uc-shell-1",
                                List.of("example.test"),
                                RunningEgress.Scope.RUN,
                                true);

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.PREVIEWED);
        assertThat(taken.closes()).containsExactly("example.test");
        assertThat(files(state)).isEqualTo(before);
        assertThat(reached(state, "example.test")).isEqualTo(NamePolicy.Answer.REACHED);
    }

    /** Every file under a directory, by its path, with its content. */
    private static java.util.Map<Path, String> files(final Path directory) throws IOException {
        final java.util.Map<Path, String> files = new java.util.TreeMap<>();
        try (var walk = Files.walk(directory)) {
            for (final Path file : walk.toList()) {
                files.put(
                        directory.relativize(file),
                        Files.isDirectory(file)
                                ? "directory"
                                : java.util.Base64.getEncoder()
                                        .encodeToString(Files.readAllBytes(file)));
            }
        }
        return files;
    }

    @Test
    void narrowingRefusesATaskThatIsNotRunning(@TempDir Path dir) {

        assertThat(narrow(context(dir), "example.test").outcome())
                .isEqualTo(RunningEgress.Outcome.NOT_RUNNING);
    }

    @Test
    void aNameThatIsNoHostNameIsNotRecorded(@TempDir Path dir) throws IOException {
        // The record is one name a line: a line break would grant a name nobody was shown.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");

        for (final String name : List.of("example.test/#", "#", "example.test\nother.test")) {
            final RunningEgress.Effect effect = widen(context, name);

            assertThat(effect.outcome()).as(name).isEqualTo(RunningEgress.Outcome.REFUSED_NAME);
            assertThat(effect.detail()).as(name).contains("is not a host name");
        }
        assertThat(GrantedNames.all(state)).isEmpty();
    }

    @Test
    void doesNotWidenANameTheTaskRefusesNorOneUnderIt(@TempDir Path dir) throws IOException {
        // A refusal wins over a grant in the task's resolver and proxy, so a success reported here
        // would be one they do not honour.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        new org.fuin.porelo.app.taskstate.TaskHelpers(
                        List.of(
                                new org.fuin.porelo.app.taskstate.TaskHelpers.Helper(
                                        "egress",
                                        List.of(
                                                "/usr/bin/porelo",
                                                "shield",
                                                "serve",
                                                "--refuse",
                                                "ads.example,Telemetry.Example"),
                                        java.util.Map.of(),
                                        org.fuin.porelo.app.taskstate.TaskHelpers.BEFORE)))
                .writeTo(state);

        for (final String name : List.of("eu.telemetry.example", "EU.Telemetry.example.")) {
            final RunningEgress.Effect effect = widen(context, name);

            assertThat(effect.outcome()).as(name).isEqualTo(RunningEgress.Outcome.REFUSED_NAME);
            assertThat(effect.detail())
                    .contains(name + " is refused for this task, under Telemetry.Example");
        }
        assertThat(GrantedNames.all(state)).isEmpty();
    }

    /** The id podman and the task's record agree on, which is what lets a task be found by name. */
    private static final String ID = "a".repeat(64);

    /**
     * A running task as {@code porelo task start} leaves one today: a container spelled from its
     * project and its name, labelled and recorded so that the name the task list shows finds it.
     */
    private Path listedTask(String container, String project, String name) throws IOException {
        final Path state = task(container, "guarded");
        runner.answering(
                "ps",
                container
                        + "\tUp 4 minutes\t1788500000\t0\t"
                        + project
                        + "\tguarded\t\t\t"
                        + ID
                        + "\t"
                        + name
                        + "\n");
        new Sidecar(
                        Sidecar.VERSION,
                        project,
                        "guarded",
                        state.resolve("r.nft").toString(),
                        "/usr/bin/porelo",
                        state.toString(),
                        name,
                        null,
                        null,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT,
                        Sidecar.NETWORK)
                .writeTo(state.resolve("sidecar.json"));
        Sidecar.recordId(state, ID);
        return state;
    }

    @Test
    void widensATaskByTheNameTheTaskListShows(@TempDir Path dir) throws IOException {
        // Filed from a VM run: 'task status cnt-2' found the task, '--task cnt-2' answered that no
        // running task had that name, and only the container's name worked.
        final PoreloContext context = context(dir);
        final Path state = listedTask("porelo-uc_cnt-2", "uc", "cnt-2");

        final RunningEgress.Effect effect =
                new RunningEgress(context)
                        .widen(
                                "cnt-2",
                                List.of("docs.example.test"),
                                RunningEgress.Scope.RUN,
                                false);

        assertThat(effect.outcome())
                .as("%s", effect.detail())
                .isEqualTo(RunningEgress.Outcome.WIDENED);
        assertThat(GrantedNames.all(state)).containsExactly("docs.example.test");
    }

    @Test
    void widensATaskByItsContainersNameAsBefore(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        final Path state = listedTask("porelo-uc_cnt-2", "uc", "cnt-2");

        assertThat(
                        new RunningEgress(context)
                                .widen(
                                        "porelo-uc_cnt-2",
                                        List.of("docs.example.test"),
                                        RunningEgress.Scope.RUN,
                                        false)
                                .outcome())
                .isEqualTo(RunningEgress.Outcome.WIDENED);
        assertThat(GrantedNames.all(state)).containsExactly("docs.example.test");
    }

    @Test
    void narrowsATaskByTheNameTheTaskListShows(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        final Path state = listedTask("porelo-uc_cnt-2", "uc", "cnt-2");
        new RunningEgress(context)
                .widen("porelo-uc_cnt-2", List.of("example.test"), RunningEgress.Scope.RUN, false);

        final RunningEgress.Withdrawal taken =
                new RunningEgress(context)
                        .narrow("cnt-2", List.of("example.test"), RunningEgress.Scope.RUN, false);

        assertThat(taken.outcome())
                .as("%s", taken.detail())
                .isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(taken.closes()).containsExactly("example.test");
        assertThat(GrantedNames.all(state)).doesNotContain("example.test");
    }

    @Test
    void aNameNoRunningTaskHasIsRefusedEitherWay(@TempDir Path dir) throws IOException {
        // Found by name or not at all: a name no task has must not reach some other task's files.
        final PoreloContext context = context(dir);
        final Path state = listedTask("porelo-uc_cnt-2", "uc", "cnt-2");

        final RunningEgress.Effect widened =
                new RunningEgress(context)
                        .widen(
                                "cnt-3",
                                List.of("docs.example.test"),
                                RunningEgress.Scope.RUN,
                                false);
        final RunningEgress.Withdrawal narrowed =
                new RunningEgress(context)
                        .narrow("cnt-3", List.of("declared.test"), RunningEgress.Scope.RUN, false);

        assertThat(widened.outcome()).isEqualTo(RunningEgress.Outcome.NOT_RUNNING);
        assertThat(widened.detail()).isEqualTo("no running task called cnt-3");
        assertThat(narrowed.outcome()).isEqualTo(RunningEgress.Outcome.NOT_RUNNING);
        assertThat(narrowed.detail()).isEqualTo("no running task called cnt-3");
        assertThat(GrantedNames.all(state)).isEmpty();
    }
}
