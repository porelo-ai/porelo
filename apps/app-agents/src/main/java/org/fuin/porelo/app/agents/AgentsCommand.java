package org.fuin.porelo.app.agents;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Callable;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.AdapterCalls;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Lists the agents installed on this machine.
 *
 * <p>Note what this class does not contain: the name of a single agent. It scans a directory,
 * starts whatever it finds and asks each one to describe itself. An agent installed after this
 * binary was built appears here without this file changing.
 */
@Command(
        name = "agents",
        mixinStandardHelpOptions = true,
        description = "Lists the agents installed on this machine.")
public class AgentsCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Option(names = "--verbose", description = "Also show what each agent needs to reach.")
    private boolean verbose;

    @Option(
            names = "--directory",
            paramLabel = "<path>",
            description = "Extra directory to scan, before the standard ones.")
    private @Nullable Path directory;

    @Option(
            names = "--supply-chain",
            description = "Show what each agent installs, and whether it can be verified.")
    private boolean supplyChain;

    @Option(
            names = "--json",
            description =
                    "Prints one JSON object: the vault's state, and each agent with the entry it signs"
                            + " in under, how its sign-in works and whether the vault holds it.")
    private boolean json;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    private void supplyChain(PrintWriter out, InstalledAgent agent) {

        final var definition = agent.definition();
        out.println(
                "             installs: "
                        + (definition.version() == null ? "nothing" : definition.version()));

        for (final var artifact : definition.artifacts()) {
            out.println("               " + artifact.target());
            out.println("                 from   " + artifact.url());
            if (artifact.unverified()) {
                // Named rather than merely omitted: an operator auditing this needs the gaps to
                // stand out, not to be inferred from a missing line.
                out.println("                 sha256 UNVERIFIED - " + artifact.reason());
            } else {
                out.println("                 sha256 " + artifact.sha256());
            }
        }
    }

    @Override
    public Integer call() {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        final XdgPaths xdg = context.paths().xdg();
        final AgentDirectory locations =
                directory == null
                        ? AgentDirectory.standard(xdg.data())
                        : new AgentDirectory(
                                java.util.stream.Stream.concat(
                                                java.util.stream.Stream.of(directory),
                                                AgentDirectory.standard(xdg.data())
                                                        .locations()
                                                        .stream())
                                        .toList());

        final java.util.Map<String, org.fuin.porelo.agent.api.ProviderDefinition> providers =
                org.fuin.porelo.agent.api.ProviderDirectory.standard(xdg.data()).all();

        try (InstalledAgents agents =
                InstalledAgents.traced(
                        locations, xdg.runtime(), context.limits(), AdapterCalls::to)) {

            if (json) {
                out.println(
                        org.fuin.porelo.contracts.base.Json.write(
                                signIns(agents, locations, providers)));
                out.flush();
                reportFailures(agents, err);
                return agents.failures().isEmpty() ? 0 : 1;
            }
            if (agents.size() == 0 && agents.failures().isEmpty()) {
                out.println("no agents installed. Looked in:");
                locations.locations().forEach(path -> out.println("  " + path));
                out.flush();
                return 0;
            }

            err.flush();
            if (agents.size() > 0) {
                out.printf("%-12s %-16s %-22s %s%n", "NAME", "BINARY", "LABEL", "FROM");
                for (final InstalledAgent agent : agents.all()) {
                    out.printf(
                            "%-12s %-16s %-22s %s%n",
                            agent.name(),
                            agent.definition().binary(),
                            agent.definition().label(),
                            agent.executable());
                    if (verbose) {
                        for (final var service : agent.description().services()) {
                            out.println(serviceLine(service));
                        }
                        out.println("             found by: " + agent.executable());
                        // The address the guard recognises. Somebody looking at a commit and
                        // wondering whether a person or an agent wrote it has nowhere else to find
                        // out, now that a pre-push hook decides on exactly this.
                        out.println(
                                "             commits: "
                                        + agent.definition().gitIdentity().name()
                                        + " <"
                                        + agent.definition().gitIdentity().email()
                                        + ">");
                        // What Porelo's commit hook runs for the trailer lines those commits carry.
                        final java.util.List<String> trailer =
                                agent.definition().commitTrailerArguments();
                        out.println(
                                "             trailer: "
                                        + (trailer == null
                                                ? "none - its commits carry no trailer of its own"
                                                : String.join(" ", trailer)));
                        out.println(
                                "             domains: "
                                        + String.join(", ", agent.definition().allowedDomains()));
                        if (agent.definition().provider() != null) {
                            out.println(
                                    "             speaks:  "
                                            + agent.definition().provider().dialect());
                            for (final var entry : providers.entrySet()) {
                                if (agent.definition().provider().canDrive(entry.getValue())) {
                                    out.println(
                                            "             provider:"
                                                    + (entry.getKey()
                                                                    .equals(
                                                                            agent.definition()
                                                                                    .provider()
                                                                                    .defaultProvider())
                                                            ? " " + entry.getKey() + " (default)"
                                                            : " " + entry.getKey())
                                                    + " -> "
                                                    + entry.getValue().upstreamHost()
                                                    + " (the credential is swapped in on the way out)");
                                }
                            }
                        }
                        if (!agent.definition().refusedDomains().isEmpty()) {
                            // Shown so that a blocked connection is something the operator was told
                            // about, rather than something they find in a drop log.
                            out.println(
                                    "             refused: "
                                            + String.join(
                                                    ", ", agent.definition().refusedDomains()));
                        }
                        out.println(
                                "             resume:  "
                                        + (agent.definition().supportsResume() ? "yes" : "no"));
                        out.println(
                                "             subagents: "
                                        + (agent.definition().subagents()
                                                        == org.fuin.porelo.agent.api.SubagentLimit
                                                                .COUNT
                                                ? "a count, at the same time"
                                                : "off only - started only for a task that allows none"));
                        // What --effort takes for it, in the agent's own words.
                        out.println(
                                "             efforts: "
                                        + (agent.definition().effort().values().isEmpty()
                                                ? "none - it takes no --effort"
                                                : String.join(
                                                        ", ",
                                                        agent.definition().effort().values())));
                        agent.definition()
                                .models()
                                .providers()
                                .forEach(
                                        (provider, models) -> {
                                            out.println("             models (" + provider + "):");
                                            models.forEach(
                                                    model ->
                                                            out.println(
                                                                    "               "
                                                                            + model.id()
                                                                            + " - "
                                                                            + model.name()));
                                        });
                        // What a check waits for once the agent is attached, and for how long. Said
                        // when it is absent too: then whether it reached work cannot be told.
                        final org.fuin.porelo.agent.api.ReadyMarker ready =
                                agent.definition().ready();
                        out.println(
                                "             ready:   "
                                        + (ready == null
                                                ? "not declared in the agent's package, so Porelo does not tell when it reached work"
                                                : "\""
                                                        + ready.text()
                                                        + "\""
                                                        + (ready.withinSeconds() == null
                                                                ? ""
                                                                : " within "
                                                                        + ready.withinSeconds()
                                                                        + "s")));
                        // What waiting for a person looks like, counted rather than quoted: the
                        // wording is the agent's, and a count says enough to see whether there is
                        // any.
                        final org.fuin.porelo.agent.api.Waiting waiting =
                                agent.definition().waiting();
                        out.println(
                                "             waiting: "
                                        + (waiting == null
                                                ? "not declared in the agent's package, so Porelo does not tell when it waits for a person"
                                                : waiting.screen().size()
                                                        + " screen rule(s)"
                                                        + (waiting.lastMessage() == null
                                                                ? ""
                                                                : ", and where a run's last message is")));
                    }
                    if (supplyChain) {
                        supplyChain(out, agent);
                    }
                }
                out.flush();
            }

            // On standard output and not an error: nothing here is broken. A second binary claiming
            // a name that is already taken means the agent runs and somebody cannot see which copy
            // they are getting - worth saying, and not worth a non-zero exit on a machine where
            // everything works.
            agents.ignored()
                    .forEach(
                            (hidden, running) -> {
                                out.println("ignored   " + hidden);
                                out.println(
                                        "          "
                                                + running
                                                + " claimed the same name first and runs");
                            });
            out.flush();

            reportFailures(agents, err);
            return agents.failures().isEmpty() ? 0 : 1;
        }
    }

    private Map<String, Object> signIns(
            InstalledAgents agents,
            AgentDirectory locations,
            Map<String, org.fuin.porelo.agent.api.ProviderDefinition> providers) {
        final java.util.List<AgentSignIns.Found> found =
                agents.all().stream()
                        .map(
                                agent ->
                                        new AgentSignIns.Found(
                                                agent.definition(), agent.executable()))
                        .toList();
        return AgentSignIns.report(
                found, providers, context.vault().exists(), ProviderViews.readable(context));
    }

    private static void reportFailures(InstalledAgents agents, PrintWriter err) {
        // Reported rather than thrown: one broken package must not make the machine look as
        // though it has no agents.
        for (final Map.Entry<String, String> failure : agents.failures().entrySet()) {
            err.println(
                    "porelo: "
                            + failure.getKey()
                            + " is installed but unusable: "
                            + failure.getValue());
        }
        err.flush();
    }

    /**
     * Returns one service's line of {@code --verbose}: its name, contract, major and minor and the
     * functions the agent serves.
     *
     * @param service The service as the agent describes it.
     * @return The line, with the agent's text made safe to show.
     */
    static String serviceLine(
            final org.fuin.porelo.wire.adapter.AdapterDescription.Service service) {
        return org.fuin.porelo.wire.AdapterWords.shown(
                "             service: "
                        + service.name()
                        + " "
                        + service.contract()
                        + " "
                        + service.version()
                        + "."
                        + service.minor()
                        + " functions: "
                        + String.join(", ", service.functions()));
    }
}
