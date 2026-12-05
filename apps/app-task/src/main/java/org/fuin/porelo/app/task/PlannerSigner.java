package org.fuin.porelo.app.task;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.vault.SigningKey;
import org.fuin.porelo.vault.SshCertificate;
import org.fuin.porelo.vault.SshSignature;

/**
 * Signs a request a task's porelo-mcp sends the project's planner, with the task's key through its
 * certificate, in the namespace {@value #NAMESPACE} alone: the key is the one that signs the task's
 * commits in {@code git}, so the namespace, fixed here and never asked for, is what keeps one kind
 * of signature from passing as the other. Only bytes that begin with the request form's label are
 * signed, so the task's socket cannot be asked to sign anything else.
 */
public final class PlannerSigner {

    /** The SSHSIG namespace of a planner request. */
    public static final String NAMESPACE = "porelo-planner";

    /** What the signed bytes begin with, before a zero byte. */
    public static final String LABEL = "porelo-planner-task-request-1";

    /** The most bytes one request form may hold. */
    public static final int MOST = 4096;

    private static final byte[] PREFIX = prefix();

    private PlannerSigner() {}

    /**
     * What was signed, and as whom.
     *
     * @param signature The armored SSHSIG.
     * @param principal {@code task:<project>:<task>}.
     */
    public record Signed(String signature, String principal) {}

    /** Why nothing was signed. */
    public enum Why {
        /** The bytes are not a planner request form. */
        NOT_A_REQUEST,
        /** No key, no certificate, a locked vault, or a certificate naming another principal. */
        UNCERTIFIED,
        /** The certificate is no longer valid. */
        ENDED
    }

    /** Refuses a signature, naming why; it never carries a key. */
    public static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        private final Why why;

        private final transient Optional<Instant> ended;

        Refused(final Why why, final String message, final Optional<Instant> ended) {
            super(message);
            this.why = why;
            this.ended = ended;
        }

        /**
         * Returns why nothing was signed.
         *
         * @return The kind of refusal.
         */
        public Why why() {
            return why;
        }

        /**
         * Returns when an ended certificate ended.
         *
         * @return Its end, only for {@link Why#ENDED}.
         */
        public Optional<Instant> ended() {
            return ended;
        }
    }

    /**
     * Signs one request form as the task.
     *
     * @param project The task's project.
     * @param task The task's name, as its certificate's principal names it.
     * @param bytes The request form, label first.
     * @param signing Reads the task's key and certificate, at this call.
     * @param now This machine's time.
     * @return The signature and the principal it names.
     * @throws Refused If the bytes are no request form, or the task has no valid certified key.
     */
    public static Signed sign(
            final String project,
            final String task,
            final byte[] bytes,
            final Supplier<Optional<TaskSecrets.Signing>> signing,
            final Instant now)
            throws Refused {
        if (bytes.length > MOST) {
            throw new Refused(
                    Why.NOT_A_REQUEST,
                    "a request form holds at most " + MOST + " bytes, not " + bytes.length,
                    Optional.empty());
        }
        if (bytes.length < PREFIX.length
                || !Arrays.equals(bytes, 0, PREFIX.length, PREFIX, 0, PREFIX.length)) {
            throw new Refused(
                    Why.NOT_A_REQUEST,
                    "the bytes do not begin with " + LABEL + " and a zero byte",
                    Optional.empty());
        }
        final String principal = principal(project, task);
        final TaskSecrets.Signing held =
                signing.get()
                        .orElseThrow(
                                () ->
                                        new Refused(
                                                Why.UNCERTIFIED,
                                                "this task's key cannot be read: the vault is"
                                                        + " locked, or the task has no certified"
                                                        + " key",
                                                Optional.empty()));
        final SshCertificate certificate;
        try {
            certificate = SshCertificate.read(held.certificate());
        } catch (final RuntimeException unreadable) {
            throw new Refused(
                    Why.UNCERTIFIED, "this task's certificate does not read", Optional.empty());
        }
        if (!certificate.namesOnly(principal)) {
            throw new Refused(
                    Why.UNCERTIFIED,
                    "this task's certificate names "
                            + String.join(", ", certificate.principals())
                            + ", not "
                            + principal,
                    Optional.empty());
        }
        if (now.isBefore(certificate.validAfter())) {
            throw new Refused(
                    Why.UNCERTIFIED,
                    "this task's certificate is valid only from " + certificate.validAfter(),
                    Optional.empty());
        }
        if (!certificate.validAt(now)) {
            throw new Refused(
                    Why.ENDED,
                    "this task's certificate is valid from "
                            + certificate.validAfter()
                            + " until "
                            + certificate.validBefore()
                            + ", not now",
                    Optional.of(certificate.validBefore()));
        }
        final byte[] seed = Base64.getDecoder().decode(held.seed());
        try {
            final SigningKey key = new SigningKey(seed, "task");
            return new Signed(
                    SshSignature.sign(key, certificate.blob(), bytes, NAMESPACE), principal);
        } finally {
            Arrays.fill(seed, (byte) 0);
        }
    }

    /**
     * Returns the principal a task's certificate names.
     *
     * @param project The project.
     * @param task The task.
     * @return {@code task:<project>:<task>}.
     */
    public static String principal(final String project, final String task) {
        return "task:" + project + ":" + task;
    }

    private static byte[] prefix() {
        final byte[] label = LABEL.getBytes(StandardCharsets.US_ASCII);
        return Arrays.copyOf(label, label.length + 1);
    }
}
