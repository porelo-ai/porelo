package org.fuin.porelo.ecosystem.api;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;
import org.fuin.porelo.contracts.adapter.adapter.Operation;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/**
 * Runs a plugin whose answers a test writes by hand, so it can answer what no plugin built on
 * {@link EcosystemServer} could. A call no script answers is answered {@code MethodNotFound}.
 */
final class ScriptedPlugin {

    private ScriptedPlugin() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns what a plugin takes after the factors handed on first.
     *
     * @param given {@code --limits <line> serve <socket>}, then what its script adds.
     * @return The arguments from {@code serve} on.
     */
    static String[] served(final String[] given) {
        return Arrays.copyOfRange(given, LimitFactors.leading(given).next(), given.length);
    }

    /**
     * Serves the scripts until the process is ended.
     *
     * @param socket Where.
     * @param scripts Gives the calls their answers.
     * @param ready Runs once the plugin has said that it is ready.
     */
    static void serve(
            final String socket, final Consumer<HttpStandIn> scripts, final Runnable ready) {
        try {
            // A plugin that was ended leaves its socket, which every real server replaces.
            Files.deleteIfExists(Path.of(socket));
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
        try (HttpStandIn server = HttpStandIn.at(Path.of(socket))) {
            server.otherwise(
                    (received, answering) ->
                            answering.error(
                                    "MethodNotFound", 404, Map.of("method", received.target())));
            scripts.accept(server);
            System.out.println("ready " + socket);
            System.out.flush();
            ready.run();
            new CountDownLatch(1).await();
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Serves the scripts and a describe until the process is ended.
     *
     * @param socket Where.
     * @param described What its describe answers.
     * @param scripts Gives the other calls their answers.
     */
    static void serve(
            final String socket,
            final Map<String, Object> described,
            final Consumer<HttpStandIn> scripts) {
        serve(
                socket,
                server -> {
                    server.on(
                            Operation.DESCRIBE,
                            (received, answering) -> answering.document(described));
                    scripts.accept(server);
                },
                () -> {});
    }

    /**
     * Returns a describe of the build-tool service as every adapter answers it, with a member of a
     * later contract.
     *
     * @param adapter The adapter's name.
     * @param version The service's version.
     * @param functions The functions it names.
     * @return The document.
     */
    static Map<String, Object> described(
            final String adapter, final String version, final String... functions) {
        final Map<String, Object> described =
                new LinkedHashMap<>(
                        AdapterDescription.of(
                                        "fake",
                                        List.of(),
                                        AdapterDescription.Service.of(
                                                EcosystemContracts.BUILD_TOOL,
                                                List.of("basic", "header"),
                                                functions))
                                .asMap());
        described.put("adapter", adapter);
        described.put("since", "a field added later");
        final Map<String, Object> service = new LinkedHashMap<>();
        ((Map<?, ?>) ((List<?>) described.get("services")).getFirst())
                .forEach((name, value) -> service.put(String.valueOf(name), value));
        service.put("version", version);
        described.put("services", List.of(service));
        return described;
    }
}
