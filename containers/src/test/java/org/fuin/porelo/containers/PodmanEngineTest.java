package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Tests what podman is really handed, by a program in its place that writes it down. */
class PodmanEngineTest {

    private static final String TASK = TestServer.TASK;

    private static final String ID = "9".repeat(64);

    private static final String HOLDER = "8".repeat(64);

    /** Notes its arguments, environment, input and file of variables, and prints an answer. */
    private static final String PODMAN =
            """
            #!/bin/sh
            here=%s
            for each in "$@"; do printf '%%s\\n' "$each" >> "$here/arguments"; done
            printf -- '--end--\\n' >> "$here/arguments"
            /usr/bin/env > "$here/environment"
            for each in "$@"; do
                case "$each" in
                    --env-file=*)
                        /bin/cp "${each#--env-file=}" "$here/variables"
                        /usr/bin/stat -c %%a "${each#--env-file=}" > "$here/mode" ;;
                esac
            done
            case "$1 $2" in
                "secret create") /bin/cat > "$here/input" ;;
                "exec --interactive")
                    if [ -f "$here/notice" ]; then printf 'whole'; /bin/cat "$here/notice" >&2; fi
                    /bin/cat; printf 'last' ;;
            esac
            [ -f "$here/errors" ] && /bin/cat "$here/errors" >&2
            [ -f "$here/answer" ] && /bin/cat "$here/answer"
            [ -f "$here/code" ] && exit "$(/bin/cat "$here/code")"
            exit 0
            """;

    @TempDir private Path directory;

    private Path folder;

    private final Map<String, String> own =
            new HashMap<>(
                    Map.of(
                            "HOME", "/home/person",
                            "PATH", "/usr/bin:/bin",
                            "CONTAINERS_CONF", "/host/conf",
                            "HTTPS_PROXY", "http://proxy"));

    private PodmanEngine engine;

    @BeforeEach
    void install() throws IOException {
        folder = directory.resolve("own");
        OwnFiles.folder(folder);
        Files.writeString(directory.resolve("podman"), String.format(PODMAN, directory));
        Files.setPosixFilePermissions(
                directory.resolve("podman"), PosixFilePermissions.fromString("rwx------"));
        engine = engine(List.of("--runtime", "/runsc"));
        answer(ID + "\n");
    }

    private PodmanEngine engine(final List<String> gvisor) throws IOException {
        return new PodmanEngine(
                new ProcessCommandRunner(),
                directory.resolve("podman").toString(),
                folder,
                own::get,
                LimitFactors.DEFAULT,
                gvisor);
    }

    private void answer(final String text) throws IOException {
        Files.writeString(directory.resolve("answer"), text);
    }

    private void fail(final int code, final String errors) throws IOException {
        Files.writeString(directory.resolve("code"), String.valueOf(code));
        Files.writeString(directory.resolve("errors"), errors);
    }

    private String noted(final String name) throws IOException {
        return Files.readString(directory.resolve(name));
    }

    private List<String> arguments() throws IOException {
        return noted("arguments").lines().toList();
    }

    private static Engine.Creation creation(
            final List<String> command,
            final Map<String, String> variables,
            final @Nullable String holder) {
        return new Engine.Creation(
                TASK,
                TestServer.POSTGRES,
                List.of("sh", "a \"b\""),
                command,
                "70:70",
                "/srv",
                variables,
                Map.of("KEY", "secret-1"),
                "porelo-task.slice",
                holder,
                TestServer.NO_CARRIER);
    }

    @Test
    void aContainerHasNoNetworkNoRightsAndNoOptionOfTheBuild() throws Exception {
        assertThat(engine.create(creation(List.of("--privileged", "-v", "/:/x"), Map.of(), null)))
                .isEqualTo(ID);

        final List<String> arguments = arguments();
        assertThat(arguments)
                .contains(
                        "create",
                        "--pull=never",
                        "--network=none",
                        "--volume=/nowhere/carrier:/.porelo:ro,z",
                        "--cap-drop=ALL",
                        "--cap-add=SETUID,SETGID",
                        "--security-opt=no-new-privileges",
                        "--read-only=false",
                        "--image-volume=ignore",
                        "--no-healthcheck",
                        "--restart=no",
                        "--log-driver=k8s-file",
                        "--log-opt=max-size=10mb",
                        "--http-proxy=false",
                        "--cgroup-parent=porelo-task.slice",
                        "--label=" + PodmanEngine.LABEL + "=" + TASK,
                        "--secret=secret-1,type=env,target=KEY",
                        "--user=70:70",
                        "--workdir=/srv",
                        "--entrypoint=[\"sh\",\"a \\\"b\\\"\"]")
                .doesNotContain("--runtime", "--security-opt=label=disable");
        assertThat(arguments.subList(arguments.indexOf(TestServer.POSTGRES), arguments.size()))
                .as("the image ends podman's options, and the command follows it")
                .containsExactly(TestServer.POSTGRES, "--privileged", "-v", "/:/x", "--end--");
    }

    @Test
    void underGvisorAContainerJoinsItsHoldersNetworkAndHasTheTasksRuntime() throws Exception {
        engine.create(creation(List.of(), Map.of(), HOLDER));

        final List<String> arguments = arguments();
        assertThat(arguments).startsWith("--runtime", "/runsc");
        assertThat(arguments)
                .contains("--network=container:" + HOLDER)
                .as("gVisor refuses a container with an SELinux label")
                .contains("--security-opt=label=disable");
        assertThat(arguments).doesNotContain("--network=none");
        assertThatThrownBy(() -> engine(List.of()).create(creation(List.of(), Map.of(), HOLDER)))
                .as("never made under the standard runtime instead")
                .isInstanceOf(EngineException.class);
    }

    @Test
    void aHolderIsAStandardContainerThatOnlySleeps() throws Exception {
        assertThat(engine.createHolder(TASK, TestServer.TASK_IMAGE, "porelo-task.slice"))
                .isEqualTo(ID);

        final List<String> arguments = arguments();
        assertThat(arguments)
                .contains(
                        "--network=none",
                        "--cap-drop=ALL",
                        "--cgroup-parent=porelo-task.slice",
                        "--label=" + PodmanEngine.LABEL + "=" + TASK,
                        "--entrypoint=[\"sleep\"]")
                .doesNotContain("--runtime", "--security-opt=label=disable")
                .noneMatch(each -> each.startsWith("--volume") || each.startsWith("--cap-add"));
        assertThat(arguments).endsWith(TestServer.TASK_IMAGE, "infinity", "--end--");
    }

    // Harm: gVisor makes no control group, so a container runs without the task's bounds.
    @Test
    void underGvisorNothingStartsWhereNoSliceCanHoldIt() {
        assertThatThrownBy(() -> engine.prepare(ID, "porelo-task.slice"))
                .isInstanceOf(EngineException.class)
                .hasMessageContaining("bounds");
        assertThatThrownBy(() -> engine.start(ID, "porelo-task.slice"))
                .isInstanceOf(EngineException.class);

        assertThat(directory.resolve("arguments")).doesNotExist();
    }

    // Harm: a client that ends its side first loses the end of its answer.
    @Test
    void aWayEndsItsInputAloneAndGivesWhatTheProgramStillSends() throws Exception {
        answer("");
        try (Engine.Way way = engine.connect(ID, 5432, TestServer.NO_CARRIER)) {
            way.input().write("query ".getBytes(StandardCharsets.US_ASCII));
            way.input().flush();
            assertThat(way.output().readNBytes(6)).as("before the end").hasSize(6);

            way.endInput();

            assertThat(new String(way.output().readAllBytes(), StandardCharsets.US_ASCII))
                    .isEqualTo("last");
        }
        assertThat(arguments())
                .containsExactly(
                        "exec",
                        "--interactive",
                        ID,
                        "/.porelo/ld-linux.so.2",
                        "--library-path",
                        "/.porelo",
                        "/.porelo/socat",
                        "-d",
                        "-d",
                        "-t",
                        "86400",
                        "-",
                        "TCP4:127.0.0.1:5432",
                        "--end--");
        assertThat(noted("environment")).doesNotContain("CONTAINERS_CONF");
        assertThatThrownBy(() -> engine.connect(ID, 0, TestServer.NO_CARRIER))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // Harm: a client that reads an answer to its end waits for ever, since the port's end stays
    // unseen while the client's own side is open.
    @Test
    @Timeout(30)
    void aWayEndsOnceThePortHasEndedItsSide() throws Exception {
        answer("");
        Files.writeString(
                directory.resolve("notice"),
                "2026/12/26 10:27:29 socat[5] N socket 2 (fd 5) is at EOF\n");
        try (Engine.Way way = engine.connect(ID, 5432, TestServer.NO_CARRIER)) {
            assertThat(new String(way.output().readAllBytes(), StandardCharsets.US_ASCII))
                    .isEqualTo("wholelast");
        }
    }

    // Harm: the client's own end, or another notice, cuts what the client still sends.
    @Test
    @Timeout(30)
    void noOtherNoticeEndsTheInput() throws Exception {
        answer("");
        Files.writeString(
                directory.resolve("notice"),
                """
                2026/12/26 10:27:29 socat[5] N starting data transfer loop with FDs [0,1] and [5,5]
                2026/12/26 10:27:29 socat[5] N socket 1 (fd 0) is at EOF
                """);
        try (Engine.Way way = engine.connect(ID, 5432, TestServer.NO_CARRIER)) {
            assertThat(way.output().readNBytes(5)).hasSize(5);
            Thread.sleep(300);

            way.input().write("query".getBytes(StandardCharsets.US_ASCII));
            way.input().flush();

            assertThat(way.output().readNBytes(5)).as("what the client sent after it").hasSize(5);
        }
    }

    // Harm: a build's variable steers the program that runs on this host.
    @Test
    void theBuildsVariablesNeverReachPodmansOwnEnvironment() throws Exception {
        final Map<String, String> variables =
                Map.of(
                        "LD_PRELOAD", "/evil.so",
                        "PATH", "/evil",
                        "CONTAINERS_CONF", "/evil.conf",
                        "PASSWORD", "hunter2 #\"'\\ ");

        engine.create(creation(List.of(), variables, null));

        assertThat(noted("environment"))
                .contains("HOME=/home/person", "PATH=/usr/bin:/bin")
                .doesNotContain("evil", "LD_PRELOAD", "CONTAINERS_CONF", "hunter2", "PROXY");
        assertThat(noted("arguments")).doesNotContain("hunter2", "evil", "LD_PRELOAD");
        assertThat(noted("variables").lines().toList())
                .containsExactly(
                        "CONTAINERS_CONF=/evil.conf",
                        "LD_PRELOAD=/evil.so",
                        "PASSWORD=hunter2 #\"'\\ ",
                        "PATH=/evil");
        assertThat(noted("mode").strip()).isEqualTo("600");
    }

    @Test
    void theFileOfVariablesIsGoneAfterACreateAndAFailedOne() throws Exception {
        final Engine.Creation creation = creation(List.of(), Map.of("A", "hunter2"), null);
        engine.create(creation);
        assertThat(folder).isEmptyDirectory();

        fail(125, "Error: no space under /home/person/.local/share\n");
        assertThatThrownBy(() -> engine.create(creation))
                .isInstanceOf(EngineException.class)
                .hasMessageContaining("no space")
                .hasMessageNotContaining("hunter2")
                .hasMessageNotContaining("/home/person");
        assertThat(folder).isEmptyDirectory();
    }

    @Test
    void aSecretIsHandedOverOnStandardInputAlone() throws Exception {
        final String name =
                engine.createSecret(TASK, "hunter2\nhunter3".getBytes(StandardCharsets.UTF_8));

        assertThat(noted("input")).isEqualTo("hunter2\nhunter3");
        assertThat(noted("arguments") + noted("environment")).doesNotContain("hunter");
        assertThat(arguments())
                .containsExactly(
                        "secret",
                        "create",
                        "--label=" + PodmanEngine.LABEL + "=" + TASK,
                        name,
                        "-",
                        "--end--");
    }

    // Harm: what podman does not say is taken for "there is none".
    @Test
    void aContainerThatIsNotThereIsToldFromOneThatCannotBeRead() throws Exception {
        answer(
                "{\"State\":{\"Status\":\"exited\",\"Running\":false,\"ExitCode\":7,"
                        + "\"OOMKilled\":true,\"StartedAt\":\"a\",\"FinishedAt\":\"b\"},"
                        + "\"Created\":\"c\"}\n");
        assertThat(engine.inspect(ID))
                .contains(new Engine.Seen("exited", false, 7, true, "c", "a", "b"));

        fail(125, "Error: no such container " + ID);
        assertThat(engine.inspect(ID)).isEmpty();

        fail(125, "Error: database is locked");
        assertThatThrownBy(() -> engine.inspect(ID)).isInstanceOf(EngineException.class);
    }

    private static String listed(final String id, final String task) {
        return "{\"Id\":\""
                + id
                + "\",\"Labels\":{\""
                + PodmanEngine.LABEL
                + "\":\""
                + task
                + "\"}}";
    }

    // Harm: the person's container goes, since podman's filter took it for the task's.
    @Test
    void onlyWhatNamesTheTaskInItsWholeLabelIsFound() throws Exception {
        answer(
                "["
                        + listed(ID, TASK)
                        + ","
                        + listed(HOLDER, TestServer.OTHER_TASK)
                        + ",{\"Id\":\""
                        + "7".repeat(64)
                        + "\",\"Labels\":null}]");

        assertThat(engine.labelled(TASK)).containsExactly(ID);
        assertThatThrownBy(() -> engine.labelled("")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anythingButAFullIdNeverBecomesAnArgument() {
        for (final String other : List.of("", "--all", "name", ID.substring(1))) {
            assertThatThrownBy(() -> engine.remove(other))
                    .as(other)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(directory.resolve("arguments")).doesNotExist();
    }

    @Test
    void aStopAndARemovalNameTheirTimes() throws Exception {
        engine.stop(ID, Duration.ofSeconds(10));
        engine.remove(ID);

        assertThat(arguments()).contains("--time=10", "--force", "--time=2");
    }

    @Test
    void aCommandInAContainerHasNoInputAndPorelosEnvironment() throws Exception {
        answer("hello\n");
        fail(3, "warned\n");
        try (Engine.Running running = engine.exec(ID, List.of("--user=0", "x"))) {
            assertThat(new String(running.output().readAllBytes(), StandardCharsets.UTF_8))
                    .isEqualTo("hello\n");
            assertThat(new String(running.errors().readAllBytes(), StandardCharsets.UTF_8))
                    .isEqualTo("warned\n");
            assertThat(running.exitCode()).isEqualTo(3);
        }
        assertThat(arguments()).containsExactly("exec", ID, "--user=0", "x", "--end--");
        assertThat(noted("environment")).doesNotContain("CONTAINERS_CONF");
    }
}
