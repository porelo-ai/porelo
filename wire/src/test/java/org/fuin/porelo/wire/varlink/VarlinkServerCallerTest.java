package org.fuin.porelo.wire.varlink;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Who a server answers: each call only to a caller its source established, and of a kind the method
 * allows. Over a real unix socket, since what a refused caller sees is the wire's: the connection
 * ends and not one byte comes back.
 */
@Timeout(20)
class VarlinkServerCallerTest {

    private static final String INTERFACE = "org.example.Callers";

    private static final Caller.Owner OWNER = new Caller.Owner("someone");

    private static final Caller.Task TASK = new Caller.Task("uc", "porelo-uc-lead");

    @TempDir Path dir;

    /** What each method called on the server saw run. */
    private final List<String> ran = new CopyOnWriteArrayList<>();

    /** A source that is asked once, for the connection, and answers what it is given. */
    private static CallerSource bound(final Caller caller) {
        return (channel, call) -> caller;
    }

    /** A source asked for every call. */
    private static CallerSource perCall(final CallerSource answer) {
        return new CallerSource() {
            @Override
            public Caller of(final SocketChannel channel, final @Nullable Map<String, Object> call)
                    throws IOException {
                return answer.of(channel, call);
            }

            @Override
            public boolean readsTheCall() {
                return true;
            }
        };
    }

    static Stream<Arguments> refusingSources() {
        final CallerSource unknown = bound(new Caller.Unknown("not established"));
        final CallerSource failing =
                (channel, call) -> {
                    throw new IOException("the credentials cannot be read");
                };
        final CallerSource breaking =
                (channel, call) -> {
                    throw new IllegalStateException("the source broke");
                };
        final List<Arguments> all = new ArrayList<>();
        for (final String method :
                List.of(
                        INTERFACE + ".Read",
                        INTERFACE + ".Missing",
                        "org.varlink.service.GetInfo")) {
            all.add(Arguments.of("unknown", unknown, method));
            all.add(Arguments.of("throwing", failing, method));
            all.add(Arguments.of("breaking", breaking, method));
            all.add(Arguments.of("unknown per call", perCall(unknown), method));
            all.add(Arguments.of("throwing per call", perCall(failing), method));
        }
        return all.stream();
    }

    @ParameterizedTest(name = "{0} source, {2}")
    @MethodSource("refusingSources")
    void aCallerNotEstablishedGetsNotOneByteForAnyMethod(
            final String kind, final CallerSource source, final String method) throws Exception {
        try (VarlinkServer server = served(source)) {
            assertThat(bytesAnswered(server.socketPath(), method))
                    .as("the %s source closes the connection without an answer", kind)
                    .isZero();
        }
        assertThat(ran).as("no method ran").isEmpty();
    }

    @Test
    void theOwnerReachesAMethodRegisteredWithoutAllowedAndTheServiceItself() throws Exception {
        try (VarlinkServer server = served(bound(OWNER))) {
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                assertThat(client.call(INTERFACE + ".Read", Map.of())).containsEntry("by", "Read");
                assertThat(client.call(INTERFACE + ".Owners", Map.of()))
                        .containsEntry("by", "Owners");
                assertThat(client.call(INTERFACE + ".Either", Map.of()))
                        .containsEntry("by", "Either");
                assertThat(client.call("org.varlink.service.GetInfo", Map.of()))
                        .containsKey("interfaces");
            }
        }
        assertThat(ran).containsExactly("Read", "Owners", "Either");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ownersOnly")
    void aTaskCallingAMethodOnlyTheOwnerMayCallGetsNotOneByte(final String method)
            throws Exception {
        try (VarlinkServer server = served(bound(TASK))) {
            assertThat(bytesAnswered(server.socketPath(), method))
                    .as("a task is refused at %s as a foreign peer is", method)
                    .isZero();
        }
        assertThat(ran).as("the method did not run").isEmpty();
    }

    static Stream<String> ownersOnly() {
        return Stream.of(
                INTERFACE + ".Read",
                INTERFACE + ".Owners",
                INTERFACE + ".Watched",
                INTERFACE + ".WatchedOwners",
                FURTHER + ".Further",
                FURTHER + ".WatchedFurther");
    }

    @Test
    void theOwnerCallingAMethodOnlyATaskMayCallGetsNotOneByte() throws Exception {
        try (VarlinkServer server = served(bound(OWNER))) {
            assertThat(bytesAnswered(server.socketPath(), INTERFACE + ".Tasks")).isZero();
        }
        assertThat(ran).isEmpty();
    }

    @Test
    void aTaskReachesWhatATaskIsAllowedAndTheService() throws Exception {
        try (VarlinkServer server = served(bound(TASK))) {
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                assertThat(client.call(INTERFACE + ".Tasks", Map.of()))
                        .containsEntry("by", "Tasks");
                assertThat(client.call(INTERFACE + ".Either", Map.of()))
                        .containsEntry("by", "Either");
                assertThat(client.call("org.varlink.service.GetInfo", Map.of()))
                        .containsKey("interfaces");
            }
        }
        assertThat(ran).containsExactly("Tasks", "Either");
    }

    @Test
    void aTaskCallingANameNobodyRegisteredGetsNotOneByteAsAtAnOwnersMethod() throws Exception {
        // Answered MethodNotFound here and a silent close there, a task could tell which names
        // only the owner may call.
        try (VarlinkServer server = served(bound(TASK))) {
            assertThat(bytesAnswered(server.socketPath(), INTERFACE + ".Missing"))
                    .as("an unregistered name is refused to a task as an owner's method is")
                    .isZero();
        }
    }

    @Test
    void aServerRefusingAsNotFoundAnswersATaskTheSameForAMissingNameAndAnOwnersMethod()
            throws Exception {
        try (VarlinkServer server = served(bound(TASK)).refusingAsNotFound();
                VarlinkClient client = new VarlinkClient(server.socketPath())) {
            for (final String method : List.of(INTERFACE + ".Missing", INTERFACE + ".Owners")) {
                assertThatThrownBy(() -> client.call(method, Map.of()))
                        .as(method)
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                ex -> {
                                    assertThat(ex.getErrorName())
                                            .isEqualTo("org.varlink.service.MethodNotFound");
                                    assertThat(ex.getParameters())
                                            .isEqualTo(Map.of("method", method));
                                });
            }
            assertThat(client.call(INTERFACE + ".Tasks", Map.of()))
                    .as("the connection is kept, and what a task may call is answered")
                    .containsEntry("by", "Tasks");
        }
        assertThat(ran).as("the owner's method never ran").containsExactly("Tasks");
    }

    @Test
    void theOwnerCallingANameNobodyRegisteredIsToldItIsNotFound() throws Exception {
        try (VarlinkServer server = served(bound(OWNER));
                VarlinkClient client = new VarlinkClient(server.socketPath())) {
            assertThatThrownBy(() -> client.call(INTERFACE + ".Missing", Map.of()))
                    .isInstanceOfSatisfying(
                            VarlinkException.class,
                            ex ->
                                    assertThat(ex.getErrorName())
                                            .isEqualTo("org.varlink.service.MethodNotFound"));
        }
    }

    @Test
    void aSourceBoundToTheConnectionIsAskedOnceBeforeAnyCallIsRead() throws Exception {
        final AtomicInteger asked = new AtomicInteger();
        final List<@Nullable Map<String, Object>> given = new CopyOnWriteArrayList<>();
        final CallerSource counting =
                (channel, call) -> {
                    asked.incrementAndGet();
                    given.add(call);
                    return OWNER;
                };
        try (VarlinkServer server = served(counting);
                VarlinkClient client = new VarlinkClient(server.socketPath())) {
            client.call(INTERFACE + ".Read", Map.of());
            client.call(INTERFACE + ".Read", Map.of());
        }
        assertThat(asked).hasValue(1);
        assertThat(given).containsExactly((Map<String, Object>) null);
    }

    @Test
    void aSourceThatReadsTheCallIsAskedForEachAndRefusesTheOneItCannotEstablish() throws Exception {
        final List<Object> methods = new CopyOnWriteArrayList<>();
        final CallerSource byCall =
                perCall(
                        (channel, call) -> {
                            final Object method = call == null ? "none" : call.get("method");
                            methods.add(method);
                            return (INTERFACE + ".Read").equals(method)
                                    ? OWNER
                                    : new Caller.Unknown("not this call");
                        });
        try (VarlinkServer server = served(byCall)) {
            try (SocketChannel channel = connected(server.socketPath())) {
                send(channel, INTERFACE + ".Read");
                assertThat(readOne(channel)).contains("\"by\":\"Read\"");
                send(channel, INTERFACE + ".Either");
                assertThat(bytesUntilEnd(channel))
                        .as("the call whose caller is unknown is answered with nothing")
                        .isZero();
            }
        }
        assertThat(methods).containsExactly(INTERFACE + ".Read", INTERFACE + ".Either");
        assertThat(ran).containsExactly("Read");
    }

    @Test
    void aServerRequiringAllowedRefusesEveryRegistrationWithoutOne() {
        try (VarlinkServer server =
                new VarlinkServer(dir.resolve("r.sock"), INTERFACE, bound(OWNER))
                        .serving(FURTHER, "interface " + FURTHER + "\n")
                        .requiringAllowed()) {
            final VarlinkServer.Method method = (parameters, replies) -> replies.last(Map.of());
            assertThatThrownBy(() -> server.method("A", method))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> server.method(FURTHER, "A", method))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> server.methodEndingWithItsCaller("A", method))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> server.methodEndingWithItsCaller(FURTHER, "A", method))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(server.methodNames()).noneMatch(name -> name.endsWith(".A"));

            server.method("B", Allowed.OWNER, method)
                    .method(FURTHER, "B", Allowed.TASK, method)
                    .methodEndingWithItsCaller("C", Allowed.OWNER_OR_TASK, method)
                    .methodEndingWithItsCaller(FURTHER, "C", Allowed.OWNER, method);
            assertThat(server.methodNames())
                    .contains(INTERFACE + ".B", FURTHER + ".B", INTERFACE + ".C", FURTHER + ".C");
        }
    }

    @Test
    void eachRegistrationSaysWhichCallersItAnswers() {
        try (VarlinkServer server =
                new VarlinkServer(dir.resolve("a.sock"), INTERFACE, bound(OWNER))
                        .serving(FURTHER, "interface " + FURTHER + "\n")) {
            final VarlinkServer.Method method = (parameters, replies) -> replies.last(Map.of());
            server.method("Plain", method)
                    .method("Tasks", Allowed.TASK, method)
                    .methodEndingWithItsCaller("Either", Allowed.OWNER_OR_TASK, method)
                    .method(FURTHER, "Owners", Allowed.OWNER, method);

            assertThat(server.allowedOf(INTERFACE + ".Plain")).contains(Allowed.OWNER);
            assertThat(server.allowedOf(INTERFACE + ".Tasks")).contains(Allowed.TASK);
            assertThat(server.allowedOf(INTERFACE + ".Either")).contains(Allowed.OWNER_OR_TASK);
            assertThat(server.allowedOf(FURTHER + ".Owners")).contains(Allowed.OWNER);
            assertThat(server.allowedOf("org.varlink.service.GetInfo"))
                    .contains(Allowed.OWNER_OR_TASK);
            assertThat(server.allowedOf(INTERFACE + ".Missing")).isEmpty();
        }
    }

    @Test
    void aNameIsRegisteredOnceAndTheFirstRegistrationStays() {
        try (VarlinkServer server =
                new VarlinkServer(dir.resolve("d.sock"), INTERFACE, bound(OWNER))
                        .serving(FURTHER, "interface " + FURTHER + "\n")) {
            final VarlinkServer.Method method = (parameters, replies) -> replies.last(Map.of());
            server.method("Once", Allowed.OWNER, method)
                    .method(FURTHER, "Once", Allowed.OWNER, method);

            assertThatThrownBy(() -> server.method("Once", Allowed.OWNER_OR_TASK, method))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(INTERFACE + ".Once");
            assertThatThrownBy(() -> server.methodEndingWithItsCaller("Once", method))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(
                            () -> server.method(INTERFACE, "Once", Allowed.OWNER_OR_TASK, method))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> server.methodEndingWithItsCaller(FURTHER, "Once", method))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(FURTHER + ".Once");
            assertThat(server.allowedOf(INTERFACE + ".Once")).contains(Allowed.OWNER);
        }
    }

    @Test
    void everyFormTakingItsCallerIsHandedTheCallerItsSourceEstablishedForThatCall()
            throws Exception {
        // Asked for each call, the source names a task after what the call carries: a method
        // handed a caller kept from another call, or the connection's first, would see another.
        final CallerSource byCall =
                perCall(
                        (channel, call) ->
                                call != null && call.get("parameters") instanceof Map<?, ?> given
                                        ? new Caller.Task("uc", String.valueOf(given.get("who")))
                                        : new Caller.Unknown("no call"));
        final List<String> seen = new CopyOnWriteArrayList<>();
        final VarlinkServer.CallerMethod telling =
                (caller, parameters, replies) -> {
                    seen.add(caller + " " + parameters.get("who"));
                    replies.last(Map.of());
                };
        try (VarlinkServer server =
                new VarlinkServer(dir.resolve("t.sock"), INTERFACE, byCall)
                        .serving(FURTHER, "interface " + FURTHER + "\n")
                        .method("Plain", Allowed.TASK, telling)
                        .method(FURTHER, "Named", Allowed.TASK, telling)
                        .methodEndingWithItsCaller("Watched", Allowed.TASK, telling)
                        .methodEndingWithItsCaller(
                                FURTHER, "NamedWatched", Allowed.TASK, telling)) {
            Thread.ofPlatform().daemon().start(server);
            final List<String> methods =
                    List.of(
                            INTERFACE + ".Plain",
                            FURTHER + ".Named",
                            INTERFACE + ".Watched",
                            FURTHER + ".NamedWatched");
            final List<String> expected = new ArrayList<>();
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                int each = 0;
                for (final String method : methods) {
                    for (final String who : List.of("first-" + each, "second-" + each)) {
                        client.call(method, Map.of("who", who));
                        expected.add(new Caller.Task("uc", who) + " " + who);
                    }
                    each++;
                }
            }
            assertThat(seen).containsExactlyElementsOf(expected);
        }
    }

    @Test
    void eachRegistrationSaysWhetherItIsHandedItsCaller() {
        try (VarlinkServer server =
                new VarlinkServer(dir.resolve("f.sock"), INTERFACE, bound(OWNER))
                        .serving(FURTHER, "interface " + FURTHER + "\n")) {
            final VarlinkServer.Method plain = (parameters, replies) -> replies.last(Map.of());
            final VarlinkServer.CallerMethod told =
                    (caller, parameters, replies) -> replies.last(Map.of());
            server.method("Two", plain)
                    .method("TwoAllowed", Allowed.OWNER, plain)
                    .methodEndingWithItsCaller(FURTHER, "TwoWatched", Allowed.OWNER, plain)
                    .method("Told", Allowed.OWNER, told)
                    .method(FURTHER, "ToldNamed", Allowed.OWNER, told)
                    .methodEndingWithItsCaller("ToldWatched", Allowed.OWNER, told)
                    .methodEndingWithItsCaller(FURTHER, "ToldNamedWatched", Allowed.OWNER, told);

            for (final String name :
                    List.of(
                            INTERFACE + ".Two",
                            INTERFACE + ".TwoAllowed",
                            FURTHER + ".TwoWatched")) {
                assertThat(server.takesItsCaller(name)).as(name).contains(false);
            }
            for (final String name :
                    List.of(
                            INTERFACE + ".Told",
                            FURTHER + ".ToldNamed",
                            INTERFACE + ".ToldWatched",
                            FURTHER + ".ToldNamedWatched",
                            "org.varlink.service.GetInfo",
                            "org.varlink.service.GetInterfaceDescription")) {
                assertThat(server.takesItsCaller(name)).as(name).contains(true);
            }
            assertThat(server.takesItsCaller(INTERFACE + ".Missing")).isEmpty();
        }
    }

    @Test
    void aServerRequiringItsCallerRefusesEveryRegistrationNotHandedIt() {
        try (VarlinkServer server =
                new VarlinkServer(dir.resolve("q.sock"), INTERFACE, bound(OWNER))
                        .serving(FURTHER, "interface " + FURTHER + "\n")
                        .requiringItsCaller()) {
            final VarlinkServer.Method plain = (parameters, replies) -> replies.last(Map.of());
            final VarlinkServer.CallerMethod told =
                    (caller, parameters, replies) -> replies.last(Map.of());
            assertThatThrownBy(() -> server.method("A", plain))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("not handed its caller");
            assertThatThrownBy(() -> server.method("A", Allowed.OWNER, plain))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> server.method(FURTHER, "A", plain))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> server.method(FURTHER, "A", Allowed.OWNER, plain))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> server.methodEndingWithItsCaller("A", plain))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> server.methodEndingWithItsCaller("A", Allowed.OWNER, plain))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> server.methodEndingWithItsCaller(FURTHER, "A", plain))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(
                            () ->
                                    server.methodEndingWithItsCaller(
                                            FURTHER, "A", Allowed.OWNER, plain))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(server.methodNames()).noneMatch(name -> name.endsWith(".A"));

            server.method("B", Allowed.OWNER, told)
                    .method(FURTHER, "B", Allowed.TASK, told)
                    .methodEndingWithItsCaller("C", Allowed.OWNER_OR_TASK, told)
                    .methodEndingWithItsCaller(FURTHER, "C", Allowed.OWNER, told);
            assertThat(server.methodNames())
                    .contains(INTERFACE + ".B", FURTHER + ".B", INTERFACE + ".C", FURTHER + ".C");
        }
    }

    @Test
    void allowedNamesNoUnknownCaller() {
        for (final Allowed allowed : Allowed.values()) {
            assertThat(allowed.admits(new Caller.Unknown("any"))).as("%s", allowed).isFalse();
        }
        assertThat(Allowed.OWNER.admits(TASK)).isFalse();
        assertThat(Allowed.TASK.admits(OWNER)).isFalse();
        assertThat(Allowed.OWNER_OR_TASK.admits(OWNER)).isTrue();
        assertThat(Allowed.OWNER_OR_TASK.admits(TASK)).isTrue();
    }

    private static final String FURTHER = "org.example.Further";

    /** A running server with one method of each registration form, each telling who answered. */
    private VarlinkServer served(final CallerSource source) {
        final VarlinkServer server =
                new VarlinkServer(dir.resolve("c.sock"), INTERFACE, source)
                        .serving(FURTHER, "interface " + FURTHER + "\n");
        server.method("Read", answering("Read"))
                .method("Owners", Allowed.OWNER, answering("Owners"))
                .method("Tasks", Allowed.TASK, answering("Tasks"))
                .method("Either", Allowed.OWNER_OR_TASK, answering("Either"))
                .methodEndingWithItsCaller("Watched", answering("Watched"))
                .methodEndingWithItsCaller(
                        "WatchedOwners", Allowed.OWNER, answering("WatchedOwners"))
                .method(FURTHER, "Further", Allowed.OWNER, answering("Further"))
                .methodEndingWithItsCaller(
                        FURTHER, "WatchedFurther", Allowed.OWNER, answering("WatchedFurther"));
        Thread.ofPlatform().daemon().start(server);
        return server;
    }

    private VarlinkServer.Method answering(final String name) {
        return (parameters, replies) -> {
            ran.add(name);
            replies.last(Map.of("by", name));
        };
    }

    private static SocketChannel connected(final Path socket) throws IOException {
        return SocketChannel.open(UnixDomainSocketAddress.of(socket));
    }

    private static void send(final SocketChannel channel, final String method) throws IOException {
        final byte[] json =
                ("{\"method\":\"" + method + "\",\"parameters\":{}}")
                        .getBytes(StandardCharsets.UTF_8);
        final ByteBuffer buffer = ByteBuffer.allocate(json.length + 1).put(json).put((byte) 0);
        buffer.flip();
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
    }

    /** Reads one answer, up to its NUL. */
    private static String readOne(final SocketChannel channel) throws IOException {
        final java.io.ByteArrayOutputStream read = new java.io.ByteArrayOutputStream();
        final ByteBuffer one = ByteBuffer.allocate(1);
        while (true) {
            one.clear();
            if (channel.read(one) < 0) {
                throw new IOException("ended before an answer: " + read);
            }
            if (one.get(0) == 0) {
                return read.toString(StandardCharsets.UTF_8);
            }
            read.write(one.get(0));
        }
    }

    /** Sends one call on a new connection and counts the bytes that come back until it ends. */
    private static int bytesAnswered(final Path socket, final String method) throws IOException {
        try (SocketChannel channel = connected(socket)) {
            try {
                send(channel, method);
            } catch (IOException closedFirst) {
                // The server may close before the call is written: nothing was answered either.
            }
            try {
                // Said all it will say: a server that answers ends the connection after it.
                channel.shutdownOutput();
            } catch (IOException closedFirst) {
                // Ended by the server already.
            }
            return bytesUntilEnd(channel);
        }
    }

    /** Counts what comes until the server ends the connection; a reset ends it too. */
    private static int bytesUntilEnd(final SocketChannel channel) {
        final ByteBuffer buffer = ByteBuffer.allocate(4096);
        int total = 0;
        try {
            int read;
            while ((read = channel.read(buffer)) >= 0) {
                total += read;
                buffer.clear();
            }
        } catch (IOException reset) {
            // A connection closed with the call unread reads as reset: it ended.
        }
        return total;
    }
}
