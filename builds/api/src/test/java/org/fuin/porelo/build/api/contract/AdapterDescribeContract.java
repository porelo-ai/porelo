package org.fuin.porelo.build.api.contract;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Function;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.ContractFunctions;
import org.fuin.porelo.wire.adapter.DescribeOutput;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;

/**
 * The contract every forge adapter's own test runs against its executable, so that what an adapter
 * describes is what it serves, found before Porelo finds it.
 *
 * <p>{@link #check} starts the executable twice, once in {@code describe} mode and once in {@code
 * serve} mode on a socket under the given directory, and holds the adapter to this:
 *
 * <ul>
 *   <li>the {@code describe} mode prints a describe that is valid against {@link
 *       ForgeContracts#KNOWN} and equal to the one the adapter's test declares;
 *   <li>{@code /Adapter/Describe} on the socket answers the same describe;
 *   <li>every function of a described service that the describe leaves out answers {@code
 *       NotSupported}, naming the function, before any request is made: each call the function
 *       covers is made with a request that names an address nothing listens on and the token {@code
 *       marker}.
 * </ul>
 *
 * <p>A call several functions cover is called as the one function needs it: {@code Build} with logs
 * {@code failure} for {@code read-log}, {@code Post} with {@code opens} true for {@code
 * thread-open} and false for {@code comment}, so each of them is checked alone.
 *
 * <p>A failed check throws {@link AssertionError}, so any test framework reports it.
 */
public final class AdapterDescribeContract {

    /** The address the checks name for the forge: nothing listens there. */
    static final String UNREACHABLE_API = "http://127.0.0.1:9/";

    /** The token the checks lend: a marker, no secret. */
    static final String TOKEN = "marker";

    private static final Duration LIMIT = Duration.ofSeconds(30);

    private AdapterDescribeContract() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Holds an adapter's executable to the describe contract.
     *
     * @param executable The adapter's executable.
     * @param declared What the adapter's test says it offers: its name, its services with the
     *     functions it serves and the credential kinds each takes, and the git addresses.
     * @param scratch A directory only the caller can write, where the socket is made.
     * @throws AssertionError When the adapter does not hold to it.
     */
    public static void check(
            final Path executable, final AdapterDescription declared, final Path scratch) {
        check(executable, declared, scratch, List.of());
    }

    /**
     * Holds an adapter's executable to the describe contract, with contracts of the caller's own
     * beside porelo's, as {@code BuildServer} serves extra services.
     *
     * @param executable The adapter's executable.
     * @param declared What the adapter's test says it offers.
     * @param scratch A directory only the caller can write, where the socket is made.
     * @param extra The caller's own service contracts, held like porelo's: a service the describe
     *     names is looked up in porelo's known contracts and these.
     * @throws AssertionError When the adapter does not hold to it, or names a service in neither.
     */
    public static void check(
            final Path executable,
            final AdapterDescription declared,
            final Path scratch,
            final List<Contract> extra) {
        Objects.requireNonNull(executable, "executable");
        Objects.requireNonNull(declared, "declared");
        Objects.requireNonNull(scratch, "scratch");
        final List<Contract> held = new ArrayList<>(ForgeContracts.KNOWN);
        held.addAll(Objects.requireNonNull(extra, "extra"));
        final AdapterDescription expected = valid("the test's declaration", declared, held);

        final AdapterDescription printed = valid("describe mode", printed(executable), held);
        require(
                expected.equals(printed),
                executable
                        + " describes "
                        + printed
                        + " in describe mode, where its test declares "
                        + expected);

        final Path socket = scratch.resolve("contract-" + System.nanoTime() + ".sock");
        final Process process = started(executable, socket);
        try (HttpClient client = AdapterHttp.client(socket, LIMIT)) {
            final AdapterDescription served =
                    valid("Describe", described(executable, client), held);
            require(
                    printed.equals(served),
                    executable
                            + " answers Describe on its socket with "
                            + served
                            + ", not what its describe mode prints, "
                            + printed);
            for (final AdapterDescription.Service service : served.services()) {
                final Contract contract =
                        ContractFunctions.named(held, service.name())
                                .orElseThrow(
                                        () ->
                                                new AssertionError(
                                                        executable
                                                                + " describes the service "
                                                                + service.name()
                                                                + ", which neither porelo's"
                                                                + " contracts nor the test's"
                                                                + " own name"));
                for (final Function function : contract.functions()) {
                    if (!service.functions().contains(function.name())) {
                        leftOut(executable, client, contract, function);
                    }
                }
            }
        } catch (CallFailedException ex) {
            throw new AssertionError(executable + " could not be asked: " + ex.getMessage(), ex);
        } finally {
            process.destroyForcibly();
            try {
                process.waitFor(5, TimeUnit.SECONDS);
                Files.deleteIfExists(socket);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (IOException ex) {
                // The socket lies in the caller's scratch directory, which goes with the test.
            }
        }
    }

    /** What a call names beyond the common parameters, for the one function it needs. */
    private static final Map<String, Map<String, Object>> NEEDING =
            Map.of(
                    "read-log", Map.of("logs", "failure"),
                    "thread-open", Map.of("opens", Boolean.TRUE),
                    "comment", Map.of("opens", Boolean.FALSE));

    private static AdapterDescription described(final Path executable, final HttpClient client)
            throws CallFailedException {
        try {
            return AdapterHttp.describe(client, executable.toString(), AdapterHttp.within(LIMIT));
        } catch (AdapterRefused ex) {
            throw new AssertionError(ex.getMessage(), ex);
        }
    }

    /** Makes each call a left-out function covers and requires {@code NotSupported}. */
    private static void leftOut(
            final Path executable,
            final HttpClient client,
            final Contract contract,
            final Function function)
            throws CallFailedException {
        for (final String call : function.calls()) {
            final Map<String, Object> request = request();
            request.putAll(NEEDING.getOrDefault(function.name(), Map.of()));
            final String path = "/" + contract.contract() + "/" + call;
            final HttpClient.PlainAnswer answer =
                    client.plain(
                            new HttpClient.PlainRequest(
                                    "POST",
                                    path,
                                    List.of(
                                            new HttpClient.Header(
                                                    "Content-Type", "application/json")),
                                    Json.write(request).getBytes(StandardCharsets.UTF_8)),
                            AdapterHttp.within(LIMIT));
            final String left =
                    executable
                            + " leaves out the function "
                            + function.name()
                            + " of its "
                            + contract.service()
                            + " service and ";
            require(answer.status() >= 400, left + "still answers " + path);
            final Map<?, ?> error = document(executable, path, answer.body());
            require(
                    FunctionNotSupported.ERROR.equals(error.get("error")),
                    left
                            + "answers "
                            + path
                            + " with "
                            + error.get("error")
                            + ", not NotSupported");
            final Object said =
                    error.get("parameters") instanceof Map<?, ?> parameters
                            ? parameters.get("function")
                            : null;
            require(
                    function.name().equals(said),
                    executable
                            + " answers "
                            + path
                            + " NotSupported naming "
                            + said
                            + ", not the function "
                            + function.name());
        }
    }

    private static Map<?, ?> document(final Path executable, final String path, final byte[] body) {
        try {
            if (Json.parseExact(new String(body, StandardCharsets.UTF_8))
                    instanceof Map<?, ?> document) {
                return document;
            }
        } catch (RuntimeException ex) {
            throw new AssertionError(executable + " answers " + path + " with no JSON", ex);
        }
        throw new AssertionError(executable + " answers " + path + " with no JSON object");
    }

    /**
     * Every member a call of a forge or issues contract requires: a member the call does not have
     * is passed over, and a request that lacks one would be refused for that instead.
     */
    private static Map<String, Object> request() {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("access", Map.of("api", UNREACHABLE_API, "token", TOKEN));
        parameters.put("api", UNREACHABLE_API);
        parameters.put("token", TOKEN);
        parameters.put("upstream", "git@forge.example:owner/name.git");
        parameters.put("url", "https://forge.example/owner/name/pull/1");
        parameters.put("branch", "porelo/contract");
        parameters.put("commit", "a".repeat(40));
        parameters.put("head", "a".repeat(40));
        parameters.put("thread", "1");
        parameters.put("document", "{}");
        parameters.put("opens", Boolean.TRUE);
        parameters.put("state", "open");
        parameters.put("login", "somebody");
        parameters.put("kind", "signing");
        parameters.put("organization", "owner");
        parameters.put("repository", "https://forge.example/owner/name");
        parameters.put("name", "name");
        parameters.put("private", Boolean.TRUE);
        parameters.put("title", "title");
        parameters.put("key", "ssh-ed25519 AAAA");
        parameters.put("readOnly", Boolean.TRUE);
        parameters.put("id", "1");
        parameters.put("board", "board");
        parameters.put("issue", "1");
        parameters.put("scope", "scope");
        parameters.put("batches", List.of());
        parameters.put("withinMillis", 1000);
        return parameters;
    }

    /** The most bytes of a describe the suite reads. */
    static final int MOST_DESCRIBE_BYTES = 64 * 1024;

    private static AdapterDescription printed(final Path executable) {
        return printed(executable, LIMIT);
    }

    /** Runs the {@code describe} mode within a wait; package-private for the suite's own test. */
    static AdapterDescription printed(final Path executable, final Duration wait) {
        final ProcessBuilder builder =
                new ProcessBuilder(DescribeOutput.inOwnSession(executable.toString(), "describe"))
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
        final long deadline = System.nanoTime() + wait.toNanos();
        final DescribeOutput output;
        try {
            output = DescribeOutput.start(builder, MOST_DESCRIBE_BYTES);
        } catch (IOException ex) {
            throw new AssertionError(executable + " could not be started: " + ex.getMessage(), ex);
        } catch (IllegalStateException ex) {
            throw new AssertionError(
                    executable + "'s describe output could not be read: " + ex.getMessage(), ex);
        }
        try (output) {
            final byte[] read =
                    output.read(deadline)
                            .orElseThrow(
                                    () ->
                                            new AssertionError(
                                                    executable
                                                            + " did not end its describe mode in time"));
            require(
                    read.length <= MOST_DESCRIBE_BYTES,
                    executable
                            + " prints more than "
                            + MOST_DESCRIBE_BYTES
                            + " bytes in describe mode: too large");
            require(output.ended(deadline), executable + " did not end its describe mode in time");
            require(
                    output.exitValue() == 0,
                    executable + " ends its describe mode with " + output.exitValue());
            final Object json;
            try {
                json = Json.parseExact(new String(read, StandardCharsets.UTF_8).strip());
            } catch (RuntimeException ex) {
                throw new AssertionError(executable + " prints no JSON in describe mode", ex);
            }
            require(
                    json instanceof Map<?, ?>,
                    executable + " prints no JSON object in describe mode");
            final AdapterDescription printed = parse(executable, (Map<?, ?>) json);
            output.succeeded();
            return printed;
        } catch (IOException ex) {
            throw new AssertionError(executable + " could not be read: " + ex, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while asking " + executable, ex);
        }
    }

    private static Process started(final Path executable, final Path socket) {
        final Process process;
        try {
            process =
                    new ProcessBuilder(
                                    executable.toString(),
                                    LimitFactors.OPTION,
                                    LimitFactors.DEFAULT.line(),
                                    "serve",
                                    socket.toString())
                            .redirectErrorStream(true)
                            .start();
        } catch (IOException ex) {
            throw new AssertionError(executable + " could not be started: " + ex.getMessage(), ex);
        }
        final long until = System.nanoTime() + LIMIT.toNanos();
        final BufferedReader reader =
                new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        try {
            while (System.nanoTime() < until) {
                if (reader.ready()) {
                    final String line = reader.readLine();
                    if (line == null) {
                        break;
                    }
                    if (line.startsWith("ready ")) {
                        Thread.ofPlatform()
                                .daemon()
                                .start(
                                        () -> {
                                            try (reader) {
                                                while (reader.readLine() != null) {
                                                    // Discarded: the answers come over the socket.
                                                }
                                            } catch (IOException ex) {
                                                // The adapter ended.
                                            }
                                        });
                        return process;
                    }
                } else if (!process.isAlive()) {
                    break;
                } else {
                    Thread.sleep(20);
                }
            }
        } catch (IOException ex) {
            // Falls through to the failure below.
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        process.destroyForcibly();
        throw new AssertionError(executable + " did not become ready in its serve mode");
    }

    private static AdapterDescription parse(final Path executable, final Map<?, ?> answer) {
        try {
            return AdapterDescription.parse(answer, executable.toString());
        } catch (AdapterRefused ex) {
            throw new AssertionError(ex.getMessage(), ex);
        }
    }

    private static AdapterDescription valid(
            final String what, final AdapterDescription given, final List<Contract> held) {
        try {
            return given.checked(held);
        } catch (AdapterRefused ex) {
            throw new AssertionError(
                    what + " is not a describe Porelo accepts: " + ex.getMessage(), ex);
        }
    }

    private static void require(final boolean holds, final String message) {
        if (!holds) {
            throw new AssertionError(message);
        }
    }
}
