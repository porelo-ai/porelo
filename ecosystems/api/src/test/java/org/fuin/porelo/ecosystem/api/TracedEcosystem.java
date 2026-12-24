package org.fuin.porelo.ecosystem.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.fuin.porelo.wire.adapter.AdapterTelemetry;

/**
 * A plugin that writes what becomes of its telemetry to the file its last argument names: when it
 * is opened and with which address, when the plugin is made, the trace of each call, and its end.
 */
public final class TracedEcosystem {

    private TracedEcosystem() {}

    /**
     * Serves the fixed answers.
     *
     * @param arguments The usual arguments, then the file.
     */
    public static void main(final String[] arguments) {
        final Path journal = Path.of(arguments[arguments.length - 1]);
        EcosystemMain.run(
                new AdapterTelemetry<>(
                        "off",
                        () -> {
                            note(
                                    journal,
                                    "opened for "
                                            + System.getenv("OTEL_EXPORTER_OTLP_ENDPOINT")
                                            + ", "
                                            + System.getenv().keySet().stream()
                                                    .filter(name -> name.contains("HEADERS"))
                                                    .count()
                                            + " header settings");
                            return "on";
                        },
                        (opened, routes) ->
                                routes.wrapped(
                                        (route, handler) ->
                                                (call, answers) -> {
                                                    note(
                                                            journal,
                                                            route.operation().call()
                                                                    + " "
                                                                    + call.trace().traceparent());
                                                    handler.handle(call, answers);
                                                }),
                        opened -> note(journal, "ended " + opened)),
                opened -> {
                    note(journal, "made with " + opened);
                    return new FakeEcosystem();
                },
                arguments);
    }

    private static void note(final Path journal, final String line) {
        try {
            Files.writeString(
                    journal, line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
