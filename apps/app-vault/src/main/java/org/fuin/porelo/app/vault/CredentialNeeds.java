package org.fuin.porelo.app.vault;

import java.util.List;
import java.util.Set;
import org.fuin.porelo.app.account.CredentialReadiness;
import org.fuin.porelo.app.account.GitCredentialNames;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.Credential.Instance;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.jspecify.annotations.Nullable;

/**
 * Answers which credential a need would use and whether it would work, without any network call.
 *
 * <p>For now the lookup goes through {@link CredentialRegistry#forUrl}: the need is mapped to the
 * instance whose adapter covers its address, then answered from the record that covers that
 * address. Nothing but this class maps a need to a record, so a lookup by instance, holder, account
 * and kind replaces it in one place.
 */
public final class CredentialNeeds {

    /**
     * What something needs a credential for. Exactly one of {@code instance} and {@code address} is
     * given.
     *
     * @param instance The instance, or {@code null}.
     * @param address A repository's address, or {@code null}.
     * @param service The service the credential is used with.
     * @param function The function of that service, or {@code null} for the whole service.
     * @param holder Whose credential it must be.
     * @param account The login it must be, or {@code null}.
     * @param kind The kind it must be, or {@code null}.
     */
    public record Need(
            @Nullable Instance instance,
            @Nullable String address,
            String service,
            @Nullable String function,
            Credential.Holder holder,
            @Nullable String account,
            @Nullable String kind) {
        /** Refuses a need that names both or neither of instance and address. */
        public Need {
            if ((instance == null) == (address == null)) {
                throw new IllegalArgumentException(
                        "a need names exactly one of instance and address");
            }
        }
    }

    /**
     * What a need finds; the record holds no secret.
     *
     * @param outcome Whether it would work, or why not.
     * @param record The record that answers it, or {@code null} for none.
     * @param instance The instance it is asked of, or {@code null} where none is known.
     * @param collidesWith The records that answer it equally.
     * @param storeCommand What to type for the value, empty for nothing.
     * @param storeStdin What that expects on standard input, in words.
     * @param detail One sentence for a person.
     */
    public record Answer(
            String outcome,
            @Nullable Credential record,
            @Nullable Instance instance,
            List<String> collidesWith,
            List<String> storeCommand,
            String storeStdin,
            String detail) {

        /** Copies the lists. */
        public Answer {
            collidesWith = List.copyOf(collidesWith);
            storeCommand = List.copyOf(storeCommand);
        }
    }

    private final PoreloContext context;

    /**
     * Constructor.
     *
     * @param context The machine.
     */
    public CredentialNeeds(final PoreloContext context) {
        this.context = context;
    }

    /**
     * Answers a need: the credential of the need's instance that answers it, by holder, function,
     * account and kind, and whether it would work.
     *
     * @param need What is needed.
     * @return What was found.
     */
    public Answer check(final Need need) {
        final NeedCredentials needs = new NeedCredentials(context);
        final String address = need.address();
        final Credential.Instance instance = need.instance();
        final CredentialNeed stated;
        final Set<String> kinds;
        if (address != null) {
            if (GitCredentialNames.kindOf(address) == GitCredentialNames.Kind.NONE) {
                return refused(
                        null, List.of(), "NOT_NEEDED", "nothing authenticates to a local path");
            }
            try {
                final CredentialNeed git = needs.gitNeed(address, need.function());
                if (git == null) {
                    return refused(
                            null, List.of(), "INSTANCE_UNKNOWN", "no instance covers " + address);
                }
                stated =
                        new CredentialNeed(
                                git.instance(),
                                need.service(),
                                need.function(),
                                need.holder(),
                                need.account(),
                                need.kind());
            } catch (CredentialRefusal ex) {
                return refused(
                        null,
                        List.of(),
                        "INSTANCE_AMBIGUOUS".equals(ex.outcome())
                                ? ex.outcome()
                                : "INSTANCE_UNKNOWN",
                        String.valueOf(ex.getMessage()));
            }
            kinds = "git".equals(need.service()) ? NeedCredentials.gitKinds(address) : null;
        } else if (instance != null) {
            stated =
                    new CredentialNeed(
                            instance,
                            need.service(),
                            need.function(),
                            need.holder(),
                            need.account(),
                            need.kind());
            kinds = null;
        } else {
            throw new IllegalStateException("a need names an instance or an address");
        }
        final Credential found;
        try {
            found =
                    kinds == null
                            ? needs.answer(stated)
                            : new NeedCredentials(context).answerKinds(stated, kinds);
        } catch (CredentialRefusal ex) {
            final String outcome = "KIND_UNSAID".equals(ex.outcome()) ? "COLLIDES" : ex.outcome();
            final String other = ex.collidesWith();
            return refused(
                    stated.instance(),
                    other == null ? List.of() : List.of(other),
                    outcome,
                    String.valueOf(ex.getMessage()));
        }
        final CredentialReadiness.Check check =
                new CredentialDeclarations(context).wouldDeclare(found);
        return new Answer(
                check.outcome().name(),
                check.credential(),
                stated.instance(),
                List.of(),
                check.storeArguments(),
                check.storeStdin(),
                check.detail());
    }

    private static Answer refused(
            final @Nullable Instance instance,
            final List<String> collidesWith,
            final String outcome,
            final String detail) {
        return new Answer(outcome, null, instance, collidesWith, List.of(), "", detail);
    }
}
