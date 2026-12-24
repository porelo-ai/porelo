package org.fuin.porelo.app.export;

import java.io.IOException;
import java.io.PrintWriter;
import java.net.URI;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.telemetry.Telemetry;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** Adds a collector that gets task records. */
@Command(
        name = "add",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description =
                "Sends the chosen kinds of lines about the tasks of the named projects to a"
                        + " collector, from now on.")
public class ExportAddCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** A file cannot be read or written. */
    static final int FILES = 74;

    @Parameters(
            index = "0",
            paramLabel = "ADDRESS",
            description =
                    "The collector's address for OTLP over HTTP, http or https, without a user, a"
                            + " query or a fragment.")
    private String address;

    @Option(
            names = "--kind",
            required = true,
            paramLabel = "KIND",
            description =
                    "lifecycle: when tasks were made, stopped and removed and their runs began and"
                            + " ended. numbers: what each run used. Give it once for each.")
    private List<String> kinds;

    @Option(
            names = "--project",
            required = true,
            paramLabel = "PROJECT",
            description = "A project whose tasks are sent. Give it once for each.")
    private List<String> projects;

    @Option(
            names = "--from",
            paramLabel = "NUMBER",
            description = "Sends older lines too, from the event log's line of this number on.")
    private @Nullable Long from;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final URI collector = Telemetry.address(address);
        if (collector == null) {
            // Not repeated, since it may hold a secret.
            return refused(
                    64,
                    "the address is no http or https address without a user, a query and a"
                            + " fragment");
        }
        final Set<ExportKind> chosen = EnumSet.noneOf(ExportKind.class);
        for (final String word : kinds) {
            final ExportKind kind = ExportKind.named(word);
            if (kind == null) {
                return refused(64, "--kind takes lifecycle or numbers, not '" + word + "'");
            }
            chosen.add(kind);
        }
        if (projects.stream().anyMatch(String::isBlank)) {
            return refused(64, "--project takes a project's name");
        }
        try {
            final ExportMark start = start();
            if (start == null) {
                return refused(64, "--from " + from + " is no line of the event log");
            }
            final ExportDestination added =
                    new ExportDestination(
                            UUID.randomUUID().toString(),
                            collector,
                            chosen,
                            Set.copyOf(projects),
                            start,
                            Instant.now());
            if (!ExportSettings.of(context.paths()).add(added)) {
                return refused(
                        64,
                        collector
                                + " is there already; 'porelo telemetry export remove "
                                + collector
                                + "' first");
            }
            final PrintWriter out = spec.commandLine().getOut();
            out.println(
                    collector
                            + " gets "
                            + String.join(", ", chosen.stream().map(ExportKind::word).toList())
                            + " of "
                            + String.join(", ", new TreeSet<>(added.projects()))
                            + " from line "
                            + (start.number() + 1)
                            + " on, while porelod runs");
            out.flush();
            return 0;
        } catch (final IOException ex) {
            return refused(FILES, String.valueOf(ex.getMessage()));
        }
    }

    /** The line it starts behind, or {@code null} when {@code --from} names none. */
    private @Nullable ExportMark start() throws IOException {
        final EventLog log = EventLog.of(context);
        if (from == null) {
            final List<Map<String, Object>> lines = log.after(0);
            return lines.isEmpty() ? ExportMark.NONE : ExportLine.mark(lines.getLast());
        }
        final List<Map<String, Object>> lines = log.after(Math.max(0, from - 2));
        if (lines.stream().noneMatch(line -> ExportLine.mark(line).number() == from)) {
            return null;
        }
        if (from == 1) {
            return ExportMark.NONE;
        }
        final ExportMark before = ExportLine.mark(lines.getFirst());
        return before.number() == from - 1 ? before : null;
    }

    private int refused(final int code, final String why) {
        final PrintWriter err = spec.commandLine().getErr();
        err.println("porelo: " + why);
        err.flush();
        return code;
    }
}
