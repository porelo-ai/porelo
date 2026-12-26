package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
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

class NetworksTest {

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

    private TestServer.Answer make(final String body) throws Exception {
        return server.call("POST", V + "/networks/create", body);
    }

    private String network(final String name) throws Exception {
        final TestServer.Answer answer = make("{\"Name\":\"" + name + "\"}");
        assertThat(answer.status()).as(answer.text()).isEqualTo(201);
        return (String) answer.at("Id");
    }

    private static String in(final String network, final String... aliases) {
        return "{\"Image\":\"postgres:16\",\"HostConfig\":{\"NetworkMode\":\""
                + network
                + "\"},\"NetworkingConfig\":{\"EndpointsConfig\":{\""
                + network
                + "\":{\"Aliases\":["
                + String.join(",", List.of(aliases).stream().map(a -> "\"" + a + "\"").toList())
                + "]}}}}";
    }

    private TestServer.Answer delete(final String network) throws Exception {
        return server.call("DELETE", V + "/networks/" + network, "");
    }

    private static String encoded(final String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    @Test
    void theRecordIsOnTheDiskBeforeTheIdIsAnswered() throws Exception {
        final String id =
                (String)
                        make("{\"Name\":\"n\",\"CheckDuplicate\":true,\"Internal\":false,"
                                        + "\"Driver\":\"bridge\",\"Labels\":{\"a\":\"b\"},"
                                        + "\"IPAM\":{\"Driver\":\"default\",\"Config\":[]},"
                                        + "\"Options\":{},\"Attachable\":false}")
                                .at("Id");

        final NetworkRecord read = ContainerRecords.open(server.folder).networks().find("n");
        assertThat(read.network()).isEqualTo(server.engine.networks.get(id));
        assertThat(read.labels()).isEqualTo(Map.of("a", "b"));
    }

    @Test
    void aNetworkIsShownByTheBuildsNameAsInternalAndWithoutPodmansNames() throws Exception {
        final String id = network("n");

        for (final String asked : List.of("n", id, id.substring(0, 12))) {
            final TestServer.Answer seen = server.get(V + "/networks/" + asked + "?verbose=false");
            assertThat(seen.at("Name")).as(asked).isEqualTo("n");
            assertThat(seen.at("Id")).isEqualTo(id);
            assertThat(seen.at("Internal")).isEqualTo(true);
            assertThat(seen.text()).doesNotContain("beside-", "por0");
        }
    }

    // Harm: a build sees, uses or removes a network of another task or of the person.
    @Test
    void aNetworkWithoutARecordIsNotThere() throws Exception {
        final Engine.Network other = server.engine.createNetwork(TestServer.OTHER_TASK);

        for (final String asked : List.of(other.id(), other.name(), other.bridge(), "podman")) {
            assertThat(server.get(V + "/networks/" + asked).status()).as(asked).isEqualTo(404);
            assertThat(delete(asked).status()).as(asked).isEqualTo(404);
            final var create = server.call("POST", V + "/containers/create", in(asked));
            assertThat(create.status()).as(asked).isEqualTo(404);
            assertThat((String) create.at("message")).contains("No such network");
        }
        assertThat(server.get(V + "/networks").json()).isEqualTo(List.of());
        assertThat(server.post(V + "/networks/prune").at("NetworksDeleted")).isEqualTo(List.of());
        assertThat(server.engine.networks).containsOnlyKeys(other.id());
        assertThat(server.engine.containers).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "{\"Name\":\"bridge\"}",
                "{\"Name\":\"default\"}",
                "{\"Name\":\"host\"}",
                "{\"Name\":\"none\"}",
                "{\"Name\":\"container\"}",
                "{\"Name\":\"container:x\"}",
                "{\"Name\":\"-n\"}",
                "{\"Name\":\"n,x\"}",
                "{\"Name\":\"n\",\"Driver\":\"macvlan\"}",
                "{\"Name\":\"n\",\"Attachable\":true}",
                "{\"Name\":\"n\",\"EnableIPv6\":true}",
                "{\"Name\":\"n\",\"Options\":{\"parent\":\"eth0\"}}",
                "{\"Name\":\"n\",\"IPAM\":{\"Driver\":\"dhcp\"}}",
                "{\"Name\":\"n\",\"IPAM\":{\"Config\":[{\"Subnet\":\"10.0.0.0/8\"}]}}",
                "{\"Name\":\"n\",\"Other\":1}"
            })
    void anythingElseIsRefusedAndMakesNoNetwork(final String body) throws Exception {
        assertThat(make(body).status()).isIn(400, 403);

        assertThat(server.engine.networks).isEmpty();
    }

    // Harm: networks without number take up this host's bridges and addresses.
    @Test
    void aTaskHasABoundedNumberOfNetworksAndEachNameOnce() throws Exception {
        network("n");
        assertThat(make("{\"Name\":\"n\"}").status()).isEqualTo(409);
        for (int i = 1; i < Networks.MOST; i++) {
            network("n" + i);
        }

        assertThat(make("{\"Name\":\"more\"}").status()).isEqualTo(409);

        assertThat(server.engine.networks).hasSize(Networks.MOST);
        assertThat(delete("n").status()).isEqualTo(204);
        network("more");
    }

    @Test
    void theRuleStandsBeforeAnythingOfTheContainerIsSetUp() throws Exception {
        final String network = network("n");
        final String id =
                (String)
                        server.call(
                                        "POST",
                                        V + "/containers/create?name=db",
                                        in("n", "postgres", "db"))
                                .at("Id");
        final String holder = server.engine.holders().getFirst();
        assertThat(server.engine.containers.get(holder).place)
                .as("its own name and its aliases, each once")
                .isEqualTo(
                        new Engine.Place(
                                server.engine.networks.get(network), List.of("db", "postgres")));
        final Engine.Creation creation = server.engine.containers.get(id).creation;
        assertThat(creation.holder()).isEqualTo(holder);
        assertThat(creation.gvisor()).as("the task's runtime").isFalse();

        assertThat(server.post(V + "/containers/" + id + "/start").status()).isEqualTo(204);

        assertThat(server.engine.asked)
                .containsSubsequence(
                        "hold " + holder, "guard " + network, "prepare " + id, "start " + id);
        assertThat(server.engine.slices).as("a standard container").containsExactly("null");
        final var seen = server.get(V + "/containers/db/json");
        assertThat(seen.at("HostConfig", "NetworkMode")).isEqualTo("n");
        assertThat(seen.at("NetworkSettings", "Networks", "n", "NetworkID")).isEqualTo(network);
        assertThat(seen.at("NetworkSettings", "Networks", "n", "IPAddress")).isEqualTo("10.89.0.1");
        assertThat(seen.at("NetworkSettings", "Networks", "n", "Aliases"))
                .isEqualTo(List.of("postgres", "db"));
        assertThat(seen.text()).doesNotContain(holder);
        assertThat(server.get(V + "/networks/n").at("Containers", id, "Name")).isEqualTo("db");
    }

    // Harm: a container runs that reaches programs of this host.
    @Test
    void withoutTheRuleTheContainerAndItsHolderGo() throws Exception {
        network("n");
        final String id = server.created(in("n"));
        server.engine.failing.add("guard");

        final var answer = server.post(V + "/containers/" + id + "/start");

        assertThat(answer.status()).isEqualTo(500);
        assertThat(answer.text()).contains("planted");
        assertThat(server.engine.asked).doesNotContain("prepare " + id, "start " + id);
        assertThat(server.engine.containers).isEmpty();
        assertThat(server.get(V + "/containers/" + id + "/json").status()).isEqualTo(404);
        assertThat(delete("n").status()).as("nothing is in it").isEqualTo(204);
    }

    @Test
    void whatCannotBeRemovedWithoutTheRuleIsEndedAndStaysKnown() throws Exception {
        network("n");
        final String id = server.created(in("n"));
        server.engine.failing.addAll(List.of("guard", "remove"));

        assertThat(server.post(V + "/containers/" + id + "/start").status()).isEqualTo(500);

        assertThat(server.records.find(id).state()).isEqualTo(ContainerState.ENDED);
        final String holder = server.engine.holders().getFirst();
        assertThat(server.engine.containers.get(holder).running()).isFalse();
    }

    @Test
    void underGvisorAContainerInANetworkHasOneHolderAndTheTasksBounds(@TempDir final Path other)
            throws Exception {
        try (TestServer gvisor = TestServer.underGvisor(other)) {
            gvisor.call("POST", V + "/networks/create", "{\"Name\":\"n\"}");

            final String id = gvisor.started(in("n"));

            assertThat(gvisor.engine.holders()).hasSize(1);
            assertThat(gvisor.engine.containers.get(id).creation.gvisor()).isTrue();
            assertThat(gvisor.engine.slices).containsExactly("porelo-task.slice");
        }
    }

    @Test
    void withoutANetworkAStandardContainerHasNoHolder() throws Exception {
        server.started(TestServer.CREATE);

        assertThat(server.engine.holders()).isEmpty();
        assertThat(server.engine.asked).noneMatch(each -> each.startsWith("guard"));
    }

    @Test
    void twoNetworksAreRefusedAndTwoNamesOfOneAreNot() throws Exception {
        final String id = network("n");
        network("m");
        final String two =
                "\"HostConfig\":{\"NetworkMode\":\"n\"},\"NetworkingConfig\":"
                        + "{\"EndpointsConfig\":{\"%s\":{}}}}";

        final var refused =
                server.call(
                        "POST",
                        V + "/containers/create",
                        "{\"Image\":\"postgres:16\"," + two.formatted("m"));

        assertThat(refused.status()).isEqualTo(403);
        assertThat((String) refused.at("message")).contains(CreateRequest.ONE_NETWORK);
        server.created("{\"Image\":\"postgres:16\"," + two.formatted(id));
        for (final String verb : List.of("connect", "disconnect")) {
            final var change =
                    server.call("POST", V + "/networks/m/" + verb, "{\"Container\":\"x\"}");
            assertThat(change.status()).isEqualTo(403);
            assertThat((String) change.at("message")).contains("/networks/m/" + verb);
        }
    }

    @Test
    void aNetworkWithAContainerStaysEvenWhenItHasEnded() throws Exception {
        final String network = network("n");
        final String id = server.started(in("n"));
        server.post(V + "/containers/" + id + "/kill");
        assertThat(server.get(V + "/networks/n").at("Containers"))
                .as("one that ended has no address")
                .isEqualTo(Map.of());

        assertThat(delete("n").status()).isEqualTo(403);
        assertThat(server.post(V + "/networks/prune").at("NetworksDeleted")).isEqualTo(List.of());
        assertThat(server.engine.asked).doesNotContain("unnetwork " + network);

        server.call("DELETE", V + "/containers/" + id, "");
        assertThat(delete(network).status()).isEqualTo(204);
        assertThat(server.engine.networks).isEmpty();
        assertThat(server.written()).isEmpty();
    }

    private void endsByItself(final String id) {
        server.engine.containers.get(id).status = "exited";
    }

    private static String holds(final TestServer server, final String id) {
        return server.engine.containers.get(id).creation.holder();
    }

    // Harm: a name leads to the address of a container that ended, and not to its successor.
    @Test
    void oneThatEndedByItselfKeepsNoNameBesideANewOne() throws Exception {
        network("n");
        final String first = server.started(in("n", "database"));
        final String waiting = server.created(in("n", "database"));
        endsByItself(first);

        final String second = server.started(in("n", "database"));

        assertThat(server.engine.asked)
                .containsSubsequence("start " + first, "stop " + holds(server, first), "create ");
        assertThat(server.records.find(first).state()).isEqualTo(ContainerState.ENDED);
        endsByItself(second);
        server.post(V + "/containers/" + waiting + "/start");
        assertThat(server.engine.asked)
                .containsSubsequence(
                        "stop " + holds(server, second), "hold " + holds(server, waiting));
    }

    @Test
    void aNetworkIsShownWithoutOneThatEndedByItself() throws Exception {
        network("n");
        final String id = server.started(in("n"));
        final String stays = server.started(in("n"));
        endsByItself(id);

        assertThat(
                        List.copyOf(
                                ((Map<?, ?>) server.get(V + "/networks/n").at("Containers"))
                                        .keySet()))
                .isEqualTo(List.of(stays));

        assertThat(server.engine.containers.get(holds(server, id)).running()).isFalse();
    }

    /** A copy before the start, which has the container wait in its network. */
    private void copyInto(final String id) throws Exception {
        server.call("PUT", V + "/containers/" + id + "/archive?path=/", "");
        assertThat(server.records.find(id).state()).isEqualTo(ContainerState.PREPARED);
    }

    // Harm: the script a build copies goes into a container whose name leads to one that ended.
    @Test
    void aCopyBeforeTheStartJoinsOnlyOnceThoseThatEndedHaveLeft() throws Exception {
        network("n");
        final String first = server.started(in("n", "database"));
        final String waiting = server.created(in("n", "database"));
        endsByItself(first);

        copyInto(waiting);

        assertThat(server.engine.asked)
                .containsSubsequence(
                        "stop " + holds(server, first), "hold " + holds(server, waiting));
    }

    @Test
    void oneThatOnlyWaitsForACopyIsShownWithoutAnAddressUntilItsStart() throws Exception {
        final String network = network("n");
        final String id = server.created(in("n"));
        copyInto(id);

        assertThat(server.get(V + "/networks/n").at("Containers")).isEqualTo(Map.of());
        assertThat(
                        server.get(V + "/containers/" + id + "/json")
                                .at("NetworkSettings", "Networks", "n", "IPAddress"))
                .isEqualTo("");
        assertThat(delete("n").status()).as("it is in use").isEqualTo(403);
        assertThat(server.engine.asked).doesNotContain("unnetwork " + network);

        server.post(V + "/containers/" + id + "/start");

        assertThat(((Map<?, ?>) server.get(V + "/networks/n").at("Containers")).containsKey(id))
                .isTrue();
    }

    @Test
    void oneThatEndedWhileItWaitedKeepsNoNameBesideANewOne() throws Exception {
        network("n");
        final String waited = server.created(in("n", "database"));
        copyInto(waited);
        endsByItself(waited);

        server.started(in("n", "database"));

        assertThat(server.engine.asked)
                .containsSubsequence("stop " + holds(server, waited), "create ");
        assertThat(server.records.find(waited).state()).isEqualTo(ContainerState.ENDED);
    }

    // Harm: a container is made in a network that was removed meanwhile.
    @Test
    void aCreateHoldsItsNetworkUntilItIsDone() throws Exception {
        network("n");
        final CountDownLatch creating = new CountDownLatch(1);
        final CountDownLatch go = new CountDownLatch(1);
        server.engine.whenCreating = creating::countDown;
        server.engine.holdCreate = go;
        try (ExecutorService other = Executors.newSingleThreadExecutor()) {
            final Future<String> made = other.submit(() -> server.created(in("n")));
            try {
                assertThat(creating.await(20, TimeUnit.SECONDS)).isTrue();

                assertThat(delete("n").status()).isEqualTo(403);
            } finally {
                go.countDown();
            }
            assertThat(made.get(20, TimeUnit.SECONDS)).isNotEmpty();
        }
        server.engine.failing.add("create");
        assertThat(server.call("POST", V + "/containers/create", in("n")).status()).isEqualTo(500);
        server.call("DELETE", V + "/containers/" + server.records.all().getFirst().id(), "");
        assertThat(delete("n").status()).as("a failed one holds it no more").isEqualTo(204);
    }

    // Harm: a network is made after the clean-up looked, and nobody removes it.
    @Test
    void theEndWaitsForANetworkThatIsBeingMade() throws Exception {
        final CountDownLatch go = new CountDownLatch(1);
        server.engine.holdNetwork = go;
        try (ExecutorService other = Executors.newFixedThreadPool(2)) {
            other.submit(() -> make("{\"Name\":\"n\"}"));
            assertThat(server.engine.creating.await(20, TimeUnit.SECONDS)).isTrue();
            final Future<?> closing = other.submit(server::close);
            try {
                assertThatThrownBy(() -> closing.get(300, TimeUnit.MILLISECONDS))
                        .isInstanceOf(TimeoutException.class);
            } finally {
                go.countDown();
            }
            closing.get(20, TimeUnit.SECONDS);
        }
        assertThat(server.records.networks().all()).as("known to the end").hasSize(1);
    }

    @Test
    void aNetworkThatCannotBeRemovedStaysKnown() throws Exception {
        network("n");
        server.engine.failing.add("unnetwork");

        assertThat(delete("n").status()).isEqualTo(500);

        assertThat(server.get(V + "/networks/n").status()).isEqualTo(200);
        server.engine.failing.clear();
        assertThat(delete("n").status()).isEqualTo(204);
    }

    @Test
    void aNetworkWhoseRecordCannotBeWrittenIsRemoved() throws Exception {
        java.nio.file.Files.delete(server.folder);

        assertThat(make("{\"Name\":\"n\"}").status()).isEqualTo(500);

        assertThat(server.engine.networks).isEmpty();
    }

    @Test
    void aListAndAPruneTakeWhatTheirFiltersName() throws Exception {
        make("{\"Name\":\"one\",\"Labels\":{\"a\":\"b\"}}");
        network("two");
        final String label = encoded("{\"label\":[\"a=b\"]}");

        assertThat(server.get(V + "/networks?filters=" + label).at(0, "Name")).isEqualTo("one");
        assertThat((List<?>) server.get(V + "/networks?filters=" + label).json()).hasSize(1);
        assertThat(
                        server.get(V + "/networks?filters=" + encoded("{\"name\":[\"^two$\"]}"))
                                .at(0, "Name"))
                .isEqualTo("two");
        assertThat(server.get(V + "/networks?filters=" + encoded("{\"driver\":[\"x\"]}")).status())
                .isEqualTo(403);
        assertThat(server.post(V + "/networks/prune?filters=" + label).at("NetworksDeleted"))
                .isEqualTo(List.of("one"));
        assertThat(server.engine.networks).hasSize(1);
    }

    @Test
    void aNetworkThatCanNeitherBeRecordedNorRemovedIsNamed() throws Exception {
        java.nio.file.Files.delete(server.folder);
        server.engine.failing.add("unnetwork");

        final TestServer.Answer answer = make("{\"Name\":\"n\"}");

        assertThat(answer.status()).isEqualTo(500);
        assertThat((String) answer.at("message"))
                .contains(server.engine.networks.values().iterator().next().name(), "may be left");
    }

    // Harm: a build that asks by a pattern is told that nothing is there.
    @ParameterizedTest
    @ValueSource(strings = {"^two.*$", "one|two", "tw[o]", "two\\\\d", "two?", "two$a"})
    void aNameFilterWithAPatternIsRefusedByName(final String pattern) throws Exception {
        network("two");
        final String filters = "?filters=" + encoded("{\"name\":[\"" + pattern + "\"]}");

        for (final String listed : List.of("/networks", "/containers/json")) {
            final TestServer.Answer answer = server.get(V + listed + filters);
            assertThat(answer.status()).as(listed).isEqualTo(403);
            assertThat((String) answer.at("message")).contains("filters.name is refused");
        }
    }

    @Test
    void aDotInANameFilterIsPartOfAName() throws Exception {
        network("a.b");
        network("axb");

        assertThat(
                        server.get(V + "/networks?filters=" + encoded("{\"name\":[\"a.b\"]}"))
                                .at(0, "Name"))
                .isEqualTo("a.b");
        assertThat(
                        (List<?>)
                                server.get(
                                                V
                                                        + "/networks?filters="
                                                        + encoded("{\"name\":[\"a.b\"]}"))
                                        .json())
                .hasSize(1);
    }

    @Test
    void aNamedContainerInANetworkHasANameTheNameServerKnows() throws Exception {
        network("n");
        final String longest = "a".repeat(64);

        assertThat(server.call("POST", V + "/containers/create?name=" + longest, in("n")).status())
                .isEqualTo(400);
        assertThat(
                        server.call(
                                        "POST",
                                        V + "/containers/create?name=" + longest,
                                        TestServer.CREATE)
                                .status())
                .as("without a network it is as before")
                .isEqualTo(201);
    }
}
