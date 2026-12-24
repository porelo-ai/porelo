package org.fuin.porelo.app;

import java.util.Set;
import java.util.StringJoiner;
import java.util.function.Supplier;
import org.fuin.porelo.app.cli.PoreloVersion;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.Telemetry;
import picocli.CommandLine;
import picocli.CommandLine.IExecutionStrategy;
import picocli.CommandLine.ParseResult;

/**
 * Opens the telemetry of one command and records the command as one span, by its name alone: what a
 * person typed beside it is never read here.
 */
final class CommandTelemetry {

    /**
     * What opens none: a command in a task's network namespace, where the loopback a collector is
     * looked for on is the task's, and one that serves a task for as long as it runs.
     */
    static final Set<String> UNOPENED =
            Set.of(
                    "vault relay",
                    "shield read",
                    "task port-relay",
                    "vault serve",
                    "vault repositories");

    private CommandTelemetry() {}

    /**
     * Returns the telemetry of this process, as its own environment sets it.
     *
     * @return The telemetry, which continues the trace the process was started with.
     */
    static Telemetry opened() {
        return Telemetry.process("porelo", PoreloVersion.version(), System.getenv());
    }

    /**
     * Has a command line record each command it executes.
     *
     * @param line The command line.
     * @param opening Opens the telemetry, asked only for a command that records.
     * @return The same command line.
     */
    static CommandLine recording(final CommandLine line, final Supplier<Telemetry> opening) {
        final IExecutionStrategy executing = line.getExecutionStrategy();
        return line.setExecutionStrategy(
                parsed -> {
                    final String name = name(parsed);
                    return UNOPENED.contains(name)
                            ? executing.execute(parsed)
                            : recorded(name, opening, () -> executing.execute(parsed));
                });
    }

    private static int recorded(
            final String name, final Supplier<Telemetry> opening, final Supplier<Integer> command) {
        // Closed before the exit code is handed on: the process ends right after it.
        try (Telemetry telemetry = opening.get()) {
            final Telemetry before = RunningTelemetry.install(telemetry);
            try (Span span = telemetry.span(name).start()) {
                span.put("porelo.command", name);
                return command.get();
            } finally {
                RunningTelemetry.install(before);
            }
        }
    }

    /** The command's name as the program defines it, such as {@code task list}. */
    private static String name(final ParseResult parsed) {
        ParseResult at = parsed;
        final StringJoiner name = new StringJoiner(" ");
        while (at.hasSubcommand()) {
            at = at.subcommand();
            name.add(at.commandSpec().name());
        }
        return name.length() == 0 ? parsed.commandSpec().name() : name.toString();
    }
}
