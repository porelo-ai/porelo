package org.fuin.porelo.build.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterTelemetry;

/**
 * The ledger adapter with a telemetry that writes what becomes of it to the file {@value #JOURNAL}
 * names: when it is opened, when the adapter is made, the trace of each call, and its end.
 */
public final class TracedLedgerAdapter {

    /** The environment variable naming the file. */
    static final String JOURNAL = "FAKE_LEDGER_JOURNAL";

    private TracedLedgerAdapter() {}

    /**
     * Serves the ledger.
     *
     * @param arguments The usual arguments.
     */
    public static void main(final String[] arguments) {
        BuildMain.run(
                new AdapterTelemetry<>(
                        "off",
                        () -> {
                            note("opened");
                            return "on";
                        },
                        (opened, routes) ->
                                routes.wrapped(
                                        (route, handler) ->
                                                (call, answers) -> {
                                                    note(
                                                            route.operation().call()
                                                                    + " "
                                                                    + call.trace().traceparent());
                                                    handler.handle(call, answers);
                                                }),
                        opened -> note("ended " + opened)),
                (opened, limits) -> {
                    if (opened.equals("on")) {
                        note("made");
                    }
                    return new BuildAdapter(
                            new FakeLedgerAdapter(), List.of(FakeLedgerAdapter.SERVICE));
                },
                arguments);
    }

    private static void note(final String line) {
        try {
            Files.writeString(
                    Path.of(System.getenv(JOURNAL)),
                    line + "\n",
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
