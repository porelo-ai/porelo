package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link CommitSignatureCheck}: a commit the window takes as the person's when it is not
 * would go out under the person's name. Each commit is made here by git and signed by a key made
 * here, so the check is held to what git itself writes.
 */
class CommitSignatureCheckTest {

    @TempDir Path dir;

    private Path repository;

    @BeforeEach
    void keysAndRepository() throws Exception {
        keygen("person");
        keygen("stranger");
        repository = dir.resolve("repository");
        Files.createDirectories(repository);
        git("init", "-q", "-b", "main");
        Files.writeString(repository.resolve("file"), "content\n");
        git("add", "file");
    }

    @Test
    void aCommitSignedByAnAllowedKeyIsAnsweredWithItsFingerprintAndPrincipal() throws Exception {
        final byte[] commit = signedCommit("person");

        final CommitSignatureCheck.Answer answer =
                CommitSignatureCheck.check(
                        commit,
                        List.of(
                                signer("stranger@example.org", "stranger"),
                                signer("person@example.org", "person")));

        assertThat(answer.principal()).isEqualTo("person@example.org");
        assertThat(answer.fingerprint()).isEqualTo(fingerprint("person"));
    }

    @Test
    void anUnsignedCommitIsRefusedAsUnsigned() throws Exception {
        git("commit", "-q", "--no-gpg-sign", "-m", "message");

        assertThat(refusal(commit(), List.of(signer("person@example.org", "person"))))
                .isEqualTo(CommitSignatureCheck.Reason.UNSIGNED);
    }

    @Test
    void aCommitSignedByAKeyOnNoLineIsRefusedAsSignerNotAllowed() throws Exception {
        final byte[] commit = signedCommit("stranger");

        assertThat(refusal(commit, List.of(signer("person@example.org", "person"))))
                .isEqualTo(CommitSignatureCheck.Reason.SIGNER_NOT_ALLOWED);
        assertThat(refusal(commit, List.of()))
                .isEqualTo(CommitSignatureCheck.Reason.SIGNER_NOT_ALLOWED);
    }

    @Test
    void aCommitChangedAfterItsSignatureIsRefusedAsABadSignature() throws Exception {
        final String commit = new String(signedCommit("person"), StandardCharsets.ISO_8859_1);

        assertThat(
                        refusal(
                                commit.replace("\nmessage\n", "\nanother message\n")
                                        .getBytes(StandardCharsets.ISO_8859_1),
                                List.of(signer("person@example.org", "person"))))
                .isEqualTo(CommitSignatureCheck.Reason.BAD_SIGNATURE);
    }

    @Test
    void aSignatureThatIsNoSshSignatureIsRefusedAsNotASignature() throws Exception {
        final String commit = new String(signedCommit("person"), StandardCharsets.ISO_8859_1);
        final String pgp =
                commit.replace("-----BEGIN SSH SIGNATURE-----", "-----BEGIN PGP SIGNATURE-----")
                        .replace("-----END SSH SIGNATURE-----", "-----END PGP SIGNATURE-----");
        final String garbled = commit.replaceAll("(?m)^ (?!-----)[A-Za-z0-9+/=]+$", " AAAA");

        assertThat(
                        refusal(
                                pgp.getBytes(StandardCharsets.ISO_8859_1),
                                List.of(signer("person@example.org", "person"))))
                .isEqualTo(CommitSignatureCheck.Reason.NOT_A_SIGNATURE);
        assertThat(
                        refusal(
                                garbled.getBytes(StandardCharsets.ISO_8859_1),
                                List.of(signer("person@example.org", "person"))))
                .isEqualTo(CommitSignatureCheck.Reason.NOT_A_SIGNATURE);
    }

    @Test
    void aSignerAllowedOnlyInAnotherNamespaceIsNotAllowed() throws Exception {
        final byte[] commit = signedCommit("person");

        assertThat(
                        refusal(
                                commit,
                                List.of(
                                        "person@example.org namespaces=\"file\" "
                                                + publicKey("person"))))
                .isEqualTo(CommitSignatureCheck.Reason.SIGNER_NOT_ALLOWED);
    }

    @Test
    void aHeaderLineEndChangedToACarriageReturnIsABadSignature() throws Exception {
        final String commit = new String(signedCommit("person"), StandardCharsets.ISO_8859_1);
        final int author = commit.indexOf("\nauthor ");
        final int end = commit.indexOf('\n', author + 1);

        for (final String ending : List.of("\r", "\r\n")) {
            final String changed = commit.substring(0, end) + ending + commit.substring(end + 1);
            assertThat(
                            refusal(
                                    changed.getBytes(StandardCharsets.ISO_8859_1),
                                    List.of(signer("person@example.org", "person"))))
                    .as("line end %s", ending.replace("\r", "CR").replace("\n", "LF"))
                    .isEqualTo(CommitSignatureCheck.Reason.BAD_SIGNATURE);
        }
    }

    @Test
    void aCommitWithASecondSignatureHeaderIsNotASignature() throws Exception {
        final String commit = new String(signedCommit("person"), StandardCharsets.ISO_8859_1);
        final int end = commit.indexOf("\n\n");
        final String header = commit.substring(commit.indexOf("\ngpgsig ") + 1, end + 1);

        for (final String second :
                List.of(header, header.replaceFirst("^gpgsig ", "gpgsig-sha256 "))) {
            final String twice = commit.substring(0, end + 1) + second + commit.substring(end + 1);
            assertThat(
                            refusal(
                                    twice.getBytes(StandardCharsets.ISO_8859_1),
                                    List.of(signer("person@example.org", "person"))))
                    .isEqualTo(CommitSignatureCheck.Reason.NOT_A_SIGNATURE);
        }
    }

    @Test
    void aSignatureMadeInAnotherNamespaceIsABadSignature() throws Exception {
        final String commit = new String(signedCommit("person"), StandardCharsets.ISO_8859_1);
        final CommitSignatureCheck.Signed signed =
                CommitSignatureCheck.split(commit.getBytes(StandardCharsets.ISO_8859_1));
        final Path payload = Files.write(dir.resolve("payload"), signed.payload());
        run(
                dir,
                List.of(
                        "ssh-keygen",
                        "-q",
                        "-Y",
                        "sign",
                        "-n",
                        "file",
                        "-f",
                        dir.resolve("person").toString(),
                        payload.toString()));
        final String other = Files.readString(dir.resolve("payload.sig"));
        final String folded = other.strip().replace("\n", "\n ");
        final int start = commit.indexOf("gpgsig ") + "gpgsig ".length();
        final int stop =
                commit.indexOf("-----END SSH SIGNATURE-----")
                        + "-----END SSH SIGNATURE-----".length();
        final String resigned = commit.substring(0, start) + folded + commit.substring(stop);

        assertThat(
                        refusal(
                                resigned.getBytes(StandardCharsets.ISO_8859_1),
                                List.of(signer("person@example.org", "person"))))
                .isEqualTo(CommitSignatureCheck.Reason.BAD_SIGNATURE);
    }

    @Test
    void theWindowsLineFormAllowingGitIsAnswered() throws Exception {
        final byte[] commit = signedCommit("person");

        final CommitSignatureCheck.Answer answer =
                CommitSignatureCheck.check(
                        commit, List.of("person namespaces=\"git\" " + publicKey("person")));

        assertThat(answer.principal()).isEqualTo("person");
        assertThat(answer.fingerprint()).isEqualTo(fingerprint("person"));
    }

    @Test
    void aKeyWhoseLineHasExpiredIsNotAllowed() throws Exception {
        final byte[] commit = signedCommit("person");

        assertThat(
                        refusal(
                                commit,
                                List.of(
                                        "person@example.org valid-before=\"20000101\" "
                                                + publicKey("person"))))
                .isEqualTo(CommitSignatureCheck.Reason.SIGNER_NOT_ALLOWED);
    }

    @Test
    void aVerifierThatFailsOtherwiseThanByRefusingIsImpossible() throws Exception {
        final byte[] commit = signedCommit("person");
        final Path failing = Files.createDirectory(dir.resolve("failing")).resolve("ssh-keygen");
        Files.writeString(failing, "#!/bin/sh\necho usage >&2\nexit 1\n");
        failing.toFile().setExecutable(true);

        final TaskSignatureCheck.Impossible impossible =
                catchThrowableOfType(
                        TaskSignatureCheck.Impossible.class,
                        () ->
                                CommitSignatureCheck.check(
                                        commit,
                                        List.of(signer("person@example.org", "person")),
                                        failing.toString()));

        assertThat(impossible.reason()).isEqualTo(TaskSignatureCheck.Cannot.VERIFIER_FAILED);
    }

    @Test
    void aKeyListedTwiceIsAllowedUnderTheLineThatAllowsGit() throws Exception {
        final byte[] commit = signedCommit("person");

        final CommitSignatureCheck.Answer answer =
                CommitSignatureCheck.check(
                        commit,
                        List.of(
                                "elsewhere@example.org namespaces=\"file\" " + publicKey("person"),
                                signer("person@example.org", "person")));

        assertThat(answer.principal()).isEqualTo("person@example.org");
    }

    @Test
    void theSignedBytesAreTheCommitWithoutItsSignatureAsGitSignsThem() throws Exception {
        final byte[] commit = signedCommit("person");

        final CommitSignatureCheck.Signed signed = CommitSignatureCheck.split(commit);

        assertThat(signed).isNotNull();
        assertThat(new String(signed.payload(), StandardCharsets.ISO_8859_1))
                .doesNotContain("gpgsig")
                .endsWith("\n\nmessage\n");
        assertThat(signed.signature())
                .startsWith("-----BEGIN SSH SIGNATURE-----\n")
                .endsWith("-----END SSH SIGNATURE-----\n");
    }

    @Test
    void signersBeyondTheBoundsAreNotAcceptable() {
        assertThat(CommitSignatureCheck.acceptable(List.of("a b c"))).isTrue();
        assertThat(CommitSignatureCheck.acceptable(Collections.nCopies(1001, "a b c"))).isFalse();
        assertThat(CommitSignatureCheck.acceptable(List.of("a b c\nd ssh-ed25519 AAAA"))).isFalse();
        assertThat(CommitSignatureCheck.acceptable(List.of("a".repeat(16 * 1024 + 1)))).isFalse();
        assertThatThrownBy(() -> CommitSignatureCheck.check(new byte[1024 * 1024 + 1], List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aVerifierThatCannotRunIsImpossibleNeverARefusal() throws Exception {
        final byte[] commit = signedCommit("person");

        final TaskSignatureCheck.Impossible impossible =
                catchThrowableOfType(
                        TaskSignatureCheck.Impossible.class,
                        () ->
                                CommitSignatureCheck.check(
                                        commit,
                                        List.of(signer("person@example.org", "person")),
                                        dir.resolve("absent").resolve("ssh-keygen").toString()));

        assertThat(impossible.reason()).isEqualTo(TaskSignatureCheck.Cannot.VERIFIER_FAILED);
    }

    private CommitSignatureCheck.Reason refusal(final byte[] commit, final List<String> signers) {
        return catchThrowableOfType(
                        CommitSignatureCheck.Refused.class,
                        () -> CommitSignatureCheck.check(commit, signers))
                .reason();
    }

    private byte[] signedCommit(final String key) throws Exception {
        git(
                "-c",
                "gpg.format=ssh",
                "-c",
                "user.signingkey=" + dir.resolve(key),
                "commit",
                "-q",
                "-S",
                "-m",
                "message");
        return commit();
    }

    private byte[] commit() throws Exception {
        return run(repository, List.of("git", "cat-file", "commit", "HEAD"));
    }

    private String signer(final String principal, final String key) throws IOException {
        return principal + " " + publicKey(key);
    }

    private String publicKey(final String key) throws IOException {
        return Files.readString(dir.resolve(key + ".pub")).strip();
    }

    private String fingerprint(final String key) throws Exception {
        final String line =
                new String(
                        run(
                                dir,
                                List.of(
                                        "ssh-keygen",
                                        "-l",
                                        "-f",
                                        dir.resolve(key + ".pub").toString())),
                        StandardCharsets.UTF_8);
        return line.split(" ")[1];
    }

    private void keygen(final String name) throws Exception {
        run(
                dir,
                List.of(
                        "ssh-keygen",
                        "-q",
                        "-t",
                        "ed25519",
                        "-N",
                        "",
                        "-C",
                        name,
                        "-f",
                        dir.resolve(name).toString()));
    }

    private void git(final String... arguments) throws Exception {
        final List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(arguments));
        run(repository, command);
    }

    /**
     * Runs a program with no configuration of the person's and no agent, and returns its output.
     */
    private byte[] run(final Path where, final List<String> command) throws Exception {
        final ProcessBuilder builder =
                new ProcessBuilder(command).directory(where.toFile()).redirectErrorStream(true);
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
                .as("%s: %s", command, new String(out, StandardCharsets.UTF_8))
                .isZero();
        return out;
    }
}
