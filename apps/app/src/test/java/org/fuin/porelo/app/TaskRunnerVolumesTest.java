package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.signing.SigningShim;
import org.fuin.porelo.app.taskstate.ScreenFile;
import org.fuin.porelo.app.taskstate.StartSpec;
import org.fuin.porelo.app.taskstate.TaskGiven;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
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
        final RecordingRuntime runtime = new RecordingRuntime();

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
