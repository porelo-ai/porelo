package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Holds where a caller is told apart: a socket's peer is read in a few named places, no daemon or
 * command class reads one to compare its user id and let a call through, the daemon's methods name
 * the callers they answer, and no registration anywhere hands its handler less than its caller.
 *
 * <p>Source scans, over the code with its comments taken out: a comment may name what it explains.
 * Each list of known files only shrinks: a file not named fails, and a named one that no longer
 * holds what it is named for fails too. No daemon registration names no callers at all.
 */
class CallerScanTest {

    private static final String MAIN = "/src/main/java/";

    /** What reads a peer's credentials: the kernel's option, or the native call behind it. */
    private static final Pattern PEER_CREDENTIALS =
            Pattern.compile("\\bSO_PEERCRED\\b|\\bgetsockopt\\b");

    /**
     * What gets a caller's account to compare with: a peer's credentials, a peer read by the core's
     * reader, or its answer whether the peer is this account.
     */
    private static final Pattern CALLER_ACCOUNT =
            Pattern.compile(
                    "\\bSO_PEERCRED\\b|\\bgetsockopt\\b|\\bUnixDomainPrincipal\\b"
                            + "|\\bSocketPeer\\s*\\.\\s*read\\s*\\(|\\bsameUser\\s*\\(");

    /** The one package whose every class may read a peer: the server that tells callers apart. */
    private static final String VARLINK = "wire" + MAIN + "org/fuin/porelo/wire/varlink/";

    /** Every peer reader outside that package, each with what it does. */
    private static final Map<String, String> PEER_READERS =
            Map.of(
                    "core" + MAIN + "org/fuin/porelo/core/process/SocketPeer.java",
                    "the reader every server is handed: same account or not, by the kernel's word",
                    "host" + MAIN + "org/fuin/porelo/host/ForgeGate.java",
                    "the host's gate names the task's login from the connecting account",
                    "host" + MAIN + "org/fuin/porelo/host/HostSocketActivation.java",
                    "the host's socket-activated service reads its caller's numeric uid");

    /** Every daemon or command class that gets an account to compare with, with why it may. */
    private static final Map<String, String> ACCOUNT_READERS =
            Map.of(
                    "apps/app-base" + MAIN + "org/fuin/porelo/app/base/HostVaultConnection.java",
                    "a client that checks the vault's server is this account; it admits no call",
                    "daemon" + MAIN + "org/fuin/porelo/daemon/McpTaskSockets.java",
                    "a task's socket's caller source: a peer of another account is no caller");

    private static final String DAEMON = "daemon" + MAIN + "org/fuin/porelo/daemon/";

    private static final Pattern REGISTRATION =
            Pattern.compile(
                    "(\\w+)\\s*\\.\\s*(?:method|methodEndingWithItsCaller)\\s*\\("
                            + "|(TypedMethods)\\s*\\.\\s*(?:register|registerDeferring|registerEndingWithItsCaller)\\s*\\(");

    /**
     * The daemon's typed registration, which hands each typed method's callers on to the server.
     */
    private static final String TYPED = "TypedMethods.java";

    /**
     * The callers a registration names: the whole argument just before its handler, the second of
     * {@code method(name, allowed, handler)} and the third of {@code method(iface, name, allowed,
     * handler)}. An {@code Allowed} anywhere else, in the handler say, names nobody.
     */
    private static final Pattern NAMED_CALLERS =
            Pattern.compile(
                    "\\s*(?:org\\.fuin\\.porelo\\.wire\\.varlink\\.)?Allowed\\s*\\.\\s*[A-Z_]+\\s*");

    /** A string literal, a text block first. */
    private static final Pattern STRINGS =
            Pattern.compile("(?s)\"\"\".*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"");

    /** A handler of two parameters, a form that is not handed its caller. */
    private static final Pattern TWO_PARAMETERS =
            Pattern.compile("^\\s*\\(\\s*\\w+\\s*,\\s*\\w+\\s*\\)\\s*->");

    @Test
    void onlyTheNamedPlacesReadAPeersCredentials() {
        final List<String> found = peerReaders(RepositoryFiles.root());

        assertThat(found)
                .as("the main source files that read a peer's credentials")
                .contains(VARLINK + "VarlinkServer.java")
                .allMatch(file -> file.startsWith(VARLINK) || PEER_READERS.containsKey(file));
        assertThat(found).as("every file named still reads one").containsAll(PEER_READERS.keySet());
    }

    @Test
    void noDaemonOrCommandClassButTheNamedOneGetsAnAccountToCompare() {
        assertThat(accountReaders(RepositoryFiles.root()))
                .as("daemon and command files that get a caller's account to compare with")
                .containsExactlyInAnyOrderElementsOf(ACCOUNT_READERS.keySet());
    }

    @Test
    void noDaemonRegistrationNamesNoCallers() {
        final Path root = RepositoryFiles.root();

        assertThat(registrations(root, false))
                .as("the scan sees the daemon's registrations, Release's among them")
                .containsKey("MessagingMethods.java");
        assertThat(registrations(root, true))
                .as("the daemon's registrations that name no callers, by file")
                .isEmpty();
    }

    @Test
    void noRegistrationInTheRepositoryHandsItsHandlerLessThanItsCaller() {
        final Path root = RepositoryFiles.root();

        assertThat(registrations(root, false))
                .as("the scan sees the daemon's registrations")
                .containsKey("TaskStartMethods.java");
        assertThat(withoutCaller(root))
                .as("files, main or test, that register a handler of two parameters")
                .isEmpty();
    }

    @Test
    void aPlantedTwoParameterHandlerIsFoundInMainAndTestCodeOfAnyModule(@TempDir final Path root) {
        plant(
                root,
                DAEMON + "PlantedMethods.java",
                "class PlantedMethods { static void register(Server server) {"
                        + " server.method(\"Told\", Allowed.OWNER, (caller, parameters, replies) ->"
                        + " replies.last()); server.method(\"Plain\", Allowed.OWNER,"
                        + " (parameters, replies) -> replies.last()); } }\n");
        plant(
                root,
                "builds/api" + MAIN + "org/fuin/porelo/build/api/PlantedServer.java",
                "class PlantedServer { void register(VarlinkServer server) {"
                        + " server.methodEndingWithItsCaller(\"Build1\", \"Head\","
                        + " Allowed.OWNER, (p, r) -> r.last(java.util.Map.of())); } }\n");
        plant(
                root,
                "wire/src/test/java/org/fuin/porelo/wire/varlink/PlantedTest.java",
                "class PlantedTest { void serve(VarlinkServer server) {"
                        + " server.method(\"Read\", Allowed.OWNER, (parameters, replies) -> {}); }"
                        + " }\n");
        plant(
                root,
                "apps/app-task" + MAIN + "org/fuin/porelo/app/task/Elsewhere.java",
                "class Elsewhere { void told(VarlinkServer server) { server.method(\"Told\","
                        + " Allowed.OWNER, (caller, parameters, replies) -> {}); } }\n");

        assertThat(withoutCaller(root))
                .containsExactly(
                        "builds/api" + MAIN + "org/fuin/porelo/build/api/PlantedServer.java",
                        DAEMON + "PlantedMethods.java",
                        "wire/src/test/java/org/fuin/porelo/wire/varlink/PlantedTest.java");
    }

    @Test
    void aPlantedSecondReaderOfTheKernelsOptionFails(@TempDir final Path root) {
        plant(
                root,
                "apps/app-task" + MAIN + "org/fuin/porelo/app/task/Planted.java",
                "class Planted { Object peer(java.nio.channels.SocketChannel channel) throws"
                        + " Exception { return channel.getOption("
                        + "jdk.net.ExtendedSocketOptions.SO_PEERCRED); } }\n");

        assertThat(peerReaders(root))
                .containsExactly("apps/app-task" + MAIN + "org/fuin/porelo/app/task/Planted.java");
    }

    @Test
    void aPlantedNumericGetsockoptReaderFails(@TempDir final Path root) {
        // Found by the native call's name, as the host's activation reads its caller.
        plant(
                root,
                "daemon" + MAIN + "org/fuin/porelo/daemon/Planted.java",
                "class Planted { int uid(java.lang.foreign.Linker linker) { var call ="
                        + " linker.defaultLookup().find(\"getsockopt\").orElseThrow(); return 1 +"
                        + " 17; } }\n");

        assertThat(peerReaders(root))
                .containsExactly("daemon" + MAIN + "org/fuin/porelo/daemon/Planted.java");
        assertThat(accountReaders(root))
                .containsExactly("daemon" + MAIN + "org/fuin/porelo/daemon/Planted.java");
    }

    @Test
    void aPlantedDaemonClassComparingAPeersUidFails(@TempDir final Path root) {
        plant(
                root,
                "daemon" + MAIN + "org/fuin/porelo/daemon/Planted.java",
                "class Planted { boolean owner(java.nio.channels.SocketChannel channel, long uid)"
                        + " { return org.fuin.porelo.core.process.SocketPeer.read(channel).uid()"
                        + " == uid; } }\n");

        assertThat(accountReaders(root))
                .containsExactly("daemon" + MAIN + "org/fuin/porelo/daemon/Planted.java");
        assertThat(peerReaders(root)).as("it reads no credentials itself").isEmpty();
    }

    @Test
    void aReaderHandedToTheServerIsNoComparisonAndACommentIsNoReader(@TempDir final Path root) {
        plant(
                root,
                "daemon" + MAIN + "org/fuin/porelo/daemon/Handed.java",
                "/** Reads SO_PEERCRED through getsockopt, as said. */ class Handed { Object"
                        + " reader = org.fuin.porelo.core.process.SocketPeer::read; // sameUser()\n"
                        + " String url = \"https://example.org/x\"; }\n");

        assertThat(peerReaders(root)).isEmpty();
        assertThat(accountReaders(root)).isEmpty();
    }

    @Test
    void aPlantedRegistrationThatNamesNoCallersIsCounted(@TempDir final Path root) {
        plant(
                root,
                DAEMON + "PlantedMethods.java",
                "class PlantedMethods { static void register(Server server) {"
                        + " server.method(\"Peek\", (parameters, replies) -> replies.last());"
                        + " server.method(\"Owned\", Allowed.OWNER, (parameters, replies) ->"
                        + " replies.last()); super.method(\"Passed\", method); } }\n");

        assertThat(registrations(root, true)).containsExactly(Map.entry("PlantedMethods.java", 1));
        assertThat(registrations(root, false)).containsExactly(Map.entry("PlantedMethods.java", 2));
    }

    @Test
    void aTypedRegistrationIsScannedAndTheTypedHelperItselfIsNot(@TempDir final Path root) {
        plant(
                root,
                DAEMON + "PlantedMethods.java",
                "class PlantedMethods { static void register(Server server) {"
                        + " TypedMethods.register(server, X.PEEK, open, (c, q, r) -> r.last());"
                        + " TypedMethods.registerDeferring(server, X.OWNED, X::bad, Allowed.OWNER,"
                        + " (c, q, m, r) -> r.last());"
                        + " TypedMethods.registerEndingWithItsCaller(server, X.ENDED, (c, q, r) -> r.last());"
                        + " } }\n");
        plant(
                root,
                DAEMON + "TypedMethods.java",
                "class TypedMethods { static void register(Server server, Allowed allowed) {"
                        + " server.method(\"x\", allowed, (c, p, r) -> r.last()); } }\n");

        assertThat(registrations(root, true)).containsExactly(Map.entry("PlantedMethods.java", 2));
        assertThat(registrations(root, false)).containsExactly(Map.entry("PlantedMethods.java", 3));
    }

    @Test
    void anAllowedThatIsNotTheRegistrationsOwnArgumentNamesNoCallers(@TempDir final Path root) {
        // Named inside the handler, it says nothing about who may call.
        plant(
                root,
                DAEMON + "PlantedMethods.java",
                "class PlantedMethods { static void register(Server server) {"
                        + " server.method(\"X\", (p, r) -> r.last(Allowed.OWNER));"
                        + " server.method(\"Y\", Allowed.OWNER, (p, r) -> r.last()); } }\n");

        assertThat(registrations(root, true)).containsExactly(Map.entry("PlantedMethods.java", 1));
    }

    private static void plant(final Path root, final String file, final String text) {
        try {
            final Path path = root.resolve(file);
            Files.createDirectories(path.getParent());
            Files.writeString(path, text, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** Every main source file of the repository that reads a peer's credentials. */
    private static List<String> peerReaders(final Path root) {
        return matching(root, file -> file.contains(MAIN), PEER_CREDENTIALS);
    }

    /** Every daemon or command main source file that gets a caller's account to compare with. */
    private static List<String> accountReaders(final Path root) {
        return matching(
                root,
                file ->
                        file.startsWith("daemon" + MAIN)
                                || (file.startsWith("apps/") && file.contains(MAIN)),
                CALLER_ACCOUNT);
    }

    private static List<String> matching(
            final Path root,
            final java.util.function.Predicate<String> scanned,
            final Pattern pattern) {
        return javaFiles(root).stream()
                .filter(file -> scanned.test(name(root, file)))
                .filter(file -> pattern.matcher(JavaSource.withoutComments(source(file))).find())
                .map(file -> name(root, file))
                .sorted()
                .toList();
    }

    /**
     * The daemon's registrations counted by file: those that name no callers alone, or every one.
     */
    private static Map<String, Integer> registrations(final Path root, final boolean unnamed) {
        final Map<String, Integer> counts = new TreeMap<>();
        for (final Path file : javaFiles(root)) {
            if (!name(root, file).startsWith("daemon" + MAIN)) {
                continue;
            }
            final String code = JavaSource.withoutComments(source(file));
            final Matcher call = REGISTRATION.matcher(code);
            while (call.find()) {
                // An override, or the typed registration, handing a registration on is no
                // registration of its own: the callers are named where it is called.
                if ("super".equals(call.group(1))
                        || TYPED.equals(file.getFileName().toString()) && call.group(2) == null) {
                    continue;
                }
                final List<String> arguments = arguments(code, call.end());
                if (arguments.size() >= 2
                        && (!unnamed
                                || !NAMED_CALLERS
                                        .matcher(arguments.get(arguments.size() - 2))
                                        .matches())) {
                    counts.merge(file.getFileName().toString(), 1, Integer::sum);
                }
            }
        }
        return counts;
    }

    /**
     * Every source file of the repository, main or test, that registers a two-parameter handler.
     */
    private static List<String> withoutCaller(final Path root) {
        final List<String> found = new ArrayList<>();
        for (final Path file : javaFiles(root)) {
            final String name = name(root, file);
            // A string's text is no registration: a test may hold one as its planted input.
            final String code =
                    STRINGS.matcher(JavaSource.withoutComments(source(file))).replaceAll("\"\"");
            final Matcher call = REGISTRATION.matcher(code);
            while (call.find()) {
                final List<String> arguments = arguments(code, call.end());
                if (TWO_PARAMETERS.matcher(arguments.getLast()).find()) {
                    found.add(name);
                    break;
                }
            }
        }
        found.sort(null);
        return found;
    }

    /** The top-level arguments of a call whose opening parenthesis ends before {@code start}. */
    private static List<String> arguments(final String code, final int start) {
        final List<String> arguments = new ArrayList<>();
        final StringBuilder current = new StringBuilder();
        int depth = 0;
        for (int at = start; at < code.length(); at++) {
            final char c = code.charAt(at);
            if (depth == 0 && c == ')') {
                break;
            }
            if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
            }
            if (depth == 0 && c == ',') {
                arguments.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        arguments.add(current.toString());
        return arguments;
    }

    private static String name(final Path root, final Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private static String source(final Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static List<Path> javaFiles(final Path root) {
        try {
            final List<Path> all = RepositoryFiles.of(root);
            try (Stream<Path> files = all.stream()) {
                return files.filter(file -> file.toString().endsWith(".java"))
                        .collect(Collectors.toList());
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
