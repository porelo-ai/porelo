package org.fuin.porelo.organization.gittree;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.organization.OrganizationQuestions.SigningKey;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.access.CommitSigning;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.fuin.porelo.testing.OpeningRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A fetched copy must not judge with old keys or remember a file before its organization is
 * checked.
 */
class FetchedProjectFileTest {
    @TempDir Path directory;
    private final ProcessCommandRunner runner = new ProcessCommandRunner();
    private final List<Command> commands = new ArrayList<>();
    private Path repository;
    private Path memory;
    private SigningKey key;
    private boolean fail;

    @BeforeEach
    void signedRepository() throws Exception {
        repository = Files.createDirectory(directory.resolve("repository"));
        memory = directory.resolve("memory");
        final Path signing = directory.resolve("signing");
        runner.runOrFail(
                Command.of(
                        "ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", signing.toString()));
        key =
                new SigningKey(
                        "admin",
                        "admin",
                        // The algorithm and the key alone, as an organization's card names it.
                        Files.readString(directory.resolve("signing.pub"))
                                .strip()
                                .replaceFirst("^(\\S+ \\S+) .*$", "$1"),
                        LocalDate.of(2000, 1, 1),
                        LocalDate.of(2999, 1, 1),
                        null);
        git("init", "-q", "-b", "main");
        Files.writeString(
                repository.resolve("project.yml"),
                "project:\n  name: demo\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\n");
        git("add", "project.yml");
        git(
                "-c",
                "user.name=Admin",
                "-c",
                "user.email=admin@example.org",
                "-c",
                "gpg.format=ssh",
                "-c",
                "user.signingkey=" + signing,
                "commit",
                "-q",
                "-S",
                "-m",
                "Project file");
    }

    private void git(String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        runner.runOrFail(
                Command.of(all)
                        .in(repository)
                        .withEnvironment(
                                Map.of(
                                        "GIT_CONFIG_GLOBAL",
                                        "/dev/null",
                                        "GIT_CONFIG_NOSYSTEM",
                                        "1")));
    }

    private ProjectFile files() {
        return new ProjectFile(
                new OpeningRunner(
                        runner,
                        command -> {
                            commands.add(command);
                            if (fail && command.arguments().contains("fetch"))
                                return new CommandResult(command, 1, "", "network unavailable");
                            return runner.run(command);
                        }),
                FetchAccess.NONE,
                CommitSigning.agent(""),
                memory);
    }

    private Path scratch() {
        return commands.stream()
                .filter(command -> command.arguments().contains("fetch"))
                .map(Command::workingDirectory)
                .findFirst()
                .orElseThrow();
    }

    @Test
    void fetchingDoesNotReadJudgeOrRememberTheFileAndClosingDiscardsIt() throws Exception {
        final Path scratch;
        try (ProjectFiles.Fetched fetched = files().fetch(repository.toString())) {
            scratch = scratch();
            assertThat(scratch).isDirectory();
            assertThat(memory).doesNotExist();
            assertThat(commands)
                    .noneSatisfy(
                            command ->
                                    assertThat(command.arguments())
                                            .containsAnyOf(
                                                    "cat-file",
                                                    "verify-commit",
                                                    "log",
                                                    "rev-list"));
        }
        assertThat(scratch).doesNotExist();
        assertThat(memory).doesNotExist();
    }

    @Test
    void aKeyWithdrawnByTheCheckCannotAuthorizeTheFetchedCopy() throws Exception {
        final Path scratch;
        try (ProjectFiles.Fetched fetched = files().fetch(repository.toString())) {
            scratch = scratch();
            assertThat(fetched.judge(List.of()).state()).isEqualTo(ProjectFiles.REFUSED);
            assertThat(memory).doesNotExist();
        }
        assertThat(scratch).doesNotExist();
    }

    @Test
    void onlyJudgingWithTheChecksKeysRemembersTheAcceptedFile() throws Exception {
        final Path scratch;
        try (ProjectFiles.Fetched fetched = files().fetch(repository.toString())) {
            scratch = scratch();
            assertThat(memory).doesNotExist();
            final ProjectFiles.Read read = fetched.judge(List.of(key));
            assertThat(read.state()).as(String.valueOf(read.why())).isEqualTo(ProjectFiles.READ);
            assertThat(memory).isDirectory();
        }
        assertThat(scratch).doesNotExist();
    }

    @Test
    void aFailedFetchLeavesNoScratchCopyOrAcceptedMemory() {
        fail = true;
        assertThatThrownBy(() -> files().fetch(repository.toString()))
                .isInstanceOf(OrganizationUnreachable.class);
        assertThat(scratch()).doesNotExist();
        assertThat(memory).doesNotExist();
    }

    private static final FetchAccess IMPATIENT =
            FetchAccess.NONE.answeringWithin(java.time.Duration.ofSeconds(1));

    // Harm: every start of the organization's projects waits ten minutes for its silent host, or
    // ends in an error nobody expects in place of the kept answer.
    @Test
    @org.junit.jupiter.api.Timeout(30)
    void aSilentHostIsLeftAtTheLimitAsAnOrganizationThatWasNotReached() throws Exception {
        try (java.net.ServerSocket host =
                        new java.net.ServerSocket(
                                0, 10, java.net.InetAddress.getLoopbackAddress());
                TreeRepository held =
                        TreeRepository.fetch(repository.toString(), runner, FetchAccess.NONE)) {
            final String address = "https://127.0.0.1:" + host.getLocalPort() + "/acme/demo.git";

            for (final org.assertj.core.api.ThrowableAssert.ThrowingCallable question :
                    List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
                            () -> TreeRepository.fetch(address, runner, IMPATIENT),
                            () -> TreeRepository.fetchDefault(address, runner, IMPATIENT),
                            () -> TreeRepository.founding(address, runner, IMPATIENT),
                            () -> held.mainAt(address, IMPATIENT),
                            () -> held.remoteTip(address, "refs/heads/main", IMPATIENT),
                            () -> held.proposal(address, "refs/pull/1/head", IMPATIENT))) {
                assertThatThrownBy(question)
                        .isInstanceOfSatisfying(
                                OrganizationUnreachable.class,
                                ex ->
                                        assertThat(ex.cause())
                                                .isEqualTo(OrganizationUnreachable.Cause.TIMEOUT))
                        .hasMessageContaining("did not answer within 1 s")
                        .hasCauseInstanceOf(org.fuin.porelo.core.process.CommandException.class);
            }
        }
    }

    // Harm: an organization whose history has grown can never be read over a slow line.
    @Test
    @org.junit.jupiter.api.Timeout(30)
    void aFetchThatTakesLongerThanTheLimitIsNotCut() throws Exception {
        final org.fuin.porelo.core.process.CommandRunner slow =
                command -> {
                    if (!command.arguments().contains("fetch")) {
                        return runner.run(command);
                    }
                    final List<String> words =
                            new ArrayList<>(List.of("sh", "-c", "sleep 2; exec \"$@\"", "sh"));
                    words.addAll(command.arguments());
                    return runner.run(command.withArguments(words));
                };

        try (TreeRepository fetched =
                TreeRepository.fetch(repository.toString(), slow, IMPATIENT)) {
            assertThat(fetched.tip()).hasSize(40);
        }
    }
}
