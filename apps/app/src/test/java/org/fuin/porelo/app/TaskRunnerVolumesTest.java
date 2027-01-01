package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.signing.SigningShim;
import org.fuin.porelo.app.taskstate.HostDirectories;
import org.fuin.porelo.app.taskstate.HostDirectories.HostDirectoryRefused;
import org.fuin.porelo.app.taskstate.ScreenFile;
import org.fuin.porelo.app.taskstate.StartSpec;
import org.fuin.porelo.app.taskstate.TaskGiven;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.hardening.AccessList;
import org.fuin.porelo.core.hardening.DirectoryAccess;
import org.fuin.porelo.core.hardening.DirectoryAccess.Kind;
import org.fuin.porelo.core.hardening.LinuxReadDescriptor;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.runtime.ContainerDescription;
import org.fuin.porelo.runtime.ContainerDescription.Volume.Purpose;
import org.fuin.porelo.runtime.PodmanArguments;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Pins the purpose and the Podman arguments of every folder a started task receives. */
class TaskRunnerVolumesTest {

    private static final String CONTAINER = "porelo-shop-all";

    @TempDir Path dir;

    private PoreloPaths paths() {
        return new PoreloPaths(
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir),
                dir.resolve("bin"));
    }

    private Path state() {
        return paths().tasks().containerState(CONTAINER);
    }

    private Mailbox mailbox() {
        return new Mailbox(paths().messaging().mailbox(CONTAINER));
    }

    private ContainerDescription startWithEveryMount() throws IOException {
        return startWithEverything(new RecordingRuntime());
    }

    private ContainerDescription startWithEverything(final RecordingRuntime runtime)
            throws IOException {
        final PoreloPaths paths = paths();
        final Path authority = paths.taskCaCertificates();
        Files.createDirectories(authority.getParent());
        try (var in = getClass().getResourceAsStream("/tls/task-authority.pem")) {
            Files.copy(Objects.requireNonNull(in), authority);
        }
        Files.setPosixFilePermissions(authority, PosixFilePermissions.fromString("rw-------"));
        Files.createDirectories(mailbox().box());
        final TaskGuide guide = new TaskGuide(paths, CONTAINER);
        Files.createDirectories(guide.directory());
        Files.writeString(guide.file(), "Read the given files and write the result.\n");
        new TaskResult(paths).prepare(CONTAINER, "answer.txt");
        new TaskGiven(paths).prepare(CONTAINER, Map.of("request.txt", "Summarize the project."));
        Files.createDirectories(new TaskRepositories(paths, CONTAINER).directory());

        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                project:
                  name: shop
                  security_class: guarded
                image:
                  from: ubuntu:24.04
                """),
                        "test");
        new TaskRunner(new FakeCommandRunner(), paths, runtime)
                .start(
                        StartSpec.builder()
                                .project(project)
                                .container(CONTAINER)
                                .environment(Map.of("GIT_SSH_KEYGEN", SigningShim.MOUNT))
                                .wiring(TaskWiring.none().withMailbox(mailbox().box()))
                                .out(new PrintWriter(new StringWriter()))
                                .build());

        assertThat(runtime.state().asked).contains("start " + CONTAINER);
        assertThat(runtime.state().described).hasSize(1);
        return runtime.state().described.getFirst();
    }

    @Test
    void everyMountOfAStartedTaskSaysWhatItIsFor() throws IOException {
        final ContainerDescription description = startWithEveryMount();

        assertThat(description.volumes().entrySet())
                .extracting(
                        Map.Entry::getKey,
                        entry -> entry.getValue().mountPoint(),
                        entry -> entry.getValue().purpose())
                .containsExactlyInAnyOrder(
                        tuple(
                                state().resolve("task-ca-certificates.pem"),
                                "/porelo/host-ca.pem",
                                Purpose.HAND_IN),
                        tuple(state().resolve("sign"), "/run/porelo/sign", Purpose.HAND_IN),
                        tuple(
                                new TaskGiven(paths()).files(CONTAINER),
                                "/run/porelo/given",
                                Purpose.HAND_IN),
                        tuple(
                                new TaskRepositories(paths(), CONTAINER).directory(),
                                "/workspace",
                                Purpose.HAND_IN),
                        tuple(
                                new TaskGuide(paths(), CONTAINER).directory(),
                                "/run/porelo/guide",
                                Purpose.HAND_IN),
                        tuple(
                                new TaskResult(paths()).box(CONTAINER),
                                "/run/porelo/result",
                                Purpose.RESULT),
                        tuple(mailbox().box(), "/run/porelo/mail", Purpose.LIVE_CHANNEL),
                        tuple(
                                ScreenFile.directory(state()),
                                "/run/porelo/screen",
                                Purpose.LIVE_CHANNEL));
    }

    // Harm: a task under gVisor starts with a directory of the person's that it cannot open.
    @Test
    void aTaskUnderGvisorGetsNoDirectoryOfThisHost() {
        final RecordingRuntime runtime = new RecordingRuntime();

        assertThat(TaskRunner.exchangeRefusal(runtime.facts(), TaskRuntime.GVISOR))
                .contains("gVisor", "porelo task give", "porelo task take-out");
        assertThat(TaskRunner.exchangeRefusal(runtime.facts(), TaskRuntime.STANDARD)).isNull();
        runtime.state().sharesFolders = false;
        assertThat(TaskRunner.exchangeRefusal(runtime.facts(), TaskRuntime.STANDARD))
                .contains("shares no folder");
    }

    // Harm: on a runtime without shared folders a task has none of what it was given, in silence.
    @Test
    void withoutSharedFoldersNothingIsMountedAndEachOfThemIsCarried() throws IOException {
        final RecordingRuntime runtime = new RecordingRuntime();
        runtime.state().sharesFolders = false;
        Files.createDirectories(new TaskRepositories(paths(), CONTAINER).directory());
        Files.writeString(
                new TaskRepositories(paths(), CONTAINER).directory().resolve("a.txt"), "one");

        final ContainerDescription description = startWithEverything(runtime);
        new TaskRunner(new FakeCommandRunner(), paths(), runtime).carryIn(CONTAINER, false);

        assertThat(description.volumes()).isEmpty();
        assertThat(PodmanArguments.create(description)).doesNotContain("--volume");
        assertThat(description.environment())
                .as("Node reads the same authority as with a mount")
                .containsEntry("NODE_EXTRA_CA_CERTS", "/porelo/host-ca.pem");
        assertThat(runtime.state().tasks.get(CONTAINER).files)
                .containsKeys("/porelo/host-ca.pem", "/run/porelo/sign")
                .containsEntry("/run/porelo/given/request.txt", "Summarize the project.")
                .containsEntry(
                        "/run/porelo/guide/README.md",
                        "Read the given files and write the result.\n")
                .containsEntry("/workspace/a.txt", "one");
        assertThat(runtime.state().tasks.get(CONTAINER).directories).contains("/run/porelo/result");
    }

    /** Starts a task whose builds may start containers from the image named. */
    private RecordingRuntime startWithContainers(
            final RecordingRuntime runtime, final StringWriter said) throws IOException {
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                project:
                  name: shop
                  security_class: guarded
                image:
                  from: ubuntu:24.04
                """),
                        "test");
        new TaskRunner(new FakeCommandRunner(), paths(), runtime)
                .start(
                        StartSpec.builder()
                                .project(project)
                                .container(CONTAINER)
                                .containerImages(List.of("docker.io/library/postgres:16"))
                                .out(new PrintWriter(said))
                                .build());
        return runtime;
    }

    @Test
    void theImagesOfABuildsContainersAreThereBeforeTheTaskRunsAndItSharesItsLimits()
            throws IOException {
        // Harm: a running task fetches an image, or its containers take its limits a second time.
        final StringWriter said = new StringWriter();
        final RecordingRuntime runtime = startWithContainers(new RecordingRuntime(), said);

        final List<String> asked = runtime.state().asked;
        assertThat(asked.indexOf("load docker.io/library/postgres:16"))
                .isPositive()
                .isLessThan(asked.indexOf("start " + CONTAINER));
        assertThat(said.toString()).contains("loading   docker.io/library/postgres:16");
        assertThat(PodmanArguments.create(runtime.state().described.getFirst()))
                .anyMatch(argument -> argument.matches("porelo-[0-9a-f]{64}\\.slice"));
    }

    /** The number a task's user has on this host in these tests. */
    private static final long AGENT = 101000;

    private Path shared() throws IOException {
        return Files.createDirectories(dir.toRealPath().resolve("shared"));
    }

    private static String identity(final Path directory) throws IOException {
        return Files.getAttribute(directory, "unix:dev")
                + " "
                + Files.getAttribute(directory, "unix:ino");
    }

    /** Whether the directory's own list names the task's user. */
    private boolean opened() throws IOException {
        try (var open = LinuxReadDescriptor.open(shared(), true)) {
            final AccessList list = DirectoryAccess.ofSystem().read(open, Kind.ACCESS);
            return list != null && list.entry(AccessList.Tag.USER, AGENT) != null;
        }
    }

    /** Starts a task with the shared directory, whose container says it has {@code inside}. */
    private RecordingRuntime startWithDirectory(final RecordingRuntime runtime, final String inside)
            throws IOException {
        return startWithDirectory(runtime, inside, 0);
    }

    /** The same, with what a look for a file in the container's directory answers. */
    private RecordingRuntime startWithDirectory(
            final RecordingRuntime runtime, final String inside, final int look)
            throws IOException {
        runtime.state().layers = dir.resolve("storage/overlay");
        runtime.state().hostUser = AGENT;
        runtime.state()
                .during
                .put(
                        "start",
                        () -> {
                            final var answers = runtime.state().tasks.get(CONTAINER).answers;
                            answers.put("stat", new RecordingRuntime.Reply(0, inside));
                            answers.put("test", new RecordingRuntime.Reply(look, ""));
                        });
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                project:
                  name: shop
                  security_class: guarded
                image:
                  from: ubuntu:24.04
                """),
                        "test");
        final PoreloContext context =
                new PoreloContext(new FakeCommandRunner(), paths(), arguments -> 0)
                        .withRuntimes(settings -> runtime);
        try (HostDirectories.Pinned pinned =
                HostDirectories.of(context).open(shared().toString())) {
            new TaskRunner(new FakeCommandRunner(), paths(), runtime)
                    .start(
                            StartSpec.builder()
                                    .project(project)
                                    .container(CONTAINER)
                                    .exchange(new StartSpec.Exchange(pinned, Instant.EPOCH))
                                    .out(new PrintWriter(new StringWriter()))
                                    .build());
        }
        return runtime;
    }

    @Test
    void aDirectoryOfTheHostIsMountedForBothSidesAndKeptWithItsTask() throws IOException {
        final RecordingRuntime runtime =
                startWithDirectory(new RecordingRuntime(), identity(shared()));

        final ContainerDescription description = runtime.state().described.getFirst();
        assertThat(PodmanArguments.create(description))
                .as("writable, at its place, with the label other tasks share")
                .contains(shared() + ":/porelo/exchange:z");
        assertThat(description.image())
                .as("made from the very image the user's number was read from")
                .matches("[0-9a-f]{64}");
        assertThat(opened()).as("the task's user may work in it").isTrue();
        assertThat(HostDirectories.known(paths().tasks(), runtime.state().tasks.get(CONTAINER).id))
                .isEqualTo(new HostDirectories.Known.Mounted(shared().toString(), Instant.EPOCH));
    }

    // Harm: the task works in another directory than the one that was judged and accepted.
    @Test
    void aContainerThatHasAnotherDirectoryIsRemovedAndTheRightsGo() throws IOException {
        final RecordingRuntime runtime = new RecordingRuntime();

        assertThatThrownBy(() -> startWithDirectory(runtime, "1 1"))
                .isInstanceOfSatisfying(
                        HostDirectoryRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(HostDirectoryRefused.Reason.REPLACED));

        assertThat(runtime.state().tasks).as("the container").isEmpty();
        assertThat(opened()).as("the right in the directory").isFalse();
    }

    // Harm: under gVisor, which numbers what it mounts itself, no task gets its directory, or the
    // same inode number of another file system passes for it.
    @Test
    void underGvisorTheNumbersInsideSayNothingAndAFileShowsTheDirectory() throws IOException {
        final RecordingRuntime runtime = new RecordingRuntime();
        runtime.state().archivesWhileRunning = false;

        startWithDirectory(runtime, "23 1");
        assertThat(opened()).as("the task's user may work in it").isTrue();
    }

    @Test
    void underGvisorAContainerWithoutTheFileIsRemovedWhateverItsNumbers() throws IOException {
        final RecordingRuntime runtime = new RecordingRuntime();
        runtime.state().archivesWhileRunning = false;
        final String same = "23 " + Files.getAttribute(shared(), "unix:ino");

        assertThatThrownBy(() -> startWithDirectory(runtime, same, 1))
                .isInstanceOfSatisfying(
                        HostDirectoryRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(HostDirectoryRefused.Reason.REPLACED));

        assertThat(runtime.state().tasks).as("the container").isEmpty();
        assertThat(opened()).as("the right in the directory").isFalse();
    }

    // Harm: what cannot be compared is taken for the same directory.
    @Test
    void aContainerThatDoesNotSayWhatItHasIsRemoved() throws IOException {
        final RecordingRuntime runtime = new RecordingRuntime();

        assertThatThrownBy(() -> startWithDirectory(runtime, "")).isInstanceOf(IOException.class);

        assertThat(runtime.state().tasks).as("the container").isEmpty();
        assertThat(opened()).as("the right in the directory").isFalse();
    }

    // Harm: a container with the directory stays behind that no record names.
    @Test
    void aContainerWhoseUseCannotBeKeptIsRemoved() throws IOException {
        final RecordingRuntime runtime = new RecordingRuntime();
        final Path uses = paths().tasks().hostDirectories().resolve("uses");
        runtime.state().during.put("create", () -> uses.toFile().setWritable(false));

        try {
            assertThatThrownBy(() -> startWithDirectory(runtime, identity(shared())))
                    .isInstanceOf(IOException.class);
        } finally {
            assertThat(uses.toFile().setWritable(true)).isTrue();
        }

        assertThat(runtime.state().tasks).as("the container").isEmpty();
        assertThat(runtime.state().asked).as("it never ran").doesNotContain("start " + CONTAINER);
    }

    @Test
    void everyMountKeepsTheSamePodmanArguments() throws IOException {
        final ContainerDescription description = startWithEveryMount();

        assertThat(PodmanArguments.create(description))
                .containsExactly(
                        "--name",
                        CONTAINER,
                        "--security-opt",
                        "no-new-privileges",
                        "--cap-drop",
                        "ALL",
                        "--cap-add",
                        "SETUID,SETGID,NET_BIND_SERVICE",
                        "--user",
                        "root",
                        "--init",
                        "--oom-score-adj=300",
                        "--memory",
                        "8g",
                        "--cpus",
                        "4",
                        "--env-merge",
                        "OMP_NUM_THREADS=${OMP_NUM_THREADS:-4}",
                        "--pids-limit",
                        "2048",
                        "--label",
                        "org.fuin.porelo.runtime=standard",
                        "--network",
                        "private",
                        "--http-proxy=false",
                        "--env",
                        "GIT_SSH_KEYGEN",
                        "--env",
                        "PORELO_LIMITS",
                        "--env",
                        "NODE_EXTRA_CA_CERTS",
                        "--dns",
                        "127.0.0.2",
                        "--dns-search=.",
                        "--annotation",
                        "org.fuin.porelo.sidecar=" + state().resolve("sidecar.json"),
                        "--label",
                        "org.fuin.porelo.project=shop",
                        "--label",
                        "org.fuin.porelo.class=guarded",
                        "--label",
                        "org.fuin.porelo.repository=shop",
                        "--label",
                        "org.fuin.porelo.commit=",
                        "--volume",
                        state().resolve("task-ca-certificates.pem") + ":/porelo/host-ca.pem:ro,Z",
                        "--volume",
                        mailbox().box() + ":/run/porelo/mail:Z",
                        "--volume",
                        ScreenFile.directory(state()) + ":/run/porelo/screen:Z",
                        "--volume",
                        state().resolve("sign") + ":/run/porelo/sign:ro,Z",
                        "--volume",
                        new TaskGuide(paths(), CONTAINER).directory() + ":/run/porelo/guide:Z",
                        "--volume",
                        new TaskResult(paths()).box(CONTAINER) + ":/run/porelo/result:Z",
                        "--volume",
                        new TaskGiven(paths()).files(CONTAINER) + ":/run/porelo/given:ro,Z",
                        "--volume",
                        new TaskRepositories(paths(), CONTAINER).directory() + ":/workspace:ro,Z",
                        "porelo/shop",
                        "sleep",
                        "infinity");
    }
}
