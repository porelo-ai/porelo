package org.fuin.porelo.app;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.app.cli.PoreloVersion;
import org.fuin.porelo.core.process.ProgramSpan;
import org.fuin.porelo.core.process.ReadTimings;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.core.process.ServedTask;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.Telemetry;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine;
import picocli.CommandLine.ExecutionException;
import picocli.CommandLine.IExecutionStrategy;
import picocli.CommandLine.ParseResult;

/**
 * Opens the telemetry of one command and records the command as one span, by its name alone: what a
 * person typed beside it is never read here.
 */
final class CommandTelemetry {

    /**
     * What opens none: a command in a task's network namespace, where the loopback a collector is
     * looked for on is the task's, and what chooses where task records go, which looks for no
     * collector of Porelo's own telemetry.
     */
    static final Set<String> UNOPENED =
            Set.of(
                    "shield read",
                    "task port-relay",
                    "telemetry",
                    "telemetry export",
                    "telemetry export add",
                    "telemetry export remove",
                    "telemetry export status");

    /**
     * What serves a task for as long as it runs, each with the name it records itself under. It has
     * no span for that whole life, which would end only with the task.
     */
    static final Map<String, String> SERVING =
            Map.of(
                    "vault serve", ServedTask.GATEWAY,
                    "vault repositories", ServedTask.REPOSITORIES,
                    "gate serve", ServedTask.GATE,
                    "shield watch", ServedTask.CLEARANCE,
                    "shield serve", ServedTask.EGRESS,
                    "task watch-builds", ServedTask.BUILDS);

    private static final String COMMAND = "porelo.command";

    private static final String EXIT_CODE = "process.exit.code";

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
        return recording(
                line,
                opening,
                service -> Telemetry.service(service, PoreloVersion.version(), System.getenv()),
                System.getenv(ProgramSpan.TRACE));
    }

    /**
     * Has a command line record each command it executes.
     *
     * @param line The command line.
     * @param opening Opens the telemetry of a command that records itself.
     * @param service Opens the telemetry of a command that serves a task, by its service's name.
     * @param started The trace this process was started with, or {@code null}.
     * @return The same command line.
     */
    static CommandLine recording(
            final CommandLine line,
            final Supplier<Telemetry> opening,
            final Function<String, Telemetry> service,
            final @Nullable String started) {
        final IExecutionStrategy executing = line.getExecutionStrategy();
        return line.setExecutionStrategy(
                parsed -> {
                    if (helpAsked(parsed)) {
                        return executing.execute(parsed);
                    }
                    final String name = name(parsed);
                    final String serving = SERVING.get(name);
                    if (serving != null) {
                        return serving(
                                () -> service.apply(serving),
                                started,
                                () -> executing.execute(parsed));
                    }
                    return UNOPENED.contains(name)
                            ? executing.execute(parsed)
                            : recorded(name, opening, () -> executing.execute(parsed));
                });
    }

    private static int serving(
            final Supplier<Telemetry> opening,
            final @Nullable String started,
            final Supplier<Integer> command) {
        try (Telemetry telemetry = opening.get()) {
            final Telemetry before = RunningTelemetry.install(telemetry);
            final String served = ServedTask.install(started);
            try {
                return command.get();
            } finally {
                ServedTask.install(served);
                RunningTelemetry.install(before);
            }
        }
    }

    private static int recorded(
            final String name, final Supplier<Telemetry> opening, final Supplier<Integer> command) {
        // Closed before the exit code is handed on: the process ends right after it.
        try (Telemetry telemetry = opening.get()) {
            final Telemetry before = RunningTelemetry.install(telemetry);
            final long since = System.nanoTime();
            final Map<String, Object> measured = new HashMap<>(Map.of(COMMAND, name));
            try (Span span = telemetry.span(name).start()) {
                span.put(COMMAND, name);
                try {
                    final int code = ReadTimings.command(name, command);
                    span.put(EXIT_CODE, code);
                    measured.put(EXIT_CODE, code);
                    if (code != 0) {
                        failed(span, measured, "NonZeroExit");
                    }
                    return code;
                } catch (final RuntimeException | Error ex) {
                    // The command's own exception, by its class: its message may hold anything.
                    final Throwable thrown =
                            ex instanceof ExecutionException && ex.getCause() != null
                                    ? ex.getCause()
                                    : ex;
                    failed(span, measured, thrown.getClass().getSimpleName());
                    throw ex;
                }
            } finally {
                telemetry
                        .duration("porelo.command.duration")
                        .record(Duration.ofNanos(System.nanoTime() - since), measured);
                RunningTelemetry.install(before);
            }
        }
    }

    private static void failed(
            final Span span, final Map<String, Object> measured, final String why) {
        span.failed(why);
        measured.put("error.type", why);
    }

    /** Whether only a help text or the version is asked, at any level: nothing runs then. */
    private static boolean helpAsked(final ParseResult parsed) {
        for (ParseResult at = parsed; at != null; at = at.subcommand()) {
            if (at.isUsageHelpRequested()
                    || at.isVersionHelpRequested()
                    || at.commandSpec().helpCommand()) {
                return true;
            }
        }
        return false;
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
