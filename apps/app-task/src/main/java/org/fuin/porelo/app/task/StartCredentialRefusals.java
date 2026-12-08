package org.fuin.porelo.app.task;

import java.util.List;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;

/**
 * Says what a refused credential answers with: its exit code and reason, whether a mode is refused
 * for want of one, and the command a refusal names to get it.
 */
final class StartCredentialRefusals {
    private StartCredentialRefusals() {}

    /**
     * Returns the exit code a refusal answers with.
     *
     * @param refusal Why the credentials are refused, or {@code null} when they are ready.
     * @return The refusal's exit code, or 69 where there is none.
     */
    static int codeOf(@Nullable StartRefusal refusal) {
        return refusal == null ? 69 : refusal.exitCode();
    }

    /**
     * Returns why a refused credential refuses, from what the check recorded of it.
     *
     * @param credential What was recorded, or {@code null}.
     * @return The reason.
     */
    static StartRefusal reasonOf(TaskLaunch.@Nullable CredentialRefusal credential) {
        if (credential == null) {
            return StartRefusal.CREDENTIAL_REFUSED;
        }
        return credential.locked() ? StartRefusal.VAULT_LOCKED : StartRefusal.SIGN_IN_NEEDED;
    }

    /**
     * Returns whether a credential that cannot be had refuses the start.
     *
     * @param mode The mode asked for.
     * @return Whether it does.
     */
    static boolean refusesWithoutCredential(TaskMode mode) {
        return mode == TaskMode.UNATTENDED || mode == TaskMode.AGENT;
    }

    /**
     * Returns the one command that gets a task its credential, said where a start is refused for
     * want of it.
     *
     * @param agent The agent's name, or {@code null} when none is installed.
     * @param logsIn Whether the agent declares a login of its own.
     * @param provider The provider chosen, or {@code null}.
     * @param credential The vault entry the credential would be under.
     * @return The sentence, ending in "; ", or empty when there is nothing to name.
     */
    static String nextStep(
            @Nullable String agent,
            boolean logsIn,
            org.fuin.porelo.agent.api.@Nullable ProviderDefinition provider,
            String credential) {
        final List<String> command = nextCommand(agent, logsIn, provider, credential);
        if (command.isEmpty()) {
            return "";
        }
        final String said = "'porelo " + String.join(" ", command) + "'";
        return switch (command.get(1)) {
            case "authorize" -> "Grant it first with " + said + "; ";
            case "login" -> "Sign in first with " + said + "; ";
            default -> "Store its key first with " + said + "; ";
        };
    }

    /**
     * Returns the one command that gets a task its credential, as {@link #nextStep} says it, as
     * arguments.
     *
     * @param agent The agent's name, or {@code null} when none is installed.
     * @param logsIn Whether the agent declares a login of its own.
     * @param provider The provider chosen, or {@code null}.
     * @param credential The vault entry the credential would be under.
     * @return Its arguments after {@code porelo}, or empty when there is nothing to name.
     */
    static List<String> nextCommand(
            @Nullable String agent,
            boolean logsIn,
            org.fuin.porelo.agent.api.@Nullable ProviderDefinition provider,
            String credential) {
        if (provider != null && !provider.grant().isEmpty()) {
            return List.of("vault", "authorize", provider.name());
        }
        if (agent != null && logsIn) {
            return List.of("vault", "login", agent);
        }
        return credential.isEmpty() ? List.of() : List.of("vault", "put", credential);
    }
}
