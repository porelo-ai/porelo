package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.task.ServiceSigner;
import org.fuin.porelo.app.task.TaskSignatureCheck;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.vault.OpenSshPrivateKey;
import org.fuin.porelo.vault.SshCertificate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link TaskSignatureCheck} that the interface's own test cannot make: with the key
 * porelod signs with, and with a verifier that does not run.
 */
class TaskSignatureCheckTest {

    private static final String SERVICE = "ledger";

    @TempDir Path dir;

    private PoreloContext context;

    private String person = "";

    @BeforeEach
    void keys() throws Exception {
        context = context();
        keygen("person");
        keygen("stranger");
        keygen("task");
        person = Files.readString(dir.resolve("person.pub")).strip();
    }

    @Test
    void whatPorelodSignsTheVerifierAnswers() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("alice", person));
        certify("person", "task:demo:fix", "-5m:+1d");
        final TaskSecrets.Signing signing =
                new TaskSecrets.Signing(
                        OpenSshPrivateKey.seedBase64(Files.readString(dir.resolve("task"))),
                        Files.readString(dir.resolve("task-cert.pub")).strip());
        final byte[] form = form();
        final String armored =
                ServiceSigner.sign(
                                SERVICE,
                                "demo",
                                "fix",
                                form,
                                () -> Optional.of(signing),
                                java.time.Instant.now())
                        .signature();

        assertThat(
                        TaskSignatureCheck.check(
                                context,
                                SERVICE,
                                "demo",
                                form,
                                Base64.getUrlDecoder().decode(blob(armored))))
                .isEqualTo(
                        new TaskSignatureCheck.Answer(
                                "task:demo:fix",
                                "demo",
                                "fix",
                                SshCertificate.read(signing.certificate()).key()));
    }

    @Test
    void aProjectOfNoOrganizationIsJudgedByItsPersonsOwnCard() throws Exception {
        final Path file = context.paths().projects().defaultProjectFile("demo");
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                "project:\n  name: demo\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\n");
        final byte[] form = form();
        final byte[] own =
                Base64.getUrlDecoder().decode(signed("person", "task:demo:fix", "-5m:+1d", form));
        final byte[] strangers =
                Base64.getUrlDecoder().decode(signed("stranger", "task:demo:fix", "-5m:+1d", form));

        assertThat(refusal(form, own))
                .as("without a card")
                .isEqualTo(TaskSignatureCheck.Reason.PROJECT_NOT_LISTED);

        final org.fuin.porelo.vault.SigningKey key =
                new org.fuin.porelo.vault.SigningKey(
                        Base64.getDecoder()
                                .decode(
                                        OpenSshPrivateKey.seedBase64(
                                                Files.readString(dir.resolve("person")))),
                        "person");
        final java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        new org.fuin.porelo.app.account.IdentityStore(context)
                .keep(
                        org.fuin.porelo.vault.PersonCard.write(
                                "alice", "Alice", "", key, today, today.plusDays(30), null));
        assertThat(TaskSignatureCheck.check(context, SERVICE, "demo", form, own).task())
                .isEqualTo("fix");
        assertThat(refusal(form, strangers))
                .isEqualTo(TaskSignatureCheck.Reason.CERTIFIER_NOT_LISTED);

        PlacedFixture.record(context, "demo", PlacedFixture.key("bob", strangersKey()));
        assertThat(refusal(form, own))
                .as("once the organization has it")
                .isEqualTo(TaskSignatureCheck.Reason.CERTIFIER_NOT_LISTED);
    }

    private String strangersKey() throws Exception {
        return Files.readString(dir.resolve("stranger.pub")).strip();
    }

    private TaskSignatureCheck.@org.jspecify.annotations.Nullable Reason refusal(
            final byte[] form, final byte[] blob) throws Exception {
        try {
            TaskSignatureCheck.check(context, SERVICE, "demo", form, blob);
        } catch (final TaskSignatureCheck.Refused ex) {
            return ex.reason();
        }
        return null;
    }

    @Test
    void aVerifierThatCannotRunIsNeitherARefusalNorAnAnswer() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("alice", person));
        final byte[] form = form();
        final byte[] blob =
                Base64.getUrlDecoder().decode(signed("person", "task:demo:fix", "-5m:+1d", form));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                TaskSignatureCheck.check(
                                        context, SERVICE, "demo", form, blob, path("ssh-keygen")))
                .isInstanceOfSatisfying(
                        TaskSignatureCheck.Impossible.class,
                        ex ->
                                assertThat(ex.reason())
                                        .as("a verifier that did not run")
                                        .isEqualTo(TaskSignatureCheck.Cannot.VERIFIER_FAILED));
    }

    @Test
    void aVerifierThatIsKilledIsNeitherARefusalNorAnAnswer() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("alice", person));
        final Path killed = dir.resolve("ssh-keygen");
        Files.writeString(killed, "#!/bin/sh\nkill -9 $$\n");
        Files.setPosixFilePermissions(
                killed, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        assertThat(impossible(killed.toString()))
                .isEqualTo(TaskSignatureCheck.Cannot.VERIFIER_FAILED);
    }

    @Test
    void aListingThatCannotBeLookedIntoIsNeitherARefusalNorAnAnswer() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("alice", person));
        final Path listings = context.paths().projects().organizationProjects();
        final var before = Files.getPosixFilePermissions(listings);
        Files.setPosixFilePermissions(listings, java.util.Set.of());
        try {
            org.junit.jupiter.api.Assumptions.assumeFalse(
                    Files.isExecutable(listings), "an account that may look anywhere");
            assertThat(impossible("ssh-keygen"))
                    .isEqualTo(TaskSignatureCheck.Cannot.LISTING_UNREADABLE);
        } finally {
            Files.setPosixFilePermissions(listings, before);
        }
    }

    private TaskSignatureCheck.@org.jspecify.annotations.Nullable Cannot impossible(
            final String verifier) throws Exception {
        final byte[] form = form();
        final byte[] blob =
                Base64.getUrlDecoder().decode(signed("person", "task:demo:fix", "-5m:+1d", form));
        try {
            TaskSignatureCheck.check(context, SERVICE, "demo", form, blob, verifier);
        } catch (final TaskSignatureCheck.Impossible ex) {
            return ex.reason();
        } catch (final TaskSignatureCheck.Refused ex) {
            throw new AssertionError("refused as " + ex.reason(), ex);
        }
        return null;
    }

    /** A request form as porelo-mcp builds one: the label, a zero byte, length-prefixed fields. */
    private static byte[] form() {
        final ByteArrayOutputStream form = new ByteArrayOutputStream();
        form.writeBytes(ServiceSigner.label(SERVICE).getBytes(StandardCharsets.US_ASCII));
        form.write(0);
        for (final String field :
                new String[] {
                    "POST", "/projects/demo/states", "127.0.0.1:4711", "application/json"
                }) {
            final byte[] bytes = field.getBytes(StandardCharsets.US_ASCII);
            form.write(bytes.length >>> 24);
            form.write(bytes.length >>> 16);
            form.write(bytes.length >>> 8);
            form.write(bytes.length);
            form.writeBytes(bytes);
        }
        return form.toByteArray();
    }

    /** The SSHSIG ssh-keygen writes with a certificate the named person issued, as base64url. */
    private String signed(
            final String certifier,
            final String principal,
            final String validity,
            final byte[] form)
            throws Exception {
        return signedIn(ServiceSigner.namespace(SERVICE), certifier, principal, validity, form);
    }

    private String signedIn(
            final String namespace,
            final String certifier,
            final String principal,
            final String validity,
            final byte[] form)
            throws Exception {
        certify(certifier, principal, validity);
        final Path message = Files.write(dir.resolve("form"), form);
        Files.deleteIfExists(dir.resolve("form.sig"));
        final Process sign =
                new ProcessBuilder(
                                "ssh-keygen",
                                "-q",
                                "-Y",
                                "sign",
                                "-f",
                                // The certificate, its key beside it, names the signer.
                                path("task-cert.pub"),
                                "-n",
                                namespace,
                                message.toString())
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
        assertThat(sign.waitFor()).isZero();
        return blob(Files.readString(dir.resolve("form.sig")));
    }

    private static String blob(final String armored) {
        final String body =
                armored.replace("-----BEGIN SSH SIGNATURE-----", "")
                        .replace("-----END SSH SIGNATURE-----", "")
                        .replaceAll("\\s", "");
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(Base64.getDecoder().decode(body));
    }

    private void certify(final String certifier, final String principal, final String validity)
            throws Exception {
        Files.deleteIfExists(dir.resolve("task-cert.pub"));
        run(
                "ssh-keygen",
                "-q",
                "-s",
                path(certifier),
                "-I",
                "porelo task fix by alice",
                "-n",
                principal,
                "-V",
                validity,
                path("task.pub"));
    }

    private void keygen(final String name) throws Exception {
        run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-C", name, "-f", path(name));
    }

    private String path(final String name) {
        return dir.resolve(name).toString();
    }

    private PoreloContext context() {
        final Path home = dir.resolve("home");
        return new PoreloContext(
                new ProcessCommandRunner(),
                new PoreloPaths(XdgPaths.of(name -> null, home), home.resolve("bin")),
                args -> 0);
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
