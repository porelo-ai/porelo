package org.fuin.porelo.app.export;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.TerminalText;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/** Shows where task records go and what waits. */
@Command(
        name = "status",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description =
                "Shows each collector with what it gets, the last line sent, what waits since when,"
                        + " what it refused and its last refusal.")
public class ExportStatusCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final List<ExportStatus.Row> rows;
        try {
            rows = ExportStatus.rows(context);
        } catch (final IOException ex) {
            final PrintWriter err = spec.commandLine().getErr();
            err.println(
                    "porelo: no task record is sent: "
                            + TerminalText.line(String.valueOf(ex.getMessage())));
            err.flush();
            return ExportAddCommand.FILES;
        }
        if (rows.isEmpty()) {
            out.println("No task records are sent.");
        }
        rows.forEach(row -> print(out, row));
        out.flush();
        return 0;
    }

    private static void print(final PrintWriter out, final ExportStatus.Row row) {
        out.println(TerminalText.line(row.destination().address().toString()));
        line(
                out,
                "kinds",
                String.join(
                        ", ",
                        row.destination().kinds().stream()
                                .sorted()
                                .map(ExportKind::word)
                                .toList()));
        line(
                out,
                "projects",
                TerminalText.line(String.join(", ", new TreeSet<>(row.destination().projects()))));
        for (final ExportStatus.Signal signal : row.signals()) {
            final ExportProgress progress = signal.progress();
            line(
                    out,
                    signal.word(),
                    (progress.sent() == 0
                                    ? "nothing sent yet"
                                    : "sent up to line " + progress.sent())
                            + ", "
                            + (signal.stopped() != null
                                    ? "stopped: " + TerminalText.line(signal.stopped())
                                    : waiting(signal.waiting())));
            line(out, "  refused", String.valueOf(progress.refused()));
            final ExportProgress.Refusal last = progress.last();
            if (last != null) {
                line(out, "  last no", last.at() + " " + TerminalText.line(last.said()));
            }
        }
    }

    private static String waiting(final List<? extends ExportLine<?>> lines) {
        if (lines.isEmpty()) {
            return "nothing waits";
        }
        final ExportLine<?> first = lines.getFirst();
        return lines.size()
                + (lines.size() == 1 ? " waits" : " wait")
                + " from line "
                + first.mark().number()
                + " on since "
                + first.at();
    }

    private static void line(final PrintWriter out, final String name, final String value) {
        out.printf("  %-10s %s%n", name, value);
    }
}
