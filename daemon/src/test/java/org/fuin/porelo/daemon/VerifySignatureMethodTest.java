package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.ServiceSigner;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@code VerifySignature}: a service that took a wrong answer for a right one would do
 * what another task, another project or nobody's task asked.
 */
class VerifySignatureMethodTest {

    private static final String SERVICE = "ledger";

    @TempDir Path dir;

    private PoreloContext context;

    private VarlinkServer server;

    private VarlinkClient client;

    @BeforeEach
    void serve() throws Exception {
        final Path home = dir.resolve("home");
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                "XDG_RUNTIME_DIR".equals(name)
                                        ? dir.resolve("run").toString()
                                        : null,
                        home);
        context =
                new PoreloContext(
                                new ProcessCommandRunner(),
                                new PoreloPaths(xdg, home.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        keygen("person");
        keygen("stranger");
        keygen("task");
        server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"));
        Thread.ofVirtual().start(server);
        client = new VarlinkClient(server.socketPath());
    }

    @AfterEach
    void close() throws Exception {
        client.close();
        server.close();
    }

    @Test
    void aCertifiedTasksSignatureIsAnsweredWithItsTaskInEitherBase64() throws Exception {
        listed("demo", "2999-01-01", "null");
        final String url = signed("person", "task:demo:fix", "-5m:+1d", form());
        final Map<String, Object> expected =
                Map.of("principal", "task:demo:fix", "project", "demo", "task", "fix");

        assertThat(verify("demo", form(), url)).as("base64url").isEqualTo(expected);
        assertThat(
                        verify(
                                "demo",
                                form(),
                                Base64.getEncoder()
                                        .encodeToString(Base64.getUrlDecoder().decode(url))))
                .as("base64")
                .isEqualTo(expected);
    }

    // Harm: a signature made in the namespace the one fixed service once had is still taken, so a
    // request signed for no listed service is read as a task's own, or a service's own signature
    // is refused for the namespace that names it.
    @Test
    void aSignatureInTheOldFixedNamespaceIsRefusedAndTheServicesOwnIsAccepted() throws Exception {
        listed("demo", "2999-01-01", "null");
        final byte[] form = form();
        final String old = signedIn("porelo-planner", "person", "task:demo:fix", "-5m:+1d", form);
        final String own = signed("person", "task:demo:fix", "-5m:+1d", form);

        assertThat(refused("demo", form, old))
                .as("a refusal of the signature, never an answer that nothing could be judged")
                .isEqualTo("notVerified");
        assertThat(verify("demo", form, own))
                .as("the same bytes in the namespace of the named service")
                .isEqualTo(Map.of("principal", "task:demo:fix", "project", "demo", "task", "fix"));
    }

    @Test
    void eachRefusalNamesItsReason() throws Exception {
        listed("demo", "2999-01-01", "null");
        listed("other", "2999-01-01", "null");
        final byte[] form = form();
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form);
        final byte[] changed = form();
        changed[changed.length - 1] ^= 1;

        assertThat(refused("other", form, good)).isEqualTo("wrongPrincipal");
        assertThat(refused("demo", changed, good)).isEqualTo("notVerified");
        // A project this machine has a file for, which the organization does not list.
        file(
                context.paths().projects().defaultProjectFile("missing"),
                "missing",
                "signed: [" + SERVICE + "]\n");
        assertThat(refused("missing", form, missing(form))).isEqualTo("projectNotListed");
        assertThat(refused("demo", form, "")).isEqualTo("notASignature");
        for (final String principals : List.of("task:demo:fix,task:demo:other", "task:demo:*")) {
            assertThat(refused("demo", form, signed("person", principals, "-5m:+1d", form)))
                    .as(principals)
                    .isEqualTo("wrongPrincipal");
        }
        assertThat(refused("demo", form, signed("stranger", "task:demo:fix", "-5m:+1d", form)))
                .isEqualTo("certifierNotListed");
        assertThat(
                        refused(
                                "demo",
                                form,
                                signed("person", "task:demo:fix", "20200101:20200108", form)))
                .isEqualTo("notValidNow");
        assertThat(
                        refused(
                                "demo",
                                form,
                                signedIn("git", "person", "task:demo:fix", "-5m:+1d", form)))
                .as("a commit's signature")
                .isEqualTo("notVerified");
        final byte[] commit = "tree 1\n\nfix\n".getBytes(StandardCharsets.UTF_8);
        assertThat(refused("demo", commit, signed("person", "task:demo:fix", "-5m:+1d", commit)))
                .isEqualTo("notARequest");
        assertThat(refused("demo", form, plain(form)))
                .as("made with the bare key")
                .isEqualTo("notCertified");
    }

    @Test
    void aRevokedKeyLeavesNoPersonListed() throws Exception {
        listed("demo", "2999-01-01", "\"2001-01-01\"");
        assertThat(refused("demo", form(), signed("person", "task:demo:fix", "-5m:+1d", form())))
                .isEqualTo("noPersonListed");
    }

    @Test
    void aListingThatCannotBeReadIsNeitherARefusalNorAnAnswer() throws Exception {
        listed("demo", "2999-01-01", "null");
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form());
        Files.writeString(record("demo"), "{ not a listing");

        final VarlinkException ex = failing(parameters("demo", form(), good));
        assertThat(ex.getErrorName()).isEqualTo(PoreloDaemon.INTERFACE + ".CheckImpossible");
        assertThat(ex.getParameters()).containsEntry("reason", "listingUnreadable");
    }

    @Test
    void whatIsNoServiceNoProjectOrNoBase64IsAnInvalidParameter() throws Exception {
        listed("demo", "2999-01-01", "null");
        for (final Map.Entry<String, String> wrong :
                Map.of("service", "Git", "project", "../demo", "bytes", "%", "signature", "a b")
                        .entrySet()) {
            final Map<String, Object> parameters = parameters("demo", form(), "AAAA");
            parameters.put(wrong.getKey(), wrong.getValue());

            final VarlinkException ex = failing(parameters);
            assertThat(ex.getErrorName()).isEqualTo("org.varlink.service.InvalidParameter");
            assertThat(ex.getParameters()).containsEntry("parameter", wrong.getKey());
        }
    }

    @Test
    void aServiceTheProjectDoesNotListIsNotJudgedWhatEverTheSignature() throws Exception {
        listed("demo", "2999-01-01", "null");
        // The project's file lists no other service, so a signature in that service's own
        // namespace is not judged: the namespace is the service's, never the caller's.
        final byte[] form = form();
        final Map<String, Object> parameters =
                parameters("demo", form, signed("person", "task:demo:fix", "-5m:+1d", form));
        parameters.put("service", "other");

        final VarlinkException ex = failing(parameters);

        assertThat(ex.getErrorName()).isEqualTo(PoreloDaemon.INTERFACE + ".ServiceNotSigned");
        assertThat(ex.getParameters()).containsEntry("service", "other");
    }

    @Test
    void aProjectWithoutSignedServicesJudgesNone() throws Exception {
        listed("demo", "2999-01-01", "null");
        file(
                context.paths().projects().organizationClone("demo").resolve("project.yml"),
                "demo",
                "");
        final byte[] form = form();

        final VarlinkException ex =
                failing(
                        parameters(
                                "demo", form, signed("person", "task:demo:fix", "-5m:+1d", form)));

        assertThat(ex.getErrorName()).isEqualTo(PoreloDaemon.INTERFACE + ".ServiceNotSigned");
    }

    @Test
    void aProjectWithNoFileHereIsJudgedAsBeforeBecauseTheNamespaceBindsTheService()
            throws Exception {
        // Listed by the organization for its persons, but no clone here to read the signed list
        // from.
        listed("demo", "2999-01-01", "null");
        Files.delete(context.paths().projects().organizationClone("demo").resolve("project.yml"));
        Files.delete(context.paths().projects().organizationClone("demo"));
        final byte[] form = form();

        assertThat(verify("demo", form, signed("person", "task:demo:fix", "-5m:+1d", form)))
                .containsEntry("principal", "task:demo:fix");
        assertThat(refused("demo", form, signed("stranger", "task:demo:fix", "-5m:+1d", form)))
                .isEqualTo("certifierNotListed");
    }

    @Test
    void aNameThatIsNoProjectOfTheOrganizationIsRefusedAsNotListed() throws Exception {
        final byte[] form = form();

        assertThat(refused("nowhere", form, signed("person", "task:nowhere:fix", "-5m:+1d", form)))
                .isEqualTo("projectNotListed");
    }

    @Test
    void aProjectFileThatIsFoundButCannotBeReadIsNeitherAnAnswerNorAnAbsence() throws Exception {
        listed("demo", "2999-01-01", "null");
        final Path clone =
                context.paths().projects().organizationClone("demo").resolve("project.yml");
        final byte[] form = form();
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form);
        // An unknown key (a former key) and a YAML error.
        for (final String broken :
                List.of(Files.readString(clone) + "  former_key: true\n", "project: [unclosed\n")) {
            Files.writeString(clone, broken);

            final VarlinkException ex = failing(parameters("demo", form, good));

            assertThat(ex.getErrorName())
                    .as(broken)
                    .isEqualTo(PoreloDaemon.INTERFACE + ".CheckImpossible");
            assertThat(ex.getParameters()).containsEntry("reason", "listingUnreadable");
            assertThat(String.valueOf(ex.getParameters().get("detail"))).contains("project.yml");
        }
    }

    private String missing(final byte[] form) throws Exception {
        return signed("person", "task:missing:fix", "-5m:+1d", form);
    }

    private Path record(final String project) {
        return context.paths().projects().organizationProjects().resolve(project + ".json");
    }

    /** A project's file as the organization's clone holds it, listing the services it signs for. */
    private void file(final Path where, final String project, final String signed)
            throws Exception {
        Files.createDirectories(where.getParent());
        Files.writeString(
                where,
                "project:\n  name: \""
                        + project
                        + "\"\n  security_class: \"guarded\"\nimage:\n  from: \"ubuntu:24.04\"\n"
                        + "mcp:\n  methods: [\"List\"]\n  agents:\n    alpha:\n"
                        + signed);
    }

    /** A project the organization lists the person for, whose file lists the service. */
    private void listed(final String project, final String until, final String revoked)
            throws Exception {
        file(
                context.paths().projects().organizationClone(project).resolve("project.yml"),
                project,
                "signed: [" + SERVICE + "]\n");
        Files.createDirectories(record(project).getParent());
        Files.writeString(
                record(project),
                """
                {"project": "%s", "revision": "56420b3", "address": "git@forge.example:acme/%s.git",
                 "fetch_from": null,
                 "signing_keys": [{"login": "alice", "role": "admin", "key": "%s",
                                   "valid_from": "2000-01-01", "valid_until": "%s",
                                   "revoked_since": %s}],
                 "homeserver": null, "room": null}
                """
                        .formatted(
                                project,
                                project,
                                Files.readString(dir.resolve("person.pub")).strip(),
                                until,
                                revoked));
    }

    private static Map<String, Object> parameters(
            final String project, final byte[] form, final String signature) {
        return new HashMap<>(
                Map.of(
                        "service",
                        SERVICE,
                        "project",
                        project,
                        "bytes",
                        Base64.getEncoder().encodeToString(form),
                        "signature",
                        signature));
    }

    private Map<String, Object> verify(
            final String project, final byte[] form, final String signature) throws Exception {
        return client.call(
                PoreloDaemon.INTERFACE + ".VerifySignature", parameters(project, form, signature));
    }

    private String refused(final String project, final byte[] form, final String signature) {
        final VarlinkException ex = failing(parameters(project, form, signature));
        assertThat(ex.getErrorName()).isEqualTo(PoreloDaemon.INTERFACE + ".SignatureRefused");
        return String.valueOf(ex.getParameters().get("reason"));
    }

    private VarlinkException failing(final Map<String, Object> parameters) {
        return catchThrowableOfType(
                VarlinkException.class,
                () -> client.call(PoreloDaemon.INTERFACE + ".VerifySignature", parameters));
    }

    /** The signature the task's bare key makes, with no certificate beside it. */
    private String plain(final byte[] form) throws Exception {
        Files.deleteIfExists(dir.resolve("task-cert.pub"));
        final Path message = Files.write(dir.resolve("form"), form);
        Files.deleteIfExists(dir.resolve("form.sig"));
        run(
                "ssh-keygen",
                "-q",
                "-Y",
                "sign",
                "-f",
                path("task"),
                "-n",
                ServiceSigner.namespace(SERVICE),
                message.toString());
        return blob(Files.readString(dir.resolve("form.sig")));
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
