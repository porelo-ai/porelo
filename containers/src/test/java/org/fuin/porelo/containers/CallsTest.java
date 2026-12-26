package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests the calls a build's tools make, each over a real connection. */
class CallsTest {

    private static final String V = "/v1.44";

    private static final String WITH_PORT =
            "{\"Image\":\"postgres:16\",\"Labels\":{\"org.testcontainers\":\"true\"},"
                    + "\"ExposedPorts\":{\"5432/tcp\":{}},"
                    + "\"HostConfig\":{\"PortBindings\":{\"5432/tcp\":[{\"HostPort\":\"\"}]}}}";

    /** Every call that names a container. */
    private static final List<String> NAMING =
            List.of(
                    "GET /containers/%s/json",
                    "GET /containers/%s/logs?stdout=1",
                    "POST /containers/%s/start",
                    "POST /containers/%s/stop",
                    "POST /containers/%s/kill",
                    "POST /containers/%s/wait",
                    "POST /containers/%s/rename?name=other",
                    "POST /containers/%s/exec",
                    "PUT /containers/%s/archive?path=/",
                    "GET /containers/%s/archive?path=/etc",
                    "HEAD /containers/%s/archive?path=/etc",
                    "DELETE /containers/%s?force=1");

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

    private static String encoded(final String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    @Test
    void theEngineTellsNothingOfThisMachineButItsKind() throws Exception {
        assertThat(server.get("/_ping").text()).isEqualTo("OK");
        final var head = server.call("HEAD", V + "/_ping", "");
        assertThat(head.status()).isEqualTo(200);
        assertThat(head.body()).isEmpty();
        assertThat(server.get("/version").at("ApiVersion")).isEqualTo("1.44");

        final Map<?, ?> info = (Map<?, ?>) server.get(V + "/info").json();
        assertThat(info.get("NCPU")).as("the task's own").isEqualTo(3L);
        assertThat(info.toString())
                .doesNotContain(System.getProperty("user.name"))
                .doesNotContain(System.getProperty("os.version"));
    }

    // Harm: the person's other images, by name.
    @Test
    void imagesAreTheNamedOnesAlone() throws Exception {
        assertThat(server.get(V + "/images/json").at(0, "RepoTags"))
                .isEqualTo(List.of("postgres:16"));
        assertThat((List<?>) server.get(V + "/images/json").json()).hasSize(2);
        assertThat(server.get(V + "/images/quay.io%2Fcorp%2Fredis%3A7/json").status())
                .isEqualTo(200);
        assertThat(server.get(V + "/images/quay.io/corp/redis:7/json").status()).isEqualTo(200);
        assertThat(server.get(V + "/images/sha256:" + TestServer.POSTGRES + "/json").status())
                .isEqualTo(200);

        assertThat(server.get(V + "/images/private:1/json").status()).isEqualTo(404);
        assertThat(server.get(V + "/images/sha256:" + "f".repeat(64) + "/json").status())
                .isEqualTo(404);
    }

    @Test
    void aPullOfANamedImageIsDoneAtOnceAndOfAnotherSaysWhatToWrite() throws Exception {
        final var named = server.post(V + "/images/create?fromImage=postgres&tag=16");
        assertThat((String) named.at("status")).contains("Image is up to date for postgres:16");

        for (final String query :
                List.of(
                        "fromImage=postgres&tag=17",
                        "fromImage=postgres",
                        "fromImage=quay.io%2Fpostgres&tag=16")) {
            final var other = server.post(V + "/images/create?" + query);
            assertThat(other.status()).as(query).isEqualTo(403);
            assertThat((String) other.at("message"))
                    .startsWith("Porelo: ")
                    .contains("containers.images")
                    .contains("start the task anew");
        }
        assertThat(server.post(V + "/images/create?fromImage=a&fromImage=postgres:16").status())
                .as("a parameter given twice")
                .isEqualTo(400);
        assertThat(server.post(V + "/images/create?fromSrc=http://x/y.tar").status())
                .isEqualTo(400);
    }

    @Test
    void aContainerIsMadeStartedSeenStoppedAndRemoved() throws Exception {
        final String id = server.started(WITH_PORT);

        final var running = server.get(V + "/containers/" + id.substring(0, 12) + "/json");
        assertThat(running.at("State", "Running")).isEqualTo(true);
        assertThat(running.at("State", "StartedAt")).isEqualTo("2026-01-02T02:04:06Z");
        assertThat(running.at("NetworkSettings", "Ports", "5432/tcp", 0, "HostPort"))
                .isEqualTo("40001");
        assertThat(running.at("Config", "Labels", "org.testcontainers")).isEqualTo("true");
        assertThat(server.post(V + "/containers/" + id + "/start").status()).isEqualTo(304);

        assertThat(server.post(V + "/containers/" + id + "/stop").status()).isEqualTo(204);
        assertThat(server.get(V + "/containers/" + id + "/json").at("State", "Status"))
                .isEqualTo("exited");
        assertThat(server.post(V + "/containers/" + id + "/wait").at("StatusCode")).isEqualTo(137L);
        assertThat(server.call("DELETE", V + "/containers/" + id + "?v=true", "").status())
                .isEqualTo(204);
        assertThat(server.engine.containers).isEmpty();
        assertThat(server.forwards.ended).contains(id);
        assertThat(server.written()).as("the records").isEmpty();
    }

    // Harm: a build that reads its database's password from an inspect finds none, and its tests
    // fail.
    @Test
    void anInspectAnswersTheVariablesAsTheBuildAndTheImageSetThemUntilTheRemoval()
            throws Exception {
        server.engine.imageVariables = Map.of("PG_MAJOR", "16", "POSTGRES_USER", "postgres");
        final String id =
                server.created(
                        "{\"Image\":\"postgres:16\",\"Env\":[\"POSTGRES_USER=shop\","
                                + "\"POSTGRES_PASSWORD=a=b c\",\"EMPTY=\",\"NOTE=one\\ntwo\"]}");
        final String path = V + "/containers/" + id;
        final List<String> set =
                List.of(
                        "POSTGRES_USER=shop",
                        "POSTGRES_PASSWORD=a=b c",
                        "EMPTY=",
                        "NOTE=one\ntwo",
                        "PG_MAJOR=16");

        assertThat(server.get(path + "/json").at("Config", "Env"))
                .as("before the start")
                .isEqualTo(set);
        server.post(path + "/start");
        assertThat(server.get(path + "/json").at("Config", "Env"))
                .as("while it runs")
                .isEqualTo(set);
        server.post(path + "/kill");
        assertThat(server.get(path + "/json").at("Config", "Env"))
                .as("after its end")
                .isEqualTo(set);

        server.call("DELETE", path, "");
        assertThat(server.records.environment(id)).as("what the server still has").isNull();
        final var gone = server.get(path + "/json");
        assertThat(gone.status()).isEqualTo(404);
        assertThat((String) gone.at("message")).contains("No such container");
    }

    @Test
    void anInspectWithoutAnyVariableAnswersAnEmptyList() throws Exception {
        server.engine.imageVariables = Map.of();
        final String id = server.created(TestServer.CREATE);

        assertThat(server.get(V + "/containers/" + id + "/json").at("Config", "Env"))
                .isEqualTo(List.of());
    }

    // Harm: a value that may be a secret is in an answer where Docker has none.
    @Test
    void aListAndAnImageHoldNoVariable() throws Exception {
        server.engine.imageVariables = Map.of("OF_IMAGE", "marker-image");
        server.created("{\"Image\":\"postgres:16\",\"Env\":[\"OF_BUILD=marker-build\"]}");

        assertThat(
                        server.get(V + "/containers/json?all=1").text()
                                + server.get(V + "/images/json").text()
                                + server.get(V + "/images/postgres:16/json").text())
                .contains("postgres:16")
                .doesNotContain("marker-")
                .doesNotContain("OF_");
    }

    private static void refusesEachCall(final TestServer at, final String foreign)
            throws Exception {
        at.engine.asked.clear();
        for (final String name : List.of(foreign, foreign.substring(0, 12), "beside-foreign")) {
            for (final String call : NAMING) {
                final String[] parts = String.format(call, name).split(" ");
                final String body = parts[1].endsWith("/exec") ? "{\"Cmd\":[\"id\"]}" : "";

                assertThat(at.call(parts[0], V + parts[1], body).status())
                        .as(call + " " + name)
                        .isEqualTo(404);
            }
        }
        try (TestServer.Pair pair = at.pair(foreign + ":5432")) {
            assertThat(pair.down.getInputStream().read()).as("a way to it").isEqualTo(-1);
        }
        assertThat(at.get(V + "/containers/json?all=1").text()).doesNotContain(foreign);
        at.post(V + "/containers/prune");
        assertThat(at.engine.asked)
                .as("what podman was asked")
                .noneMatch(each -> each.contains(foreign));
        assertThat(at.engine.containers).containsKey(foreign);
    }

    // Harm: another task's data, and the person's own.
    @Test
    void noCallReachesAContainerOfAnotherTask() throws Exception {
        final String foreign = server.engine.foreign(TestServer.OTHER_TASK);
        server.started(TestServer.CREATE);

        refusesEachCall(server, foreign);
    }

    // Harm: the build ends or enters the container its database's network hangs on.
    @Test
    void noCallReachesOrShowsAHolder(@TempDir final Path other) throws Exception {
        try (TestServer gvisor = TestServer.underGvisor(other)) {
            final String id = gvisor.started(WITH_PORT);
            final String holder = gvisor.engine.holders().getFirst();

            refusesEachCall(gvisor, holder);

            assertThat(gvisor.get(V + "/containers/" + id + "/json").text()).doesNotContain(holder);
            assertThat((List<?>) gvisor.get(V + "/containers/json?all=1").json()).hasSize(1);
        }
    }

    // Harm: a label the build writes makes a container look like another task's to clean up.
    @Test
    void aLabelOfTheBuildNeverReachesPodman() throws Exception {
        final String id =
                server.created(
                        "{\"Image\":\"postgres:16\",\"Labels\":{\""
                                + PodmanEngine.LABEL
                                + "\":\""
                                + TestServer.OTHER_TASK
                                + "\"}}");

        assertThat(server.engine.containers.get(id).creation.task()).isEqualTo(TestServer.TASK);
        assertThat(server.engine.containers.get(id).creation.toString())
                .doesNotContain(TestServer.OTHER_TASK);
    }

    // Harm: a stop that never ends keeps the task from ending.
    @ParameterizedTest
    @ValueSource(strings = {"1000000000", "-1", "999999999999999999"})
    void aStopTakesTenSecondsAtMost(final String asked) throws Exception {
        final String id = server.started(TestServer.CREATE);

        assertThat(server.post(V + "/containers/" + id + "/stop?t=" + asked).status())
                .isEqualTo(204);

        assertThat(server.engine.graces).containsExactly(Duration.ofSeconds(10));
    }

    @Test
    void onlyTheKillSignalIsSent() throws Exception {
        final String id = server.started(TestServer.CREATE);

        assertThat(server.post(V + "/containers/" + id + "/kill?signal=HUP").status())
                .isEqualTo(400);
        assertThat(server.post(V + "/containers/" + id + "/kill?signal=SIGKILL").status())
                .isEqualTo(204);
        assertThat(server.post(V + "/containers/" + id + "/kill").status()).isEqualTo(409);
        assertThat(server.engine.graces).containsExactly(Duration.ZERO);
    }

    @Test
    void aLogComesInDockersFramesOfTheStreamsAskedFor() throws Exception {
        server.engine.printed = "out\n";
        server.engine.printedErrors = "err\n";
        final String id = server.created(TestServer.CREATE);

        final var both =
                server.get(
                        V
                                + "/containers/"
                                + id
                                + "/logs?stdout=1&stderr=1&timestamps=1&tail=5&since=1700000000.5");
        final var errors = server.get(V + "/containers/" + id + "/logs?stderr=true&since=0");

        assertThat(both.body()).hasSize(24);
        assertThat(errors.body())
                .isEqualTo("\2\0\0\0\0\0\0\4err\n".getBytes(StandardCharsets.ISO_8859_1));
        assertThat(server.engine.logRequests)
                .containsExactly(
                        new Engine.LogRequest(false, true, "2023-11-14T22:13:20.500Z", 5),
                        new Engine.LogRequest(false, false, null, -1));
        assertThat(server.get(V + "/containers/" + id + "/logs").status()).isEqualTo(400);
        assertThat(server.get(V + "/containers/" + id + "/logs?stdout=1&since=--x").status())
                .isEqualTo(400);
    }

    // Harm: a build that waits for a line of the log or for the end hangs.
    @Test
    void aFollowedLogAndAWaitEndWithTheContainer() throws Exception {
        server.engine.printed = "ready\n";
        final String id = server.started(TestServer.CREATE);
        try (Socket log = server.connect();
                Socket wait = server.connect()) {
            TestServer.send(
                    log, "GET /containers/" + id + "/logs?stdout=1&follow=true HTTP/1.1\r\n\r\n");
            TestServer.send(wait, "POST /containers/" + id + "/wait HTTP/1.1\r\n\r\n");
            TestServer.head(log.getInputStream());
            assertThat(log.getInputStream().readNBytes(14)).as("while it runs").hasSize(14);

            server.post(V + "/containers/" + id + "/kill");

            assertThat(log.getInputStream().read()).isEqualTo(-1);
            assertThat(TestServer.read(wait).at("StatusCode")).isEqualTo(137L);
        }
    }

    @Test
    void anExecAnswersItsOutputAndThenItsCode() throws Exception {
        final String id = server.started(TestServer.CREATE);
        server.engine.printed = "hello\n";
        server.engine.execCode = 3;
        final String exec =
                (String)
                        server.call(
                                        "POST",
                                        V + "/containers/" + id + "/exec",
                                        "{\"AttachStdout\":true,\"Cmd\":[\"-x\",\"a b\"]}")
                                .at("Id");
        assertThat(server.get(V + "/exec/" + exec + "/json").at("ExitCode")).isNull();

        final var plain = server.call("POST", V + "/exec/" + exec + "/start", "{}");

        assertThat(plain.status()).isEqualTo(200);
        assertThat(plain.body()).hasSize(14);
        assertThat(server.get(V + "/exec/" + exec + "/json").at("ExitCode")).isEqualTo(3L);
        assertThat(server.get(V + "/exec/" + exec + "/json").at("Running")).isEqualTo(false);
        assertThat(server.engine.commands).containsExactly(List.of("-x", "a b"));
        assertThat(server.call("POST", V + "/exec/" + exec + "/start", "{}").status())
                .as("a second start")
                .isEqualTo(409);
    }

    // Harm: Testcontainers runs no command in a container, since its client repeats the container's
    // id in the body.
    @Test
    void anExecTakesTheContainerItsBodyRepeatsAndNoOther() throws Exception {
        final String id = server.started(TestServer.CREATE);
        final String other = server.started(TestServer.CREATE);
        final String body =
                "{\"containerId\":\"%s\",\"AttachStdin\":null,\"AttachStdout\":true,\"AttachStderr\":true,"
                        + "\"Tty\":null,\"Privileged\":null,\"User\":null,\"Cmd\":[\"id\"],\"Env\":null,"
                        + "\"WorkingDir\":null}";
        final String path = V + "/containers/" + id + "/exec";

        assertThat(server.call("POST", path, body.formatted(id)).status())
                .as("the body docker-java sends")
                .isEqualTo(201);
        assertThat(server.call("POST", path, body.formatted(other)).status())
                .as("a body that names another container than the address")
                .isEqualTo(400);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "\"Privileged\":true",
                "\"User\":\"root\"",
                "\"Env\":[\"A=1\"]",
                "\"AttachStdin\":true",
                "\"WorkingDir\":\"/x\"",
                "\"New\":1"
            })
    void anExecAsksForNothingButItsCommand(final String member) throws Exception {
        final String id = server.started(TestServer.CREATE);

        assertThat(
                        server.call(
                                        "POST",
                                        V + "/containers/" + id + "/exec",
                                        "{\"Cmd\":[\"id\"]," + member + "}")
                                .status())
                .isEqualTo(403);
    }

    @Test
    void aListIsNarrowedByLabelImageNameAndStatus() throws Exception {
        final String one = server.started(WITH_PORT);
        server.call("POST", V + "/containers/create?name=db-1", TestServer.CREATE);

        assertThat((List<?>) server.get(V + "/containers/json").json()).as("running").hasSize(1);
        assertThat((List<?>) server.get(V + "/containers/json?all=1").json()).hasSize(2);
        final var labelled =
                server.get(
                        V
                                + "/containers/json?all=true&filters="
                                + encoded("{\"label\":[\"org.testcontainers=true\"]}"));
        assertThat((List<?>) labelled.json()).hasSize(1);
        assertThat(labelled.at(0, "Id")).isEqualTo(one);
        final String three =
                "{\"name\":{\"^/db-1$\":true},\"ancestor\":[\"postgres:16\"],"
                        + "\"status\":[\"created\"]}";
        assertThat(
                        (List<?>)
                                server.get(V + "/containers/json?all=1&filters=" + encoded(three))
                                        .json())
                .hasSize(1);
        assertThat(
                        server.get(
                                        V
                                                + "/containers/json?filters="
                                                + encoded("{\"network\":[\"x\"]}"))
                                .status())
                .isEqualTo(403);
    }

    @Test
    void aPruneTakesTheTasksEndedContainersAndNothingElse() throws Exception {
        final String runs = server.started(TestServer.CREATE);
        final String waits = server.created(TestServer.CREATE);
        final String ended = server.started(TestServer.CREATE);
        server.post(V + "/containers/" + ended + "/kill");

        assertThat(server.post(V + "/containers/prune").at("ContainersDeleted"))
                .isEqualTo(List.of(ended));
        assertThat(server.engine.containers).containsOnlyKeys(runs, waits);
        assertThat(server.post(V + "/images/prune").at("ImagesDeleted")).isEqualTo(List.of());
        assertThat(server.post(V + "/networks/prune?filters=%7B%7D").at("NetworksDeleted"))
                .isEqualTo(List.of());
        assertThat(server.post(V + "/volumes/prune").at("VolumesDeleted")).isEqualTo(List.of());
    }

    @Test
    void whatIsNotServedSaysWhichCallItIs() throws Exception {
        final var volumes = server.call("POST", V + "/volumes/create", "{\"Name\":\"n\"}");
        assertThat(volumes.status()).isEqualTo(501);
        assertThat((String) volumes.at("message"))
                .isEqualTo("Porelo: POST /volumes/create is not served in a task");
        final var build = server.call("POST", V + "/build?t=x", "tar");
        assertThat(build.status()).isEqualTo(403);
        assertThat(server.get("/v1.45/info").status()).isEqualTo(400);
        assertThat(server.get("/containers/..%2f..%2fx/json").status()).isEqualTo(404);
        assertThat(server.get("/%zz").status()).isEqualTo(400);
        assertThat(server.get("/info?x=1&x=1").status()).isEqualTo(400);
    }

    @Test
    void aBodyWhereNoneBelongsIsRefused() throws Exception {
        final String id = server.created(TestServer.CREATE);

        assertThat(
                        server.call(
                                        "POST",
                                        V + "/containers/" + id + "/start",
                                        "{\"Privileged\":true}")
                                .status())
                .isEqualTo(400);
        assertThat(server.call("POST", V + "/containers/" + id + "/start", "null").status())
                .as("what a client sends for no body")
                .isEqualTo(204);
    }
}
