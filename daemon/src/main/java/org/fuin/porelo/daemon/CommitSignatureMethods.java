package org.fuin.porelo.daemon;

import java.util.Base64;
import java.util.List;
import java.util.Objects;
import org.fuin.porelo.app.task.CommitSignatureCheck;
import org.fuin.porelo.app.task.TaskSignatureCheck;
import org.fuin.porelo.contracts.daemon.common.CheckImpossible;
import org.fuin.porelo.contracts.daemon.gate.CommitSignatureRefused;
import org.fuin.porelo.contracts.daemon.gate.VerifyCommitSignatureAnswer;
import org.fuin.porelo.contracts.daemon.gate.VerifyCommitSignatureRequest;
import org.fuin.porelo.contracts.http.InvalidParameter;

/**
 * {@code VerifyCommitSignature}: the person's window judges a commit's signature before it pushes
 * it. The daemon judges only what the call carries, the commit object and the allowed signers, and
 * reads no repository of the person's.
 */
final class CommitSignatureMethods {

    private CommitSignatureMethods() {}

    /**
     * Judges the commit the call carries.
     *
     * @param request The commit, base64 or base64url, and the allowed signers.
     * @return The signing key's fingerprint and its principal.
     */
    static VerifyCommitSignatureAnswer verify(final VerifyCommitSignatureRequest request) {
        // The commit is judged whole, its size and encoding too, before the signers are.
        final byte[] commit = commit(request.commit());
        final List<String> signers = signers(request.allowedSigners());
        try {
            final CommitSignatureCheck.Answer signed = CommitSignatureCheck.check(commit, signers);
            return VerifyCommitSignatureAnswer.builder()
                    .fingerprint(signed.fingerprint())
                    .principal(signed.principal())
                    .build();
        } catch (CommitSignatureCheck.Refused refused) {
            throw new CommitSignatureRefused(
                    refused.reason().word(), Objects.requireNonNull(refused.getMessage()));
        } catch (TaskSignatureCheck.Impossible impossible) {
            throw new CheckImpossible(
                    impossible.reason().word(), Objects.requireNonNull(impossible.getMessage()));
        }
    }

    /** The commit object, refusing one that is no base64 or beyond the bound. */
    private static byte[] commit(final String text) {
        if (text.isEmpty()
                // Four base64 characters hold three bytes; anything longer is beyond the bound.
                || text.length() > (CommitSignatureCheck.MOST_COMMIT_BYTES / 3 + 1) * 4) {
            throw new InvalidParameter("commit");
        }
        final byte[] commit;
        try {
            commit = Base64.getUrlDecoder().decode(text.replace('+', '-').replace('/', '_'));
        } catch (IllegalArgumentException notBase64) {
            throw new InvalidParameter("commit");
        }
        if (commit.length == 0 || commit.length > CommitSignatureCheck.MOST_COMMIT_BYTES) {
            throw new InvalidParameter("commit");
        }
        return commit;
    }

    /**
     * The allowed-signers lines, refusing one too long or not lines an allowed-signers file holds.
     */
    private static List<String> signers(final List<String> lines) {
        if (lines.size() > CommitSignatureCheck.MOST_SIGNERS
                || !CommitSignatureCheck.acceptable(lines)) {
            throw new InvalidParameter("allowedSigners");
        }
        return lines;
    }
}
