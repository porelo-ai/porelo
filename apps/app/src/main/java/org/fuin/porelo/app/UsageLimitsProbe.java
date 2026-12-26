package org.fuin.porelo.app;

import java.util.List;
import org.fuin.porelo.agent.api.AgentContracts;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.Probe;
import org.fuin.porelo.core.process.AdapterCalls;

/**
 * Says which installed agents cannot tell Porelo that a usage limit is reached: those whose
 * describe leaves {@code read-usage} out, as {@code porelo agents --verbose} shows it. A program
 * that starts tasks cannot hold back a start for their limits. Public for the test that installs an
 * agent, in another package.
 */
public final class UsageLimitsProbe {

    /** The line's name. */
    static final String NAME = "usage limits";

    private UsageLimitsProbe() {}

    /**
     * Asks the installed agents.
     *
     * @param context The machine.
     * @return The probe.
     */
    public static Probe of(final PoreloContext context) {
        try (InstalledAgents agents =
                InstalledAgents.traced(
                        AgentDirectory.standard(context.paths().xdg().data()),
                        context.paths().xdg().runtime(),
                        context.limits(),
                        AdapterCalls::to)) {
            return of(
                    agents.all().stream().map(UsageLimitsProbe::name).toList(),
                    agents.all().stream()
                            .filter(agent -> !readsUsage(agent))
                            .map(UsageLimitsProbe::name)
                            .toList());
        } catch (final RuntimeException ex) {
            return Probe.unknown(
                    NAME, "the installed agents cannot be asked", "porelo agents --verbose");
        }
    }

    /**
     * Says it from names alone.
     *
     * @param installed Every installed agent's name.
     * @param silent The names of those that do not offer {@code read-usage}.
     * @return The probe: always ok, since an agent that reports no limit is its maker's choice.
     */
    static Probe of(final List<String> installed, final List<String> silent) {
        if (installed.isEmpty()) {
            return Probe.ok(NAME, "no agent installed");
        }
        if (silent.isEmpty()) {
            return Probe.ok(NAME, "reported by every installed agent");
        }
        return Probe.ok(NAME, "not reported by " + String.join(", ", silent));
    }

    private static boolean readsUsage(final InstalledAgent agent) {
        return agent.description()
                .service(AgentContracts.AGENT.service())
                .map(service -> service.functions().contains("read-usage"))
                .orElse(false);
    }

    private static String name(final InstalledAgent agent) {
        return org.fuin.porelo.app.cli.TerminalText.line(agent.name());
    }
}
