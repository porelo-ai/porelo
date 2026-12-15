package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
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
 * Tests for {@code VerifyCommitSignature} as the window calls it: a commit taken as the person's
 * when it is not would go out under the person's name.
 */
class VerifyCommitSignatureMethodTest {

    @TempDir Path dir;

    private VarlinkServer server;

    private VarlinkClient client;

    private Path repository;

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
        final PoreloContext context =
                new PoreloContext(
                                new ProcessCommandRunner(),
                                new PoreloPaths(xdg, home.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"));
        Thread.ofVirtual().start(server);
        client = new VarlinkClient(server.socketPath());
        run(
                dir,
                "ssh-keygen",
                "-q",
                "-t",
                "ed25519",
                "-N",
                "",
                "-C",
                "person",
                "-f",
                dir.resolve("person").toString());
        repository = dir.resolve("repository");
        Files.createDirectories(repository);
        run(repository, "git", "init", "-q", "-b", "main");
        Files.writeString(repository.resolve("file"), "content\n");
        run(repository, "git", "add", "file");
    }

    @AfterEach
    void close() throws Exception {
        client.close();
        server.close();
    }

    @Test
    void aSignedCommitIsAnsweredWithItsKeyAndPrincipalInEitherBase64() throws Exception {
        run(
                repository,
                "git",
                "-c",
                "gpg.format=ssh",
                "-c",
                "user.signingkey=" + dir.resolve("person"),
                "commit",
                "-q",
                "-S",
                "-m",
                "message");
        final byte[] commit = run(repository, "git", "cat-file", "commit", "HEAD");
        final List<String> signers = List.of("person@example.org " + publicKey());

        final Map<String, Object> answer =
                verify(Base64.getEncoder().encodeToString(commit), signers);

        assertThat(answer).containsEntry("principal", "person@example.org");
        assertThat((String) answer.get("fingerprint")).startsWith("SHA256:");
        assertThat(verify(Base64.getUrlEncoder().withoutPadding().encodeToString(commit), signers))
                .isEqualTo(answer);
    }

    @Test
    void anUnsignedCommitIsRefusedWithItsReason() throws Exception {
        run(repository, "git", "commit", "-q", "--no-gpg-sign", "-m", "message");
        final byte[] commit = run(repository, "git", "cat-file", "commit", "HEAD");

        final VarlinkException refused =
                catchThrowableOfType(
                        VarlinkException.class,
                        () ->
                                verify(
                                        Base64.getEncoder().encodeToString(commit),
                                        List.of("person@example.org " + publicKey())));

        assertThat(refused.getErrorName())
                .isEqualTo(PoreloDaemon.INTERFACE + ".CommitSignatureRefused");
        assertThat(refused.getParameters()).containsEntry("reason", "unsigned");
    }

    @Test
    void parametersBeyondTheContractAreInvalidBeforeAnyCheck() throws Exception {
        final String commit =
                Base64.getEncoder()
                        .encodeToString("tree x\n\nm\n".getBytes(StandardCharsets.UTF_8));

        assertThat(invalid(Map.of("allowedSigners", List.of()))).isEqualTo("commit");
        assertThat(invalid(Map.of("commit", "", "allowedSigners", List.of()))).isEqualTo("commit");
        assertThat(invalid(Map.of("commit", "not base64!", "allowedSigners", List.of())))
                .isEqualTo("commit");
        assertThat(
                        invalid(
                                Map.of(
                                        "commit",
                                        Base64.getEncoder()
                                                .encodeToString(new byte[1024 * 1024 + 1]),
                                        "allowedSigners",
                                        List.of())))
                .isEqualTo("commit");
        assertThat(invalid(Map.of("commit", commit))).isEqualTo("allowedSigners");
        assertThat(
                        invalid(
                                Map.of(
                                        "commit",
                                        commit,
                                        "allowedSigners",
                                        Collections.nCopies(1001, "a ssh-ed25519 AAAA"))))
                .isEqualTo("allowedSigners");
        assertThat(
                        invalid(
                                Map.of(
                                        "commit",
                                        commit,
                                        "allowedSigners",
                                        List.of("a ssh-ed25519 AAAA\nb ssh-ed25519 BBBB"))))
                .isEqualTo("allowedSigners");
    }

    // Harm: a call with two wrong fields names another one than before, and a client that fixes the
    // field it was told about is refused again for one it was never told of.
    @Test
    void theCommitIsJudgedWhollyBeforeTheSignersAreLookedAt() throws Exception {
        final String commit =
                Base64.getEncoder()
                        .encodeToString("tree x\n\nm\n".getBytes(StandardCharsets.UTF_8));

        assertThat(invalid(Map.of())).isEqualTo("commit");
        assertThat(invalid(Map.of("commit", 5, "allowedSigners", "x"))).isEqualTo("commit");
        // Signers of the contract's type that no allowed-signers file holds wait for the commit.
        assertThat(invalid(Map.of("commit", "not base64!", "allowedSigners", List.of("x"))))
                .isEqualTo("commit");
        assertThat(
                        invalid(
                                Map.of(
                                        "commit",
                                        Base64.getEncoder()
                                                .encodeToString(new byte[1024 * 1024 + 1]),
                                        "allowedSigners",
                                        List.of("x"))))
                .isEqualTo("commit");
        // A field of another type is refused as the call is read, before any value is judged.
        assertThat(invalid(Map.of("commit", "not base64!", "allowedSigners", "x")))
                .isEqualTo("allowedSigners");
        assertThat(invalid(Map.of("commit", commit, "allowedSigners", "x")))
                .isEqualTo("allowedSigners");
        assertThat(invalid(Map.of("commit", commit, "allowedSigners", List.of(5))))
                .isEqualTo("allowedSigners");
        assertThat(
                        invalid(
                                Map.of(
                                        "commit",
                                        commit,
                                        "allowedSigners",
                                        Collections.nCopies(1001, 5))))
                .isEqualTo("allowedSigners");
    }

    @Test
    void noAgentIsOfferedTheCheck() {
        assertThat(McpMethods.NEVER).contains("VerifyCommitSignature");
    }

    private Map<String, Object> verify(final String commit, final List<String> signers)
            throws Exception {
        final Map<String, Object> parameters = new HashMap<>();
        parameters.put("commit", commit);
        parameters.put("allowedSigners", signers);
        return client.call(PoreloDaemon.INTERFACE + ".VerifyCommitSignature", parameters);
    }

    private String invalid(final Map<String, Object> parameters) {
        final VarlinkException refused =
                catchThrowableOfType(
                        VarlinkException.class,
                        () ->
                                client.call(
                                        PoreloDaemon.INTERFACE + ".VerifyCommitSignature",
                                        parameters));
        assertThat(refused.getErrorName()).isEqualTo("org.varlink.service.InvalidParameter");
        return (String) refused.getParameters().get("parameter");
    }

    private String publicKey() throws Exception {
        return Files.readString(dir.resolve("person.pub")).strip();
    }

    /**
     * Runs a program with no configuration of the person's and no agent, and returns its output.
     */
    private byte[] run(final Path where, final String... command) throws Exception {
        final ProcessBuilder builder =
                new ProcessBuilder(new ArrayList<>(List.of(command)))
                        .directory(where.toFile())
                        .redirectErrorStream(true);
        final Map<String, String> environment = builder.environment();
        environment.keySet().removeIf(name -> name.startsWith("GIT_") || name.startsWith("SSH_"));
        environment.put("HOME", dir.toString());
        environment.put("GIT_CONFIG_NOSYSTEM", "1");
        environment.put("GIT_CONFIG_GLOBAL", "/dev/null");
        environment.put("GIT_AUTHOR_NAME", "Person");
        environment.put("GIT_AUTHOR_EMAIL", "person@example.org");
        environment.put("GIT_COMMITTER_NAME", "Person");
        environment.put("GIT_COMMITTER_EMAIL", "person@example.org");
        final Process process = builder.start();
        final byte[] out = process.getInputStream().readAllBytes();
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue())
                .as("%s: %s", List.of(command), new String(out, StandardCharsets.UTF_8))
                .isZero();
        return out;
    }
}
