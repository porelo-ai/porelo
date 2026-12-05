package org.fuin.porelo.build.api.contract;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;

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
 *   <li>{@code org.fuin.porelo.Adapter1.Describe} on the socket answers the same describe;
 *   <li>every function of a described service that the describe leaves out answers {@code
 *       NotSupported}, naming the function, before any request is made: each method the function
 *       covers is called with parameters that name an address nothing listens on and the token
 *       {@code marker}.
 * </ul>
 *
 * <p>A method several functions cover is called as the one function needs it: {@code Build} with
 * logs {@code failure} for {@code read-log}, {@code Post} with {@code opens} true for {@code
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
        Objects.requireNonNull(executable, "executable");
        Objects.requireNonNull(declared, "declared");
        Objects.requireNonNull(scratch, "scratch");
        final AdapterDescription expected = valid("the test's declaration", declared);

        final AdapterDescription printed = valid("describe mode", printed(executable));
        require(
                expected.equals(printed),
                executable
                        + " describes "
                        + printed
                        + " in describe mode, where its test declares "
                        + expected);

        final Path socket = scratch.resolve("contract-" + System.nanoTime() + ".sock");
        final Process process = started(executable, socket);
        try (VarlinkClient client = new VarlinkClient(socket, LimitFactors.DEFAULT)) {
            final AdapterDescription served =
                    valid(
                            "Adapter1.Describe",
                            parse(
                                    executable,
                                    client.call(AdapterProtocol.DESCRIBE, Map.of(), LIMIT)));
            require(
                    printed.equals(served),
                    executable
                            + " answers Describe on its socket with "
                            + served
                            + ", not what its describe mode prints, "
                            + printed);
            for (final AdapterDescription.Service service : served.services()) {
                final ServiceContract contract =
                        ServiceContract.named(ForgeContracts.KNOWN, service.name()).orElseThrow();
                for (final ServiceContract.Function function : contract.functions()) {
                    if (!service.functions().contains(function.name())) {
                        leftOut(executable, client, contract, function);
                    }
                }
            }
        } catch (IOException ex) {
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

    /** Calls each method a left-out function covers and requires {@code NotSupported}. */
    private static void leftOut(
            final Path executable,
            final VarlinkClient client,
            final ServiceContract contract,
            final ServiceContract.Function function) {
        for (final String method : function.methods()) {
            final Map<String, Object> parameters = parameters();
            parameters.putAll(NEEDING.getOrDefault(function.name(), Map.of()));
            final String name = contract.method(method);
            try {
                client.call(name, parameters, LIMIT);
            } catch (VarlinkException ex) {
                require(
                        contract.method(FunctionNotSupported.ERROR).equals(ex.getErrorName()),
                        executable
                                + " leaves out the function "
                                + function.name()
                                + " of its "
                                + contract.name()
                                + " service and answers "
                                + name
                                + " with "
                                + ex.getErrorName()
                                + ", not NotSupported");
                final Object said =
                        ex.getParameters() == null ? null : ex.getParameters().get("function");
                require(
                        function.name().equals(said),
                        executable
                                + " answers "
                                + name
                                + " NotSupported naming "
                                + said
                                + ", not the function "
                                + function.name());
                continue;
            }
            throw new AssertionError(
                    executable
                            + " leaves out the function "
                            + function.name()
                            + " of its "
                            + contract.name()
                            + " service and still answers "
                            + name);
        }
    }

    private static Map<String, Object> parameters() {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("api", UNREACHABLE_API);
        parameters.put("token", TOKEN);
        parameters.put("upstream", "git@forge.example:owner/name.git");
        parameters.put("url", "https://forge.example/owner/name/pull/1");
        parameters.put("branch", "porelo/contract");
        parameters.put("commit", "a".repeat(40));
        parameters.put("head", "a".repeat(40));
        parameters.put("thread", "1");
        parameters.put("document", "{}");
        return parameters;
    }

    /** The most bytes of a describe the suite reads. */
    static final int MOST_DESCRIBE_BYTES = 64 * 1024;

    private static AdapterDescription printed(final Path executable) {
        return printed(executable, LIMIT);
    }

    /** Runs the {@code describe} mode within a wait; package-private for the suite's own test. */
    static AdapterDescription printed(final Path executable, final Duration wait) {
        final Process process;
        try {
            process =
                    new ProcessBuilder(inOwnSession(executable.toString(), "describe"))
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .redirectInput(
                                    ProcessBuilder.Redirect.from(new java.io.File("/dev/null")))
                            .start();
        } catch (IOException ex) {
            throw new AssertionError(executable + " could not be started: " + ex.getMessage(), ex);
        }
        final java.util.Set<ProcessHandle> started = new java.util.LinkedHashSet<>();
        boolean ended = false;
        final long deadline = System.nanoTime() + wait.toNanos();
        final java.util.concurrent.CompletableFuture<byte[]> reading =
                new java.util.concurrent.CompletableFuture<>();
        // Read apart, so an adapter that never closes its output is given up on at the deadline.
        Thread.ofVirtual()
                .start(
                        () -> {
                            try (java.io.InputStream in = process.getInputStream()) {
                                reading.complete(in.readNBytes(MOST_DESCRIBE_BYTES + 1));
                            } catch (IOException ex) {
                                reading.completeExceptionally(ex);
                            }
                        });
        try {
            byte[] read = null;
            while (read == null) {
                process.descendants().forEach(started::add);
                final long left = deadline - System.nanoTime();
                require(left > 0, executable + " did not end its describe mode in time");
                try {
                    read =
                            reading.get(
                                    Math.min(left, TimeUnit.MILLISECONDS.toNanos(50)),
                                    TimeUnit.NANOSECONDS);
                } catch (java.util.concurrent.TimeoutException ex) {
                    // Looked at again.
                }
            }
            require(
                    read.length <= MOST_DESCRIBE_BYTES,
                    executable
                            + " prints more than "
                            + MOST_DESCRIBE_BYTES
                            + " bytes in describe mode: too large");
            require(
                    process.waitFor(
                            Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS),
                    executable + " did not end its describe mode in time");
            require(
                    process.exitValue() == 0,
                    executable + " ends its describe mode with " + process.exitValue());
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
            ended = true;
            return printed;
        } catch (java.util.concurrent.ExecutionException ex) {
            throw new AssertionError(executable + " could not be read: " + ex.getCause(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while asking " + executable, ex);
        } finally {
            process.descendants().forEach(started::add);
            started.forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            if (!ended) {
                endSession(process.pid());
            }
            try {
                process.getInputStream().close();
            } catch (IOException ex) {
                // Closed to free the reader.
            }
        }
    }

    /** Runs a program as the leader of a session of its own, where {@code setsid} is there. */
    private static java.util.List<String> inOwnSession(final String... command) {
        final java.util.List<String> all = new java.util.ArrayList<>();
        if (Files.isExecutable(Path.of("/usr/bin/setsid"))) {
            all.add("/usr/bin/setsid");
        }
        all.addAll(java.util.List.of(command));
        return all;
    }

    /** Ends what a program left running in its session, a child that outlived it too. */
    private static void endSession(final long leader) {
        try {
            new ProcessBuilder("kill", "-KILL", "--", "-" + leader)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start()
                    .waitFor(2, TimeUnit.SECONDS);
        } catch (IOException ex) {
            // Nothing more can be done; the process itself was ended.
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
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

    private static AdapterDescription valid(final String what, final AdapterDescription given) {
        try {
            return given.checked(ForgeContracts.KNOWN);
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
