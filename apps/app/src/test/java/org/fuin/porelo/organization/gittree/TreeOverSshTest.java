package org.fuin.porelo.organization.gittree;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.BoundedCommandRunner;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.access.CommitSigning;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.vault.AgentKey;
import org.fuin.porelo.vault.PersonCard;
import org.fuin.porelo.vault.SshAgentClient;
import org.fuin.porelo.vault.SshSignature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What an organization's repository needs of ssh and of the ssh agent, on each system. */
class TreeOverSshTest {

    @TempDir private Path folder;

    // Harm: a person reads nothing of their organization, or a server that is not theirs.
    @Test
    void theCommitsComeWithTheAgentsKeyFromTheServerOfTheKnownKeyAlone() throws Exception {
        final String tip = committed();
        try (RunnersSshAgent agent = RunnersSshAgent.start(folder);
                GitSshServer server =
                        GitSshServer.serving(
                                folder.resolve("organization"), agent.holding(folder, "ecdsa"))) {
            final AccountContext machine = machine();
            final Path known = HostKeys.knownHostsFile(machine.paths().xdg());
            Files.writeString(known, server.known());
            try (TreeRepository read =
                    TreeRepository.fetch(
                            server.address(),
                            runner(60),
                            OrganizationAccess.lent(machine, agent.socket()))) {
                assertThat(read.tip()).isEqualTo(tip);
            }

            Files.writeString(known, server.knownOtherwise());

            assertThatThrownBy(
                            () ->
                                    TreeRepository.fetch(
                                                    server.address(),
                                                    runner(60),
                                                    OrganizationAccess.lent(
                                                            machine, agent.socket()))
                                            .close())
                    .as("a server with another key")
                    .isInstanceOf(OrganizationUnreachable.class);
        }
    }

    // Harm: nothing a person decides can be written, or it carries no signature of theirs.
    @Test
    void aCommitIsSignedWithTheKeyInTheAgent() throws Exception {
        final Path empty = folder.resolve("empty.git");
        runner(60)
                .runOrFail(
                        Command.of("git", "init", "-q", "--bare", "-b", "main", empty.toString()));
        try (RunnersSshAgent agent = RunnersSshAgent.start(folder)) {
            final Path held = agent.holding(folder, "ed25519");
            final String key =
                    String.join(" ", List.of(Files.readString(held).split(" ")).subList(0, 2));
            final AgentKey served =
                    new SshAgentClient(Path.of(agent.socket()))
                            .identities().stream()
                                    .filter(each -> PersonCard.keyLine(each).equals(key))
                                    .findFirst()
                                    .orElseThrow();
            // Ten times, since the agent of Windows has not always a free place.
            for (int time = 0; time < 9; time++) {
                served.sign(new byte[] {(byte) time}, 0);
            }
            final byte[] text = "text".getBytes(StandardCharsets.UTF_8);
            assertThat(
                            SshSignature.verify(
                                    text,
                                    SshSignature.sign(served, text, "porelo"),
                                    served.keyBlob(),
                                    "porelo"))
                    .as("signed by Porelo's own words with the agent")
                    .isTrue();

            try (TreeRepository tree =
                    TreeRepository.founding(empty.toString(), runner(60), FetchAccess.NONE)
                            .orElseThrow()) {
                final String commit =
                        tree.commit(
                                "",
                                Map.of("owners.yml", "owners: []\n"),
                                "founded",
                                "id-1",
                                CommitSigning.agent(agent.socket()),
                                key,
                                "mia");

                assertThat(tree.signedBy(commit, PersonCard.fingerprint(key))).isTrue();
            }
        }
    }

    // Harm: a call to a server that never answers never ends, or leaves its programs running.
    @Test
    void aServerThatNeverAnswersEndsTheReadAtItsLimitAndLeavesNoProgram() throws Exception {
        final List<Socket> held = new CopyOnWriteArrayList<>();
        final AtomicInteger asked = new AtomicInteger();
        final List<Long> before = programs();
        try (ServerSocket silent = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread.ofPlatform()
                    .daemon()
                    .start(
                            () -> {
                                try {
                                    while (true) {
                                        held.add(silent.accept());
                                        asked.incrementAndGet();
                                    }
                                } catch (final IOException ex) {
                                    // Closed: the test has ended.
                                }
                            });
            final long from = System.nanoTime();

            assertThatThrownBy(
                            () ->
                                    TreeRepository.fetch(
                                                    "ssh://git@127.0.0.1:"
                                                            + silent.getLocalPort()
                                                            + "/acme/porelo",
                                                    runner(60),
                                                    FetchAccess.NONE.answeringWithin(
                                                            Duration.ofSeconds(5)))
                                            .close())
                    .isInstanceOf(org.fuin.porelo.organization.OrganizationUnreachable.class);

            assertThat(Duration.ofNanos(System.nanoTime() - from))
                    .isBetween(Duration.ofSeconds(4), Duration.ofSeconds(40));
            assertThat(asked).as("the server was reached").hasPositiveValue();
            // A program that was ended is listed for a moment more.
            final long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            List<Long> left = programs();
            left.removeAll(before);
            while (!left.isEmpty() && System.nanoTime() - until < 0) {
                Thread.sleep(50);
                left = programs();
                left.removeAll(before);
            }
            assertThat(left).as("programs still running").isEmpty();
        } finally {
            for (final Socket each : held) {
                each.close();
            }
        }
    }

    private static List<Long> programs() {
        return new java.util.ArrayList<>(
                ProcessHandle.current()
                        .descendants()
                        .filter(ProcessHandle::isAlive)
                        .map(ProcessHandle::pid)
                        .toList());
    }

    /** The runner of the commands, so that the bound of memory is set as they set it. */
    private static BoundedCommandRunner runner(final int seconds) {
        return new BoundedCommandRunner(Duration.ofSeconds(seconds));
    }

    /** A machine without a vault, whose commands lend the agent alone, as they do. */
    private PoreloContext machine() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> folder.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> folder.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> folder.resolve("state").toString();
                                    default -> null;
                                },
                        folder);
        return new PoreloContext(
                runner(60),
                new PoreloPaths(xdg, folder.resolve("bin")),
                arguments -> 0,
                name -> null);
    }

    /** One commit in a repository to read; who signed it is not asked here. */
    private String committed() {
        final Path made = folder.resolve("organization");
        git(folder, "init", "-q", "-b", "main", made.toString());
        git(
                made,
                "-c",
                "user.name=a",
                "-c",
                "user.email=a@example.org",
                "-c",
                "commit.gpgsign=false",
                "commit",
                "-q",
                "--allow-empty",
                "-m",
                "founded");
        return git(made, "rev-parse", "HEAD");
    }

    private static String git(final Path in, final String... arguments) {
        final List<String> all = new java.util.ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        return runner(60).runOrFail(Command.of(all).in(in)).trimmedOutput();
    }
}
