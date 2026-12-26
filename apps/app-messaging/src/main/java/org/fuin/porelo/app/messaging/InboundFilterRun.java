package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.HelperEnvironment;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.wire.BoundedCommand;
import org.fuin.porelo.wire.LimitFactors;

/**
 * How the message filter is run on the way in, shared by every inbound check so each blocks, is
 * handed the factors first and finds its messages where the others do.
 */
final class InboundFilterRun {

    /**
     * The most bytes of memory of the filter over all a task's mailbox holds: twelve messages of
     * the largest size, each full of findings, take close to 1 GiB.
     */
    static final long PASS = 2L << 30;

    private InboundFilterRun() {}

    /**
     * Returns the filter's command for a check area, in blocking mode.
     *
     * @param filter The filter's executable.
     * @param limits The factors of the account that runs it, handed first.
     * @param check The mailbox-shaped tree the message waits in.
     * @param extra Further arguments, after the shared ones.
     * @return The command.
     */
    static Command command(
            final Path filter, final LimitFactors limits, final Path check, final String... extra) {
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                filter.toString(),
                                LimitFactors.OPTION,
                                limits.line(),
                                "--mail",
                                check.toString(),
                                "--blocking",
                                // No settle: what is checked here was put in place by rename.
                                "--stabilityDelayMillis",
                                "0"));
        arguments.addAll(List.of(extra));
        return traced(filter, arguments, BoundedCommand.ADAPTER);
    }

    /**
     * Returns the filter's command with the current trace, recorded under {@code porelo-} and the
     * name of the adapter it is installed as, and behind a bound of memory.
     *
     * @param filter The filter's executable.
     * @param arguments The whole command.
     * @param bytes The most bytes of memory it may take.
     * @return The command.
     * @throws UncheckedIOException If the program that sets the bound is missing.
     */
    static Command traced(final Path filter, final List<String> arguments, final long bytes) {
        final List<String> bounded;
        try {
            bounded = BoundedCommand.of(bytes, arguments);
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex.getMessage(), ex);
        }
        return HelperEnvironment.traced(
                Command.of(bounded), "porelo-" + TransportDirectory.name(filter));
    }

    /**
     * Whether the filter ran to its end: it accepted everything or refused something. One that
     * ended for want of memory did not, though it ends with the code of a refusal.
     *
     * @param result How it ended.
     * @return {@code true} for either ordinary outcome.
     */
    static boolean ran(final CommandResult result) {
        return result.exitCode() == MessageFiltering.ALL_ACCEPTED
                || (result.exitCode() == MessageFiltering.SOMETHING_REFUSED && !exhausted(result));
    }

    /**
     * Says how a filter ended that did not run to its end.
     *
     * @param result How it ended.
     * @return The words, to follow what names the filter.
     */
    static String stopped(final CommandResult result) {
        return exhausted(result)
                ? BoundedCommand.reached(BoundedCommand.boundIn(result.command().arguments()))
                : "stopped with " + result.exitCode();
    }

    /** Whether it says that it met its bound. */
    static boolean exhausted(final CommandResult result) {
        return BoundedCommand.isBounded(result.command().arguments())
                && BoundedCommand.exhausted(result.standardError());
    }

    /**
     * Empties a mailbox's check area, before and after a check, so nothing a crash left is ever
     * taken for this message's verdict.
     *
     * @param mailbox The mailbox whose check area it is.
     * @throws IOException Deleting failed.
     */
    static void clear(final Mailbox mailbox) throws IOException {
        for (final Path directory :
                List.of(
                        mailbox.checkIncoming(),
                        mailbox.checkAccepted(),
                        mailbox.checkRejected(),
                        mailbox.checkFeedback(),
                        mailbox.checkError())) {
            if (!Files.isDirectory(directory)) {
                continue;
            }
            try (Stream<Path> entries = Files.list(directory)) {
                for (final Path entry : entries.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(entry);
                }
            }
        }
    }
}
