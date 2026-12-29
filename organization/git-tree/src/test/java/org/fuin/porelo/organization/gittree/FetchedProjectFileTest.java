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
}
