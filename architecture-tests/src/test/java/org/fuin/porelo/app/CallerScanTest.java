package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Holds where a caller is told apart: a socket's peer is read in a few named places, and no daemon
 * or command class reads one to compare its user id and let a call through. Which callers each
 * daemon call answers is checked on its served routes, in the daemon's own tests.
 *
 * <p>Source scans, over the code with its comments taken out: a comment may name what it explains.
 * Each list of known files only shrinks: a file not named fails, and a named one that no longer
 * holds what it is named for fails too.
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

    /** Every peer reader, each with what it does. */
    private static final Map<String, String> PEER_READERS =
            Map.of(
                    "core-process" + MAIN + "org/fuin/porelo/core/process/SocketPeer.java",
                    "the reader every server is handed: same account or not, by the kernel's word",
                    "host" + MAIN + "org/fuin/porelo/host/ForgeGate.java",
                    "the host's gate names the task's login from the connecting account",
                    "host" + MAIN + "org/fuin/porelo/host/HostSocketActivation.java",
                    "the host's socket-activated service reads its caller's numeric uid");

    /** Every daemon or command class that gets an account to compare with, with why it may. */
    private static final Map<String, String> ACCOUNT_READERS =
            Map.of(
                    "apps/app-account"
                            + MAIN
                            + "org/fuin/porelo/app/account/HostVaultConnection.java",
                    "a client that checks the vault's server is this account; it admits no call",
                    "daemon" + MAIN + "org/fuin/porelo/daemon/McpTaskSockets.java",
                    "a task's socket's caller source: a peer of another account is no caller");

    @Test
    void onlyTheNamedPlacesReadAPeersCredentials() {
        final List<String> found = peerReaders(RepositoryFiles.root());

        assertThat(found)
                .as("the main source files that read a peer's credentials")
                .containsExactlyInAnyOrderElementsOf(PEER_READERS.keySet());
    }

    @Test
    void noDaemonOrCommandClassButTheNamedOneGetsAnAccountToCompare() {
        assertThat(accountReaders(RepositoryFiles.root()))
                .as("daemon and command files that get a caller's account to compare with")
                .containsExactlyInAnyOrderElementsOf(ACCOUNT_READERS.keySet());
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
