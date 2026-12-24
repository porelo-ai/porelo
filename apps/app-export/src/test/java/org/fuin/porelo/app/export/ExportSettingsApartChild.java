package org.fuin.porelo.app.export;

import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.testing.FakeCommandRunner;

/**
 * A program of its own, since only one's own environment is one a test can set: it records a span
 * as Porelo does and lets the export pass over one line about a task.
 *
 * <p>Arguments: its home and, for a destination, that one's address.
 */
final class ExportSettingsApartChild {

    private ExportSettingsApartChild() {}

    public static void main(final String... arguments) throws Exception {
        final Path home = Path.of(arguments[0]);
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(name -> null, home), home.resolve("bin")),
                                all -> 0)
                        .readingAccount();
        if (arguments.length > 1) {
            ExportSettings.of(context.paths())
                    .add(
                            new ExportDestination(
                                    "a",
                                    URI.create(arguments[1]),
                                    Set.of(ExportKind.LIFECYCLE),
                                    Set.of("alpha"),
                                    ExportMark.NONE,
                                    java.time.Instant.EPOCH));
        }
        EventLog.of(context)
                .append(
                        EventLog.RUN_STARTED,
                        "alpha",
                        "porelo-alpha_one",
                        "run started",
                        "5".repeat(32),
                        Map.of());
        try (Telemetry own = Telemetry.process("porelo", "1", System.getenv());
                Span span = own.span("own-work").start()) {
            span.put("porelo.command", "own-work");
        }
        final ExportSender sender = new ExportSender(context, System.err::println);
        while (sender.pass()) {
            // Goes on until nothing is left.
        }
    }
}
