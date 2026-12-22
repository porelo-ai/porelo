package org.fuin.porelo.build.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;
import org.fuin.porelo.contracts.adapter.adapter.Operation;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.standin.Answering;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/**
 * Runs an adapter whose answers a test writes by hand, so it can answer what no adapter built on
 * {@link BuildServer} could.
 */
final class ScriptedAdapter {

    private ScriptedAdapter() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Describes the adapter, or serves the scripts until the process is ended.
     *
     * @param arguments The adapter's arguments: {@code describe} or the socket comes last.
     * @param description What it describes, in both modes.
     * @param scripts Gives the calls their answers.
     * @throws IOException When the socket cannot be served.
     */
    static void run(
            final String[] arguments,
            final AdapterDescription description,
            final Consumer<HttpStandIn> scripts)
            throws IOException {
        final String described = Json.write(description.asMap());
        final String last = arguments[arguments.length - 1];
        if (last.equals("describe")) {
            System.out.println(described);
            return;
        }
        try (HttpStandIn server = HttpStandIn.at(Path.of(last))) {
            server.on(Operation.DESCRIBE, (received, answering) -> raw(answering, described));
            scripts.accept(server);
            System.out.println("ready " + last);
            System.out.flush();
            new CountDownLatch(1).await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Answers as a test wrote it down.
     *
     * @param answering Where the answer goes.
     * @param written An object with {@code parameters} and, for a refusal, {@code error}; or a
     *     string, the body as it stands.
     * @throws IOException When it cannot be written.
     */
    static void written(final Answering answering, final Object written) throws IOException {
        if (!(written instanceof Map<?, ?> answer)) {
            raw(answering, String.valueOf(written));
            return;
        }
        final Map<String, Object> parameters = new LinkedHashMap<>();
        ((Map<?, ?>) answer.get("parameters"))
                .forEach((name, value) -> parameters.put(String.valueOf(name), value));
        if (answer.get("error") instanceof String error) {
            answering.error(error, 500, parameters);
        } else {
            answering.document(parameters);
        }
    }

    /**
     * Answers with a body as it stands, whatever it holds.
     *
     * @param answering Where the answer goes.
     * @param body The body.
     * @throws IOException When it cannot be written.
     */
    static void raw(final Answering answering, final String body) throws IOException {
        answering.raw(
                200,
                List.of(new HttpClient.Header("Content-Type", "application/json")),
                body.getBytes(StandardCharsets.UTF_8));
    }
}
