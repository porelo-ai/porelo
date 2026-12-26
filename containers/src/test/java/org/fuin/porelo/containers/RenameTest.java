package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests the new name of a container, which docker compose gives when it makes one anew. */
class RenameTest {

    private static final String V = "/v1.44";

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

    private static TestServer.Answer rename(
            final TestServer at, final String asked, final String name) throws Exception {
        return at.post(
                V
                        + "/containers/"
                        + asked
                        + "/rename?name="
                        + URLEncoder.encode(name, StandardCharsets.UTF_8));
    }

    private TestServer.Answer rename(final String asked, final String name) throws Exception {
        return rename(server, asked, name);
    }

    private TestServer.Answer make(final String name, final String body) throws Exception {
        return server.call("POST", V + "/containers/create?name=" + name, body);
    }

    private String named(final String name) throws Exception {
        final TestServer.Answer answer = make(name, TestServer.CREATE);
        assertThat(answer.status()).as(answer.text()).isEqualTo(201);
        return (String) answer.at("Id");
    }

    private String name(final String id) {
        return server.records.find(id).name();
    }

    /** Says that a step is reached, and holds it until it may go on. */
    private static void held(final CountDownLatch reached, final CountDownLatch go) {
        reached.countDown();
        try {
            go.await();
        } catch (InterruptedException ex) {
            throw new EngineException("interrupted", ex);
        }
    }

    @Test
    void aRenamedContainerIsKnownByItsNewNameAndTheOldOneIsFree() throws Exception {
        final String id = named("0123456789ab_db");

        final TestServer.Answer answer = rename("0123456789ab_db", "db");

        assertThat(answer.status()).as(answer.text()).isEqualTo(204);
        assertThat(ContainerRecords.open(server.folder).find(id).name())
                .as("the record on the disk")
                .isEqualTo("db");
        assertThat(server.get(V + "/containers/db/json").at("Id")).isEqualTo(id);
        assertThat(server.get(V + "/containers/db/json").at("Name")).isEqualTo("/db");
        assertThat(server.get(V + "/containers/json?all=1").at(0, "Names"))
                .isEqualTo(List.of("/db"));
        assertThat(server.get(V + "/containers/0123456789ab_db/json").status()).isEqualTo(404);
        assertThat(named("0123456789ab_db")).as("one made with the old name").isNotEqualTo(id);
        assertThat(server.post(V + "/containers/db/start").status()).isEqualTo(204);
        assertThat(server.records.find(id).state()).isEqualTo(ContainerState.STARTED);
    }

    @Test
    void aContainerIsRenamedByItsIdOrTheBeginningOfItWhateverItsState() throws Exception {
        final String id = named("made");

        assertThat(rename(id, "by-id").status()).isEqualTo(204);
        server.post(V + "/containers/" + id + "/start");
        assertThat(rename(id.substring(0, 12), "runs").status()).isEqualTo(204);
        assertThat(server.records.find("runs").state()).isEqualTo(ContainerState.STARTED);
        server.post(V + "/containers/runs/kill");
        assertThat(rename("runs", "ended").status()).isEqualTo(204);

        assertThat(name(id)).isEqualTo("ended");
        assertThat(server.records.find(id).state()).isEqualTo(ContainerState.ENDED);
    }

    @Test
    void theVariablesOfARenamedContainerStayWithIt() throws Exception {
        make("old", "{\"Image\":\"postgres:16\",\"Env\":[\"POSTGRES_USER=marker\"]}");

        assertThat(rename("old", "db").status()).isEqualTo(204);

        assertThat((List<?>) server.get(V + "/containers/db/json").at("Config", "Env"))
                .anyMatch("POSTGRES_USER=marker"::equals);
        assertThat(server.written()).as("what is on the disk").doesNotContain("marker");
    }

    // Harm: two containers under one name, and a stop or a removal that takes the wrong one.
    @Test
    void aNameInUseIsRefusedAndSoIsItsOwn() throws Exception {
        final String id = named("one");
        final String other = named("two");

        final TestServer.Answer taken = rename("one", "two");
        assertThat(taken.status()).as(taken.text()).isEqualTo(409);
        assertThat((String) taken.at("message")).contains("'two' is in use by another container");
        final TestServer.Answer own = rename("one", "one");
        assertThat(own.status()).as(own.text()).isEqualTo(409);
        assertThat((String) own.at("message")).contains("has the name 'one' already");

        assertThat(name(id)).isEqualTo("one");
        assertThat(name(other)).isEqualTo("two");
    }

    @Test
    void theNameOfAContainerThatIsBeingMadeIsRefused() throws Exception {
        final String id = named("one");
        final CountDownLatch creating = new CountDownLatch(1);
        final CountDownLatch go = new CountDownLatch(1);
        server.engine.whenCreating = creating::countDown;
        server.engine.holdCreate = go;
        try (ExecutorService other = Executors.newSingleThreadExecutor()) {
            final Future<String> made = other.submit(() -> named("db"));
            try {
                assertThat(creating.await(20, TimeUnit.SECONDS)).isTrue();

                assertThat(rename("one", "db").status()).isEqualTo(409);
            } finally {
                go.countDown();
            }
            assertThat(name(made.get(20, TimeUnit.SECONDS))).isEqualTo("db");
        }
        assertThat(name(id)).isEqualTo("one");
    }

    // Harm: two builds that run at once both believe the name is theirs.
    @Test
    void ofManyRenamesToOneNameAtOnceOneIsDone() throws Exception {
        final int many = 8;
        final List<String> ids = new ArrayList<>();
        for (int i = 0; i < many; i++) {
            ids.add(named("c" + i));
        }
        try (ExecutorService others = Executors.newFixedThreadPool(many)) {
            for (int round = 0; round < 20; round++) {
                final String wanted = "db" + round;
                final CountDownLatch go = new CountDownLatch(1);
                final List<Future<Integer>> answers = new ArrayList<>();
                for (final String id : ids) {
                    answers.add(
                            others.submit(
                                    () -> {
                                        go.await();
                                        return rename(id, wanted).status();
                                    }));
                }
                go.countDown();
                final List<Integer> statuses = new ArrayList<>();
                for (final Future<Integer> each : answers) {
                    statuses.add(each.get(20, TimeUnit.SECONDS));
                }
                assertThat(statuses).as(wanted).containsOnlyOnce(204).contains(409);
                assertThat(server.records.all().stream().map(ContainerRecord::name))
                        .as("names after " + wanted)
                        .doesNotHaveDuplicates();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/db", "-db", "a b", "a/b", "../db", "d\u00e4b", "long"})
    void aNameOfAnotherFormIsRefused(final String form) throws Exception {
        final String id = named("one");

        final TestServer.Answer answer =
                rename("one", form.equals("long") ? "a".repeat(256) : form);

        assertThat(answer.status()).as(answer.text()).isEqualTo(400);
        assertThat(name(id)).isEqualTo("one");
    }

    @Test
    void aRenameWithoutANameOrWithABodyIsRefused() throws Exception {
        final String id = named("one");

        assertThat(server.post(V + "/containers/one/rename").status()).isEqualTo(400);
        assertThat(server.call("POST", V + "/containers/one/rename?name=db", "{\"a\":1}").status())
                .isEqualTo(400);

        assertThat(name(id)).isEqualTo("one");
    }

    private String inNetwork(final String name, final String alias) throws Exception {
        final TestServer.Answer answer =
                make(
                        name,
                        "{\"Image\":\"postgres:16\",\"HostConfig\":{\"NetworkMode\":\"n\"},"
                                + "\"NetworkingConfig\":{\"EndpointsConfig\":{\"n\":"
                                + "{\"Aliases\":[\""
                                + alias
                                + "\"]}}}}");
        assertThat(answer.status()).as(answer.text()).isEqualTo(201);
        return (String) answer.at("Id");
    }

    @Test
    void inANetworkAContainerTakesANameItIsReachedByThere() throws Exception {
        server.call("POST", V + "/networks/create", "{\"Name\":\"n\"}");
        final String id = inNetwork("0123456789ab_db", "db");

        final TestServer.Answer answer = rename("0123456789ab_db", "db");

        assertThat(answer.status()).as(answer.text()).isEqualTo(204);
        assertThat(name(id)).isEqualTo("db");
        assertThat(server.engine.containers.get(server.engine.holders().getFirst()).place.names())
                .as("what podman has it reached by")
                .contains("db");
    }

    // Harm: the build goes on, and no other container finds this one by the name it was given.
    @Test
    void inANetworkANameItIsNotReachedByIsRefused() throws Exception {
        server.call("POST", V + "/networks/create", "{\"Name\":\"n\"}");
        final String id = inNetwork("one", "db");

        final TestServer.Answer answer = rename("one", "shop");

        assertThat(answer.status()).isEqualTo(403);
        assertThat((String) answer.at("message")).contains("shop").contains("network n");
        assertThat(rename("one", "a".repeat(64)).status()).isEqualTo(400);
        assertThat(name(id)).isEqualTo("one");
    }

    // Harm: a start that writes its own copy of the record gives the container its old name back.
    @Test
    void aRenameWaitsForAStartAndBothStay(@TempDir final Path other) throws Exception {
        final CountDownLatch starting = new CountDownLatch(1);
        final CountDownLatch go = new CountDownLatch(1);
        try (TestServer gvisor = TestServer.underGvisor(other);
                ExecutorService others = Executors.newFixedThreadPool(2)) {
            final String id = gvisor.created(TestServer.CREATE);
            gvisor.engine.whenHeld = () -> held(starting, go);
            final Future<Integer> started =
                    others.submit(() -> gvisor.post(V + "/containers/" + id + "/start").status());
            final Future<Integer> renamed;
            try {
                assertThat(starting.await(20, TimeUnit.SECONDS)).isTrue();
                renamed = others.submit(() -> rename(gvisor, id, "db").status());
                assertThatThrownBy(() -> renamed.get(300, TimeUnit.MILLISECONDS))
                        .as("the rename beside the start")
                        .isInstanceOf(TimeoutException.class);
            } finally {
                go.countDown();
            }

            assertThat(started.get(20, TimeUnit.SECONDS)).isEqualTo(204);
            assertThat(renamed.get(20, TimeUnit.SECONDS)).isEqualTo(204);
            assertThat(gvisor.records.find(id).name()).isEqualTo("db");
            assertThat(gvisor.records.find(id).state()).isEqualTo(ContainerState.STARTED);
        }
    }

    // Harm: the record of a container that is gone comes back and holds its name for good.
    @Test
    void aRenameBesideARemovalBringsNothingBack() throws Exception {
        final String id = named("one");
        final CountDownLatch removing = new CountDownLatch(1);
        final CountDownLatch go = new CountDownLatch(1);
        server.engine.whenRemoving = () -> held(removing, go);
        try (ExecutorService others = Executors.newFixedThreadPool(2)) {
            final Future<Integer> removed =
                    others.submit(() -> server.call("DELETE", V + "/containers/one", "").status());
            final Future<Integer> renamed;
            try {
                assertThat(removing.await(20, TimeUnit.SECONDS)).isTrue();
                renamed = others.submit(() -> rename(id, "db").status());
                assertThatThrownBy(() -> renamed.get(300, TimeUnit.MILLISECONDS))
                        .as("the rename beside the removal")
                        .isInstanceOf(TimeoutException.class);
            } finally {
                go.countDown();
            }
            assertThat(removed.get(20, TimeUnit.SECONDS)).isEqualTo(204);
            assertThat(renamed.get(20, TimeUnit.SECONDS)).isEqualTo(404);
        }
        assertThat(server.records.all()).isEmpty();
        assertThat(server.written()).isEmpty();
    }

    // Harm: a record is written after the clean-up read them all.
    @Test
    void theEndWaitsForARenameAtWorkAndNoneBeginsAfterIt() throws Exception {
        final String id = named("one");
        final CountDownLatch renaming = new CountDownLatch(1);
        final CountDownLatch go = new CountDownLatch(1);
        server.engine.whenInspecting = () -> held(renaming, go);
        final Containers containers =
                new Containers(
                        new ContainerServer.Parts(
                                TestServer.TASK,
                                TestServer.POLICY,
                                server.records,
                                server.engine,
                                server.forwards,
                                server.log::add));
        try (ExecutorService others = Executors.newFixedThreadPool(2)) {
            final Future<?> renamed = others.submit(() -> containers.rename("one", "db"));
            final Future<?> closing;
            try {
                assertThat(renaming.await(20, TimeUnit.SECONDS)).isTrue();
                closing = others.submit(containers::close);
                assertThatThrownBy(() -> closing.get(300, TimeUnit.MILLISECONDS))
                        .as("the end beside a rename")
                        .isInstanceOf(TimeoutException.class);
            } finally {
                go.countDown();
            }
            renamed.get(20, TimeUnit.SECONDS);
            closing.get(20, TimeUnit.SECONDS);
        }

        assertThatThrownBy(() -> containers.rename("db", "late"))
                .isInstanceOfSatisfying(
                        Refused.class, refused -> assertThat(refused.status()).isEqualTo(503));
        assertThat(ContainerRecords.open(server.folder).find(id).name()).isEqualTo("db");
    }

    @Test
    void aRenameThatCannotBeWrittenLeavesTheOldName() throws Exception {
        final String id = named("one");
        final Path aside = directory.resolve("aside");
        Files.move(server.folder, aside);
        try {
            assertThat(rename("one", "db").status()).isEqualTo(500);
        } finally {
            Files.move(aside, server.folder);
        }

        assertThat(name(id)).isEqualTo("one");
        assertThat(rename("one", "db").status()).as("asked again").isEqualTo(204);
    }

    // Harm: a task at its bound could no longer recreate what it has.
    @Test
    void aTaskWithAsManyContainersAsItMayHaveStillRenamesOne() throws Exception {
        for (int i = 0; i < Containers.MOST; i++) {
            named("c" + i);
        }

        assertThat(rename("c0", "db").status()).isEqualTo(204);
    }
}
