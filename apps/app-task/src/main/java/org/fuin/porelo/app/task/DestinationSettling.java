package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.app.account.RecordLoan;
import org.fuin.porelo.app.base.Destination;
import org.jspecify.annotations.Nullable;

/**
 * Opens a shut vault where the start reads it and resolves where each credential the start names
 * goes. It writes no destination and adds no undo action: an unlocked vault is the person's doing,
 * as 'porelo vault unlock' is.
 */
final class DestinationSettling implements LaunchStep<DestinationsAsked, DestinationsSettled> {

    /** What the step takes from the launch and from the machine. */
    interface Ports {

        /** Keeps that the start is at its credentials. */
        void atCredentials();

        /**
         * Says whether the agent's own credential is missing or locked.
         *
         * @param agent The agent, or {@code null}.
         * @return {@code true} when it is not present.
         */
        boolean credentialUnavailable(@Nullable InstalledAgent agent);

        /**
         * Opens a shut vault at a terminal.
         *
         * @param needed Whether this start reads the vault.
         */
        void openIfShut(boolean needed);

        /**
         * Refuses an agent whose credential is not ready.
         *
         * @param agent The agent, or {@code null}.
         * @return The refusal, or {@code null} when the credential is ready.
         */
        StartResult.@Nullable Refused credentialRefusal(@Nullable InstalledAgent agent);

        /**
         * Returns the kind of a stored credential.
         *
         * @param name The credential's name.
         * @return The kind, or {@code null} when none is stored or it has none.
         */
        @Nullable String kindOf(String name);

        /**
         * Resolves what a credential is for to a declared destination or provider.
         *
         * @param name What it is for.
         * @param kind The credential's kind.
         * @return The destination, or {@code null} when nothing of that name is declared.
         */
        @Nullable Destination resolve(String name, @Nullable String kind);

        /**
         * Says why a name resolves to nothing although a file declares it.
         *
         * @param name What the credential is for.
         * @return That the file is refused, or {@code null} when nothing declares the name.
         */
        @Nullable String refusal(String name);

        /**
         * Finds the person's credential record a run asks to be lent, and has its token once.
         *
         * @param instance The instance the run names.
         * @return The loan.
         * @throws org.fuin.porelo.core.credential.CredentialRefusal When it cannot be used.
         */
        RecordLoan lent(String instance);

        /**
         * Returns the file in which a destination is declared.
         *
         * @return The file.
         */
        Path destinationsFile();

        /**
         * Gives the task what it may be given of the destinations: a reviewer reads untrusted work
         * and is given none.
         *
         * @param resolved Each credential's name with its destination.
         * @return What the task is given.
         */
        Map<String, Destination> given(Map<String, Destination> resolved);
    }

    private final AgentSelection agentSelection;

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param agentSelection The launch's agent choice.
     * @param ports What it takes from the launch and from the machine.
     */
    DestinationSettling(final AgentSelection agentSelection, final Ports ports) {
        this.agentSelection = agentSelection;
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<DestinationsSettled> run(
            final DestinationsAsked input, final StartNotices notices) {
        final Map<String, String> declaredOrAdded = input.declaredOrAdded();
        final Map<String, Destination> extras = new LinkedHashMap<>();
        // A shut vault is opened here, at a terminal, as 'porelo vault unlock' would: the
        // broker spends its tokens for the task's life. Only where this start reads it; without
        // a terminal the refusals below stay as they were.
        ports.atCredentials();
        ports.openIfShut(
                !declaredOrAdded.isEmpty()
                        || input.mcpServers().values().stream()
                                .map(name -> ports.resolve(name, null))
                                .anyMatch(each -> each != null && each.takesKey())
                        || ports.credentialUnavailable(agentSelection.select(input.agents())));
        // Unlocking can reveal a refused kind that the early check could not read.
        final StartResult.Refused credential =
                ports.credentialRefusal(agentSelection.select(input.agents()));
        if (credential != null) {
            return new StepOutcome.Refused<>(credential);
        }
        final Map<String, String> all = new LinkedHashMap<>(declaredOrAdded);
        all.putAll(input.mcpServers());
        for (final Map.Entry<String, String> named : all.entrySet()) {
            final boolean server = input.mcpServers().containsKey(named.getKey());
            if (!server && RecordLoan.asked(named.getValue())) {
                // Asked again here, right before its broker: the record may have changed since.
                final TaskLoans.Refused unlent =
                        TaskLoans.refused(
                                named.getKey(),
                                () ->
                                        extras.put(
                                                named.getKey(),
                                                Destination.lent(ports.lent(named.getValue()))));
                if (unlent != null) {
                    return new StepOutcome.Refused<>(unlent.start());
                }
                continue;
            }
            final Destination destination =
                    ports.resolve(named.getValue(), server ? null : ports.kindOf(named.getKey()));
            if (destination == null) {
                final String refusal = ports.refusal(named.getValue());
                return new StepOutcome.Refused<>(
                        new StartResult.Refused(
                                StartRefusal.CREDENTIAL_REFUSED,
                                java.util.List.of(
                                        (server
                                                        ? "the project names MCP server '"
                                                        : "the project names credential '")
                                                + named.getKey()
                                                + "' for '"
                                                + named.getValue()
                                                + "', and "
                                                + (refusal != null
                                                        ? refusal
                                                        : "no destination or provider of that name is declared here"),
                                        refusal != null
                                                ? "nothing was created; run 'porelo doctor' and"
                                                        + " do what it says about that file"
                                                : "nothing was created; declare it in "
                                                        + ports.destinationsFile()
                                                        + ", or correct the project file"),
                                false));
            }
            if (destination.mcp() != server) {
                // Asked again here, since every start comes through here, right before its gateway.
                return new StepOutcome.Refused<>(
                        new StartResult.Refused(
                                StartRefusal.CREDENTIAL_REFUSED,
                                java.util.List.of(
                                        "'"
                                                + named.getKey()
                                                + "' is for '"
                                                + named.getValue()
                                                + (server
                                                        ? "', which is no MCP server, so it cannot stand"
                                                                + " under 'mcp_servers'"
                                                        : "', which is an MCP server; the project file"
                                                                + " names it under 'mcp_servers'"),
                                        "nothing was created; correct the project file"),
                                false));
            }
            extras.put(named.getKey(), destination);
        }
        if (agentSelection.select(input.agents()) == null) {
            // Without an agent there is nobody to call a server.
            extras.keySet().removeAll(input.mcpServers().keySet());
        }
        return new StepOutcome.GoOn<>(
                new DestinationsSettled(
                        ports.given(java.util.Collections.unmodifiableMap(extras))));
    }
}
