package org.fuin.porelo.build.api;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/**
 * A forge adapter the tests start that writes its answers by hand, so it can answer what no reader
 * built on the typed server could: a deploy key without its key, a reach with a need missing, a
 * permission that holds the lent token, a failure that holds it too.
 *
 * <p>It describes itself as the adapter {@code raw} serving the directory, the administration, the
 * review and the build. Its answers are a JSON file, named by the environment variable {@link
 * #ANSWERS}: each call's path maps to a list of answers, one per call of it and the last one
 * repeated. An answer is an object ({@code parameters} and, for a refusal, {@code error}), or a
 * string written as it stands; a call not named is answered with {@code not-json}.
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
                            "revision",
                            "reachable"),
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
                            ForgeContracts.BUILD, List.of("token"), "read-status"));

    private RawForgeAdapter() {}

    /**
     * Writes an executable that starts the adapter with the answers it is given.
     *
     * @param folder A folder of the test's.
     * @param answers The answers: a call's path, and what it is answered.
     * @return The executable.
     * @throws IOException When it cannot be written.
     */
    public static Path install(final Path folder, final Map<String, List<Object>> answers)
            throws IOException {
        final Path file =
                Files.writeString(folder.resolve("raw-answers.json"), Json.write(answers));
        return Launcher.write(
                folder.resolve("adapter-raw"),
                Map.of(ANSWERS, file.toString()),
                RawForgeAdapter.class);
    }

    /**
     * Serves until the process is ended.
     *
     * @param arguments {@code --limits <line> serve <socket>}: the socket comes last.
     * @throws IOException When the socket cannot be served.
     */
    public static void main(final String[] arguments) throws IOException {
        final Map<?, ?> answers =
                (Map<?, ?>) Json.parseExact(Files.readString(Path.of(System.getenv(ANSWERS))));
        final Map<String, Integer> calls = new ConcurrentHashMap<>();
        ScriptedAdapter.run(
                arguments,
                DESCRIBE,
                server ->
                        server.otherwise(
                                (received, answering) -> {
                                    final String call = received.target();
                                    if (answers.get(call) instanceof List<?> given
                                            && !given.isEmpty()) {
                                        final int at = calls.merge(call, 1, Integer::sum) - 1;
                                        ScriptedAdapter.written(
                                                answering,
                                                given.get(Math.min(at, given.size() - 1)));
                                    } else {
                                        ScriptedAdapter.raw(answering, "not-json");
                                    }
                                }));
    }
}
