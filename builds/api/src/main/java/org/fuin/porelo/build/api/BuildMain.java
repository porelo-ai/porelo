package org.fuin.porelo.build.api;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import org.fuin.porelo.wire.adapter.AdapterTelemetry;
import org.fuin.porelo.wire.adapter.StarterWatch;

/**
 * The whole main method of a build reader: {@code describe} prints what it is, {@code serve
 * <socket>} answers Porelo.
 */
public final class BuildMain {

    private BuildMain() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Runs a reader and exits with its code.
     *
     * @param reader The reader this executable serves.
     * @param arguments Command line arguments.
     */
    public static void run(final BuildReader reader, final String[] arguments) {
        run(reader, arguments, List.of());
    }

    /**
     * Runs a reader that also serves services beyond Porelo's own, and exits with its code.
     *
     * @param reader The reader this executable serves.
     * @param arguments Command line arguments.
     * @param extra The services served beyond Porelo's own; empty for none.
     */
    public static void run(
            final BuildReader reader, final String[] arguments, final List<ExtraService> extra) {
        StarterWatch.begin(arguments);
        System.exit(execute(reader, arguments, System.out, System.err, extra));
    }

    /**
     * Runs an adapter that records what it does and exits with its code.
     *
     * @param telemetry What opens its telemetry, for {@code serve} alone, and ends it.
     * @param makes Makes the reader and its extra services, once.
     * @param arguments Command line arguments.
     * @param <T> The adapter's telemetry.
     */
    public static <T> void run(
            final AdapterTelemetry<T> telemetry,
            final BuildAdapter.Maker<? super T> makes,
            final String[] arguments) {
        StarterWatch.begin(arguments);
        System.exit(execute(telemetry, makes, arguments, System.out, System.err));
    }

    /**
     * Runs a reader and returns the exit code.
     *
     * @param given The reader, before it is given its time factors.
     * @param arguments Command line arguments.
     * @param out Standard output.
     * @param err Standard error.
     * @return 0, 2 for a wrong command line, 70 when it failed.
     */
    public static int execute(
            final BuildReader given,
            final String[] arguments,
            final PrintStream out,
            final PrintStream err) {
        return execute(given, arguments, out, err, List.of());
    }

    /**
     * Runs a reader that also serves services beyond Porelo's own and returns the exit code; the
     * describe and the server are held to Porelo's contracts and the extra ones.
     *
     * @param given The reader, before it is given its time factors.
     * @param arguments Command line arguments.
     * @param out Standard output.
     * @param err Standard error.
     * @param extra The services served beyond Porelo's own; empty for none.
     * @return 0, 2 for a wrong command line, 70 when it failed.
     */
    public static int execute(
            final BuildReader given,
            final String[] arguments,
            final PrintStream out,
            final PrintStream err,
            final List<ExtraService> extra) {
        return execute(
                AdapterTelemetry.none(),
                (none, limits) -> new BuildAdapter(following(given, limits), extra),
                arguments,
                out,
                err);
    }

    private static BuildReader following(
            final BuildReader given, final org.fuin.porelo.wire.LimitFactors limits) {
        try {
            return Objects.requireNonNull(
                    given.withLimits(limits), "withLimits returns what to serve");
        } catch (RuntimeException ex) {
            throw new IllegalStateException(
                    given.describe().adapter() + ": " + ex.getMessage(), ex);
        }
    }

    /**
     * Runs an adapter that records what it does and returns the exit code.
     *
     * @param telemetry What opens its telemetry, for {@code serve} alone, and ends it.
     * @param makes Makes the reader and its extra services, once.
     * @param arguments Command line arguments.
     * @param out Standard output.
     * @param err Standard error.
     * @param <T> The adapter's telemetry.
     * @return 0, 2 for a wrong command line, 70 when it failed.
     */
    public static <T> int execute(
            final AdapterTelemetry<T> telemetry,
            final BuildAdapter.Maker<? super T> makes,
            final String[] arguments,
            final PrintStream out,
            final PrintStream err) {

        // Porelo names the time factors before the mode: <program> --limits <line> serve <socket>.
        final org.fuin.porelo.wire.LimitFactors.Leading leading;
        try {
            leading = org.fuin.porelo.wire.LimitFactors.leading(arguments);
        } catch (IllegalArgumentException ex) {
            err.println(ex.getMessage());
            return 64;
        }
        final int first = leading.next();
        final String mode = arguments.length > first ? arguments[first] : "describe";
        final boolean serves = mode.equals("serve") && arguments.length >= first + 2;
        final T opened = serves ? telemetry.opens().get() : telemetry.off();
        final BuildAdapter adapter;
        try {
            adapter = makes.make(opened, leading.factors());
        } catch (RuntimeException ex) {
            err.println(ex.getMessage());
            return 70;
        }
        final BuildReader reader = adapter.reader();
        try {
            switch (mode) {
                case "describe" -> {
                    out.println(
                            org.fuin.porelo.contracts.base.Json.write(
                                    BuildServer.described(reader, adapter.extra()).asMap()));
                    return 0;
                }
                case "serve" -> {
                    if (!serves) {
                        err.println(
                                "usage: "
                                        + reader.describe().adapter()
                                        + " [--limits <line>] serve <socket>");
                        return 2;
                    }
                    try (BuildServer server =
                            new BuildServer(
                                    reader,
                                    Path.of(arguments[first + 1]),
                                    adapter.extra(),
                                    routes -> telemetry.served().apply(opened, routes))) {
                        // What Porelo waits for: the socket file appears before bind() returns, so
                        // waiting for the file could connect to a socket nobody listens on.
                        out.println("ready " + server.socketPath());
                        out.flush();
                        telemetry.serving(opened, server::close, server::serve);
                    }
                    return 0;
                }
                default -> {
                    err.println("unknown mode '" + mode + "', expected 'describe' or 'serve'");
                    return 2;
                }
            }
        } catch (RuntimeException ex) {
            err.println(reader.describe().adapter() + ": " + ex.getMessage());
            return 70;
        }
    }
}
