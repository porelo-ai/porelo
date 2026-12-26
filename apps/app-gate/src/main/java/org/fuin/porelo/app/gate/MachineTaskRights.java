package org.fuin.porelo.app.gate;

import java.util.Objects;
import java.util.Optional;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.gate.review.ForgeCredential;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.PushEnd;
import org.fuin.porelo.gate.review.ReviewNeed;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.vault.VaultEntry;

/**
 * A machine's one assembly of a task's recorded rights and of the vault's lending of a forge
 * credential, which the daemon's runs and every answer of what is open read alike. Tasks are named
 * by their container.
 */
public final class MachineTaskRights {

    private MachineTaskRights() {}

    /**
     * Returns the rights of this machine's tasks: the parts each start recorded, the vault entries
     * its items may go out under, the forge account each entry's token is, and where its last push
     * stands at its gate.
     *
     * @param context The machine.
     * @param forwarded What a task's gate last forwarded, for the pin of a task at its own work.
     * @return The rights.
     */
    public static RecordedTaskRights of(
            final PoreloContext context, final RecordedTaskRights.Forwarded forwarded) {
        final GateEnds ends = new GateEnds(context);
        return new RecordedTaskRights(
                container -> context.paths().tasks().containerState(container),
                container -> context.paths().tasks().taskRecord(container),
                need -> lend(context, need) != null,
                (ref, place, function) -> {
                    if (!(place instanceof PullRequestPlace at)) {
                        throw new PlaceUnreadable(
                                PlaceUnreadable.Reason.UNKNOWN_FORGE,
                                "the pull request has no project review instance");
                    }
                    return at.need(function, null);
                },
                new ForgeAccounts(
                        (ref, need, credential) ->
                                AdapterForgeReview.of(context, need.need().instance().adapter())
                                        .facts(ref, credential),
                        need -> lend(context, need)),
                task -> {
                    final Optional<String> id =
                            summary(context, task)
                                    .map(ContainerSummary::id)
                                    .filter(Objects::nonNull);
                    final Optional<PushEnd> end =
                            id.isEmpty() ? Optional.empty() : ends.store().read(id.get());
                    return end;
                },
                forwarded);
    }

    /**
     * Lends the credential a vault entry holds, for one call, read from the vault each time.
     *
     * @param context The machine.
     * @param need The complete review need and project credential choice.
     * @return The credential.
     * @throws PlaceUnreadable As {@code MissingForgeToken} when the vault is shut or holds no such
     *     entry.
     */
    public static ForgeCredential lend(final PoreloContext context, final ReviewNeed need)
            throws PlaceUnreadable {
        final NeedCredentials needs = new NeedCredentials(context);
        final org.fuin.porelo.core.credential.Credential record = answering(needs, need);
        final VaultEntry secret;
        try {
            secret = needs.secretOf(record);
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            final PlaceUnreadable refusal =
                    new PlaceUnreadable(
                            PlaceUnreadable.Reason.MISSING_FORGE_TOKEN,
                            String.valueOf(ex.getMessage()));
            refusal.initCause(ex);
            throw refusal;
        }
        if (secret == null || secret.value().isBlank()) {
            throw new PlaceUnreadable(
                    PlaceUnreadable.Reason.MISSING_FORGE_TOKEN,
                    "no secret can be lent for " + need.need().words());
        }
        return new ForgeCredential(record.id(), secret.value());
    }

    /**
     * Finds the credential that answers a need from the credential records alone, reading no
     * secret, so it is told with the vault shut whether one does.
     *
     * @param context The machine.
     * @param need The complete review need and project credential choice.
     * @return The record that answers it.
     * @throws PlaceUnreadable As {@code MissingForgeToken} naming the need when none answers it or
     *     two answer it equally; for a need bound to an account it also says that a credential with
     *     no account is declared with {@code --account <login>}.
     */
    public static org.fuin.porelo.core.credential.Credential answered(
            final PoreloContext context, final ReviewNeed need) throws PlaceUnreadable {
        return answering(new NeedCredentials(context), need);
    }

    private static org.fuin.porelo.core.credential.Credential answering(
            final NeedCredentials needs, final ReviewNeed need) throws PlaceUnreadable {
        try {
            return need.credential() == null
                    ? needs.answer(need.need())
                    : needs.named(need.credential(), need.need());
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            final String account = need.need().account();
            final boolean none = ex instanceof org.fuin.porelo.core.credential.NoCredential;
            final String hint =
                    account != null && none
                            ? "; only a credential declared with --account "
                                    + account
                                    + " answers a write as that account"
                            : "";
            final PlaceUnreadable refusal =
                    new PlaceUnreadable(
                            PlaceUnreadable.Reason.MISSING_FORGE_TOKEN,
                            String.valueOf(ex.getMessage()) + hint);
            refusal.initCause(ex);
            throw refusal;
        }
    }

    /** Finds the task's project from its durable identity, including a stopped task. */
    public static String project(final PoreloContext context, final String task) {
        return switch (new TaskIdentities(context).lookup(task, null)) {
            case TaskIdentities.Found found -> found.identity().project();
            case TaskIdentities.Refused refused -> throw new IllegalStateException(refused.said());
        };
    }

    private static Optional<ContainerSummary> summary(
            final PoreloContext context, final String container) {
        return context.containers().taskCandidates().stream()
                .filter(each -> container.equals(each.name()))
                .findFirst();
    }
}
