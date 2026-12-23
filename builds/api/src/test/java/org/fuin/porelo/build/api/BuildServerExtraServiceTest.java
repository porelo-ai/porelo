package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.fuin.porelo.contracts.adapter.adapter.AdapterClient;
import org.fuin.porelo.contracts.adapter.adapter.DescribeRequest;
import org.fuin.porelo.contracts.adapter.issues.Access;
import org.fuin.porelo.contracts.adapter.issues.CommentsAnswer;
import org.fuin.porelo.contracts.adapter.issues.CommentsRequest;
import org.fuin.porelo.contracts.adapter.issues.IssuesClient;
import org.fuin.porelo.contracts.adapter.issues.IssuesContract;
import org.fuin.porelo.contracts.adapter.issues.IssuesRoutes;
import org.fuin.porelo.contracts.adapter.issues.IssuesServer;
import org.fuin.porelo.contracts.adapter.issues.Label;
import org.fuin.porelo.contracts.adapter.issues.LabelsAnswer;
import org.fuin.porelo.contracts.adapter.issues.LabelsRequest;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.Guard;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A service an adapter serves beyond Porelo's own, through {@link ExtraService}. */
class BuildServerExtraServiceTest {

    private static final Contract ISSUES = IssuesContract.CONTRACT;

    private static final Access ACCESS = new Access("https://forge.example/", "marker");

    @TempDir Path directory;

    /** The names of the calls that reached the service's own code. */
    private final List<String> reached = new ArrayList<>();

    @Test
    void anExtraServiceTheDescribeNamesIsServedBesideTheDescribeOnOneConnection() throws Exception {
        try (BuildServer server =
                new BuildServer(
                        own("read", "labels", "execute"),
                        directory.resolve("r.sock"),
                        List.of(issues()))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (HttpClient client =
                    HttpClient.of(
                            new HttpClient.Settings(
                                    server.socketPath(), Duration.ofSeconds(10), null))) {
                final Limits limits = Limits.within(Duration.ofSeconds(10));
                assertThat(
                                new AdapterClient(client)
                                        .describe(new DescribeRequest(), limits)
                                        .services())
                        .singleElement()
                        .satisfies(
                                service -> {
                                    assertThat(service.name()).isEqualTo("issues");
                                    assertThat(service.version()).isEqualTo(ISSUES.version());
                                });
                final IssuesClient asked = new IssuesClient(client);
                assertThat(asked.labels(new LabelsRequest(ACCESS, "o/r", "o/r"), limits).labels())
                        .extracting(Label::name)
                        .containsExactly("bug");
                assertThatThrownBy(
                                () ->
                                        asked.comments(
                                                new CommentsRequest(ACCESS, "o/r", "1"), limits))
                        .as("a function the describe leaves out")
                        .isInstanceOfSatisfying(
                                org.fuin.porelo.contracts.adapter.issues.NotSupported.class,
                                refused -> assertThat(refused.function()).isEqualTo("comments"));
                assertThat(reached).containsExactly("labels");
            }
        }
    }

    // Harm: an adapter's code runs for a function it says it does not have.
    @Test
    void aFunctionTheDescribeLeavesOutIsRefusedBeforeTheServicesCode() throws Exception {
        final ContractRoutes served = served(own("read", "labels", "execute"));

        assertThatThrownBy(() -> call(served, "Comments"))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        refused -> {
                            assertThat(refused.error()).isEqualTo("NotSupported");
                            assertThat(refused.status()).isEqualTo(501);
                            assertThat(refused.parameters())
                                    .isEqualTo(Map.of("function", "comments"));
                        });
        assertThat(reached).isEmpty();
        call(served, "Labels");
        assertThat(reached).containsExactly("labels");
    }

    @Test
    void aFunctionTheServicesCodeRefusesIsAnsweredTheSameWay() {
        final ContractRoutes served = served(own("read", "labels", "execute"));

        assertThatThrownBy(() -> call(served, "Execute"))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        refused ->
                                assertThat(refused.parameters())
                                        .isEqualTo(Map.of("function", "execute")));
    }

    @Test
    void anExtraServiceTheDescribeLeavesOutIsNotServedAndNotAskedForItsRoutes() {
        final ExtraService unasked =
                service(
                        ISSUES,
                        description -> {
                            throw new AssertionError("asked for routes nobody described");
                        });

        assertThat(ServedCalls.routes(new FakeReader(), List.of(unasked)))
                .extracting(routes -> routes.contract().service())
                .containsExactly("adapter", "build");
    }

    // Harm: a caller of the described version is answered by another one and misreads it.
    @Test
    void anExtraContractOfAnotherVersionThanDescribedIsRefusedBeforeItsRoutes() {
        final Contract newer =
                new Contract(
                        "issues", "Issues", ISSUES.major(), ISSUES.minor() + 1, ISSUES.functions());
        for (final BuildReader reader :
                List.of(
                        adapter(1, 0, "read"),
                        adapter(ISSUES.major() + 1, 0, "read"),
                        own("read"))) {
            final ExtraService other =
                    service(
                            newer,
                            description -> {
                                throw new AssertionError("asked for routes before the check");
                            });
            refusedVersion(() -> server(reader, other));
            assertThat(described(reader, other))
                    .as("the describe mode refuses it too")
                    .isEqualTo(70);
        }
        assertThat(described(own("read"), issues())).isZero();
    }

    @Test
    void aDescribedServiceNeitherPorelosNorExtraIsRefusedAtStart() {
        assertThatThrownBy(() -> server(own("read")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("describes an issues service it does not implement");
    }

    @Test
    void anExtraContractNamedLikeOneOfPorelosOrAnotherExtraIsRefused() {
        for (final Contract taken :
                List.of(
                        new Contract("review", "Mine", 9, 0, ISSUES.functions()),
                        new Contract("mine", "Review", 9, 0, ISSUES.functions()),
                        new Contract("adapter", "Mine", 9, 0, ISSUES.functions()),
                        new Contract("mine", "Adapter", 9, 0, ISSUES.functions()))) {
            assertThatThrownBy(() -> server(own("read"), service(taken, null)))
                    .as(taken.toString())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(taken.service());
        }
        for (final Contract again :
                List.of(
                        ISSUES,
                        new Contract("issues", "Mine", 1, 0, List.of()),
                        new Contract("mine", "Issues", 1, 0, List.of()))) {
            assertThatThrownBy(() -> server(own("read"), issues(), service(again, null)))
                    .as(again.toString())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(again.service());
        }
    }

    // Harm: the describe is checked against one contract and calls are answered by another.
    @Test
    void routesOfAnotherContractThanTheExtraServiceNamesAreRefused() {
        final Contract named =
                new Contract(
                        "issues", "Issues", ISSUES.major(), ISSUES.minor() + 1, ISSUES.functions());

        assertThatThrownBy(
                        () ->
                                server(
                                        adapter(ISSUES.major(), ISSUES.minor() + 1, "read"),
                                        service(
                                                named,
                                                description -> issues().routes(description))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Issues " + named.version())
                .hasMessageContaining("Issues " + ISSUES.version());
    }

    private void refusedVersion(final org.assertj.core.api.ThrowableAssert.ThrowingCallable start) {
        assertThatThrownBy(start)
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(AdapterRefused.Reason.VERSION_UNKNOWN));
    }

    private void server(final BuildReader reader, final ExtraService... extra) {
        new BuildServer(reader, directory.resolve("r.sock"), List.of(extra)).close();
    }

    private static int described(final BuildReader reader, final ExtraService extra) {
        final PrintStream nowhere =
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        return BuildMain.execute(
                reader, new String[] {"describe"}, nowhere, nowhere, List.of(extra));
    }

    private ContractRoutes served(final BuildReader reader) {
        return ServedCalls.routes(reader, List.of(issues())).stream()
                .filter(routes -> routes.contract().equals(ISSUES))
                .findFirst()
                .orElseThrow();
    }

    /** Runs a call's handler as the server does, with a call and answers that say nothing. */
    private static void call(final ContractRoutes served, final String call) throws Exception {
        served.route(call)
                .orElseThrow()
                .handler()
                .handle(silent(Call.class), silent(Answers.class));
    }

    @SuppressWarnings("unchecked")
    private static <T> T silent(final Class<?> type) {
        return (T)
                Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, arguments) -> method.getName().equals("as") ? proxy : null);
    }

    private ExtraService issues() {
        final IssuesServer server =
                (IssuesServer)
                        Proxy.newProxyInstance(
                                IssuesServer.class.getClassLoader(),
                                new Class<?>[] {IssuesServer.class},
                                (proxy, method, arguments) -> {
                                    reached.add(method.getName());
                                    return switch (method.getName()) {
                                        case "labels" ->
                                                new LabelsAnswer(
                                                        List.of(new Label("bug", null, null)));
                                        case "execute" -> throw new FunctionNotSupported("execute");
                                        case "comments" -> new CommentsAnswer(List.of(), false);
                                        default -> throw new AssertionError(method.getName());
                                    };
                                });
        return service(
                ISSUES,
                description -> IssuesRoutes.of(server, operation -> Allowed.OWNER, Guard.none()));
    }

    private static ExtraService service(
            final Contract contract, final Function<AdapterDescription, ContractRoutes> routes) {
        return new ExtraService() {
            @Override
            public Contract contract() {
                return contract;
            }

            @Override
            public ContractRoutes routes(final AdapterDescription description) {
                return routes.apply(description);
            }
        };
    }

    /** An adapter that offers the issues service alone. */
    /** An adapter that describes the version of the contract this build has. */
    private static BuildReader own(final String... functions) {
        return adapter(ISSUES.major(), ISSUES.minor(), functions);
    }

    private static BuildReader adapter(
            final int major, final int minor, final String... functions) {
        return new BuildReader() {
            @Override
            public AdapterDescription describe() {
                return AdapterDescription.of(
                        "fake",
                        List.of(),
                        new AdapterDescription.Service(
                                "issues",
                                "Issues",
                                major,
                                minor,
                                List.of(functions),
                                List.of("token")));
            }

            @Override
            public String head(final Target target, final String branch) {
                throw new UnsupportedOperationException("no build service");
            }

            @Override
            public Build build(final Target target, final String commit, final Build.Logs logs) {
                throw new UnsupportedOperationException("no build service");
            }
        };
    }
}
