package org.fuin.porelo.build.api;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/**
 * A forge adapter the tests start that writes its frames by hand, so it can answer what no reader
 * built on the typed server could: a deploy key without its key, a reach with a need missing, a
 * permission that holds the lent token, a failure that holds it too.
 *
 * <p>It describes itself as the adapter {@code raw} serving the directory, the administration, the
 * review, the build and the issues. Its answers are a JSON file, named by the environment variable
 * {@link #ANSWERS}: each method's name maps to a list of frames, one per call of that method and
 * the last one repeated. A frame is an object ({@code parameters} and, for a refusal, {@code
 * error}), or a string written as it stands; a method not named is answered with {@code not-json}.
 */
public final class RawForgeAdapter {

    /** The adapter's name. */
    public static final String NAME = "raw";

    /** The environment variable that names the file of answers. */
    public static final String ANSWERS = "RAW_FORGE_ANSWERS";

    private static final AdapterDescription DESCRIBE =
            AdapterDescription.of(
                    NAME,
                    List.of(),
                    AdapterDescription.Service.of(
                            ForgeContracts.DIRECTORY,
                            List.of("token"),
                            "profile",
                            "keys",
                            "membership",
                            "reach",
                            "repositories",
                            "installation",
                            "revision"),
                    AdapterDescription.Service.of(
                            ForgeContracts.ADMIN, List.of("token"), "deploy-keys"),
                    AdapterDescription.Service.of(
                            ForgeContracts.REVIEW,
                            List.of("token"),
                            "account",
                            "read",
                            "comment",
                            "thread-open",
                            "thread-resolve"),
                    AdapterDescription.Service.of(
                            ForgeContracts.BUILD, List.of("token"), "read-status"),
                    AdapterDescription.Service.of(
                            ForgeContracts.ISSUES,
                            List.of("token"),
                            "read",
                            "create",
                            "edit",
                            "comment",
                            "board"));

    private RawForgeAdapter() {}

    /**
     * Writes an executable that starts the adapter with the answers it is given.
     *
     * @param folder A folder of the test's.
     * @param answers The answers: a method's name, and its frames.
     * @return The executable.
     * @throws IOException When it cannot be written.
     */
    public static Path install(final Path folder, final Map<String, List<Object>> answers)
            throws IOException {
        final Path file =
                Files.writeString(folder.resolve("raw-answers.json"), Json.write(answers));
        final Path executable = folder.resolve("adapter-raw");
        Files.writeString(
                executable,
                "#!/bin/sh\n"
                        + ANSWERS
                        + "='"
                        + file
                        + "' exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + RawForgeAdapter.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
        return executable;
    }

    /**
     * Serves one connection after another until the process is ended.
     *
     * @param arguments {@code --limits <line> serve <socket>}: the socket comes last.
     * @throws IOException When the socket cannot be served.
     */
    public static void main(final String[] arguments) throws IOException {
        final Path socket = Path.of(arguments[arguments.length - 1]);
        final Map<?, ?> answers =
                (Map<?, ?>) Json.parseExact(Files.readString(Path.of(System.getenv(ANSWERS))));
        final Map<String, Integer> calls = new HashMap<>();
        Files.deleteIfExists(socket);
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(socket));
            System.out.println("ready " + socket);
            System.out.flush();
            while (true) {
                try (SocketChannel connection = server.accept()) {
                    serve(connection, answers, calls);
                } catch (IOException ex) {
                    // The caller went; the next one connects anew.
                }
            }
        }
    }

    private static void serve(
            final SocketChannel connection,
            final Map<?, ?> answers,
            final Map<String, Integer> calls)
            throws IOException {
        while (true) {
            final String frame = frame(connection);
            if (frame == null) {
                return;
            }
            final Map<?, ?> call = (Map<?, ?>) Json.parseExact(frame);
            final String method = String.valueOf(call.get("method"));
            final String answer;
            if (method.endsWith(".Describe")) {
                answer = Json.write(Map.of("parameters", DESCRIBE.asMap()));
            } else if (answers.get(method) instanceof List<?> frames && !frames.isEmpty()) {
                final int at = calls.merge(method, 1, Integer::sum) - 1;
                final Object chosen = frames.get(Math.min(at, frames.size() - 1));
                answer = chosen instanceof String text ? text : Json.write(chosen);
            } else {
                answer = "not-json";
            }
            final ByteBuffer buffer =
                    ByteBuffer.wrap((answer + "\0").getBytes(StandardCharsets.UTF_8));
            while (buffer.hasRemaining()) {
                connection.write(buffer);
            }
        }
    }

    private static String frame(final SocketChannel connection) throws IOException {
        final ByteArrayOutputStream read = new ByteArrayOutputStream();
        final ByteBuffer one = ByteBuffer.allocate(1);
        while (true) {
            one.clear();
            if (connection.read(one) < 0) {
                return null;
            }
            final byte got = one.get(0);
            if (got == 0) {
                return read.toString(StandardCharsets.UTF_8);
            }
            read.write(got);
        }
    }
}
