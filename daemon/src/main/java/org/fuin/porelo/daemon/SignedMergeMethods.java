package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.SignedMerging;
import org.fuin.porelo.app.identity.IdentityOrganization;
import org.fuin.porelo.app.identity.IdentityStore;
import org.fuin.porelo.app.kernel.AnswerSize;
import org.fuin.porelo.app.task.CommitSignatureCheck;
import org.fuin.porelo.app.task.TaskSignatureCheck;
import org.fuin.porelo.app.vault.OrganizationRepository;
import org.fuin.porelo.contracts.daemon.gate.MergeTooLarge;
import org.fuin.porelo.contracts.daemon.gate.SignedMergeMakeAnswer;
import org.fuin.porelo.contracts.daemon.gate.SignedMergeMakeRequest;
import org.fuin.porelo.contracts.daemon.gate.SignedMergePrepareAnswer;
import org.fuin.porelo.contracts.daemon.gate.SignedMergePrepareRequest;
import org.fuin.porelo.contracts.daemon.gate.SigningKey;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.IncomingMerge;
import org.fuin.porelo.gate.MergeRefused;
import org.fuin.porelo.vault.CardException;
import org.jspecify.annotations.Nullable;

/**
 * {@code SignedMergePrepare} and {@code SignedMergeMake}: a change that waits on another machine is
 * shown to the person here, then signed with their key and pushed with their credential. No gate of
 * this machine is opened for it.
 */
final class SignedMergeMethods {

    private final Merges merges;

    private final int most;

    /**
     * Constructor.
     *
     * @param merges What prepares and makes them.
     * @param most The most bytes of JSON an answer may have.
     */
    SignedMergeMethods(final Merges merges, final int most) {
        this.merges = merges;
        this.most = most;
    }

    /**
     * What prepares and makes the merges.
     *
     * @param prepare Prepares one.
     * @param make Makes one that was shown.
     * @param discard Lets go of one that is not shown.
     */
    record Merges(
            Function<SignedMerging.Asked, SignedMerging.Prepared> prepare,
            Making make,
            Consumer<String> discard) {}

    /** Makes a merge that was shown. */
    @FunctionalInterface
    interface Making {
        SignedMerging.Made make(String id, String commit, String branchCommit, String fingerprint);
    }

    /**
     * Returns this machine's, and has the sweep let go of what nobody made in time.
     *
     * @param context The machine.
     * @param sweep The server's timer.
     * @return The methods.
     */
    static SignedMergeMethods of(final PoreloContext context, final ReadingSweep sweep) {
        final SignedMerging merging =
                SignedMerging.of(
                        context,
                        project ->
                                new OrganizationRepository(
                                                context,
                                                IdentityOrganization::real,
                                                OrganizationProjects.of(context))
                                        .of(project),
                        () -> card(context),
                        SignedMergeMethods::judged);
        sweep.add(merging::expire);
        return new SignedMergeMethods(
                new Merges(merging::prepare, merging::make, merging::discard), AnswerSize.MOST);
    }

    /**
     * Prepares a merge and shows it.
     *
     * @param request The change.
     * @return What the person decides on.
     */
    SignedMergePrepareAnswer prepare(final SignedMergePrepareRequest request) {
        final SignedMerging.Prepared prepared;
        try {
            prepared =
                    merges.prepare()
                            .apply(
                                    new SignedMerging.Asked(
                                            request.project(),
                                            request.name(),
                                            request.commit(),
                                            bundle(request.bundle()),
                                            request.address(),
                                            request.branch()));
        } catch (final MergeRefused ex) {
            throw GateRefusals.merge(ex);
        }
        final SignedMergePrepareAnswer answer = answer(prepared);
        final long bytes = MessagePages.sent(answer.toDocument());
        if (bytes > most) {
            // Never a part of it: the person signs only what they were shown whole.
            merges.discard().accept(prepared.id());
            throw new MergeTooLarge(bytes, most);
        }
        return answer;
    }

    /**
     * Signs and pushes a merge that was shown.
     *
     * @param request What was shown, and the key.
     * @return The merge and its branch.
     */
    SignedMergeMakeAnswer make(final SignedMergeMakeRequest request) {
        try {
            final SignedMerging.Made made =
                    merges.make()
                            .make(
                                    request.preparation(),
                                    request.commit(),
                                    request.branchCommit(),
                                    request.fingerprint());
            return SignedMergeMakeAnswer.builder()
                    .merge(made.commit())
                    .branch(made.branch())
                    .build();
        } catch (final MergeRefused ex) {
            throw GateRefusals.merge(ex);
        }
    }

    private static byte[] bundle(final String text) {
        try {
            return Base64.getDecoder().decode(text);
        } catch (final IllegalArgumentException notBase64) {
            throw new InvalidParameter("bundle");
        }
    }

    private static SignedMergePrepareAnswer answer(final SignedMerging.Prepared prepared) {
        final IncomingMerge.Shown shown = prepared.shown();
        return SignedMergePrepareAnswer.builder()
                .preparation(prepared.id())
                .address(prepared.address())
                .branch(shown.branch())
                .branchCommit(shown.branchCommit())
                .commit(shown.commit())
                .commits(shown.commits().stream().map(GateMethods::commit).toList())
                .files(
                        shown.review().files().stream()
                                .map(file -> GateMethods.file(file, null))
                                .toList())
                .diff(shown.review().patch())
                .message(shown.message())
                .keys(prepared.keys().stream().map(SignedMergeMethods::key).toList())
                .build();
    }

    private static SigningKey key(final SignedMerging.Key key) {
        return SigningKey.builder()
                .type(key.type())
                .fingerprint(key.fingerprint())
                .comment(key.comment())
                .configured(key.configured())
                .build();
    }

    private static SignedMerging.@Nullable Person card(final PoreloContext context) {
        try {
            return new IdentityStore(context)
                    .card()
                    .map(card -> new SignedMerging.Person(card.name(), card.email()))
                    .orElse(null);
        } catch (final IOException | CardException ex) {
            throw new GateException(
                    "your git names no user.name and user.email, and your card cannot be read", ex);
        }
    }

    /**
     * Judges a merge's signature before it is pushed.
     *
     * @param commit The merge as git keeps it.
     * @param key The public key chosen.
     * @return Why it is not that key's, or {@code null} when it is.
     */
    static @Nullable String judged(final byte[] commit, final String key) {
        try {
            CommitSignatureCheck.check(commit, List.of("person " + key));
            return null;
        } catch (final CommitSignatureCheck.Refused | TaskSignatureCheck.Impossible ex) {
            return Objects.requireNonNull(ex.getMessage());
        }
    }
}
