package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class InstalledReviewLendingTest {

    private static final String API = "http://127.0.0.1:32123";
    private static final String REPOSITORY = API + "/o/r";
    private static final String URL = REPOSITORY + "/pulls/1";
    private static final ForgeAccess ACCESS = new ForgeAccess(API, "marker");
    private static final Map<String, Consumer<InstalledReviewReader>> CALLS =
            Map.ofEntries(
                    Map.entry("account", reader -> reader.account(ACCESS)),
                    Map.entry(
                            "open",
                            reader -> reader.open(ACCESS, REPOSITORY, "branch", null, null, null)),
                    Map.entry("approve", reader -> reader.approve(ACCESS, URL, "a".repeat(40))),
                    Map.entry("merge", reader -> reader.merge(ACCESS, URL, "a".repeat(40))),
                    Map.entry("pullRequest", reader -> reader.pullRequest(ACCESS, URL)),
                    Map.entry(
                            "pullRequestOf",
                            reader -> reader.pullRequestOf(ACCESS, REPOSITORY, "branch", null)),
                    Map.entry("comments", reader -> reader.comments(ACCESS, URL, null)),
                    Map.entry("post", reader -> reader.post(ACCESS, URL, new byte[] {'x'}, true)),
                    Map.entry("resolve", reader -> reader.resolve(ACCESS, URL, "7")),
                    Map.entry(
                            "pullRequests",
                            reader ->
                                    reader.pullRequests(
                                            ACCESS,
                                            REPOSITORY,
                                            ReviewFacts.State.OPEN,
                                            null,
                                            null)),
                    Map.entry("close", reader -> reader.close(ACCESS, URL, null)),
                    Map.entry("fork", reader -> reader.fork(ACCESS, REPOSITORY)));

    @TempDir Path directory;

    @Test
    void everyConstructorRequiresLendingLastAndRefusesNullBeforeStarting() {
        for (final var constructor : InstalledReviewReader.class.getDeclaredConstructors()) {
            assertThat(constructor.getParameterTypes()[constructor.getParameterCount() - 1])
                    .isEqualTo(Lending.class);
            assertThatThrownBy(
                            () ->
                                    constructor.newInstance(
                                            new Object[constructor.getParameterCount()]))
                    .isInstanceOf(java.lang.reflect.InvocationTargetException.class)
                    .hasCauseInstanceOf(NullPointerException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "account",
                "open",
                "approve",
                "merge",
                "pullRequest",
                "pullRequestOf",
                "comments",
                "post",
                "resolve",
                "pullRequests",
                "close",
                "fork"
            })
    void aRefusedLoanSendsNothingForEachTokenCall(final String method) throws IOException {
        final LendingRefused refusal = new LendingRefused("the forge is withheld", 77);
        try (InstalledReviewReader reader =
                reader(
                        address -> {
                            throw refusal;
                        })) {
            assertThatThrownBy(
                            () ->
                                    java.util.Objects.requireNonNull(CALLS.get(method))
                                            .accept(reader))
                    .isSameAs(refusal);
        }
        assertThat(called()).as("no token call reached the stand-in").doesNotExist();
    }

    @Test
    void everyPublicTokenEntryPointHasARefusalCaseIncludingInheritedMethods()
            throws NoSuchMethodException {
        final Set<Method> tokenless =
                Set.of(
                        InstalledReviewReader.class.getMethod("signIn", String.class, String.class),
                        InstalledReviewReader.class.getMethod("serves", String.class),
                        InstalledReviewReader.class.getMethod(
                                "offering",
                                String.class,
                                org.fuin.porelo.wire.adapter.AdapterDirectory.class,
                                java.time.Duration.class));
        assertThat(
                        Arrays.stream(InstalledReviewReader.class.getMethods())
                                .filter(method -> method.getDeclaringClass() != Object.class)
                                .filter(method -> !tokenless.contains(method))
                                .filter(method -> method.getParameterCount() > 0)
                                .toList())
                .as("every public method that takes a token, by its whole signature")
                .containsExactlyInAnyOrderElementsOf(tokenCalls());
        assertThat(tokenCalls().stream().map(Method::getName))
                .containsExactlyInAnyOrderElementsOf(CALLS.keySet());
    }

    /** The signatures each refusal case calls: an overload or a changed signature is not one. */
    private static List<Method> tokenCalls() throws NoSuchMethodException {
        final Class<InstalledReviewReader> reader = InstalledReviewReader.class;
        final Class<String> text = String.class;
        return List.of(
                reader.getMethod("account", ForgeAccess.class),
                reader.getMethod("open", ForgeAccess.class, text, text, text, text, text),
                reader.getMethod("approve", ForgeAccess.class, text, text),
                reader.getMethod("merge", ForgeAccess.class, text, text),
                reader.getMethod("pullRequest", ForgeAccess.class, text),
                reader.getMethod("pullRequestOf", ForgeAccess.class, text, text, text),
                reader.getMethod("comments", ForgeAccess.class, text, text),
                reader.getMethod("post", ForgeAccess.class, text, byte[].class, boolean.class),
                reader.getMethod("resolve", ForgeAccess.class, text, text),
                reader.getMethod(
                        "pullRequests",
                        ForgeAccess.class,
                        text,
                        ReviewFacts.State.class,
                        text,
                        text),
                reader.getMethod("close", ForgeAccess.class, text, text),
                reader.getMethod("fork", ForgeAccess.class, text));
    }

    @ParameterizedTest
    @ValueSource(strings = {"open", "fork", "pullRequests", "pullRequestOf"})
    void anOmittedApiStillHoldsTheUpstreamOrRefusesItUnsent(final String method)
            throws IOException {
        final LendingRefused refusal = new LendingRefused("the upstream is withheld", 77);
        try (InstalledReviewReader reader =
                reader(
                        address -> {
                            if (address.equals(REPOSITORY)) throw refusal;
                            assertThat(address).isEmpty();
                            return () -> {};
                        })) {
            final ForgeAccess access = new ForgeAccess("", "marker");
            final org.assertj.core.api.AbstractThrowableAssert<?, ? extends Throwable> thrown =
                    assertThatThrownBy(
                            () -> {
                                switch (method) {
                                    case "open" ->
                                            reader.open(
                                                    access, REPOSITORY, "branch", null, null, null);
                                    case "fork" -> reader.fork(access, REPOSITORY);
                                    case "pullRequests" ->
                                            reader.pullRequests(
                                                    access,
                                                    REPOSITORY,
                                                    ReviewFacts.State.OPEN,
                                                    null,
                                                    null);
                                    case "pullRequestOf" ->
                                            reader.pullRequestOf(
                                                    access, REPOSITORY, "branch", null);
                                    default -> throw new AssertionError(method);
                                }
                            });
            if (method.equals("pullRequestOf")) {
                // An upstream on no instance's host is refused before any hold.
                thrown.isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("the upstream lies on another host");
            } else {
                thrown.isSameAs(refusal);
            }
        }
        assertThat(called()).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"approve", "merge", "pullRequest", "comments", "post", "resolve", "close"})
    void aPullRequestIsHeldAndASecondRefusalReleasesTheInstance(final String method)
            throws IOException {
        final java.util.ArrayList<String> released = new java.util.ArrayList<>();
        final LendingRefused refusal = new LendingRefused("the pull request is withheld", 75);
        try (InstalledReviewReader reader =
                reader(
                        address -> {
                            if (address.equals(URL)) throw refusal;
                            assertThat(address).isEqualTo(API);
                            return () -> released.add(address);
                        })) {
            assertThatThrownBy(
                            () ->
                                    java.util.Objects.requireNonNull(CALLS.get(method))
                                            .accept(reader))
                    .isSameAs(refusal);
        }
        assertThat(released).containsExactly(API);
        assertThat(called()).doesNotExist();
    }

    @Test
    void theLoanOutlivesTheCallAndIsReleasedOnSuccessAndAdapterRefusal() throws IOException {
        try (InstalledReviewReader reader =
                reader(
                        address -> {
                            assertThat(address).isEqualTo(API);
                            final Path held = directory.resolve("held");
                            try {
                                Files.createFile(held);
                            } catch (IOException ex) {
                                throw new UncheckedIOException(ex);
                            }
                            return () -> {
                                try {
                                    Files.delete(held);
                                } catch (IOException ex) {
                                    throw new UncheckedIOException(ex);
                                }
                            };
                        })) {
            assertThat(reader.account(ACCESS).login()).isEqualTo("person");
            assertThat(directory.resolve("held")).doesNotExist();
            assertThatThrownBy(() -> reader.account(new ForgeAccess(API, "refused")))
                    .isInstanceOf(ForgeReviewRefused.class);
            assertThat(directory.resolve("held")).doesNotExist();
        }
        assertThat(Files.readAllLines(called())).containsExactly("Account held", "Account held");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "https://forge.example/"})
    void publicAndHttpsApisStillAskLending(final String api) throws IOException {
        final java.util.ArrayList<String> asked = new java.util.ArrayList<>();
        try (InstalledReviewReader reader =
                reader(
                        address -> {
                            asked.add(address);
                            return () -> {};
                        })) {
            assertThat(reader.account(new ForgeAccess(api, "marker")).login()).isEqualTo("person");
        }
        assertThat(asked).containsExactly(api);
        assertThat(Files.readAllLines(called())).hasSize(1);
    }

    private InstalledReviewReader reader(final Lending lending) throws IOException {
        return new InstalledReviewReader(
                "fake", Catalogs.of(java(), "fake"), directory.resolve("r.sock"), lending);
    }

    private Path java() throws IOException {
        final Path executable = directory.resolve("adapter");
        Files.writeString(
                executable,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + StandIn.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(
                executable, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return executable;
    }

    private Path called() {
        return directory.resolve("called");
    }

    /** Records method names alone, never the token, for every token-bearing review call. */
    public static final class StandIn {
        private static AdapterDescription description() {
            return AdapterDescription.of(
                    "fake",
                    List.of(),
                    AdapterDescription.Service.of(
                            ForgeContracts.REVIEW,
                            List.of("token"),
                            "read",
                            "open",
                            "approve",
                            "merge",
                            "thread-open",
                            "comment",
                            "thread-resolve",
                            "list",
                            "close",
                            "fork",
                            "account"));
        }

        /**
         * Serves the recording stand-in.
         *
         * @param arguments The adapter arguments; the socket comes last.
         */
        public static void main(final String[] arguments) {
            if (arguments[arguments.length - 1].equals("describe")) {
                System.out.println(Json.write(description().asMap()));
                return;
            }
            final Path socket = Path.of(arguments[arguments.length - 1]);
            try (VarlinkServer server = new VarlinkServer(socket, AdapterProtocol.INTERFACE)) {
                server.method(
                        "Describe",
                        Allowed.OWNER,
                        (caller, parameters, replies) -> replies.last(description().asMap()));
                server.serving(ReviewProtocol.INTERFACE, "interface " + ReviewProtocol.INTERFACE);
                for (String method :
                        List.of(
                                "Account",
                                "OpenPullRequest",
                                "Approve",
                                "Merge",
                                "PullRequest",
                                "PullRequestOf",
                                "Comments",
                                "Post",
                                "Resolve",
                                "PullRequests",
                                "Close",
                                "Fork")) {
                    server.method(
                            ReviewProtocol.INTERFACE,
                            method,
                            Allowed.OWNER,
                            (caller, parameters, replies) -> {
                                final boolean held = Files.exists(socket.resolveSibling("held"));
                                try {
                                    Files.writeString(
                                            socket.resolveSibling("called"),
                                            method + (held ? " held" : "") + "\n",
                                            StandardOpenOption.CREATE,
                                            StandardOpenOption.APPEND);
                                } catch (IOException ex) {
                                    throw new UncheckedIOException(ex);
                                }
                                if ("refused".equals(parameters.get("token")))
                                    throw new org.fuin.porelo.wire.varlink.VarlinkException(
                                            ReviewProtocol.INTERFACE + ".CredentialRefused",
                                            Map.of());
                                else replies.last(Map.of("id", "1", "login", "person"));
                            });
                }
                System.out.println("ready " + socket);
                System.out.flush();
                server.run();
            }
        }
    }
}
