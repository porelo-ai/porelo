package org.fuin.porelo.app;

import java.io.IOException;
import java.io.PrintWriter;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.vault.SshCertificate;
import org.fuin.porelo.vault.SshSignature;
import org.fuin.porelo.wire.Json;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Verifies a task's signature over a request to the planner, and writes nothing that stays.
 *
 * <p>Run by the planner for each request a task's porelo-mcp signed: the request form and the
 * signature on standard input, the project by a flag. It answers the task only when the signature
 * verifies in the planner's namespace through a certificate naming exactly one task of that
 * project, issued by a person the organization lists for the project today, and valid now. {@code
 * ssh-keygen -Y verify} judges the signature and the certificate, as it judges every other task
 * signature here. Anything else is a refusal with a nonzero exit, an organization listing that
 * cannot be read among them, never an empty answer. The answer is a contract for the planner: its
 * names are kept.
 */
@picocli.CommandLine.Command(
        name = "verify-signature",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description =
                "Verifies a task's signature over a request to the planner, read on standard input.")
public class TaskVerifySignatureCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** The most bytes standard input may hold: a request form and its signature, in base64. */
    static final int MAX_INPUT = 16 * 1024;

    /** How long ssh-keygen is given. */
    static final long KEYGEN_SECONDS = 30;

    @Option(
            names = "--namespace",
            required = true,
            paramLabel = "NAMESPACE",
            description = "What the signature is for; only " + PlannerSigner.NAMESPACE + ".")
    private String namespace = "";

    @Option(
            names = "--project",
            required = true,
            paramLabel = "PROJECT",
            description = "The project the signing task must belong to.")
    private String project = "";

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.real();

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        if (!PlannerSigner.NAMESPACE.equals(namespace)) {
            return refuse(
                    err,
                    64,
                    "'"
                            + printable(namespace)
                            + "' is no namespace this verifies; only "
                            + PlannerSigner.NAMESPACE);
        }
        if (!project.matches(RemoteStart.PROJECT)) {
            return refuse(err, 64, "'" + printable(project) + "' is not a project name");
        }
        final byte[] form;
        final byte[] blob;
        try {
            final List<String> lines = lines(context.input().stream().readNBytes(MAX_INPUT + 1));
            form = Base64.getDecoder().decode(lines.get(0));
            blob = Base64.getUrlDecoder().decode(urlSafe(lines.get(1)));
        } catch (final IOException ex) {
            return refuse(err, 65, "standard input cannot be read: " + ex.getMessage());
        } catch (final Refused ex) {
            return refuse(err, 65, String.valueOf(ex.getMessage()));
        } catch (final IllegalArgumentException ex) {
            return refuse(err, 65, "standard input is not two lines of base64");
        }
        try {
            final Map<String, Object> answer = verify(form, blob);
            out.println(Json.write(answer));
            out.flush();
            return 0;
        } catch (final Refused ex) {
            return refuse(err, ex.code, String.valueOf(ex.getMessage()));
        }
    }

    private Map<String, Object> verify(final byte[] form, final byte[] blob) throws Refused {
        if (form.length > PlannerSigner.MOST || !isRequestForm(form)) {
            throw new Refused(
                    65,
                    "the signed bytes are no request form: at most "
                            + PlannerSigner.MOST
                            + " bytes, beginning with "
                            + PlannerSigner.LABEL
                            + " and a zero byte");
        }
        final String armored;
        final byte @org.jspecify.annotations.Nullable [] signer;
        try {
            armored = SshSignature.armor(blob);
            signer = SshSignature.signerOf(armored);
        } catch (final RuntimeException ex) {
            throw new Refused(65, "the signature is no SSH signature");
        }
        if (signer == null) {
            throw new Refused(65, "the signature is no SSH signature");
        }
        final SshCertificate certificate;
        try {
            certificate =
                    SshCertificate.read(
                            SshCertificate.TYPE + " " + Base64.getEncoder().encodeToString(signer));
        } catch (final RuntimeException ex) {
            // A certificate that does not read is no certificate: refused, never a stack trace.
            throw new Refused(65, "the signature is not made through a task's certificate");
        }
        final List<String> principals = certificate.principals();
        final String prefix = PlannerSigner.principal(project, "");
        final String principal = principals.size() == 1 ? principals.getFirst() : "";
        final String task =
                principal.startsWith(prefix) ? principal.substring(prefix.length()) : "";
        if (task.isEmpty() || ContainerName.refusal(project, task).isPresent()) {
            throw new Refused(
                    65,
                    "the certificate must name exactly one principal, "
                            + prefix
                            + "<task>, not "
                            + printable(String.join(", ", principals)));
        }
        final Instant now = Instant.now();
        if (!certificate.validAt(now)) {
            throw new Refused(
                    65,
                    "the certificate is valid from "
                            + certificate.validAfter()
                            + " until "
                            + certificate.validBefore()
                            + ", not now");
        }
        final List<String> certifiers = certifiers();
        if (!certifiers.contains(keyOnly(certificate.signer()))) {
            throw new Refused(
                    65,
                    "the certificate is signed by "
                            + certificate.fingerprint()
                            + "'s certifier, whom the organization does not list for "
                            + project
                            + " today");
        }
        keygenVerifies(form, armored, principal, certifiers);
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("principal", principal);
        answer.put("project", project);
        answer.put("task", task);
        return answer;
    }

    /** The keys the organization lists for the project today, every one it holds. */
    private List<String> certifiers() throws Refused {
        final OrganizationProjects.Placed placed;
        try {
            final OrganizationProjects projects = OrganizationProjects.of(context);
            final OrganizationProjects.Placed started = projects.find(project);
            // A host lists a project for its persons before any start here placed it.
            placed = started != null ? started : projects.host(project);
        } catch (final IOException | RuntimeException ex) {
            // Never an empty list: a listing that cannot be read would let nobody be refused.
            throw new Refused(
                    66,
                    "the organization's listing of "
                            + project
                            + " cannot be read: "
                            + ex.getMessage());
        }
        if (placed == null) {
            throw new Refused(65, "the organization lists no project " + project);
        }
        final List<String> keys = new ArrayList<>();
        for (final OrganizationProjects.Key key : placed.holding(LocalDate.now(ZoneOffset.UTC))) {
            final String only = keyOnly(key.key());
            if (!only.isEmpty()) {
                keys.add(only);
            }
        }
        if (keys.isEmpty()) {
            throw new Refused(65, "the organization lists no person's key for " + project);
        }
        return List.copyOf(keys);
    }

    /**
     * Asks ssh-keygen, the verifier every task signature here answers to, with the certifiers as
     * its allowed signers for this principal and namespace alone.
     */
    private static void keygenVerifies(
            final byte[] form,
            final String armored,
            final String principal,
            final List<String> certifiers)
            throws Refused {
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
                        .append(PlannerSigner.NAMESPACE)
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
                                    "ssh-keygen",
                                    "-Y",
                                    "verify",
                                    "-f",
                                    signers.toString(),
                                    "-I",
                                    principal,
                                    "-n",
                                    PlannerSigner.NAMESPACE,
                                    "-s",
                                    signature.toString())
                            .redirectInput(message.toFile())
                            .redirectErrorStream(true)
                            .redirectOutput(said.toFile())
                            .start();
            // Waited for first: a read of its output would block past the bound.
            if (!keygen.waitFor(KEYGEN_SECONDS, TimeUnit.SECONDS)) {
                keygen.destroyForcibly();
                throw new Refused(70, "ssh-keygen did not answer in " + KEYGEN_SECONDS + " s");
            }
            if (keygen.exitValue() != 0) {
                throw new Refused(
                        65,
                        "ssh-keygen does not verify the signature: " + printable(firstLine(said)));
            }
        } catch (final IOException ex) {
            throw new Refused(70, "ssh-keygen cannot be run: " + ex.getMessage());
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Refused(70, "interrupted while ssh-keygen verified");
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

    private static boolean isRequestForm(final byte[] form) {
        final byte[] label = PlannerSigner.LABEL.getBytes(StandardCharsets.US_ASCII);
        return form.length > label.length
                && Arrays.equals(form, 0, label.length, label, 0, label.length)
                && form[label.length] == 0;
    }

    /** Standard input's two lines: the request form and the signature, each in base64. */
    private static List<String> lines(final byte[] read) throws Refused {
        if (read.length > MAX_INPUT) {
            throw new Refused(65, "standard input holds more than " + MAX_INPUT + " bytes");
        }
        final String text = new String(read, StandardCharsets.US_ASCII);
        final List<String> lines = text.lines().map(String::strip).toList();
        if (lines.size() != 2 || lines.get(0).isEmpty() || lines.get(1).isEmpty()) {
            throw new Refused(
                    65,
                    "standard input must be two lines: the request form, then its signature,"
                            + " each in base64");
        }
        return lines;
    }

    /** The signature as base64url either way, padding dropped. */
    private static String urlSafe(final String base64) {
        return base64.replace('+', '-').replace('/', '_').replace("=", "");
    }

    /** A key line's type and key, without its comment; {@code ""} for a blank line. */
    private static String keyOnly(final String line) {
        final String[] fields = line.strip().split("\\s+");
        return fields.length < 2 ? "" : fields[0] + " " + fields[1];
    }

    private static String printable(final String value) {
        return value.replaceAll("[\\p{Cc}\\p{Cf}]", "?");
    }

    private static int refuse(final PrintWriter err, final int code, final String message) {
        err.println("porelo: " + printable(message));
        err.flush();
        return code;
    }

    /** Why nothing is answered, and the exit it ends with. */
    private static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        private final int code;

        Refused(final int code, final String message) {
            super(message);
            this.code = code;
        }
    }
}
