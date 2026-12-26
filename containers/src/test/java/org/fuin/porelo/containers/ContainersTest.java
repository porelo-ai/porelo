package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests a container's life: what is left when a step of it fails, and what is not done twice. */
class ContainersTest {

    private static final String V = "/v1.44";

    private static final String SECRET =
            "{\"Image\":\"postgres:16\",\"Env\":[\"KEY=hunter2\\nhunter3\",\"PLAIN=hunter4\"]}";

    @TempDir private Path directory;

    private TestServer server;

    @BeforeEach
    void serve() throws Exception {
        server = new TestServer(directory);
    }

    @AfterEach
    void end() {
        server.close();
    }

    private ContainerState state(final String id) {
        return server.records.find(id).state();
    }

    @Test
    void theRecordIsOnTheDiskBeforeTheIdIsAnsweredAndKeepsWhatRuns() throws Exception {
        final String id =
                server.created(
                        "{\"Image\":\"postgres:16\",\"Cmd\":[\"-c\",\"x\"],\"User\":\"70\"}");

        final ContainerRecord read = ContainerRecords.open(server.folder).find(id);
        assertThat(read.entrypoint()).isEqualTo(List.of("docker-entrypoint.sh"));
        assertThat(read.command()).isEqualTo(List.of("-c", "x"));
        assertThat(read.user()).isEqualTo("70");
        assertThat(read.workingDir()).isEqualTo("/srv");
        assertThat(read.imageId()).isEqualTo(TestServer.POSTGRES);
        assertThat(read.state()).isEqualTo(ContainerState.RECORDED);
        final Engine.Creation creation = server.engine.containers.get(id).creation;
        assertThat(creation.image()).as("made from the id").isEqualTo(TestServer.POSTGRES);
        assertThat(creation.cgroupParent()).isEqualTo("porelo-task.slice");
        assertThat(creation.holder()).isNull();
    }

    @Test
    void anEntrypointOfTheBuildDropsTheImagesCommand() throws Exception {
        final String id =
                server.created("{\"Image\":\"postgres:16\",\"Entrypoint\":[\"sleep\",\"9\"]}");

        assertThat(server.engine.containers.get(id).creation.command())
                .as("what the container runs once it is started")
                .containsExactly("sleep", "9");
    }

    // Harm: a holder that runs and stands in no record is nobody's while the task lives.
    @Test
    void aHolderIsInTheRecordBeforeItStartsAndGoesWithItsContainer(@TempDir final Path other)
            throws Exception {
        try (TestServer gvisor = TestServer.underGvisor(other)) {
            final List<String> recorded = new ArrayList<>();
            gvisor.engine.whenHeld =
                    () -> {
                        try {
                            recorded.add(
                                    ContainerRecords.open(gvisor.folder).all().getFirst().holder());
                        } catch (IOException ex) {
                            throw new UncheckedIOException(ex);
                        }
                    };

            final String id = gvisor.started(TestServer.CREATE);

            final String holder = gvisor.engine.holders().getFirst();
            assertThat(recorded).containsExactly(holder);
            assertThat(gvisor.engine.containers.get(holder).creation.image())
                    .isEqualTo(TestServer.TASK_IMAGE);
            assertThat(gvisor.engine.containers.get(id).creation.holder()).isEqualTo(holder);
            assertThat(gvisor.engine.slices).containsExactly("porelo-task.slice");

            gvisor.post(V + "/containers/" + id + "/kill");
            assertThat(gvisor.engine.containers.get(holder).running())
                    .as("a holder nothing runs beside")
                    .isFalse();
            assertThat(gvisor.call("DELETE", V + "/containers/" + id, "").status()).isEqualTo(204);
            assertThat(gvisor.engine.containers).isEmpty();
        }
    }

    @Test
    void aFailedCreateLeavesNoHolder(@TempDir final Path other) throws Exception {
        try (TestServer gvisor = TestServer.underGvisor(other)) {
            gvisor.engine.failing.add("create");

            assertThat(gvisor.call("POST", V + "/containers/create", SECRET).status())
                    .isEqualTo(500);

            assertThat(gvisor.engine.asked).contains("holder " + TestServer.TASK_IMAGE);
            assertThat(gvisor.engine.containers).isEmpty();
        }
    }

    // Harm: a database that starts and that no connection ever reaches.
    @Test
    void withoutTheCarryingProgramNothingIsMadeAndItsNameIsSaid() throws Exception {
        Files.delete(server.carrier.resolve("ld-linux.so.2"));
        assertThat(server.call("POST", V + "/containers/create", SECRET).text())
                .contains("ld-linux.so.2");
        for (final String each : List.of("socat", "bash", "sleep", "tar")) {
            Files.delete(server.carrier.resolve(each));
        }
        Files.delete(server.carrier);

        final var answer = server.call("POST", V + "/containers/create", SECRET);

        assertThat(answer.status()).isEqualTo(500);
        assertThat((String) answer.at("message")).startsWith("Porelo: socat").contains("missing");
        assertThat(server.engine.asked).as("what podman was asked").isEmpty();
    }

    // Harm: a password stays readable on this host after the container that had it.
    @Test
    void aValueWithALineBreakIsASecretOnlyUntilTheContainerRuns() throws Exception {
        final String id = server.created(SECRET);
        final Engine.Creation creation = server.engine.containers.get(id).creation;
        assertThat(creation.variables()).isEqualTo(Map.of("PLAIN", "hunter4"));
        assertThat(creation.secrets()).containsOnlyKeys("KEY");
        assertThat(server.engine.secrets).hasSize(1);
        assertThat(server.engine.values.values().iterator().next())
                .isEqualTo("hunter2\nhunter3".getBytes(StandardCharsets.UTF_8));

        server.post(V + "/containers/" + id + "/start");

        assertThat(server.engine.secrets).isEmpty();
        assertThat(server.written() + server.log).doesNotContain("hunter");
    }

    /** The files below the records' folder that hold a text. */
    private List<Path> holding(final String text) throws IOException {
        final List<Path> found = new ArrayList<>();
        try (var files = Files.walk(server.folder)) {
            for (final Path each : files.filter(Files::isRegularFile).toList()) {
                if (Files.readString(each).contains(text)) {
                    found.add(each);
                }
            }
        }
        return found;
    }

    // Harm: a build's password is read from a file or a log of this host.
    @Test
    void aVariablesValueIsInNoFileAndNothingPrinted() throws Exception {
        final String id = server.created(SECRET);
        final String path = V + "/containers/" + id;

        assertThat(holding("hunter")).as("before the start").isEmpty();
        server.post(path + "/start");
        assertThat(holding("hunter")).as("while it runs").isEmpty();
        server.engine.failing.add("inspect");
        assertThat(server.get(path + "/json").text()).contains("planted").doesNotContain("hunter");
        server.engine.failing.clear();
        server.post(path + "/kill");
        assertThat(holding("hunter")).as("after its end").isEmpty();

        assertThat(server.records.find(id) + " " + server.records.environment(id))
                .contains("KEY", "PLAIN")
                .doesNotContain("hunter");
        assertThat(server.log.toString()).doesNotContain("hunter");
        final Path planted = server.folder.resolve("waiting-planted").resolve("file");
        Files.createDirectory(planted.getParent());
        Files.writeString(planted, "KEY=hunter2");
        assertThat(holding("hunter")).as("the search finds one").containsExactly(planted);
    }

    // Harm: a password stays in the server's memory after the container that had it.
    @Test
    void theVariablesGoWithARemovedContainerThoughASecretOfItStays() throws Exception {
        final String id = server.created(SECRET);
        assertThat(server.records.environment(id)).isNotNull();
        server.engine.failing.add("unsecret");

        assertThat(server.call("DELETE", V + "/containers/" + id, "").status()).isEqualTo(500);

        assertThat(server.records.all()).as("its record stays").hasSize(1);
        assertThat(server.records.environment(id)).isNull();
    }

    @Test
    void theVariablesGoWithARemovedContainerThoughPodmanDoesNotSayAfterwards() throws Exception {
        final String id = server.created(SECRET);
        server.engine.failing.add("inspect after remove");

        assertThat(server.call("DELETE", V + "/containers/" + id, "").status()).isEqualTo(500);

        assertThat(server.records.all()).as("its record stays").hasSize(1);
        assertThat(server.records.environment(id)).isNull();
    }

    @Test
    void theVariablesGoWithAContainerThatWentByItselfThoughItsHolderStays(@TempDir final Path other)
            throws Exception {
        try (TestServer gvisor = TestServer.underGvisor(other)) {
            final String id = gvisor.created(SECRET);
            assertThat(gvisor.records.environment(id)).isNotNull();
            gvisor.engine.containers.remove(id);
            gvisor.engine.failing.add("remove");

            assertThat(gvisor.get(V + "/containers/" + id + "/json").status()).isEqualTo(500);

            assertThat(gvisor.engine.holders()).hasSize(1);
            assertThat(gvisor.records.environment(id)).isNull();
        }
    }

    @Test
    void theVariablesGoWithAContainerWhoseNetworkHasNoRule() throws Exception {
        server.call("POST", V + "/networks/create", "{\"Name\":\"n\"}");
        final String id =
                server.created(
                        "{\"Image\":\"postgres:16\",\"Env\":[\"KEY=hunter2\"],"
                                + "\"HostConfig\":{\"NetworkMode\":\"n\"}}");
        assertThat(server.records.environment(id)).isNotNull();
        server.engine.failing.add("guard");

        assertThat(server.post(V + "/containers/" + id + "/start").status()).isEqualTo(500);

        assertThat(server.records.all()).isEmpty();
        assertThat(server.records.environment(id)).isNull();
    }

    @Test
    void theVariablesGoWithTheServer() throws Exception {
        final String id = server.created(SECRET);
        assertThat(server.records.environment(id)).isNotNull();

        server.close();

        assertThat(server.records.environment(id)).isNull();
    }

    @Test
    void aFailedCreateLeavesNoSecretAndNoRecord() throws Exception {
        server.engine.failing.add("create");

        final var answer = server.call("POST", V + "/containers/create?name=db", SECRET);

        assertThat(answer.status()).isEqualTo(500);
        assertThat(answer.text()).contains("planted").doesNotContain("hunter");
        assertThat(server.engine.secrets).isEmpty();
        assertThat(server.written()).isEmpty();
        server.engine.failing.clear();
        assertThat(server.call("POST", V + "/containers/create?name=db", SECRET).status())
                .as("the name is free again")
                .isEqualTo(201);
    }

    // Harm: a container nobody has a record of runs on.
    @Test
    void aContainerWhoseRecordCannotBeWrittenIsRemoved() throws Exception {
        server.engine.whenCreating =
                () -> {
                    try (var files = Files.list(server.folder)) {
                        for (final Path each : files.toList()) {
                            Files.delete(each);
                        }
                        Files.delete(server.folder);
                    } catch (IOException ex) {
                        throw new UncheckedIOException(ex);
                    }
                };

        final var answer = server.call("POST", V + "/containers/create", SECRET);

        assertThat(answer.status()).isEqualTo(500);
        assertThat(server.engine.containers).isEmpty();
        assertThat(server.engine.secrets).isEmpty();
        assertThat(answer.text() + server.log).doesNotContain("hunter");
        assertThat(server.records.environment(FakeEngine.id(2)))
                .as("the variables of the container, whose id comes after its secret's")
                .isNull();
    }

    @Test
    void aContainerIsPreparedBeforeItsProgramRunsAndEndedWhenThatFails() throws Exception {
        final String id = server.created(TestServer.CREATE);
        server.engine.failing.add("start");

        assertThat(server.post(V + "/containers/" + id + "/start").status()).isEqualTo(500);

        assertThat(server.engine.asked)
                .containsSubsequence("prepare " + id, "start " + id, "stop " + id);
        assertThat(state(id)).isEqualTo(ContainerState.ENDED);
        assertThat(server.forwards.ended).contains(id);
    }

    @Test
    void aPortThatIsTakenEndsTheContainerBeforeItsProgramRuns() throws Exception {
        final String id =
                server.created(
                        "{\"Image\":\"postgres:16\",\"HostConfig\":{\"PortBindings\":"
                                + "{\"5432/tcp\":[{\"HostPort\":\"5432\"}]}}}");
        server.forwards.taken = true;

        final var answer = server.post(V + "/containers/" + id + "/start");

        assertThat(answer.status()).isEqualTo(500);
        assertThat(answer.text()).contains("5432").contains("taken");
        assertThat(server.records.waiting(server.records.find(id).waiting()))
                .as("its own program never got the word")
                .isEmptyDirectory();
        assertThat(state(id)).isEqualTo(ContainerState.ENDED);
    }

    @Test
    void aProgramThatIsNotThereFailsTheStartInPodmansWords() throws Exception {
        final String id = server.created("{\"Image\":\"postgres:16\",\"Entrypoint\":[\"nope\"]}");
        server.engine.runCode = 127;

        final var answer = server.post(V + "/containers/" + id + "/start");

        assertThat(answer.status()).isEqualTo(500);
        assertThat((String) answer.at("message"))
                .contains("executable file `nope` not found in $PATH");
        assertThat(state(id)).isEqualTo(ContainerState.ENDED);
    }

    // Harm: started without the secrets that are gone, a database comes up without its password.
    @Test
    void anEndedContainerIsNotStartedAgain() throws Exception {
        final String id = server.started(TestServer.CREATE);
        // Its program ends by itself.
        server.engine.containers.get(id).status = "exited";

        final var answer = server.post(V + "/containers/" + id + "/start");

        assertThat(answer.status()).isEqualTo(409);
        assertThat((String) answer.at("message")).contains("not started again");
        assertThat(state(id)).isEqualTo(ContainerState.ENDED);
        assertThat(server.forwards.ended).as("its ports").contains(id);
    }

    @Test
    void aRunningContainerIsOnlyRemovedByForceAndAFailedRemovalIsNoSuccess() throws Exception {
        final String id = server.started(TestServer.CREATE);

        assertThat(server.call("DELETE", V + "/containers/" + id, "").status()).isEqualTo(409);
        server.engine.failing.add("remove");
        assertThat(server.call("DELETE", V + "/containers/" + id + "?force=true", "").status())
                .isEqualTo(500);
        assertThat(server.records.all()).as("its record stays").hasSize(1);
        server.engine.failing.clear();
        assertThat(server.call("DELETE", V + "/containers/" + id + "?force=true", "").status())
                .isEqualTo(204);
    }

    // Harm: a build's password stays in podman's store, and nothing knows of it any more.
    @Test
    void aSecretThatCannotBeRemovedKeepsTheRecordUntilItIs() throws Exception {
        final String id = server.created(SECRET);
        server.engine.failing.add("unsecret");

        assertThat(server.call("DELETE", V + "/containers/" + id, "").status()).isEqualTo(500);
        assertThat(server.records.all()).as("it goes on counting").hasSize(1);

        server.engine.failing.clear();
        server.get(V + "/containers/" + id + "/json");
        assertThat(server.engine.secrets).isEmpty();
        assertThat(server.records.all()).isEmpty();
    }

    // Harm: the task's stop waits for thousands of calls one create began.
    @Test
    void aCreateThatNeedsTooManySecretsIsRefusedBeforeTheFirst() throws Exception {
        final StringBuilder env = new StringBuilder();
        for (int i = 0; i <= Variables.MOST_SECRETS; i++) {
            env.append(i == 0 ? "" : ",").append("\"K").append(i).append("=a\\nb\"");
        }

        final var refused =
                server.call(
                        "POST",
                        V + "/containers/create",
                        "{\"Image\":\"postgres:16\",\"Env\":[" + env + "]}");

        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.text()).contains("at most 32 variables");
        assertThat(server.engine.values).isEmpty();
    }

    // Harm: stopped containers without number fill the disk.
    @Test
    void aTaskHasABoundedNumberOfContainersAndEachNameOnce() throws Exception {
        final String named = V + "/containers/create?name=db";
        assertThat(server.call("POST", named, TestServer.CREATE).status()).isEqualTo(201);
        assertThat(server.call("POST", named, TestServer.CREATE).status()).isEqualTo(409);
        for (int i = 1; i < Containers.MOST; i++) {
            server.created(TestServer.CREATE);
        }

        final var more = server.call("POST", V + "/containers/create", TestServer.CREATE);

        assertThat(more.status()).isEqualTo(409);
        assertThat(server.engine.containers).hasSize(Containers.MOST);
    }
}
