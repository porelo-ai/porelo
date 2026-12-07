package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.task.ServiceSigner;
import org.fuin.porelo.vault.OpenSshPrivateKey;
import org.fuin.porelo.vault.SshCertificate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link ServiceSigner}: a task's request to a service its project lists signed with the
 * task's key, through its certificate, in that service's namespace alone.
 */
class ServiceSignerTest {

    private static final String SERVICE = "ledger";

    @TempDir Path dir;

    /**
     * A test vector: a service's request form, and what {@code ssh-keygen -Y sign -f task-cert.pub
     * -n porelo-service-ledger} wrote over it with the task's throwaway key, made for the vector
     * alone. Ed25519 signs the same bytes alike, so porelod's signature is that one, byte for byte,
     * and the planner and porelo-mcp are held to the same form.
     */
    @Test
    void theSignatureOverTheVectorIsTheOneSshKeygenWrote() throws Exception {
        final TaskSecrets.Signing signing =
                new TaskSecrets.Signing(
                        OpenSshPrivateKey.seedBase64(vector("task-key")),
                        vector("task-cert.pub").strip());
        final byte[] form = vectorBytes("form.bin");

        final ServiceSigner.Signed signed =
                ServiceSigner.sign(
                        SERVICE,
                        "walk357",
                        "coord",
                        form,
                        () -> Optional.of(signing),
                        Instant.parse("2026-12-01T00:00:00Z"));

        assertThat(signed.principal()).isEqualTo("task:walk357:coord");
        assertThat(signed.signature().strip()).isEqualTo(vector("form.bin.sig").strip());
    }

    private static String vector(final String name) throws Exception {
        return new String(vectorBytes(name), StandardCharsets.UTF_8);
    }

    private static byte[] vectorBytes(final String name) throws Exception {
        try (java.io.InputStream in =
                ServiceSignerTest.class.getResourceAsStream("service-request-vector/" + name)) {
            assertThat(in).as(name).isNotNull();
            return java.util.Objects.requireNonNull(in).readAllBytes();
        }
    }

    @Test
    void aRequestSignedForATaskVerifiesInTheServicesNamespaceAndInNoOther() throws Exception {
        final TaskSecrets.Signing signing = certified("task:demo:fix", "+1d");
        final byte[] request = request("GET");

        final ServiceSigner.Signed signed =
                ServiceSigner.sign(
                        SERVICE, "demo", "fix", request, () -> Optional.of(signing), now());

        assertThat(signed.principal()).isEqualTo("task:demo:fix");
        Files.writeString(dir.resolve("request.sig"), signed.signature());
        assertThat(verifies(request, "task:demo:fix", ServiceSigner.namespace(SERVICE))).isTrue();
        assertThat(verifies(request, "task:demo:fix", "git")).as("never a commit's").isFalse();
        assertThat(verifies(request, "task:demo:fix", "porelo-message"))
                .as("never a message's")
                .isFalse();
        assertThat(verifies(request("PUT"), "task:demo:fix", ServiceSigner.namespace(SERVICE)))
                .as("over these bytes alone")
                .isFalse();
    }

    @Test
    void theNamespaceAndTheLabelAreBuiltFromTheServicesName() {

        assertThat(ServiceSigner.namespace("billing")).isEqualTo("porelo-service-billing");
        assertThat(ServiceSigner.label("billing"))
                .isEqualTo("porelo-service-billing-task-request-1");
    }

    @Test
    void aNameThatIsNoServicesIsRefusedBeforeAnyNamespaceOrLabelIsBuilt() {
        for (final String bad : List.of("", "Ledger", "led ger", "led\0ger", "a".repeat(33))) {
            assertThatThrownBy(() -> ServiceSigner.namespace(bad))
                    .as(bad)
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> ServiceSigner.label(bad))
                    .as(bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void aRequestFormOfAnotherServiceIsNotSignedAndItsNamespaceIsNotVerified() throws Exception {
        final TaskSecrets.Signing signing = certified("task:demo:fix", "+1d");
        final byte[] request = request("GET");

        assertThatThrownBy(
                        () ->
                                ServiceSigner.sign(
                                        "billing",
                                        "demo",
                                        "fix",
                                        request,
                                        () -> Optional.of(signing),
                                        now()))
                .isInstanceOfSatisfying(
                        ServiceSigner.Refused.class,
                        refused ->
                                assertThat(refused.why())
                                        .isEqualTo(ServiceSigner.Why.NOT_A_REQUEST));
        Files.writeString(
                dir.resolve("request.sig"),
                ServiceSigner.sign(
                                SERVICE, "demo", "fix", request, () -> Optional.of(signing), now())
                        .signature());
        assertThat(verifies(request, "task:demo:fix", ServiceSigner.namespace("billing")))
                .as("a service's signature is no other's")
                .isFalse();
    }

    @Test
    void bytesThatAreNoRequestFormAreRefusedBeforeTheKeyIsRead() throws Exception {
        final TaskSecrets.Signing signing = certified("task:demo:fix", "+1d");
        final byte[] commit = "tree 1\n\nfix\n".getBytes(StandardCharsets.UTF_8);
        // The label without its zero byte, and another form's label, are not this form.
        final byte[] noZero =
                (ServiceSigner.label(SERVICE) + "x").getBytes(StandardCharsets.US_ASCII);

        for (final byte[] bytes : new byte[][] {commit, noZero, new byte[0]}) {
            assertThatThrownBy(
                            () ->
                                    ServiceSigner.sign(
                                            SERVICE,
                                            "demo",
                                            "fix",
                                            bytes,
                                            () -> {
                                                throw new AssertionError("the key was read");
                                            },
                                            now()))
                    .isInstanceOfSatisfying(
                            ServiceSigner.Refused.class,
                            refused ->
                                    assertThat(refused.why())
                                            .isEqualTo(ServiceSigner.Why.NOT_A_REQUEST));
        }
        assertThat(signing).isNotNull();
    }

    @Test
    void aRequestPastTheBoundIsRefusedAndOneAtItIsSigned() throws Exception {
        final TaskSecrets.Signing signing = certified("task:demo:fix", "+1d");
        final byte[] at = padded(ServiceSigner.MOST);

        assertThat(
                        ServiceSigner.sign(
                                SERVICE, "demo", "fix", at, () -> Optional.of(signing), now()))
                .isNotNull();
        assertThatThrownBy(
                        () ->
                                ServiceSigner.sign(
                                        SERVICE,
                                        "demo",
                                        "fix",
                                        padded(ServiceSigner.MOST + 1),
                                        () -> Optional.of(signing),
                                        now()))
                .isInstanceOfSatisfying(
                        ServiceSigner.Refused.class,
                        refused ->
                                assertThat(refused.why())
                                        .isEqualTo(ServiceSigner.Why.NOT_A_REQUEST));
    }

    @Test
    void aCertificateNamingAnotherTaskSignsNothing() throws Exception {
        final TaskSecrets.Signing signing = certified("task:demo:other", "+1d");

        assertThatThrownBy(
                        () ->
                                ServiceSigner.sign(
                                        SERVICE,
                                        "demo",
                                        "fix",
                                        request("GET"),
                                        () -> Optional.of(signing),
                                        now()))
                .isInstanceOfSatisfying(
                        ServiceSigner.Refused.class,
                        refused -> {
                            assertThat(refused.why()).isEqualTo(ServiceSigner.Why.UNCERTIFIED);
                            assertThat(refused.getMessage())
                                    .contains("task:demo:other", "task:demo:fix");
                        });
    }

    @Test
    void aTaskWithoutAReadableKeySignsNothing() {
        // A locked vault and a task never certified both read as no key.
        assertThatThrownBy(
                        () ->
                                ServiceSigner.sign(
                                        SERVICE,
                                        "demo",
                                        "fix",
                                        request("GET"),
                                        Optional::empty,
                                        now()))
                .isInstanceOfSatisfying(
                        ServiceSigner.Refused.class,
                        refused ->
                                assertThat(refused.why()).isEqualTo(ServiceSigner.Why.UNCERTIFIED));
    }

    @Test
    void anEndedCertificateSignsNothingAndSaysWhenItEnded() throws Exception {
        final TaskSecrets.Signing signing = certified("task:demo:fix", "+1d");
        final Instant ended = SshCertificate.read(signing.certificate()).validBefore();

        assertThatThrownBy(
                        () ->
                                ServiceSigner.sign(
                                        SERVICE,
                                        "demo",
                                        "fix",
                                        request("GET"),
                                        () -> Optional.of(signing),
                                        ended))
                .isInstanceOfSatisfying(
                        ServiceSigner.Refused.class,
                        refused -> {
                            assertThat(refused.why()).isEqualTo(ServiceSigner.Why.ENDED);
                            assertThat(refused.ended()).contains(ended);
                        });
    }

    @Test
    void aCertificateNotYetValidOrUnreadableSignsNothing() throws Exception {
        final TaskSecrets.Signing signing = certified("task:demo:fix", "+1h:+1d");
        final TaskSecrets.Signing garbled =
                new TaskSecrets.Signing(signing.seed(), "ssh-ed25519-cert-v01@openssh.com AAAA");

        for (final TaskSecrets.Signing each : List.of(signing, garbled)) {
            assertThatThrownBy(
                            () ->
                                    ServiceSigner.sign(
                                            SERVICE,
                                            "demo",
                                            "fix",
                                            request("GET"),
                                            () -> Optional.of(each),
                                            now()))
                    .isInstanceOfSatisfying(
                            ServiceSigner.Refused.class,
                            refused ->
                                    assertThat(refused.why())
                                            .isEqualTo(ServiceSigner.Why.UNCERTIFIED));
        }
    }

    @Test
    void theSignatureNeverHoldsTheSeed() throws Exception {
        final TaskSecrets.Signing signing = certified("task:demo:fix", "+1d");

        final ServiceSigner.Signed signed =
                ServiceSigner.sign(
                        SERVICE, "demo", "fix", request("GET"), () -> Optional.of(signing), now());

        assertThat(signed.signature()).doesNotContain(signing.seed());
        assertThat(signed.toString()).doesNotContain(signing.seed());
    }

    private static Instant now() {
        return Instant.now();
    }

    /** A request form: the label, a zero byte, then fields each prefixed by its length. */
    private static byte[] request(final String method) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ServiceSigner.label(SERVICE).getBytes(StandardCharsets.US_ASCII));
        out.write(0);
        for (final String field : new String[] {method, "/issues/7", "127.0.0.1:4711", ""}) {
            final byte[] bytes = field.getBytes(StandardCharsets.US_ASCII);
            out.write(bytes.length >>> 24);
            out.write(bytes.length >>> 16);
            out.write(bytes.length >>> 8);
            out.write(bytes.length);
            out.writeBytes(bytes);
        }
        return out.toByteArray();
    }

    /** A request form padded to exactly a length. */
    private static byte[] padded(final int length) {
        final byte[] bytes = new byte[length];
        final byte[] head = request("GET");
        System.arraycopy(head, 0, bytes, 0, head.length);
        return bytes;
    }

    /** A throwaway task key, certified for a principal by a throwaway person's key. */
    private TaskSecrets.Signing certified(final String principal, final String validity)
            throws Exception {
        run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-C", "person", "-f", path("person"));
        run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-C", "task", "-f", path("task"));
        run(
                "ssh-keygen",
                "-q",
                "-s",
                path("person"),
                "-I",
                "porelo task by alice",
                "-n",
                principal,
                "-V",
                validity,
                path("task.pub"));
        // Every namespace the task's key signs in, so only the namespace in the signature decides.
        Files.writeString(
                dir.resolve("allowed"),
                "task:demo:* cert-authority,namespaces=\"porelo-service-ledger,porelo-service-billing,git,porelo-message\" "
                        + Files.readString(dir.resolve("person.pub")));
        return new TaskSecrets.Signing(
                OpenSshPrivateKey.seedBase64(Files.readString(dir.resolve("task"))),
                Files.readString(dir.resolve("task-cert.pub")).strip());
    }

    private String path(final String name) {
        return dir.resolve(name).toString();
    }

    /** Whether ssh-keygen verifies the signature beside the bytes as by a principal. */
    private boolean verifies(final byte[] bytes, final String principal, final String namespace)
            throws Exception {
        Files.write(dir.resolve("request"), bytes);
        final Process verify =
                new ProcessBuilder(
                                "ssh-keygen",
                                "-Y",
                                "verify",
                                "-n",
                                namespace,
                                "-I",
                                principal,
                                "-f",
                                path("allowed"),
                                "-s",
                                path("request.sig"))
                        .redirectInput(dir.resolve("request").toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
        return verify.waitFor() == 0;
    }

    private static void run(final String... command) throws Exception {
        assertThat(
                        new ProcessBuilder(command)
                                .redirectErrorStream(true)
                                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                                .start()
                                .waitFor())
                .isZero();
    }
}
