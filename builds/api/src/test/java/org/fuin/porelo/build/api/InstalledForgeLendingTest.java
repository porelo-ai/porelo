package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Every call of the build, directory and admin readers that lends a token. Harm guarded: a token
 * sent over plain http to whoever listens on the port, unchecked or after its hold was let go.
 */
class InstalledForgeLendingTest {

    private static final String API = "http://127.0.0.1:32123";

    private static final String REPOSITORY = "https://forge.example/o/r";

    private static final String SHA = "a".repeat(40);

    @TempDir Path directory;

    /** One call, made with an api and a token. */
    @FunctionalInterface
    private interface Call<R> {
        void ask(R reader, String api, String token);
    }

    private static final Map<String, Call<InstalledBuildReader>> BUILD =
            Map.of(
                    "head",
                    (reader, api, token) ->
                            reader.head(new Target("git@forge.example:o/r.git", api, token), "b"),
                    "build",
                    (reader, api, token) ->
                            reader.build(
                                    new Target("git@forge.example:o/r.git", api, token),
                                    SHA,
                                    Build.Logs.ALL));

    private static final Map<String, Call<InstalledDirectoryReader>> DIRECTORY =
            Map.of(
                    "profile",
                    (reader, api, token) -> reader.profile(new OptionalAccess(api, token), "octo"),
                    "keys",
                    (reader, api, token) ->
                            reader.keys(
                                    new OptionalAccess(api, token),
                                    "octo",
                                    DirectoryReader.KeyKind.SIGNING),
                    "membership",
                    (reader, api, token) ->
                            reader.membership(new ForgeAccess(api, token), "o", null),
                    "reach",
                    (reader, api, token) -> reader.reach(new ForgeAccess(api, token), "o", "r"),
                    "repositories",
                    (reader, api, token) ->
                            reader.repositories(new ForgeAccess(api, token), "o", null),
                    "installation",
                    (reader, api, token) -> reader.installation(new ForgeAccess(api, token)),
                    "revision",
                    (reader, api, token) ->
                            reader.revision(new ForgeAccess(api, token), REPOSITORY),
                    "reachable",
                    (reader, api, token) ->
                            reader.reachable(new ForgeAccess(api, token), null, null));

    private static final Map<String, Call<InstalledAdminWriter>> ADMIN =
            Map.of(
                    "deployKeys",
                    (writer, api, token) ->
                            writer.deployKeys(new ForgeAccess(api, token), REPOSITORY),
                    "addDeployKey",
                    (writer, api, token) ->
                            writer.addDeployKey(
                                    new ForgeAccess(api, token), REPOSITORY, "t", "k", true),
                    "removeDeployKey",
                    (writer, api, token) ->
                            writer.removeDeployKey(new ForgeAccess(api, token), REPOSITORY, "7"),
                    "createRepository",
                    (writer, api, token) ->
                            writer.createRepository(new ForgeAccess(api, token), "o", "r", true));

    static Stream<String> calls() {
        return Stream.of(
                        BUILD.keySet().stream().map(name -> "build " + name),
                        DIRECTORY.keySet().stream().map(name -> "directory " + name),
                        ADMIN.keySet().stream().map(name -> "admin " + name))
                .flatMap(names -> names)
                .sorted();
    }

    @ParameterizedTest
    @MethodSource("calls")
    void theAddressIsHeldWhileTheAdapterIsAskedAndLetGoAfterAnAnswerAndAFailure(final String call)
            throws IOException {
        final List<String> asked = new ArrayList<>();
        final Path held = directory.resolve("held");
        final Lending lending =
                address -> {
                    asked.add(address);
                    write(held);
                    return () -> delete(held);
                };

        try (InstalledService reader = open(call, lending)) {
            ask(call, reader, API, "marker");

            assertThat(held).as("the hold after an answer").doesNotExist();
            assertThatThrownBy(() -> ask(call, reader, API, "refused"))
                    .as("the forge refuses the token")
                    .isNotInstanceOf(LendingRefused.class);
            assertThat(held).as("the hold after a failure").doesNotExist();
        }
        assertThat(asked).as("one hold of the api for each call").containsExactly(API, API);
        assertThat(sent())
                .as("the hold as the adapter saw it when each request came")
                .containsExactly("held", "held");
    }

    @ParameterizedTest
    @MethodSource("calls")
    void aRefusedLoanSendsNothing(final String call) throws IOException {
        final LendingRefused refusal = new LendingRefused("the forge is withheld", 75);

        try (InstalledService reader =
                open(
                        call,
                        address -> {
                            throw refusal;
                        })) {
            assertThatThrownBy(() -> ask(call, reader, API, "marker"))
                    .as("the refusal as it was made")
                    .isSameAs(refusal);
        }

        assertThat(sent()).as("requests that reached the adapter").isEmpty();
    }

    @ParameterizedTest
    @MethodSource("calls")
    void anApiThatIsNoAddressATokenIsLentToIsRefusedUnsentAndUnheld(final String call)
            throws IOException {
        final Lending lending =
                address -> {
                    throw new AssertionError("no hold is asked for " + address);
                };
        try (InstalledService reader = open(call, lending)) {
            for (final String api :
                    List.of(
                            "http://forge.example:3000",
                            "http://localhost:3000",
                            "http://[::1]:3000",
                            "http://user@127.0.0.1:3000",
                            "http://127.0.0.1:3000?x=1",
                            "http://127.0.0.1")) {
                assertThatThrownBy(() -> ask(call, reader, api, "marker"))
                        .as(api)
                        .isInstanceOf(IllegalArgumentException.class);
            }
        }

        assertThat(sent()).as("requests that reached the adapter").isEmpty();
    }

    @ParameterizedTest
    @MethodSource("calls")
    void aReaderStartedWithoutALendingRefusesPlainHttpAndAsksHttpsAndThePublicApi(final String call)
            throws IOException {
        try (InstalledService reader = open(call, null)) {
            for (final String api :
                    List.of(API, "http://forge.example/", "HTTP://127.0.0.1:3000")) {
                assertThatThrownBy(() -> ask(call, reader, api, "marker"))
                        .as(api)
                        .isInstanceOfSatisfying(
                                LendingRefused.class,
                                refused -> assertThat(refused.exitCode()).isEqualTo(77));
            }
            assertThat(sent()).as("requests that reached the adapter").isEmpty();

            ask(call, reader, "https://forge.example/", "marker");
            ask(call, reader, "", "marker");
        }

        assertThat(sent()).as("the calls over https and to the public API").hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"build", "directory", "admin"})
    void aReaderThatTakesKnownContractsRefusesPlainHttpToo(final String service)
            throws IOException {
        final AdapterDirectory catalog = catalog();
        final Path socket = directory.resolve("k.sock");
        final String first =
                calls().filter(name -> name.startsWith(service + " ")).findFirst().orElseThrow();
        try (InstalledService reader =
                switch (service) {
                    case "build" ->
                            new InstalledBuildReader(
                                    "fake",
                                    catalog,
                                    socket,
                                    LimitFactors.DEFAULT,
                                    ForgeContracts.HELD);
                    case "directory" ->
                            new InstalledDirectoryReader(
                                    "fake",
                                    catalog,
                                    socket,
                                    LimitFactors.DEFAULT,
                                    ForgeContracts.HELD);
                    default ->
                            new InstalledAdminWriter(
                                    "fake",
                                    catalog,
                                    socket,
                                    LimitFactors.DEFAULT,
                                    ForgeContracts.HELD);
                }) {
            assertThatThrownBy(() -> ask(first, reader, API, "marker"))
                    .isInstanceOf(LendingRefused.class);
        }

        assertThat(sent()).as("requests that reached the adapter").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"head", "build"})
    void anOmittedApiHoldsThePlainHttpUpstreamTheAdapterDerivesItsInstanceFrom(final String call)
            throws IOException {
        final String upstream = API + "/o/r.git";
        final List<String> asked = new ArrayList<>();
        final LendingRefused refusal = new LendingRefused("the upstream is withheld", 77);
        try (InstalledBuildReader reader =
                new InstalledBuildReader(
                        "fake",
                        catalog(),
                        directory.resolve("u.sock"),
                        LimitFactors.DEFAULT,
                        address -> {
                            asked.add(address);
                            if (address.equals(upstream)) {
                                throw refusal;
                            }
                            return () -> asked.add("released");
                        })) {
            final Target target = new Target(upstream, "", "marker");
            assertThatThrownBy(
                            () -> {
                                if (call.equals("head")) {
                                    reader.head(target, "b");
                                } else {
                                    reader.build(target, SHA, Build.Logs.NONE);
                                }
                            })
                    .isSameAs(refusal);
        }

        assertThat(asked)
                .as("the api, then the upstream, and the first hold let go")
                .containsExactly("", upstream, "released");
        assertThat(sent()).as("requests that reached the adapter").isEmpty();
    }

    // Harm: the hold of the one address that needs it is let go before the token goes out.
    @ParameterizedTest
    @ValueSource(strings = {"head", "build"})
    void thePlainHttpUpstreamOfAnOmittedApiIsHeldWhileTheAdapterIsAsked(final String call)
            throws IOException {
        final Path held = directory.resolve("held");
        final Target target = new Target(API + "/o/r.git", "", "marker");
        try (InstalledBuildReader reader =
                new InstalledBuildReader(
                        "fake",
                        catalog(),
                        directory.resolve("u.sock"),
                        LimitFactors.DEFAULT,
                        holdingPlainHttp(held, new ArrayList<>()))) {
            if (call.equals("head")) {
                reader.head(target, "b");
            } else {
                reader.build(target, SHA, Build.Logs.NONE);
            }
        }

        assertThat(sent()).as("the hold as the adapter saw it").containsExactly("held");
        assertThat(held).as("the hold after the answer").doesNotExist();
    }

    static Map<String, java.util.function.BiConsumer<InstalledService, String>> repositoryCalls() {
        final ForgeAccess access = new ForgeAccess("", "marker");
        return Map.of(
                "directory revision",
                (reader, at) -> ((InstalledDirectoryReader) reader).revision(access, at),
                "admin deployKeys",
                (reader, at) -> ((InstalledAdminWriter) reader).deployKeys(access, at),
                "admin addDeployKey",
                (reader, at) ->
                        ((InstalledAdminWriter) reader).addDeployKey(access, at, "t", "k", true),
                "admin removeDeployKey",
                (reader, at) -> ((InstalledAdminWriter) reader).removeDeployKey(access, at, "7"));
    }

    // Harm: an adapter that finds the instance by the repository's address sends the token there.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "directory revision",
                "admin deployKeys",
                "admin addDeployKey",
                "admin removeDeployKey"
            })
    void aRepositoryNamedOverPlainHttpIsHeldToo(final String call) throws IOException {
        final Path held = directory.resolve("held");
        final List<String> asked = new ArrayList<>();
        final String repository = API + "/o/r";
        try (InstalledService reader = open(call, holdingPlainHttp(held, asked))) {
            repositoryCalls().get(call).accept(reader, repository);
        }
        assertThat(asked).as("the address held").containsExactly(repository);
        assertThat(sent()).as("the hold as the adapter saw it").containsExactly("held");
        assertThat(held).as("the hold after the answer").doesNotExist();

        Files.delete(directory.resolve("sent"));
        try (InstalledService reader = open(call, null)) {
            assertThatThrownBy(() -> repositoryCalls().get(call).accept(reader, repository))
                    .as("a reader without a lending")
                    .isInstanceOf(LendingRefused.class);
        }
        assertThat(sent()).as("requests that reached the adapter").isEmpty();
    }

    private static Lending holdingPlainHttp(final Path held, final List<String> asked) {
        return address -> {
            if (!address.startsWith("http:")) {
                return () -> {};
            }
            asked.add(address);
            write(held);
            return () -> delete(held);
        };
    }

    // Harm: an https forge that was asked before is refused as if it were plain http.
    @Test
    void anUpstreamInAnUpperCaseHttpsSchemeIsAskedAsBefore() throws IOException {
        try (InstalledBuildReader reader =
                new InstalledBuildReader(
                        "fake",
                        catalog(),
                        directory.resolve("u.sock"),
                        LimitFactors.DEFAULT,
                        address -> {
                            if (ReviewAddress.isLendable(address)) {
                                return () -> {};
                            }
                            throw new LendingRefused("no address a token is lent to", 77);
                        })) {
            reader.head(new Target("HTTPS://forge.example/o/r.git", "", "marker"), "b");
        }

        assertThat(sent()).as("the call as the adapter got it").hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"profile", "keys"})
    void aCallWithoutATokenIsAskedWithNothingHeld(final String call) throws IOException {
        try (InstalledService reader =
                open(
                        "directory " + call,
                        address -> {
                            throw new AssertionError("no token is lent, so nothing is held");
                        })) {
            ask("directory " + call, reader, API, null);
        }

        assertThat(sent()).as("the call as the adapter got it").containsExactly("free");
    }

    @Test
    void everyPublicCallThatTakesAForgeAccessIsOneOfTheseCases() {
        assertThat(lendingMethods(InstalledBuildReader.class))
                .containsExactlyInAnyOrderElementsOf(BUILD.keySet());
        assertThat(lendingMethods(InstalledDirectoryReader.class))
                .containsExactlyInAnyOrderElementsOf(DIRECTORY.keySet());
        assertThat(lendingMethods(InstalledAdminWriter.class))
                .containsExactlyInAnyOrderElementsOf(ADMIN.keySet());
    }

    // Harm: a caller that lost its lending gets a reader that says it holds the forge and does not.
    @Test
    void aNullLendingIsRefused() throws IOException {
        final AdapterDirectory catalog = catalog();
        for (final Class<?> reader :
                List.of(
                        InstalledBuildReader.class,
                        InstalledDirectoryReader.class,
                        InstalledAdminWriter.class)) {
            assertThatThrownBy(
                            () ->
                                    reader.getConstructor(
                                                    String.class,
                                                    AdapterDirectory.class,
                                                    Path.class,
                                                    LimitFactors.class,
                                                    Lending.class)
                                            .newInstance(
                                                    "fake",
                                                    catalog,
                                                    directory.resolve("n.sock"),
                                                    LimitFactors.DEFAULT,
                                                    null))
                    .as(reader.getSimpleName())
                    .isInstanceOf(InvocationTargetException.class)
                    .hasCauseInstanceOf(NullPointerException.class);
        }
    }

    private static List<String> lendingMethods(final Class<?> reader) {
        final List<Class<?>> lent = List.of(Target.class, ForgeAccess.class, OptionalAccess.class);
        return Arrays.stream(reader.getDeclaredMethods())
                .filter(method -> java.lang.reflect.Modifier.isPublic(method.getModifiers()))
                .filter(
                        method ->
                                Arrays.stream(method.getParameterTypes()).anyMatch(lent::contains))
                .map(Method::getName)
                .toList();
    }

    /** Starts the call's reader, without a lending when none is given. */
    private InstalledService open(final String call, final Lending lending) throws IOException {
        final AdapterDirectory catalog = catalog();
        final Path socket = directory.resolve("r.sock");
        final LimitFactors limits = LimitFactors.DEFAULT;
        return switch (call.substring(0, call.indexOf(' '))) {
            case "build" ->
                    lending == null
                            ? new InstalledBuildReader("fake", catalog, socket, limits)
                            : new InstalledBuildReader("fake", catalog, socket, limits, lending);
            case "directory" ->
                    lending == null
                            ? new InstalledDirectoryReader("fake", catalog, socket, limits)
                            : new InstalledDirectoryReader(
                                    "fake", catalog, socket, limits, lending);
            default ->
                    lending == null
                            ? new InstalledAdminWriter("fake", catalog, socket, limits)
                            : new InstalledAdminWriter("fake", catalog, socket, limits, lending);
        };
    }

    private static void ask(
            final String call,
            final InstalledService reader,
            final String api,
            final String token) {
        final String name = call.substring(call.indexOf(' ') + 1);
        switch (reader) {
            case InstalledBuildReader build -> BUILD.get(name).ask(build, api, token);
            case InstalledDirectoryReader read -> DIRECTORY.get(name).ask(read, api, token);
            case InstalledAdminWriter admin -> ADMIN.get(name).ask(admin, api, token);
            default -> throw new AssertionError(call);
        }
    }

    private AdapterDirectory catalog() throws IOException {
        return Catalogs.of(
                Launcher.write(directory.resolve("adapter"), Map.of(), StandIn.class), "fake");
    }

    /** For each request the adapter got, whether the address was held then. */
    private List<String> sent() throws IOException {
        final Path file = directory.resolve("sent");
        return Files.exists(file) ? Files.readAllLines(file) : List.of();
    }

    private static void write(final Path held) {
        try {
            Files.createFile(held);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static void delete(final Path held) {
        try {
            Files.delete(held);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** Answers every call, and records for each whether the address is held, never the token. */
    public static final class StandIn {

        private static final AdapterDescription DESCRIPTION =
                AdapterDescription.of(
                        "fake",
                        List.of(),
                        AdapterDescription.Service.of(
                                ForgeContracts.BUILD, List.of("token"), "read-status", "read-log"),
                        AdapterDescription.Service.of(
                                ForgeContracts.DIRECTORY,
                                List.of("token"),
                                "profile",
                                "keys",
                                "membership",
                                "reach",
                                "repositories",
                                "installation",
                                "revision",
                                "reachable"),
                        AdapterDescription.Service.of(
                                ForgeContracts.ADMIN,
                                List.of("token"),
                                "deploy-keys",
                                "repository-create"));

        /**
         * Serves.
         *
         * @param arguments {@code --limits <line> serve <socket>}: the socket comes last.
         * @throws IOException When the socket cannot be served.
         */
        public static void main(final String[] arguments) throws IOException {
            final Path folder =
                    Path.of(arguments[arguments.length - 1]).toAbsolutePath().getParent();
            ScriptedAdapter.run(
                    arguments,
                    DESCRIPTION,
                    server ->
                            server.otherwise(
                                    (received, answering) -> {
                                        Files.writeString(
                                                folder.resolve("sent"),
                                                Files.exists(folder.resolve("held"))
                                                        ? "held\n"
                                                        : "free\n",
                                                StandardOpenOption.CREATE,
                                                StandardOpenOption.APPEND);
                                        if ("refused".equals(received.document().get("token"))) {
                                            answering.error(
                                                    "CredentialRefused",
                                                    403,
                                                    received.target().startsWith("/Build/")
                                                            ? Map.of("detail", "no")
                                                            : Map.of());
                                        } else {
                                            answering.document(answer(received.target()));
                                        }
                                    }));
        }

        private static Map<String, Object> answer(final String call) {
            return switch (call.substring(call.lastIndexOf('/') + 1)) {
                case "Head", "Revision" -> Map.of("commit", SHA);
                case "Build" -> Map.of("verdict", "success", "jobs", List.of(), "detail", "");
                case "Profile" -> Map.of("login", "octo");
                case "Keys", "DeployKeys" -> Map.of("keys", List.of());
                case "Membership" -> Map.of("role", "member");
                case "Reach" ->
                        Map.of(
                                "reach",
                                Stream.of("members", "administration", "contents", "workflows")
                                        .map(StandIn::ready)
                                        .toList());
                case "Repositories", "Reachable" -> Map.of("repositories", List.of());
                case "Installation" -> Map.of("seesRepositories", true);
                case "AddDeployKey" -> Map.of("id", "7", "added", true);
                case "CreateRepository" -> Map.of("url", REPOSITORY, "created", true);
                default -> Map.of();
            };
        }

        private static Map<String, Object> ready(final String need) {
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("need", need);
            entry.put("permission", "p");
            entry.put("state", "ready");
            return entry;
        }
    }
}
