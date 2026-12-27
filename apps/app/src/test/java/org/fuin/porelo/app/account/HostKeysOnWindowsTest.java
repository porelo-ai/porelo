package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.OwnerOnlyPaths;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** How the keys of a host are read on Windows, with a stand-in for its ssh. */
class HostKeysOnWindowsTest {

    private static final String ED25519 =
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl";

    private static final String ECDSA = "ecdsa-sha2-nistp256 AAAAE2VjZHNh";

    private static final String RSA = "ssh-rsa AAAAB3NzaC1yc2E=";

    private static final String REFUSED =
            "Unable to negotiate with 192.0.2.1 port 22: no matching host key type found.";

    private static final java.util.function.Supplier<LimitFactors> LIMITS =
            () -> LimitFactors.parse("services=2");

    /** Writes the key of each kind it has, as ssh does for a host it accepts, and always fails. */
    private static final class Ssh implements CommandRunner {

        private final Map<String, String> keys;

        private final String otherwise;

        private final List<Command> asked = new ArrayList<>();

        private final List<Path> folders = new ArrayList<>();

        /** Ends a call after what it wrote, and one that wrote nothing too. */
        private @Nullable RuntimeException failing;

        private Ssh(final Map<String, String> keys, final String otherwise) {
            this.keys = keys;
            this.otherwise = otherwise;
        }

        @Override
        public CommandResult run(final Command command) {
            asked.add(command);
            final String named = option(command, "UserKnownHostsFile");
            final Path file = Path.of(named.substring(1, named.length() - 1));
            folders.add(file.getParent());
            try {
                assertThat(OwnerOnlyPaths.holds(file.getParent()))
                        .as("the folder is this account's alone")
                        .isTrue();
                assertThat(file).as("each kind is written into a file of its own").doesNotExist();
                for (final Map.Entry<String, String> key : keys.entrySet()) {
                    if (option(command, "HostKeyAlgorithms").contains(key.getKey())) {
                        Files.writeString(file, "[whatever]:1 " + key.getValue() + "\n");
                        if (failing != null) {
                            throw failing;
                        }
                        return new CommandResult(
                                command, 255, "", "nobody@host: Permission denied (publickey).");
                    }
                }
            } catch (final IOException ex) {
                throw new UncheckedIOException(ex);
            }
            if (failing != null) {
                throw failing;
            }
            return new CommandResult(command, 255, "", otherwise);
        }

        private static String option(final Command command, final String name) {
            return command.arguments().stream()
                    .filter(argument -> argument.startsWith(name + "="))
                    .map(argument -> argument.substring(name.length() + 1))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError(name + " in " + command.arguments()));
        }
    }

    private static HostKeys.Scan scan(final Ssh ssh, final String host) {
        final HostKeys.Scan scan = HostKeys.scan(ssh, LIMITS, host, HostSystem.WINDOWS);
        assertThat(ssh.folders).as("no folder is left").allSatisfy(HostKeysOnWindowsTest::gone);
        return scan;
    }

    private static void gone(final Path folder) {
        assertThat(folder).doesNotExist();
    }

    // Harm: no host can be trusted on Windows, since its ssh-keyscan reads no key.
    @Test
    void theKeysOfEachKindAreReadUnderTheNameSshLooksUp() {
        final Ssh ssh =
                new Ssh(Map.of("ssh-ed25519", ED25519, "nistp256", ECDSA, "rsa-sha2-512", RSA), "");

        final HostKeys.Scan scan = scan(ssh, "forge.example:7999");

        assertThat(scan.unread()).isNull();
        assertThat(scan.offered())
                .extracting(HostKeys.Offered::line)
                .containsExactly(
                        "[forge.example]:7999 " + ED25519,
                        "[forge.example]:7999 " + ECDSA,
                        "[forge.example]:7999 " + RSA);
        assertThat(ssh.asked)
                .extracting(asked -> Ssh.option(asked, "HostKeyAlgorithms"))
                .containsExactly(
                        "ssh-ed25519",
                        "ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521",
                        "rsa-sha2-512,rsa-sha2-256,ssh-rsa");
    }

    // Harm: reading a key logs somebody in, names their account or changes what they trust.
    @Test
    void nothingOfThePersonReachesTheHostOrIsChanged() {
        final Ssh ssh = new Ssh(Map.of("ssh-ed25519", ED25519), REFUSED);

        scan(ssh, "forge.example:7999");

        assertThat(ssh.asked)
                .hasSize(3)
                .allSatisfy(
                        asked -> {
                            assertThat(asked.program())
                                    .as("Windows' own, never one found on the path")
                                    .endsWith("/System32/OpenSSH/ssh.exe");
                            assertThat(asked.arguments())
                                    .containsSubsequence("-F", "none")
                                    .containsSubsequence("-l", "nobody")
                                    .containsSubsequence("-p", "7999")
                                    .contains("-N")
                                    .as("no command follows the host")
                                    .endsWith("--", "forge.example")
                                    .contains(
                                            "BatchMode=yes",
                                            "ConnectTimeout=10",
                                            "StrictHostKeyChecking=accept-new",
                                            "GlobalKnownHostsFile=none",
                                            "HashKnownHosts=no",
                                            "UpdateHostKeys=no",
                                            "IdentityAgent=none",
                                            "IdentityFile=none",
                                            "IdentitiesOnly=yes",
                                            "PreferredAuthentications=none",
                                            "PubkeyAuthentication=no",
                                            "PasswordAuthentication=no",
                                            "KbdInteractiveAuthentication=no",
                                            "GSSAPIAuthentication=no",
                                            "ForwardAgent=no",
                                            "ClearAllForwardings=yes",
                                            "ProxyCommand=none",
                                            "ProxyJump=none")
                                    .doesNotContain("-i", "-A", "-J");
                            assertThat(asked.inheritsEnvironment()).isFalse();
                        });
        assertThat(ssh.folders)
                .as("known hosts are named among the temporary files alone")
                .allSatisfy(
                        folder ->
                                assertThat(folder.getFileName().toString())
                                        .startsWith("porelo-host-keys-"));
    }

    @Test
    void sshIsNeverToldOfThePersonsAgent() {
        assertThat(HostKeys.environment(name -> "a value"))
                .containsEntry("SSH_ASKPASS_REQUIRE", "never")
                .containsEntry("PATH", "a value")
                .doesNotContainKey("SSH_AUTH_SOCK");
    }

    @Test
    void aKindTheHostRefusesIsLeftOut() {
        final Ssh ssh = new Ssh(Map.of("ssh-ed25519", ED25519, "rsa-sha2-512", RSA), REFUSED);

        final HostKeys.Scan scan = scan(ssh, "forge.example");

        assertThat(scan.unread()).isNull();
        assertThat(scan.offered())
                .extracting(HostKeys.Offered::type)
                .containsExactly("ssh-ed25519", "ssh-rsa");
    }

    // Harm: a person waits for the same limit three times.
    @Test
    void aHostThatCannotBeReachedIsAskedOnceAndTheReasonIsNamed() {
        for (final String said :
                List.of(
                        "ssh: connect to host forge.example port 22: Connection refused",
                        "ssh: Could not resolve hostname forge.example: No such host is known.")) {
            final Ssh ssh = new Ssh(Map.of(), said + "\r\n");

            final HostKeys.Scan scan = scan(ssh, "forge.example");

            assertThat(scan.offered()).isEmpty();
            assertThat(scan.unread()).isEqualTo("ssh said: " + said);
            assertThat(ssh.asked).hasSize(1);
        }
    }

    // Harm: Windows' ssh names no host here, so three calls in a row, and words that say nothing.
    @Test
    void aRefusalInWindowsWordsIsAskedOnceAndSaidWithoutTheUnknownHost() {
        final Ssh ssh =
                new Ssh(
                        Map.of(),
                        "banner exchange: Connection to UNKNOWN port -1: Connection refused\r\n");

        assertThat(scan(ssh, "forge.example").unread())
                .as("the reason alone")
                .isEqualTo("ssh said: Connection refused");
        assertThat(ssh.asked).as("no further kind of key").hasSize(1);
    }

    @Test
    void aFailedKeyExchangeIsNamedOnceAndItsWordsCannotMoveTheCursor() {
        final String said =
                "Unable to negotiate with 192.0.2.1 port 22: no matching key exchange method"
                        + " found.";
        final Ssh ssh = new Ssh(Map.of(), said + " \u001b[2J\n");

        assertThat(scan(ssh, "forge.example").unread()).isEqualTo("ssh said: " + said + " ?[2J");
        assertThat(ssh.asked).hasSize(3);
    }

    private static CommandException ended() {
        return CommandException.timedOut(
                Command.of("ssh"), java.time.Duration.ofSeconds(30), "the host said a word\n");
    }

    // Harm: a server that never ends its login keeps the person for minutes and takes the keys too.
    @Test
    void theKeysReadBeforeSshIsEndedAtItsLimitCount() {
        final Ssh ssh = new Ssh(Map.of("ssh-ed25519", ED25519, "nistp256", ECDSA), "");
        ssh.failing = ended();

        final HostKeys.Scan scan = scan(ssh, "forge.example");

        assertThat(scan.unread()).isNull();
        assertThat(scan.offered())
                .extracting(HostKeys.Offered::type)
                .containsExactly("ssh-ed25519", "ecdsa-sha2-nistp256");
        assertThat(ssh.asked)
                .hasSize(3)
                .extracting(Command::timeout)
                .as("fifteen seconds, times the factor for an answer from outside")
                .containsOnly(java.time.Duration.ofSeconds(30));
    }

    @Test
    void aHostThatGivesNoKeyWithinTheLimitIsAskedForNoFurtherKind() {
        final Ssh ssh = new Ssh(Map.of(), "");
        ssh.failing = ended();

        assertThat(scan(ssh, "forge.example").unread())
                .isEqualTo("ssh said: the host said a word (ended after 30 seconds)");
        assertThat(ssh.asked).hasSize(1);
    }

    @Test
    void aCallThatIsCalledOffIsPassedOnAndLeavesNoFolder() {
        final Ssh ssh = new Ssh(Map.of("ssh-ed25519", ED25519), "");
        ssh.failing = CommandException.cancelled(Command.of("ssh"), "");

        assertThatThrownBy(() -> HostKeys.scan(ssh, LIMITS, "forge.example", HostSystem.WINDOWS))
                .isSameAs(ssh.failing);

        assertThat(ssh.folders).hasSize(1).allSatisfy(HostKeysOnWindowsTest::gone);
    }

    // Harm: ssh takes the percent sign of a folder's name for a token and ends, or writes
    // elsewhere.
    @Test
    void aPercentSignInTheFoldersNameIsNoTokenOfSsh() {
        assertThat(HostKeys.knownHosts(Path.of("/tmp/100%h of/ed25519")))
                .isEqualTo("UserKnownHostsFile=\"/tmp/100%%h of/ed25519\"");
    }
}
