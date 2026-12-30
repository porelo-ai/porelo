package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.certify.RemoteStart;
import org.fuin.porelo.core.process.BoundedPrograms;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.vault.SshCertificate;
import org.fuin.porelo.vault.SshSignature;

/**
 * Judges a task's signature over a request to a service, for whoever asks: it answers the task only
 * when the signature verifies in the service's namespace through a certificate naming exactly one
 * task of that project, issued by a person the organization lists for the project today, and valid
 * now. {@code ssh-keygen -Y verify} judges the signature and the certificate, as it judges every
 * other task signature here. A check that cannot run is never an answer, nor a refusal.
 */
public final class TaskSignatureCheck {

    /** How long ssh-keygen is given. */
    static final long KEYGEN_SECONDS = 30;

    private TaskSignatureCheck() {}

    /**
     * Whose task signed.
     *
     * @param principal {@code task:<project>:<task>}.
     * @param project The project.
     * @param task The task's name in it.
     * @param key The task's key its certificate names, {@code ssh-ed25519 AAAA...}.
     */
    public record Answer(String principal, String project, String task, String key) {}

    /** Why a signature is refused, each with the word the interface gives it. */
    public enum Reason {
        NOT_A_REQUEST("notARequest"),
        NOT_A_SIGNATURE("notASignature"),
        NOT_CERTIFIED("notCertified"),
        WRONG_PRINCIPAL("wrongPrincipal"),
        NOT_VALID_NOW("notValidNow"),
        CERTIFIER_NOT_LISTED("certifierNotListed"),
        PROJECT_NOT_LISTED("projectNotListed"),
        NO_PERSON_LISTED("noPersonListed"),
        NOT_VERIFIED("notVerified");

        private final String word;

        Reason(final String word) {
            this.word = word;
        }

        /**
         * Returns the interface's word.
         *
         * @return The word.
         */
        public String word() {
            return word;
        }
    }

    /** Why nothing can be said of a signature, each with the word the interface gives it. */
    public enum Cannot {
        LISTING_UNREADABLE("listingUnreadable"),
        VERIFIER_FAILED("verifierFailed");

        private final String word;

        Cannot(final String word) {
            this.word = word;
        }

        /**
         * Returns the interface's word.
         *
         * @return The word.
         */
        public String word() {
            return word;
        }
    }

    /** The signature was judged and does not hold. */
    public static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        private final Reason reason;

        Refused(final Reason reason, final String message) {
            super(message);
            this.reason = reason;
        }

        /**
         * Returns why.
         *
         * @return The reason.
         */
        public Reason reason() {
            return reason;
        }
    }

    /** The signature could not be judged. */
    public static final class Impossible extends Exception {

        private static final long serialVersionUID = 1L;

        private final Cannot reason;

        /**
         * Says why nothing can be said.
         *
         * @param reason Why.
         * @param message What a person is told.
         */
        public Impossible(final Cannot reason, final String message) {
            super(message);
            this.reason = reason;
        }

        /**
         * Returns why.
         *
         * @return The reason.
         */
        public Cannot reason() {
            return reason;
        }
    }

    /**
     * Returns whether a text can be a project's name.
     *
     * @param project The text.
     * @return Whether it can.
     */
    public static boolean isProject(final String project) {
        return project.matches(RemoteStart.PROJECT);
    }

    /**
     * Judges one signature.
     *
     * @param context The machine.
     * @param service The service the request is for, one the project lists.
     * @param project The project the task must belong to, a project's name.
     * @param form The request form.
     * @param blob The signature, not armored.
     * @return Whose task signed it.
     * @throws Refused When it does not hold.
     * @throws Impossible When it could not be judged.
     */
    public static Answer check(
            final PoreloContext context,
            final String service,
            final String project,
            final byte[] form,
            final byte[] blob)
            throws Refused, Impossible {
        return check(context, service, project, form, blob, "ssh-keygen");
    }

    /** Public for the tests that use it, which live in another package. */
    public static Answer check(
            final PoreloContext context,
            final String service,
            final String project,
            final byte[] form,
            final byte[] blob,
            final String verifier)
            throws Refused, Impossible {
        if (form.length > ServiceSigner.MOST || !isRequestForm(service, form)) {
            throw new Refused(
                    Reason.NOT_A_REQUEST,
                    "the signed bytes are no request form: at most "
                            + ServiceSigner.MOST
                            + " bytes, beginning with "
                            + ServiceSigner.label(service)
                            + " and a zero byte");
        }
        final String armored;
        final byte @org.jspecify.annotations.Nullable [] signer;
        try {
            armored = SshSignature.armor(blob);
            signer = SshSignature.signerOf(armored);
        } catch (final RuntimeException ex) {
            throw new Refused(Reason.NOT_A_SIGNATURE, "the signature is no SSH signature");
        }
        if (signer == null) {
            throw new Refused(Reason.NOT_A_SIGNATURE, "the signature is no SSH signature");
        }
        final SshCertificate certificate;
        try {
            certificate =
                    SshCertificate.read(
                            SshCertificate.TYPE + " " + Base64.getEncoder().encodeToString(signer));
        } catch (final RuntimeException ex) {
            // A certificate that does not read is no certificate: refused, never a stack trace.
            throw new Refused(
                    Reason.NOT_CERTIFIED, "the signature is not made through a task's certificate");
        }
        final List<String> principals = certificate.principals();
        final String prefix = ServiceSigner.principal(project, "");
        final String principal = principals.size() == 1 ? principals.getFirst() : "";
        final String task =
                principal.startsWith(prefix) ? principal.substring(prefix.length()) : "";
        if (task.isEmpty() || ContainerName.refusal(project, task).isPresent()) {
            throw new Refused(
                    Reason.WRONG_PRINCIPAL,
                    "the certificate must name exactly one principal, "
                            + prefix
                            + "<task>, not "
                            + printable(String.join(", ", principals)));
        }
        final Instant now = Instant.now();
        if (!certificate.validAt(now)) {
            throw new Refused(
                    Reason.NOT_VALID_NOW,
                    "the certificate is valid from "
                            + certificate.validAfter()
                            + " until "
                            + certificate.validBefore()
                            + ", not now");
        }
        final List<String> certifiers = certifiers(context, project);
        if (!certifiers.contains(keyOnly(certificate.signer()))) {
            throw new Refused(
                    Reason.CERTIFIER_NOT_LISTED,
                    "the certificate is signed by "
                            + certificate.fingerprint()
                            + "'s certifier, whom the organization does not list for "
                            + project
                            + " today");
        }
        keygenVerifies(service, form, armored, principal, certifiers, verifier);
        return new Answer(principal, project, task, certificate.key());
    }

    /**
     * The keys that certify the project's tasks today: every one the organization lists, or for a
     * project of no organization on its person's own machine the key of their card.
     */
    private static List<String> certifiers(final PoreloContext context, final String project)
            throws Refused, Impossible {
        final OrganizationProjects.Placed placed;
        try {
            final OrganizationProjects projects = OrganizationProjects.of(context);
            final OrganizationProjects.Placed started = projects.find(project);
            // A host lists a project for its persons before any start here placed it.
            placed = started != null ? started : projects.host(project);
        } catch (final IOException | RuntimeException ex) {
            // Never an empty list: a listing that cannot be read would let nobody be refused.
            throw new Impossible(
                    Cannot.LISTING_UNREADABLE,
                    "the organization's listing of "
                            + project
                            + " cannot be read: "
                            + ex.getMessage());
        }
        if (placed == null
                && !Files.notExists(
                        context.paths()
                                .projects()
                                .organizationProjects()
                                .resolve(project + ".json"))) {
            // Absence has to be seen: a directory that cannot be looked into lists nobody out.
            throw new Impossible(
                    Cannot.LISTING_UNREADABLE,
                    "the organization's listing of " + project + " cannot be looked up");
        }
        if (placed == null) {
            return List.of(ownKey(context, project));
        }
        final List<String> keys = new ArrayList<>();
        for (final OrganizationProjects.Key key : placed.holding(LocalDate.now(ZoneOffset.UTC))) {
            final String only = keyOnly(key.key());
            if (!only.isEmpty()) {
                keys.add(only);
            }
        }
        if (keys.isEmpty()) {
            throw new Refused(
                    Reason.NO_PERSON_LISTED,
                    "the organization lists no person's key for " + project);
        }
        return List.copyOf(keys);
    }

    /** The person's own key, for a project no organization placed here. */
    private static String ownKey(final PoreloContext context, final String project)
            throws Refused, Impossible {
        final String unlisted = "the organization lists no project " + project;
        if (ProjectSource.resolve(context, project).file() == null) {
            throw new Refused(Reason.PROJECT_NOT_LISTED, unlisted);
        }
        return switch (ProjectCertifiers.of(context).certifying(project)) {
            case ProjectCertifiers.Answer.Own own -> own.key();
            case ProjectCertifiers.Answer.Nobody nobody -> {
                if (nobody.unsaid()) {
                    throw new Impossible(Cannot.LISTING_UNREADABLE, nobody.why());
                }
                throw new Refused(Reason.PROJECT_NOT_LISTED, unlisted + "; " + nobody.why());
            }
            // Placed since it was looked for: the next question finds its keys.
            case ProjectCertifiers.Answer.Listed listed ->
                    throw new Refused(Reason.PROJECT_NOT_LISTED, unlisted);
        };
    }

    /**
     * Asks ssh-keygen, the verifier every task signature here answers to, with the certifiers as
     * its allowed signers for this principal and namespace alone.
     */
    private static void keygenVerifies(
            final String service,
            final byte[] form,
            final String armored,
            final String principal,
            final List<String> certifiers,
            final String verifier)
            throws Refused, Impossible {
        Path dir = null;
        try {
            dir =
                    Files.createTempDirectory(
                            "porelo-verify-",
                            PosixFilePermissions.asFileAttribute(
                                    PosixFilePermissions.fromString("rwx------")));
            final Path message = Files.write(dir.resolve("form"), form);
            final Path signature =
                    Files.writeString(dir.resolve("form.sig"), armored, StandardCharsets.US_ASCII);
            final StringBuilder allowed = new StringBuilder();
            for (final String key : certifiers) {
                allowed.append(principal)
                        .append(" cert-authority,namespaces=\"")
                        .append(ServiceSigner.namespace(service))
                        .append("\" ")
                        .append(key)
                        .append('\n');
            }
            final Path signers =
                    Files.writeString(
                            dir.resolve("allowed_signers"),
                            allowed.toString(),
                            StandardCharsets.US_ASCII);
            final Path said = dir.resolve("said");
            final Process keygen =
                    new ProcessBuilder(
                                    BoundedPrograms.held(
                                            List.of(
                                                    verifier,
                                                    "-Y",
                                                    "verify",
                                                    "-f",
                                                    signers.toString(),
                                                    "-I",
                                                    principal,
                                                    "-n",
                                                    ServiceSigner.namespace(service),
                                                    "-s",
                                                    signature.toString())))
                            .redirectInput(message.toFile())
                            .redirectErrorStream(true)
                            .redirectOutput(said.toFile())
                            .start();
            // Waited for first: a read of its output would block past the bound.
            if (!keygen.waitFor(KEYGEN_SECONDS, TimeUnit.SECONDS)) {
                keygen.destroyForcibly();
                throw new Impossible(
                        Cannot.VERIFIER_FAILED,
                        "ssh-keygen did not answer in " + KEYGEN_SECONDS + " s");
            }
            // 255 is its own refusal; a signal ends it with 128 and the signal's number.
            if (keygen.exitValue() > 128 && keygen.exitValue() < 255) {
                throw new Impossible(
                        Cannot.VERIFIER_FAILED,
                        "ssh-keygen was ended by signal " + (keygen.exitValue() - 128));
            }
            if (keygen.exitValue() != 0) {
                throw new Refused(
                        Reason.NOT_VERIFIED,
                        "ssh-keygen does not verify the signature: " + printable(firstLine(said)));
            }
        } catch (final IOException ex) {
            throw new Impossible(
                    Cannot.VERIFIER_FAILED, "ssh-keygen cannot be run: " + ex.getMessage());
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Impossible(Cannot.VERIFIER_FAILED, "interrupted while ssh-keygen verified");
        } finally {
            delete(dir);
        }
    }

    private static void delete(final @org.jspecify.annotations.Nullable Path dir) {
        if (dir == null) {
            return;
        }
        try (var each = Files.list(dir)) {
            for (final Path file : each.toList()) {
                Files.deleteIfExists(file);
            }
            Files.deleteIfExists(dir);
        } catch (final IOException ex) {
            // A temporary file of public bytes alone: the signature and the form were handed in.
        }
    }

    private static String firstLine(final Path said) throws IOException {
        final byte[] bytes;
        try (java.io.InputStream in = Files.newInputStream(said)) {
            bytes = in.readNBytes(4096);
        }
        return new String(bytes, StandardCharsets.UTF_8).strip().lines().findFirst().orElse("");
    }

    private static boolean isRequestForm(final String service, final byte[] form) {
        final byte[] label = ServiceSigner.label(service).getBytes(StandardCharsets.US_ASCII);
        return form.length > label.length
                && Arrays.equals(form, 0, label.length, label, 0, label.length)
                && form[label.length] == 0;
    }

    /** A key line's type and key, without its comment; {@code ""} for a blank line. */
    private static String keyOnly(final String line) {
        final String[] fields = line.strip().split("\\s+");
        return fields.length < 2 ? "" : fields[0] + " " + fields[1];
    }

    private static String printable(final String value) {
        return value.replaceAll("[\\p{Cc}\\p{Cf}]", "?");
    }
}
