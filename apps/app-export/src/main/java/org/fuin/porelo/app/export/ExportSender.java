package org.fuin.porelo.app.export;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.kernel.BackgroundPass;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * The daemon's pass that sends the event log's lines about tasks to the destinations a person named
 * in the command line, one batch of each signal in turn.
 *
 * <p>It only reads the log, so a collector that does not answer holds up no task. A position moves
 * after the collector's answer alone: an answer lost on its way, or with {@code porelod}'s end, has
 * that batch sent again. It is apart from Porelo's own telemetry and reads no setting of it.
 */
public final class ExportSender implements AutoCloseable {

    /** How often the settings and the log are looked at. */
    private static final Duration INTERVAL = Duration.ofSeconds(5);

    /**
     * What the pass works with.
     *
     * @param log The event log.
     * @param file The event log's file, whose change is looked for.
     * @param settings The destinations.
     * @param positions How far each is.
     * @param collectors What takes a destination's batches.
     * @param limits The factors its waits follow.
     * @param nanos A clock that only goes on.
     * @param said Where a person reads what stops it, one line each.
     */
    record Parts(
            EventLog log,
            Path file,
            ExportSettings settings,
            ExportPositions positions,
            Function<ExportDestination, ExportCollector> collectors,
            LimitFactors limits,
            LongSupplier nanos,
            Consumer<String> said) {

        static Parts of(final PoreloContext context, final Consumer<String> said) {
            return new Parts(
                    EventLog.of(context),
                    context.paths().eventLog(),
                    ExportSettings.of(context.paths()),
                    ExportPositions.of(context.paths()),
                    ExportCollector::of,
                    context.limits(),
                    System::nanoTime,
                    said);
        }
    }

    /** What a signal's turn means for the pass. */
    private enum Turn {
        MORE,
        OVER,
        SILENT
    }

    private final Parts parts;

    private final Map<ExportDestination, Map<String, ExportFlow<?>>> flows = new HashMap<>();

    /**
     * What was said last of each signal of each destination, and under "" of the files, so it is
     * said once.
     */
    private final Map<String, String> told = new HashMap<>();

    /** Every kept position; {@code null} until the file was read. */
    private @Nullable Map<String, Map<String, ExportProgress>> positions;

    /** The positions the file does not hold yet: nothing is sent until it does. */
    private boolean unkept;

    private volatile boolean running = true;

    private volatile @Nullable Thread thread;

    /**
     * Constructor.
     *
     * @param context The account.
     * @param said Where what stops it is said, one line each.
     */
    public ExportSender(final PoreloContext context, final Consumer<String> said) {
        this(Parts.of(context, said));
    }

    ExportSender(final Parts parts) {
        this.parts = parts;
    }

    /** Starts it, on a thread of its own. */
    public void start() {
        thread =
                BackgroundPass.start(
                        "porelo-export",
                        () -> {
                            while (running) {
                                if (pass()) {
                                    continue;
                                }
                                try {
                                    Thread.sleep(parts.limits().polling(INTERVAL));
                                } catch (final InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                    return;
                                }
                            }
                        });
    }

    /** Ends it at once; a send under way is broken off and moves no position. */
    @Override
    public void close() {
        running = false;
        final Thread started = thread;
        if (started != null) {
            started.interrupt();
        }
    }

    /**
     * Gives each destination one turn.
     *
     * @return Whether one may have more to send at once.
     */
    boolean pass() {
        final List<ExportDestination> destinations;
        try {
            destinations = parts.settings().destinations();
            flows.keySet().retainAll(destinations);
            if (positions == null) {
                positions = new LinkedHashMap<>(parts.positions().read());
            }
            final Set<String> there =
                    destinations.stream().map(ExportDestination::id).collect(Collectors.toSet());
            told.keySet()
                    .removeIf(about -> !about.isEmpty() && !there.contains(about.split(" ")[0]));
            if (unkept || !there.containsAll(positions.keySet())) {
                keep(positions, destinations);
            }
        } catch (final IOException | RuntimeException ex) {
            say("", "no task record is sent: " + ex.getMessage());
            return false;
        }
        told.remove("");
        boolean more = false;
        for (final ExportDestination destination : destinations) {
            for (final ExportSignal<?> signal : ExportSignal.ALL) {
                if (Thread.currentThread().isInterrupted()) {
                    return false;
                }
                if (!signal.goesTo(destination)) {
                    continue;
                }
                final Turn turn = turn(destination, signal, destinations, positions);
                more |= turn == Turn.MORE;
                if (turn == Turn.SILENT) {
                    // Its other signals would wait for the same silence: they go in the next pass.
                    break;
                }
            }
        }
        return more && !unkept;
    }

    private <T> Turn turn(
            final ExportDestination destination,
            final ExportSignal<T> signal,
            final List<ExportDestination> all,
            final Map<String, Map<String, ExportProgress>> kept) {
        if (unkept) {
            return Turn.OVER;
        }
        final ExportFlow<?> flow =
                flows.computeIfAbsent(destination, added -> new HashMap<>())
                        .computeIfAbsent(
                                signal.word(),
                                word ->
                                        new ExportFlow<>(
                                                destination,
                                                ExportPositions.of(kept, destination, word),
                                                parts.log(),
                                                parts.file(),
                                                signal,
                                                parts.collectors().apply(destination),
                                                parts.limits(),
                                                parts.nanos()));
        if (flow.waits()) {
            return Turn.OVER;
        }
        final ExportProgress before = flow.progress();
        final boolean more;
        try {
            more = flow.turn();
        } catch (final IOException | RuntimeException ex) {
            flow.stop();
            say(destination, signal, String.valueOf(ex.getMessage()));
            return Turn.OVER;
        }
        final ExportProgress after = flow.progress();
        final ExportProgress.Refusal last = after.last();
        if (flow.waits() && last != null) {
            say(destination, signal, "the collector answered: " + last.said());
        } else if (!after.done().equals(before.done())) {
            told.remove(about(destination, signal));
        }
        if (!after.equals(before)) {
            final Map<String, ExportProgress> signals =
                    new LinkedHashMap<>(kept.getOrDefault(destination.id(), Map.of()));
            signals.put(signal.word(), after);
            kept.put(destination.id(), signals);
            unkept = true;
            try {
                keep(kept, all);
            } catch (final IOException ex) {
                say("", "no task record is sent, its position cannot be kept: " + ex.getMessage());
            }
        }
        if (flow.waits() && last != null && last.status() == 0) {
            return Turn.SILENT;
        }
        return more ? Turn.MORE : Turn.OVER;
    }

    private void keep(
            final Map<String, Map<String, ExportProgress>> kept,
            final List<ExportDestination> destinations)
            throws IOException {
        kept.keySet().retainAll(destinations.stream().map(ExportDestination::id).toList());
        // An interrupted thread cannot write; the collector's answer has to be kept all the same.
        final boolean interrupted = Thread.interrupted();
        try {
            parts.positions().write(kept);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        unkept = false;
    }

    private void say(
            final ExportDestination destination, final ExportSignal<?> signal, final String why) {
        say(
                about(destination, signal),
                "task records for "
                        + destination.address()
                        + " wait as "
                        + signal.word()
                        + ": "
                        + why);
    }

    private static String about(final ExportDestination destination, final ExportSignal<?> signal) {
        return destination.id() + " " + signal.word();
    }

    private void say(final String about, final String line) {
        if (!line.equals(told.put(about, line))) {
            parts.said().accept(TerminalText.line(line));
        }
    }
}
