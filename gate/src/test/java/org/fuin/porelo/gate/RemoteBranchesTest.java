package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The branches of an address a client names are read with git, told no more than that address. */
class RemoteBranchesTest {

    private static final String HTTPS = "https://forge.example/acme/shop.git";

    private static final String SSH = "git@forge.example:acme/shop.git";

    private static final String COMMIT = "1111111111111111111111111111111111111111";

    private static final Duration LIMIT = Duration.ofSeconds(30);

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final List<String> lentFor = new ArrayList<>();

    private GitCredentials lending(
            final List<String> arguments, final Map<String, String> environment) {
        return url -> {
            lentFor.add(url);
            return new GitCredentials.Lease() {
                @Override
                public Map<String, String> environment() {
                    return environment;
                }

                @Override
                public List<String> arguments() {
                    return arguments;
                }

                @Override
                public void close() {
                    lentFor.add("closed");
                }
            };
        };
    }

    private RemoteBranches.Answer read(final CommandRunner with, final String address) {
        return RemoteBranches.read(
                with, lending(List.of(), Map.of()), address, UnaryOperator.identity(), LIMIT);
    }

    private RemoteBranches.Answer answering(final String output) {
        return read(new FakeCommandRunner().answering("ls-remote", output), HTTPS);
    }

    // Harm: an address becomes an option or a program, a redirect or the account's configuration
    // sends the person's credential elsewhere, or a prompt waits for nobody.
    @Test
    void gitIsToldTheAddressAsNoOptionAndMayUseItsProtocolAlone() {
        RemoteBranches.read(
                runner,
                lending(List.of("-c", "lent=1"), Map.of("LENT", "1")),
                HTTPS,
                environment -> {
                    assertThat(environment).as("what is bounded").containsEntry("LENT", "1");
                    return Map.of("BOUNDED", "1", "GIT_ALLOW_PROTOCOL", "ext");
                },
                LIMIT);

        final Command asked = runner.only("ls-remote");
        assertThat(asked.arguments())
                .as("the command")
                .containsExactly(
                        "git",
                        "-c",
                        "protocol.ext.allow=never",
                        "-c",
                        "http.followRedirects=false",
                        "-c",
                        "credential.helper=",
                        "-c",
                        "lent=1",
                        "ls-remote",
                        "--symref",
                        "--end-of-options",
                        HTTPS,
                        "HEAD",
                        "refs/heads/*");
        assertThat(asked.environment())
                .as("its environment")
                .containsEntry("GIT_ALLOW_PROTOCOL", "https")
                .containsEntry("GIT_TERMINAL_PROMPT", "0")
                .containsEntry("GIT_ASKPASS", "/bin/false")
                .containsEntry("GIT_CONFIG_GLOBAL", "/dev/null")
                .containsEntry("GIT_CONFIG_SYSTEM", "/dev/null")
                .containsEntry("BOUNDED", "1");
        assertThat(asked.workingDirectory())
                .as("outside every repository, whose configuration would count")
                .isEqualTo(Path.of("/"));
        assertThat(asked.timeout()).as("its time limit").isEqualTo(LIMIT);
        assertThat(lentFor)
                .as("lent for that address alone, and given back")
                .containsExactly(HTTPS, "closed");
    }

    @Test
    void anSshAddressMayUseSshAlone() {
        read(runner, SSH);

        assertThat(runner.only("ls-remote").environment())
                .as("the protocols git may use")
                .containsEntry("GIT_ALLOW_PROTOCOL", "ssh");
    }

    // Harm: a pasted token or a path of this machine reaches git, or a credential is lent for it.
    @Test
    void anAddressThatIsNoneIsRefusedBeforeAnythingIsLentOrRun() {
        for (final String address :
                List.of(
                        "https://marker@forge.example/acme/shop.git",
                        "--upload-pack=echo marker",
                        "ext::echo marker",
                        "/home/someone/shop",
                        "http://forge.example/acme/shop.git")) {
            assertThatThrownBy(() -> read(runner, address))
                    .as(address)
                    .isInstanceOf(SourceInputs.NotAllowed.class);
        }
        assertThat(lentFor).as("credentials lent").isEmpty();
        assertThat(runner.lines()).as("commands run").isEmpty();
    }

    @Test
    void theBranchesAndTheOneHeadNamesAreRead() {
        final RemoteBranches.Answer answer =
                answering(
                        "ref: refs/heads/main\tHEAD\n"
                                + COMMIT
                                + "\tHEAD\n"
                                + COMMIT
                                + "\trefs/heads/fix/login\n"
                                + COMMIT
                                + "\trefs/heads/main\n");

        assertThat(answer.branches())
                .as("the branches, in git's order")
                .containsExactly(
                        new RemoteBranches.Branch("fix/login", COMMIT),
                        new RemoteBranches.Branch("main", COMMIT));
        assertThat(answer.head()).as("the default branch").isEqualTo("main");
    }

    @Test
    void anEmptyRepositoryHasNoBranchAndNoDefault() {
        final RemoteBranches.Answer answer = answering("");

        assertThat(answer.branches()).as("the branches").isEmpty();
        assertThat(answer.head()).as("the default branch").isNull();
    }

    // Harm: a start is offered a default branch that is not there.
    @Test
    void aHeadThatNamesABranchThatIsNotThereIsNoDefault() {
        final RemoteBranches.Answer answer =
                answering("ref: refs/heads/gone\tHEAD\n" + COMMIT + "\trefs/heads/main\n");

        assertThat(answer.branches()).as("the branches").hasSize(1);
        assertThat(answer.head()).as("the default branch").isNull();
    }

    // Harm: another namespace's reference that ends the same way is offered as a branch.
    @Test
    void aReferenceOfAnotherNamespaceIsNoBranch() {
        final RemoteBranches.Answer answer =
                answering(
                        COMMIT
                                + "\trefs/other/refs/heads/main\n"
                                + "ref: refs/heads/x\trefs/remotes/origin/HEAD\n");

        assertThat(answer.branches()).as("the branches").isEmpty();
        assertThat(answer.head()).as("the default branch").isNull();
    }

    // Harm: a remote's text moves the terminal's cursor, or becomes an option of a later command.
    @Test
    void aBranchThatCannotBeShownRefusesTheAnswerWithoutItsName() {
        for (final String hostile : List.of("a\u001b[2Jb", "a\u202eb", "-x", "a..b")) {
            assertThatThrownBy(() -> answering(COMMIT + "\trefs/heads/" + hostile + "\n"))
                    .as("a branch name of %d characters", hostile.length())
                    .isInstanceOf(RemoteBranches.NotShown.class)
                    .hasMessageContaining("cannot be shown")
                    .hasMessageNotContaining(hostile);
        }
        assertThatThrownBy(() -> answering("main\trefs/heads/main\n"))
                .as("a branch whose commit is none")
                .isInstanceOf(RemoteBranches.NotShown.class);
    }

    // Harm: a remote answers without end and takes the daemon's memory.
    @Test
    void moreBranchesThanAreReadAreRefusedNeverCutShort() {
        final StringBuilder output = new StringBuilder();
        for (int i = 0; i < RemoteBranches.MOST; i++) {
            output.append(COMMIT).append("\trefs/heads/b").append(i).append('\n');
        }
        assertThat(answering(output.toString()).branches())
                .as("as many as are read")
                .hasSize(RemoteBranches.MOST);

        output.append(COMMIT).append("\trefs/heads/last\n");
        assertThatThrownBy(() -> answering(output.toString()))
                .as("one more")
                .isInstanceOf(RemoteBranches.NotShown.class)
                .hasMessageContaining("more than " + RemoteBranches.MOST);
    }

    @Test
    void aFailureIsAnsweredWithGitsOwnEndAndNoBranch() {
        final RemoteBranches.Answer answer =
                read(new FakeCommandRunner().failing("ls-remote", 128, "said"), HTTPS);

        assertThat(answer.result().exitCode()).as("git's exit code").isEqualTo(128);
        assertThat(answer.branches()).as("the branches").isEmpty();
    }

    // Harm: the options are ones a real git refuses, which no stand-in shows.
    @Test
    void aRealGitAnswersOverSsh(@TempDir final Path dir) throws IOException {
        final CommandRunner real = new ProcessCommandRunner(LIMIT);
        final Path repository = dir.resolve("shop");
        git(real, "init", "--quiet", "--initial-branch=trunk", repository.toString());
        assertThat(overSsh(real, dir, repository).branches()).as("while empty").isEmpty();
        git(
                real,
                "-C",
                repository.toString(),
                "-c",
                "user.name=t",
                "-c",
                "user.email=t@example.org",
                "commit",
                "--quiet",
                "--allow-empty",
                "--no-gpg-sign",
                "-m",
                "first");
        git(real, "-C", repository.toString(), "branch", "fix/login");

        final RemoteBranches.Answer answer = overSsh(real, dir, repository);

        assertThat(answer.branches())
                .as("the branches")
                .extracting(RemoteBranches.Branch::name)
                .containsExactly("fix/login", "trunk");
        assertThat(answer.head()).as("the default branch").isEqualTo("trunk");
    }

    /** Over an ssh that reaches no host: it serves the repository given. */
    private RemoteBranches.Answer overSsh(
            final CommandRunner real, final Path dir, final Path repository) throws IOException {
        final Path ssh = dir.resolve("served-ssh");
        Files.writeString(
                ssh,
                "#!/bin/sh\n[ \"$1\" = -G ] && exit 1\nexec git upload-pack '"
                        + repository
                        + "'\n");
        Files.setPosixFilePermissions(ssh, PosixFilePermissions.fromString("rwx------"));
        final RemoteBranches.Answer answer =
                RemoteBranches.read(
                        real,
                        lending(List.of(), Map.of("GIT_SSH_COMMAND", ssh.toString())),
                        SSH,
                        UnaryOperator.identity(),
                        LIMIT);
        assertThat(answer.result().exitCode()).as(answer.result().standardError()).isZero();
        return answer;
    }

    private static void git(final CommandRunner real, final String... arguments) {
        final List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        real.runOrFail(Command.of(command));
    }
}
