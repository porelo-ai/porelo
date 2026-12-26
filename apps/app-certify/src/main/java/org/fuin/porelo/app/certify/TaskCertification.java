package org.fuin.porelo.app.certify;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.DefaultNames;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.vault.SigningKey;
import org.fuin.porelo.vault.SshCertificate;

/**
 * A task's own key, certified at its start by the person who starts it.
 *
 * <p>The key is made here and never leaves the host; its public half goes to the starting person's
 * Porelo, which certifies it with their key through their own agent, the agent never forwarded.
 * What comes back is checked before anything is kept: a certificate of this key, for exactly this
 * task's principal, valid now and for no longer than the account's {@code task.certificate_days},
 * signed by one of the project's certifiers. A task with no project is certified by its starting
 * person alone.
 */
public final class TaskCertification {

    /**
     * How long a task's certificate is valid when the account's settings name no other time;
     * renewed by {@code porelo task certify}.
     */
    public static final Duration DEFAULT_VALIDITY = Duration.ofDays(7);

    /**
     * What a clock on the certifier's side may differ by. A protocol value, no time limit: the side
     * that issues and the side that checks run under different accounts, so no factor scales it.
     */
    public static final Duration SLACK = Duration.ofMinutes(5);

    /** The project of a task that has none. */
    public static final String NO_PROJECT = DefaultNames.PROJECT;

    /** The shape of the task name Porelo gives a key of a stock. */
    public static final Pattern STOCK_NAME = Pattern.compile("ahead-[0-9a-f]{8}");

    /** Certifies a task's key: the starting person's side. */
    @FunctionalInterface
    public interface Certifier {

        /**
         * Certifies a key.
         *
         * @param key The task's public key, {@code ssh-ed25519 AAAA...}.
         * @param principal The one principal, {@code task:<project>:<task>}.
         * @param keyId The certificate's key id.
         * @param validBefore Until when.
         * @return The certificate line.
         */
        String certify(String key, String principal, String keyId, Instant validBefore);
    }

    /** A certificate that is not accepted for the task; the start stops. */
    public static final class Refused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor.
         *
         * @param message Why.
         */
        public Refused(String message) {
            super(message);
        }
    }

    /**
     * A certified task key.
     *
     * @param key The task's key, held only here.
     * @param certificate Its certificate.
     * @param principal The task's principal.
     * @param signers The lines the task's gate judges its commits by.
     */
    public record Issued(
            SigningKey key, SshCertificate certificate, String principal, String signers) {

        @Override
        public String toString() {
            return "Issued[" + principal + ", " + certificate.fingerprint() + "]";
        }
    }

    private TaskCertification() {}

    /**
     * Returns how long a task's certificate is valid, as the account's settings say.
     *
     * @param context The machine.
     * @return Its {@code task.certificate_days}, whole days no factor scales.
     */
    public static Duration validity(AccountContext context) {
        return Duration.ofDays(context.account().certificateDays());
    }

    /**
     * Checks a task certificate's validity as a start does: valid now or within {@link #SLACK} of
     * now, for a certifier's clock a little ahead, and for no longer than the validity from now,
     * the same slack allowed.
     *
     * @param certificate The certificate.
     * @param now The time of the side that checks.
     * @param validity The longest a certificate may hold.
     * @throws Refused If it is not valid now, or valid too long.
     */
    public static void checkValidity(SshCertificate certificate, Instant now, Duration validity) {
        final Duration slack = SLACK;
        if (!certificate.validAt(now.plus(slack)) && !certificate.validAt(now)) {
            throw new Refused("the certificate is not valid now");
        }
        if (certificate.validBefore().isAfter(now.plus(validity).plus(slack))) {
            throw new Refused(
                    "the certificate is valid longer than " + validity.toDays() + " days");
        }
    }

    /**
     * Makes a task's key and has it certified.
     *
     * @param project The task's project, or {@link #NO_PROJECT}.
     * @param task The task's name.
     * @param login Who starts it.
     * @param certifier The starting person's side.
     * @param certifiers The keys allowed to certify the project's tasks; empty for a task with no
     *     project, which its certifier's own key certifies.
     * @param validity How long the certificate holds.
     * @param clock The time.
     * @return The key, its certificate and the gate's lines.
     * @throws Refused If what came back is not accepted.
     */
    public static Issued certify(
            String project,
            String task,
            String login,
            Certifier certifier,
            List<String> certifiers,
            Duration validity,
            Clock clock) {
        return certify(
                project,
                task,
                login,
                SigningKey.generate(keyId(task, login)),
                certifier,
                certifiers,
                validity,
                clock);
    }

    /**
     * Has a task's key certified anew, as a renewal does before its certificate ends.
     *
     * @param project The task's project, or {@link #NO_PROJECT}.
     * @param task The task's name.
     * @param login Who certifies it.
     * @param key The task's key, kept.
     * @param certifier The person's side.
     * @param certifiers The keys allowed to certify the project's tasks.
     * @param validity How long the certificate holds.
     * @param clock The time.
     * @return The same key, its new certificate and the gate's lines.
     * @throws Refused If what came back is not accepted.
     */
    public static Issued certify(
            String project,
            String task,
            String login,
            SigningKey key,
            Certifier certifier,
            List<String> certifiers,
            Duration validity,
            Clock clock) {
        // None named is no leave to take whichever key signed it: only a task without a project
        // is certified by its starting person alone.
        if (certifiers.isEmpty() && !NO_PROJECT.equals(project)) {
            throw new Refused("no key of project " + project + "'s members may certify it");
        }
        final String principal = "task:" + project + ":" + task;
        final String keyId = keyId(task, login);
        final Instant now = clock.instant();
        final String[] fields = key.authorizedKeysLine().split(" ");
        final String publicKey = fields[0] + " " + fields[1];
        final String line = certifier.certify(publicKey, principal, keyId, now.plus(validity));
        return accepted(project, principal, key, publicKey, line, certifiers, validity, now);
    }

    /**
     * Returns the key id of a task's certificate, the one form every certificate of a task carries,
     * whether certified at its start or ahead in a stock, and the one a host checks.
     *
     * @param task The task's name.
     * @param login The person's login that starts it.
     * @return The key id.
     */
    public static String keyId(final String task, final String login) {
        return "porelo task " + task + " by " + login;
    }

    /**
     * Checks a certificate as a start does and names what the task's gate judges by.
     *
     * @param project The task's project.
     * @param principal The one principal it must name.
     * @param key The task's key.
     * @param publicKey Its public half, which the certificate must be of.
     * @param line The certificate line.
     * @param certifiers The keys allowed to certify the project's tasks.
     * @param validity How long a certificate may hold.
     * @param now The time.
     * @return The key, its certificate and the gate's lines.
     * @throws Refused If the certificate is not accepted.
     */
    public static Issued accepted(
            String project,
            String principal,
            SigningKey key,
            String publicKey,
            String line,
            List<String> certifiers,
            Duration validity,
            Instant now) {
        final SshCertificate certificate;
        try {
            certificate = SshCertificate.read(line);
        } catch (CardException ex) {
            throw new Refused("the task's certificate is not accepted: " + ex.getMessage());
        }
        if (!certificate.key().equals(publicKey)) {
            throw new Refused("the certificate is of another key than this task's");
        }
        if (!certificate.namesOnly(principal)) {
            throw new Refused("the certificate must name exactly " + principal);
        }
        checkValidity(certificate, now, validity);
        if (!certifiers.isEmpty() && !certifiers.contains(certificate.signer())) {
            throw new Refused(
                    "the certificate is signed by "
                            + certificate.signer().split(" ")[0]
                            + " "
                            + org.fuin.porelo.vault.PersonCard.fingerprint(certificate.signer())
                            + ", not a certifier of "
                            + project);
        }
        final List<String> allowed =
                certifiers.isEmpty() ? List.of(certificate.signer()) : certifiers;
        final StringBuilder signers = new StringBuilder();
        for (final String each : allowed) {
            signers.append("task:")
                    .append(project)
                    .append(":* cert-authority,namespaces=\"git\" ")
                    .append(each)
                    .append('\n');
        }
        return new Issued(key, certificate, principal, signers.toString());
    }
}
