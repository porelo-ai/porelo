package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.vault.OpenSshPrivateKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests for {@code porelo task verify-signature}: the planner's one verifier of a task's request,
 * with real keys and certificates ssh-keygen made, against the organization's listing.
 */
class TaskVerifySignatureCommandTest {

    @TempDir Path dir;

    private final StringWriter out = new StringWriter();
    private final StringWriter err = new StringWriter();

    private PoreloContext context;

    private String person = "";

    @BeforeEach
    void keys() throws Exception {
        context = context(new ByteArrayInputStream(new byte[0]));
        keygen("person");
        keygen("stranger");
        keygen("task");
        person = Files.readString(dir.resolve("person.pub")).strip();
    }

    @Test
    void aRequestSignedByACertifiedTaskOfTheProjectIsAnsweredWithItsTask() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("alice", person));
        final byte[] form = form();

        final int code = execute(input(form, signed("person", "task:demo:fix", "-5m:+1d", form)));

        assertThat(code).as(err.toString()).isZero();
        assertThat(out.toString().strip())
                .isEqualTo(
                        "{\"principal\":\"task:demo:fix\",\"project\":\"demo\",\"task\":\"fix\"}");
    }

    @Test
    void theSignatureMayComeAsStandardBase64Too() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("alice", person));
        final byte[] form = form();
        final String url = signed("person", "task:demo:fix", "-5m:+1d", form);
        final String standard =
                Base64.getEncoder().encodeToString(Base64.getUrlDecoder().decode(url));

        assertThat(execute(input(form, standard))).as(err.toString()).isZero();
    }

    @Test
    void aTaskOfAnotherProjectIsRefused() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("alice", person));
        PlacedFixture.record(context, "other", PlacedFixture.key("alice", person));
        final byte[] form = form();

        final int code =
                execute(
                        input(form, signed("person", "task:demo:fix", "-5m:+1d", form)),
                        "--project",
                        "other");

        assertThat(code).isNotZero();
        assertThat(err.toString()).contains("task:other:<task>");
        assertThat(out.toString()).isEmpty();
    }

    @Test
    void aCertificateNamingMoreThanOneTaskOrAPatternIsRefused() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("alice", person));
        final byte[] form = form();

        for (final String principals : List.of("task:demo:fix,task:demo:other", "task:demo:*")) {
            final int code = execute(input(form, signed("person", principals, "-5m:+1d", form)));

            assertThat(code).as(principals).isNotZero();
            assertThat(err.toString()).contains("exactly one principal");
            assertThat(out.toString()).isEmpty();
        }
    }

    @Test
    void aCertificateFromAPersonTheOrganizationDoesNotListIsRefused() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("alice", person));
        final byte[] form = form();

        final int code = execute(input(form, signed("stranger", "task:demo:fix", "-5m:+1d", form)));

        assertThat(code).isNotZero();
        assertThat(err.toString()).contains("does not list");
        assertThat(out.toString()).isEmpty();
    }

    @Test
    void aCertifierWhoseListedKeyIsRevokedIsRefused() throws Exception {
        PlacedFixture.record(
                context,
                "demo",
                new OrganizationProjects.Key(
                        "alice",
                        "member",
                        person,
                        LocalDate.of(2000, 1, 1),
                        LocalDate.of(2999, 1, 1),
                        "2001-01-01"));
        final byte[] form = form();

        final int code = execute(input(form, signed("person", "task:demo:fix", "-5m:+1d", form)));

        assertThat(code).isNotZero();
        assertThat(out.toString()).isEmpty();
    }

    @Test
    void anEndedCertificateIsRefused() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("alice", person));
        final byte[] form = form();

        final int code =
                execute(input(form, signed("person", "task:demo:fix", "20200101:20200108", form)));

        assertThat(code).isNotZero();
        assertThat(err.toString()).contains("not now");
        assertThat(out.toString()).isEmpty();
    }

    @Test
    void aChangedByteOfTheRequestIsRefused() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("alice", person));
        final byte[] form = form();
        final String signature = signed("person", "task:demo:fix", "-5m:+1d", form);
        form[form.length - 1] ^= 1;

        final int code = execute(input(form, signature));

        assertThat(code).isNotZero();
        assertThat(err.toString()).contains("ssh-keygen does not verify");
        assertThat(out.toString()).isEmpty();
    }

    @Test
    void aSignatureInAnotherNamespaceIsRefused() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("alice", person));
        final byte[] form = form();

        final int code =
                execute(input(form, signedIn("git", "person", "task:demo:fix", "-5m:+1d", form)));

        assertThat(code).isNotZero();
        assertThat(out.toString()).isEmpty();
    }

    @Test
    void bytesThatAreNoRequestFormAreRefused() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("alice", person));
        final byte[] commit = "tree 1\n\nfix\n".getBytes(StandardCharsets.UTF_8);

        final int code =
                execute(input(commit, signed("person", "task:demo:fix", "-5m:+1d", commit)));

        assertThat(code).isNotZero();
        assertThat(err.toString()).contains("no request form");
    }

    @Test
    void anOrganizationListingThatCannotBeReadIsARefusalNeverAnAnswer() throws Exception {
        PlacedFixture.record(context, "demo", PlacedFixture.key("alice", person));
        final byte[] form = form();
        final String signature = signed("person", "task:demo:fix", "-5m:+1d", form);
        try (Stream<Path> files = Files.walk(dir.resolve("home"))) {
            final List<Path> listing =
                    files.filter(Files::isRegularFile)
                            .filter(file -> contains(file, "forge.example/demo"))
                            .toList();
            assertThat(listing).as("the listing written").isNotEmpty();
            for (final Path file : listing) {
                Files.writeString(file, "{ not a listing");
            }
        }

        final int code = execute(input(form, signature));

        assertThat(code).isEqualTo(66);
        assertThat(err.toString()).contains("cannot be read");
        assertThat(out.toString()).isEmpty();
    }

    @Test
    void aProjectTheOrganizationDoesNotListIsRefused() throws Exception {
        final byte[] form = form();

        final int code = execute(input(form, signed("person", "task:demo:fix", "-5m:+1d", form)));

        assertThat(code).isNotZero();
        assertThat(out.toString()).isEmpty();
    }

    @Test
    void anotherNamespaceThanThePlannersIsAUsageError() throws Exception {
        final int code = execute(new byte[0], "--namespace", "git", "--project", "demo");

        assertThat(code).isEqualTo(64);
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
                PlannerSigner.sign(
                                "demo",
                                "fix",
                                form,
                                () -> Optional.of(signing),
                                java.time.Instant.now())
                        .signature();

        assertThat(execute(input(form, blob(armored)))).as(err.toString()).isZero();
    }

    private static boolean contains(final Path file, final String text) {
        try {
            return Files.readString(file).contains(text);
        } catch (final java.io.IOException | java.io.UncheckedIOException ex) {
            return false;
        }
    }

    /** A request form as porelo-mcp builds one: the label, a zero byte, length-prefixed fields. */
    private static byte[] form() {
        final ByteArrayOutputStream form = new ByteArrayOutputStream();
        form.writeBytes(PlannerSigner.LABEL.getBytes(StandardCharsets.US_ASCII));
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

    private static byte[] input(final byte[] form, final String signature) {
        return (Base64.getEncoder().encodeToString(form) + "\n" + signature + "\n")
                .getBytes(StandardCharsets.US_ASCII);
    }

    /** The SSHSIG ssh-keygen writes with a certificate the named person issued, as base64url. */
    private String signed(
            final String certifier,
            final String principal,
            final String validity,
            final byte[] form)
            throws Exception {
        return signedIn(PlannerSigner.NAMESPACE, certifier, principal, validity, form);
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

    private int execute(final byte[] input) {
        return execute(input, "--namespace", PlannerSigner.NAMESPACE, "--project", "demo");
    }

    private int execute(final byte[] input, final String... args) {
        out.getBuffer().setLength(0);
        err.getBuffer().setLength(0);
        final CommandLine cmd = PoreloCli.commandLine(context(new ByteArrayInputStream(input)));
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        final List<String> all = new ArrayList<>(List.of("task", "verify-signature"));
        if (args.length == 2 && "--project".equals(args[0])) {
            all.addAll(List.of("--namespace", PlannerSigner.NAMESPACE));
        }
        all.addAll(List.of(args));
        return cmd.execute(all.toArray(String[]::new));
    }

    private PoreloContext context(final java.io.InputStream input) {
        final Path home = dir.resolve("home");
        return new PoreloContext(
                        new ProcessCommandRunner(),
                        new PoreloPaths(XdgPaths.of(name -> null, home), home.resolve("bin")),
                        args -> 0)
                .reading(new StandardInput(input, false));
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
