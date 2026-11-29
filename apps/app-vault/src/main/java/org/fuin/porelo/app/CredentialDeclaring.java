package org.fuin.porelo.app;

import java.io.IOException;
import org.fuin.porelo.core.credential.Credential;
import org.jspecify.annotations.Nullable;

/** Declares readable credential metadata or previews its local and forge checks without writing. */
public final class CredentialDeclaring {
    /** The declaration, optional local source file and preview choice. */
    public record Request(Credential credential, String fromFile, boolean dryRun) {}

    /** What the forge said about the offered credential. */
    public record Identity(String said, boolean refused) {}

    /** The declaration's state and the local action for supplying its value. */
    public record Result(
            @Nullable Credential connection,
            String outcome,
            String storeCommand,
            String identity,
            String detail,
            boolean replaced,
            boolean recorded) {}

    /** Asks a forge about a credential that is locally ready. */
    @FunctionalInterface
    public interface IdentityProbe {
        /** Returns the forge's answer, or null when it cannot be asked. */
        @Nullable Identity ask(Credential credential);
    }

    interface Declarations {
        CredentialDeclarations.Check wouldDeclare(Credential credential);

        void checkPossible(Credential credential);

        boolean replaces(Credential credential);

        void declare(Credential credential) throws IOException;

        CredentialDeclarations.Check check(Credential credential);
    }

    private final Declarations declarations;
    private final IdentityProbe identity;

    /** Uses the machine's declarations and an injected forge identity probe. */
    public CredentialDeclaring(PoreloContext context, IdentityProbe identity) {
        this(
                new Declarations() {
                    private final CredentialDeclarations values =
                            new CredentialDeclarations(context);

                    @Override
                    public CredentialDeclarations.Check wouldDeclare(Credential credential) {
                        return values.wouldDeclare(credential);
                    }

                    @Override
                    public void checkPossible(Credential credential) {
                        CredentialDeclarations.checkPossible(credential);
                    }

                    @Override
                    public boolean replaces(Credential credential) {
                        return context.credentialRegistry().all().stream()
                                .anyMatch(
                                        existing ->
                                                existing.match().equals(credential.match())
                                                        && existing.purpose()
                                                                .equals(credential.purpose()));
                    }

                    @Override
                    public void declare(Credential credential) throws IOException {
                        values.declare(credential);
                    }

                    @Override
                    public CredentialDeclarations.Check check(Credential credential) {
                        return values.check(credential.match(), credential.purpose());
                    }
                },
                identity);
    }

    CredentialDeclaring(Declarations declarations, IdentityProbe identity) {
        this.declarations = declarations;
        this.identity = identity;
    }

    /** Previews without writing, or checks and stores one declaration before reporting it. */
    public Result declare(Request request) throws IOException {
        final Credential declared = CredentialDeclarations.named(request.credential());
        if (request.dryRun()) {
            final var would = declarations.wouldDeclare(declared);
            final var offered = would.credential();
            final Identity answer =
                    offered == null || would.outcome() != CredentialDeclarations.Outcome.READY
                            ? null
                            : identity.ask(offered);
            final boolean refused = answer != null && answer.refused();
            return new Result(
                    offered,
                    refused
                            ? CredentialDeclarations.Outcome.KEY_REFUSED.name()
                            : would.outcome().name(),
                    storeCommand(would, declared, request.fromFile()),
                    answer == null ? "" : answer.said(),
                    answer != null && answer.refused()
                            ? "that host turns this key away: " + answer.said()
                            : would.detail(),
                    false,
                    false);
        }
        declarations.checkPossible(declared);
        final boolean replaced = declarations.replaces(declared);
        declarations.declare(declared);
        final var check = declarations.check(declared);
        return new Result(
                declared,
                check.outcome().name(),
                storeCommand(check, declared, request.fromFile()),
                "",
                check.detail(),
                replaced,
                true);
    }

    /** Keeps the check's action unless the local source file makes it more specific. */
    public static String storeCommand(
            CredentialDeclarations.Check check, Credential declared, @Nullable String fromFile) {
        if (check.outcome() == CredentialDeclarations.Outcome.VAULT_LOCKED) {
            return check.storeCommand();
        }
        return check.storeCommand().isEmpty()
                        || (fromFile != null
                                && (check.outcome() == CredentialDeclarations.Outcome.MISSING_VALUE
                                        || check.outcome()
                                                == CredentialDeclarations.Outcome.EXPIRED))
                ? CredentialDeclarations.storeCommandFor(
                        check.credential() == null ? declared : check.credential(), fromFile)
                : check.storeCommand();
    }
}
