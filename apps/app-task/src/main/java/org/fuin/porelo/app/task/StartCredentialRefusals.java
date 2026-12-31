package org.fuin.porelo.app.task;

import java.util.List;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.vault.ProviderSignIn;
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
     * Says the command that gets a task its credential, where a start is refused for want of it.
     *
     * @param command Its arguments after {@code porelo}, or empty when there is nothing to name.
     * @return The sentence, ending in "; ", or empty when there is nothing to name.
     */
    static String nextStep(List<String> command) {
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
     * Returns the one command that gets a task its credential where no agent signs in for it.
     *
     * @param provider The provider chosen, or {@code null}.
     * @param credential The vault entry the credential would be under.
     * @return Its arguments after {@code porelo}, or empty when there is nothing to name.
     */
    static List<String> nextCommand(
            org.fuin.porelo.agent.api.@Nullable ProviderDefinition provider, String credential) {
        if (provider != null && !provider.grant().isEmpty()) {
            return List.of("vault", "authorize", provider.name());
        }
        return credential.isEmpty() ? List.of() : List.of("vault", "put", credential);
    }

    /**
     * Returns the one command that puts a new credential in the place of one that ended: storing a
     * key anew, else the sign-in, never a copy, which would end the same way.
     *
     * @param ended The credential that ended.
     * @param signIn The way to sign in for its provider.
     * @return Its arguments after {@code porelo}.
     */
    static List<String> anew(ProviderCredentials.Held ended, ProviderSignIn signIn) {
        final String provider = ended.record().instance().adapter();
        if (isKey(ended)) {
            return List.of("vault", "put", provider);
        }
        // Of the same kind: without it a key is stored beside the sign-in that ended.
        return signIn.command().isEmpty()
                ? List.of("vault", "put", provider, "--type", ended.record().kind())
                : signIn.command();
    }

    /**
     * Returns the one command that stores a credential of the kind a running task uses: one of
     * another kind is another record, which its broker never reads.
     *
     * @param provider The provider.
     * @param kind The kind the task uses.
     * @param signIn The way to sign in for the provider.
     * @param ended Whether the one it uses ended with nothing to renew it: the broker takes only
     *     another such token in its place, never a sign-in that brings its own renewal.
     * @return Its arguments after {@code porelo}.
     */
    static List<String> anew(String provider, String kind, ProviderSignIn signIn, boolean ended) {
        final List<String> command = signIn.command();
        // An agent's sign-in is kept as 'oauth'; a provider's grant in the kind it had before.
        final boolean granted = command.size() > 1 && "authorize".equals(command.get(1));
        return !command.isEmpty()
                        && (!ended && ProviderCredentials.OAUTH.equals(kind)
                                || granted && ProviderCredentials.ACCESS_TOKEN.equals(kind))
                ? command
                : List.of("vault", "put", provider, "--type", kind);
    }

    /** Returns whether a model credential is a key a person stores, not a sign-in. */
    static boolean isKey(ProviderCredentials.Held held) {
        return ProviderCredentials.API_KEY.equals(held.record().kind());
    }
}
