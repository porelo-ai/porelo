package org.fuin.porelo.app.gate;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.AdapterRows;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.contracts.base.Json;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** Lists installed adapters and their descriptions. */
@Command(
        name = "list",
        mixinStandardHelpOptions = true,
        description = "Lists installed adapters and their services.")
public class ForgeListCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Option(names = "--json", description = "Lists adapter descriptions as JSON.")
    private boolean json;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final List<ForgeAdapters.Described> described =
                ForgeAdapters.of(context).described(context.limits().machines(DESCRIBE_WAIT));
        if (json) {
            final List<Map<String, Object>> rows = new ArrayList<>();
            for (final ForgeAdapters.Described adapter : described) {
                final Map<String, Object> row = new LinkedHashMap<>();
                row.put("adapter", adapter.name());
                row.put("builtIn", adapter.builtIn());
                row.put(
                        "description",
                        adapter.description() == null
                                ? null
                                : AdapterRows.of(adapter.description()));
                if (adapter.refused() != null) row.put("refused", adapter.refused());
                rows.add(row);
            }
            out.println(Json.write(Map.of("adapters", rows)));
        } else {
            for (final ForgeAdapters.Described adapter : described) out.println(line(adapter));
        }
        out.flush();
        return 0;
    }

    /** How long one adapter may take to describe itself. */
    public static final java.time.Duration DESCRIBE_WAIT = java.time.Duration.ofSeconds(10);

    /**
     * Returns one adapter's line: its services with the functions it serves and the credential
     * kinds each takes, and where its instances host git; or why it is refused.
     */
    static String line(final ForgeAdapters.Described adapter) {
        final String name = adapter.name() + (adapter.builtIn() ? " (built in)" : "");
        final org.fuin.porelo.wire.adapter.AdapterDescription description = adapter.description();
        if (description == null) {
            return "adapter   " + name + " refused: " + adapter.refused();
        }
        final List<String> parts = new ArrayList<>();
        for (final org.fuin.porelo.wire.adapter.AdapterDescription.Service service :
                description.services()) {
            parts.add(
                    service.name()
                            + " "
                            + service.contract()
                            + " "
                            + service.version()
                            + "."
                            + service.minor()
                            + " "
                            + String.join(", ", service.functions())
                            + " (takes "
                            + String.join(", ", service.credentialKinds())
                            + ")");
        }
        if (!description.gitAddresses().isEmpty()) {
            parts.add("git at " + String.join(", ", description.gitAddresses()));
        }
        return "adapter   " + name + ": " + String.join("; ", parts);
    }
}
