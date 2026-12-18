package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A source is asked with real git at real repositories, and nothing is left behind by asking. */
class SourceRemoteTest {

    private static final GitCredentials NOTHING = url -> GitCredentials.Lease.EMPTY;

    @TempDir Path dir;

    private final CommandRunner real = new ProcessCommandRunner();

    private final List<Command> ran = new CopyOnWriteArrayList<>();

    private final CommandRunner runner =
            command -> {
                ran.add(command);
                return real.run(command);
            };

    private Path work;

    private Path source;

    @BeforeEach
    void source() {
        work = dir.resolve("work");
        source = dir.resolve("source.git");
        git(dir, "init", "-q", "-b", "main", work.toString());
        git(work, "commit", "-q", "--allow-empty", "-m", "one");
        git(work, "commit", "-q", "--allow-empty", "-m", "two");
        git(work, "branch", "stable", "HEAD~1");
        git(dir, "clone", "-q", "--bare", work.toString(), source.toString());
    }

    @Test
    void itsBranchesAreNamedWithTheirCommitsAndItsDefault() {
        final SourceRemote.Branches all = remote().branches(source.toString(), List.of());

        assertThat(all.reply().answered()).isTrue();
        assertThat(all.commits())
                .isEqualTo(Map.of("main", commit("main"), "stable", commit("stable")));
        assertThat(all.defaultBranch()).isEqualTo("main");
    }

    @Test
    void onlyTheAskedBranchIsNamed() {
        assertThat(remote().branches(source.toString(), List.of("stable", "porelo/t")).commits())
                .containsOnlyKeys("stable");
    }

    @Test
    void anAddressWithoutARepositoryIsNotAnswered() {
        final SourceRemote.Branches none =
                remote().branches(dir.resolve("none").toString(), List.of());

        assertThat(none.reply().answered()).isFalse();
        assertThat(none.reply().said()).isNotBlank();
        assertThat(none.reply().toString()).doesNotContain(none.reply().said().strip());
    }

    @Test
    void aCommitIsHeldWhereItIsInTheBranchsHistory() {
        final String old = commit("main~1");
        git(work, "commit", "-q", "--allow-empty", "-m", "elsewhere");

        assertThat(remote().holds(source.toString(), "main", commit("main~1")))
                .as("a tip")
                .isEqualTo(SourceRemote.Holding.HOLDS);
        assertThat(remote().holds(source.toString(), "main", old))
                .as("a commit the branch has moved past")
                .isEqualTo(SourceRemote.Holding.HOLDS);
        assertThat(remote().holds(source.toString(), null, old))
                .isEqualTo(SourceRemote.Holding.HOLDS);
        assertThat(remote().holds(source.toString(), "main", commit("main")))
                .as("a commit only this machine has")
                .isEqualTo(SourceRemote.Holding.LACKS);
        assertThat(remote().holds(source.toString(), "gone", old))
                .isEqualTo(SourceRemote.Holding.LACKS);
        assertThat(remote().holds(dir.resolve("none").toString(), "main", old))
                .isEqualTo(SourceRemote.Holding.UNASKED);
    }

    @Test
    void askingForAPushLeavesNoBranch() {
        assertThat(remote().pushOffered(source.toString(), "porelo/t").answered()).isTrue();

        assertThat(git(source, "for-each-ref", "--format=%(refname)").lines())
                .containsExactly("refs/heads/main", "refs/heads/stable");
    }

    @Test
    void aForgeThatRefusesThePushItselfIsHeard() throws IOException {
        final List<String> services = new CopyOnWriteArrayList<>();
        final HttpServer forge =
                HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        forge.createContext(
                "/",
                exchange -> {
                    services.add(String.valueOf(exchange.getRequestURI().getQuery()));
                    exchange.sendResponseHeaders(403, -1);
                    exchange.close();
                });
        forge.start();
        try {
            final String address =
                    "http://127.0.0.1:" + forge.getAddress().getPort() + "/acme/app.git";
            final CommandRunner overHttp =
                    command ->
                            real.run(command.withEnvironment(Map.of("GIT_ALLOW_PROTOCOL", "http")));

            final SourceRemote.Reply reply = remote(overHttp).pushOffered(address, "porelo/t");

            assertThat(reply.answered()).isFalse();
            assertThat(reply.late()).isFalse();
            assertThat(reply.said()).contains("403");
            assertThat(services).containsExactly("service=git-receive-pack");
        } finally {
            forge.stop(0);
        }
    }

    @Test
    void aSourceThatDoesNotAnswerInTimeIsLate() throws IOException {
        try (java.net.ServerSocket silent =
                new java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            final CommandRunner overHttp =
                    command ->
                            real.run(command.withEnvironment(Map.of("GIT_ALLOW_PROTOCOL", "http")));
            final SourceRemote remote =
                    new SourceRemote(
                            overHttp,
                            NOTHING,
                            java.util.function.UnaryOperator.identity(),
                            Duration.ofSeconds(1));

            assertThat(
                            remote.branches(
                                            "http://127.0.0.1:" + silent.getLocalPort() + "/a/b",
                                            List.of())
                                    .reply()
                                    .late())
                    .isTrue();
        }
    }

    @Test
    void everyCommandIsHeldToItsProtocolAndNoneRunsInARepositoryOfThePersons() {
        remote().branches(source.toString(), List.of());
        remote().holds(source.toString(), "main", commit("main~1"));
        remote().pushOffered(source.toString(), "porelo/t");

        assertThat(ran)
                .isNotEmpty()
                .allSatisfy(
                        command -> {
                            assertThat(String.join(" ", command.arguments()))
                                    .contains("-c protocol.ext.allow=never")
                                    .contains("-c http.followRedirects=false")
                                    .contains("-c core.hooksPath=/dev/null");
                            assertThat(String.valueOf(command.workingDirectory()))
                                    .contains("porelo-source-");
                        });
        assertThat(ran.stream().filter(c -> c.arguments().contains(source.toString())))
                .hasSize(4)
                .allSatisfy(
                        command -> {
                            final int at = command.arguments().indexOf(source.toString());
                            assertThat(command.arguments().get(at - 1))
                                    .isEqualTo("--end-of-options");
                            assertThat(command.environment())
                                    .containsEntry("GIT_ALLOW_PROTOCOL", "file");
                            assertThat(command.timeout()).isNotNull();
                        });
        assertThat(ran.stream().map(Command::workingDirectory).distinct())
                .as("what was made to ask is gone")
                .allSatisfy(folder -> assertThat(folder).doesNotExist());
    }

    @Test
    void theFolderItAsksFromIsItsOwners() {
        final List<String> modes = new CopyOnWriteArrayList<>();
        final CommandRunner watching =
                command -> {
                    final CommandResult result = real.run(command);
                    try {
                        modes.add(
                                PosixFilePermissions.toString(
                                        Files.getPosixFilePermissions(
                                                java.util.Objects.requireNonNull(
                                                        command.workingDirectory()))));
                    } catch (final IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                    return result;
                };

        remote(watching).branches(source.toString(), List.of());

        assertThat(modes).isNotEmpty().containsOnly("rwx------");
    }

    @Test
    void theCredentialIsLentForTheAddressItself() {
        final List<String> lent = new ArrayList<>();
        final GitCredentials lending =
                new GitCredentials() {
                    @Override
                    public Lease forUrl(final String url) {
                        lent.add("read " + url);
                        return Lease.EMPTY;
                    }

                    @Override
                    public Lease forPush(final String url) {
                        lent.add("push " + url);
                        return Lease.EMPTY;
                    }
                };
        final SourceRemote remote =
                new SourceRemote(
                        runner,
                        lending,
                        java.util.function.UnaryOperator.identity(),
                        Duration.ofSeconds(30));

        remote.branches(source.toString(), List.of());
        remote.pushOffered(source.toString(), "porelo/t");

        assertThat(lent).containsExactly("read " + source, "push " + source);
    }

    @Test
    void aBranchOrCommitGitWouldReadOtherwiseIsNeverAsked() {
        assertThatThrownBy(() -> remote().pushOffered(source.toString(), "a:b"))
                .isInstanceOf(SourceInputs.NotAllowed.class);
        assertThatThrownBy(() -> remote().holds(source.toString(), "main", "--all"))
                .isInstanceOf(SourceInputs.NotAllowed.class);
        assertThat(ran).isEmpty();
    }

    private SourceRemote remote() {
        return remote(runner);
    }

    private static SourceRemote remote(final CommandRunner with) {
        return new SourceRemote(
                with, NOTHING, java.util.function.UnaryOperator.identity(), Duration.ofSeconds(30));
    }

    private String commit(final String name) {
        return git(work, "rev-parse", name).strip();
    }

    private String git(final Path where, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        return real.runOrFail(
                        Command.of(all)
                                .in(where)
                                .withEnvironment(
                                        Map.of(
                                                "GIT_CONFIG_GLOBAL", "/dev/null",
                                                "GIT_AUTHOR_NAME", "T",
                                                "GIT_AUTHOR_EMAIL", "t@example.org",
                                                "GIT_COMMITTER_NAME", "T",
                                                "GIT_COMMITTER_EMAIL", "t@example.org")))
                .standardOutput();
    }
}
