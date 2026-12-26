package org.fuin.porelo.app.certify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import org.fuin.porelo.app.testsupport.TestSshAgent;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link AgentCertifier}: a task's key certified through the person's own agent. */
class AgentCertifierTest {

    @TempDir Path dir;

    @RegisterExtension final TestSshAgent agents = new TestSshAgent();

    @Test
    void anOpensshOlderThanNineOneCertifiesInUtc() throws Exception {
        run(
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
        final String person = keyOnly(Files.readString(dir.resolve("person.pub")));
        final Path said = dir.resolve("said");
        final Path older = Files.createDirectory(dir.resolve("older")).resolve("ssh-keygen");
        Files.writeString(
                older,
                """
                #!/bin/sh
                while [ $# -gt 1 ]; do
                  if [ "$1" = -V ]; then time=$2; fi
                  shift
                done
                case "$time" in
                  *[zZ]*) echo "Invalid from time \\"$time\\"" >&2; exit 255 ;;
                esac
                echo "$TZ $time" > "%s"
                echo cert > "${1%%.pub}-cert.pub"
                """
                        .formatted(said));
        assertThat(older.toFile().setExecutable(true)).as("the stand-in can run").isTrue();

        final String certificate =
                new AgentCertifier(
                                person,
                                dir.resolve("agent.sock"),
                                older.toString(),
                                LimitFactors.DEFAULT)
                        .certify(
                                person,
                                "task:demo:fix",
                                "demo-fix",
                                java.time.Instant.parse("2031-02-03T04:05:06Z"));

        assertThat(certificate).as("a time ending in Z is refused before 9.1").isEqualTo("cert");
        assertThat(Files.readString(said))
                .as("the end as asked, by a clock in UTC whatever this desk's is")
                .matches("UTC \\d{14}:20310203040506\\n");
    }

    @Test
    void aCertificateStartsAMinuteBackAtEveryMachinesFactor() throws Exception {
        // The side that checks runs under another account's factors, so the backdating is fixed.
        final Path said = dir.resolve("window");
        final Path older = Files.createDirectory(dir.resolve("backdated")).resolve("ssh-keygen");
        Files.writeString(
                older,
                """
                #!/bin/sh
                while [ $# -gt 1 ]; do
                  if [ "$1" = -V ]; then time=$2; fi
                  shift
                done
                echo "$time" > "%s"
                echo cert > "${1%%.pub}-cert.pub"
                """
                        .formatted(said));
        assertThat(older.toFile().setExecutable(true)).as("the stand-in can run").isTrue();
        final java.time.format.DateTimeFormatter when =
                java.time.format.DateTimeFormatter.ofPattern("uuuuMMddHHmmss")
                        .withZone(java.time.ZoneOffset.UTC);
        for (final String machines : List.of("0.1", "10")) {
            final java.time.Instant asked = java.time.Instant.now();
            new AgentCertifier(
                            "ssh-ed25519 AAAA",
                            dir.resolve("agent.sock"),
                            older.toString(),
                            LimitFactors.parse("machines=" + machines))
                    .certify(
                            "ssh-ed25519 AAAA",
                            "task:demo:fix",
                            "demo-fix",
                            java.time.Instant.parse("2031-02-03T04:05:06Z"));
            final java.time.Instant from =
                    java.time.Instant.from(
                            when.parse(Files.readString(said).strip().split(":")[0]));
            assertThat(java.time.Duration.between(from, asked))
                    .as("at machines " + machines)
                    .isBetween(
                            AgentCertifier.BACKDATE.minusSeconds(1),
                            AgentCertifier.BACKDATE.plusSeconds(5));
        }
    }

    @Test
    void thePersonsAgentCertifiesTheTaskKeyAndNoKeyFileIsRead() throws Exception {
        run(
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
        final String person = keyOnly(Files.readString(dir.resolve("person.pub")));
        final Path socket = dir.resolve("agent.sock");
        agents.start(socket);
        try {
            final ProcessBuilder add =
                    new ProcessBuilder("ssh-add", "-q", dir.resolve("person").toString());
            add.environment().put("SSH_AUTH_SOCK", socket.toString());
            assertThat(
                            add.redirectErrorStream(true)
                                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                                    .start()
                                    .waitFor())
                    .isZero();
            // Gone from disk: only the agent holds it now.
            Files.delete(dir.resolve("person"));

            final TaskCertification.Issued issued =
                    TaskCertification.certify(
                            "demo",
                            "fix",
                            "alice",
                            new AgentCertifier(person, socket, LimitFactors.DEFAULT),
                            List.of(person),
                            TaskCertification.DEFAULT_VALIDITY,
                            Clock.systemUTC());

            assertThat(issued.certificate().signer()).isEqualTo(person);
            assertThat(issued.certificate().principals()).containsExactly("task:demo:fix");

            assertThatThrownBy(
                            () ->
                                    TaskCertification.certify(
                                            "demo",
                                            "fix",
                                            "alice",
                                            new AgentCertifier(
                                                    person,
                                                    dir.resolve("none.sock"),
                                                    LimitFactors.DEFAULT),
                                            List.of(person),
                                            TaskCertification.DEFAULT_VALIDITY,
                                            Clock.systemUTC()))
                    .isInstanceOf(TaskCertification.Refused.class)
                    .hasMessageContaining("agent");

            final KeyRelease release =
                    new KeyRelease("nightly", "plan \u201cRound 13\u201d", List.of("app"), true);
            final String stockKey =
                    org.fuin.porelo.vault.SigningKey.generate("stock").authorizedKeysLine();
            final String line =
                    new AgentCertifier(person, socket, LimitFactors.DEFAULT, release)
                            .certify(
                                    stockKey.split(" ")[0] + " " + stockKey.split(" ")[1],
                                    "task:demo:ahead-0123abcd",
                                    "porelo task ahead-0123abcd by alice",
                                    java.time.Instant.now().plusSeconds(3600));
            assertThat(KeyRelease.of(org.fuin.porelo.vault.SshCertificate.read(line)))
                    .as("a stock's key carries the release the person chose")
                    .contains(release);
            assertThat(issued.certificate().extensions())
                    .as("a task's own key carries none")
                    .doesNotContainKey(KeyRelease.EXTENSION);
        } finally {
            agents.close();
        }
    }

    private static String keyOnly(String line) {
        final String[] fields = line.strip().split(" ");
        return fields[0] + " " + fields[1];
    }

    private static void run(String... command) throws Exception {
        assertThat(
                        new ProcessBuilder(command)
                                .redirectErrorStream(true)
                                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                                .start()
                                .waitFor())
                .isZero();
    }
}
