package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.vault.OpenSshPrivateKey;
import org.fuin.porelo.vault.SigningKey;
import org.fuin.porelo.vault.SshCertificate;
import org.fuin.porelo.vault.SshSignature;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A release remains compatible with OpenSSH inspection and Git signature verification. */
class HostCertificateTest {
    private static final String RELEASE =
            "v1:cGxhbm5lci83:c3Rvcnkg4oCcQ0NORyA34oCd:own:porelo,porelo-planner";

    @TempDir Path directory;

    @BeforeEach
    void certifyWithARelease() throws Exception {
        for (final String name : List.of("person", "task")) {
            run("-q", "-t", "ed25519", "-N", "", "-f", directory.resolve(name).toString());
        }
        run(
                "-q",
                "-s",
                directory.resolve("person").toString(),
                "-I",
                "porelo task fix by alice",
                "-n",
                "task:demo:fix",
                "-V",
                "-1m:+1d",
                "-O",
                "extension:release@porelo=" + RELEASE,
                directory.resolve("task.pub").toString());
    }

    @Test
    void readsOpenSshInspectionWithAReleaseExtension() throws Exception {
        final String shown = run("-L", "-f", directory.resolve("task-cert.pub").toString());
        assertThat(shown).contains("                release@porelo");

        final HostCertificate certificate = HostCertificate.read(shown);

        assertThat(certificate.type()).isEqualTo(HostCertificate.KIND + " user certificate");
        assertThat(certificate.keyId()).isEqualTo("porelo task fix by alice");
        assertThat(certificate.principals()).containsExactly("task:demo:fix");
        assertThat(certificate.after()).isNotNull();
        assertThat(certificate.before())
                .isAfter(java.util.Objects.requireNonNull(certificate.after()));
        final String line =
                HostCertificate.line(Files.readAllBytes(directory.resolve("task-cert.pub")));
        assertThat(certificate.entry("alice", "fix", line)).containsEntry("certificate", line);
    }

    @Test
    void openSshVerifiesACommitSignatureMadeWithAReleaseCertificate() throws Exception {
        final Path payload = Files.writeString(directory.resolve("commit"), "tree 0\n\nchange\n");
        final SigningKey task =
                new SigningKey(
                        Base64.getDecoder()
                                .decode(
                                        OpenSshPrivateKey.seedBase64(
                                                Files.readString(directory.resolve("task")))),
                        "task");
        final SshCertificate certificate =
                SshCertificate.read(Files.readString(directory.resolve("task-cert.pub")));
        Files.writeString(
                directory.resolve("commit.sig"),
                SshSignature.sign(task, certificate.blob(), Files.readAllBytes(payload), "git"));
        final Path allowed =
                Files.writeString(
                        directory.resolve("allowed"),
                        "task:demo:* cert-authority,namespaces=\"git\" "
                                + Files.readString(directory.resolve("person.pub")));

        final String verified =
                execute(
                        new ProcessBuilder(
                                        "ssh-keygen",
                                        "-Y",
                                        "verify",
                                        "-f",
                                        allowed.toString(),
                                        "-I",
                                        "task:demo:fix",
                                        "-n",
                                        "git",
                                        "-s",
                                        directory.resolve("commit.sig").toString())
                                .redirectInput(payload.toFile()));

        assertThat(verified).contains("Good \"git\" signature");
    }

    private static String run(final String... arguments) throws Exception {
        final List<String> command = new ArrayList<>(List.of("ssh-keygen"));
        command.addAll(List.of(arguments));
        return execute(new ProcessBuilder(command));
    }

    private static String execute(final ProcessBuilder builder) throws Exception {
        final Process process = builder.redirectErrorStream(true).start();
        try {
            assertThat(process.waitFor(10, TimeUnit.SECONDS)).as("ssh-keygen finishes").isTrue();
            final String output =
                    new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.exitValue()).as(output).isZero();
            return output;
        } finally {
            process.destroyForcibly();
            process.getInputStream().close();
            process.getOutputStream().close();
        }
    }
}
