package org.fuin.porelo.daemon;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.task.CommitSignatureCheck;
import org.fuin.porelo.app.task.TaskSignatureCheck;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * {@code VerifyCommitSignature}: the person's window judges a commit's signature before it pushes
 * it. The daemon judges only what the call carries, the commit object and the allowed signers, and
 * reads no repository of the person's.
 */
final class CommitSignatureMethods {

    private static final String INTERFACE = PoreloDaemon.INTERFACE;

    private CommitSignatureMethods() {}

    static void register(final VarlinkServer server) {
        server.method(
                "VerifyCommitSignature",
                Allowed.OWNER,
                (caller, parameters, replies) -> replies.last(verify(parameters)));
    }

    /**
     * Judges the commit the call carries.
     *
     * @param parameters {@code commit}, base64 or base64url, and {@code allowedSigners}.
     * @return The signing key's fingerprint and its principal.
     */
    static Map<String, Object> verify(final Map<String, Object> parameters) {
        final byte[] commit = commit(parameters);
        final List<String> signers = signers(parameters);
        try {
            final CommitSignatureCheck.Answer signed = CommitSignatureCheck.check(commit, signers);
            return Map.of("fingerprint", signed.fingerprint(), "principal", signed.principal());
        } catch (CommitSignatureCheck.Refused refused) {
            throw new VarlinkException(
                    INTERFACE + ".CommitSignatureRefused",
                    Map.of(
                            "reason",
                            refused.reason().word(),
                            "detail",
                            Objects.requireNonNull(refused.getMessage())));
        } catch (TaskSignatureCheck.Impossible impossible) {
            throw new VarlinkException(
                    INTERFACE + ".CheckImpossible",
                    Map.of(
                            "reason",
                            impossible.reason().word(),
                            "detail",
                            Objects.requireNonNull(impossible.getMessage())));
        }
    }

    /** The commit object, refusing one that is no base64 or beyond the bound. */
    private static byte[] commit(final Map<String, Object> parameters) {
        if (!(parameters.get("commit") instanceof String text)
                || text.isEmpty()
                // Four base64 characters hold three bytes; anything longer is beyond the bound.
                || text.length() > (CommitSignatureCheck.MOST_COMMIT_BYTES / 3 + 1) * 4) {
            throw invalid("commit");
        }
        final byte[] commit;
        try {
            commit = Base64.getUrlDecoder().decode(text.replace('+', '-').replace('/', '_'));
        } catch (IllegalArgumentException notBase64) {
            throw invalid("commit");
        }
        if (commit.length == 0 || commit.length > CommitSignatureCheck.MOST_COMMIT_BYTES) {
            throw invalid("commit");
        }
        return commit;
    }

    /**
     * The allowed-signers lines, refusing a list that is missing, too long or not lines of text.
     */
    private static List<String> signers(final Map<String, Object> parameters) {
        if (!(parameters.get("allowedSigners") instanceof List<?> values)
                || values.size() > CommitSignatureCheck.MOST_SIGNERS) {
            throw invalid("allowedSigners");
        }
        final List<String> lines = new java.util.ArrayList<>(values.size());
        for (final Object value : values) {
            if (!(value instanceof String line)) {
                throw invalid("allowedSigners");
            }
            lines.add(line);
        }
        if (!CommitSignatureCheck.acceptable(lines)) {
            throw invalid("allowedSigners");
        }
        return lines;
    }

    private static VarlinkException invalid(final String parameter) {
        return new VarlinkException(
                "org.varlink.service.InvalidParameter", Map.of("parameter", parameter));
    }
}
