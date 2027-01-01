package org.fuin.porelo.organization.gittree;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationQuestions.SigningKey;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.OrganizationWrites.Acting;
import org.fuin.porelo.organization.OrganizationWrites.Change;
import org.fuin.porelo.organization.OrganizationWrites.Written;
import org.fuin.porelo.organization.access.CommitSigning;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.fuin.porelo.testing.OpeningRunner;
import org.fuin.porelo.vault.OpenSshPrivateKey;
import org.fuin.porelo.vault.PersonCard;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A project's own file. Harm guarded: a host and its people act on the repositories this names, so
 * a file nobody allowed must not be read as the project's, and a failure must not read as empty.
 */
class ProjectFileTest {

    private static final String UPSTREAM = "git@forge.example:acme/app.git";

    private static final String TEXT =
            """
            project:
              name: "demo"
              description: "A project"
              security_class: "online"
              upstream: "git@forge.example:acme/demo.git"

            image:
              from: "ubuntu:24.04"

            repositories:
              first:
                upstream: "git@forge.example:acme/first.git"
            """;

    @TempDir private Path dir;

    private Path repo;

    private final ProcessCommandRunner runner = new ProcessCommandRunner();

    private final Map<String, Path> keyFiles = new HashMap<>();

    private final Map<String, org.fuin.porelo.vault.SigningKey> keys = new HashMap<>();

    @BeforeEach
    void repository() throws Exception {
        repo = Files.createDirectory(dir.resolve("demo"));
        for (final String login : List.of("alice", "carol", "mallory", "gone")) {
            final Path file = dir.resolve(login);
            runner.runOrFail(
                    Command.of(
                            "ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", file.toString()));
            keyFiles.put(login, file);
            keys.put(
                    login,
                    new org.fuin.porelo.vault.SigningKey(
                            Base64.getDecoder()
                                    .decode(OpenSshPrivateKey.seedBase64(Files.readString(file))),
                            "test"));
        }
        git("init", "-q", "-b", "main");
        git("config", "user.name", "Project");
        git("config", "user.email", "project@example.org");
        git("config", "gpg.format", "ssh");
        git("config", "receive.denyCurrentBranch", "updateInstead");
        commit("project.yml", TEXT, "alice");
    }

    private String git(final String... args) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(args));
        return runner.runOrFail(
                        Command.of(all)
                                .in(repo)
                                .withEnvironment(
                                        Map.of(
                                                "GIT_CONFIG_GLOBAL",
                                                "/dev/null",
                                                "GIT_CONFIG_NOSYSTEM",
                                                "1")))
                .trimmedOutput();
    }

    private String commit(final String path, final String text, final String signer)
            throws IOException {
        Files.writeString(repo.resolve(path), text);
        git("add", "-A");
        git(
                "-c",
                "user.signingkey=" + keyFiles.get(signer),
                "commit",
                "-q",
                "-S",
                "-m",
                "a change");
        return git("rev-parse", "HEAD");
    }

    /** A commit that changes no file, signed by this key or, for {@code null}, by none. */
    private String emptyCommit(final @Nullable String signer, final String message) {
        final List<String> args = new ArrayList<>();
        if (signer != null) {
            args.addAll(List.of("-c", "user.signingkey=" + keyFiles.get(signer)));
        }
        args.addAll(List.of("commit", "-q", "--allow-empty", "-m", message));
        if (signer != null) {
            args.add("-S");
        }
        git(args.toArray(String[]::new));
        return git("rev-parse", "HEAD");
    }

    private static final String SIGNS_ANEW = "a change\n\nPorelo-Signs-Anew: project.yml\n";

    private String key(final String holder) {
        return PersonCard.keyLine(keys.get(holder));
    }

    private SigningKey row(final String holder, final String role) {
        return new SigningKey(
                holder,
                role,
                key(holder),
                LocalDate.of(2000, 1, 1),
                LocalDate.of(2999, 1, 1),
                null);
    }

    private List<SigningKey> rows() {
        return List.of(row("alice", "admin"), row("carol", "developer"));
    }

    private ProjectFile file() {
        return file(dir.resolve("memory"));
    }

    private ProjectFile file(final Path memory) {
        final Map<String, Path> files = new HashMap<>();
        keys.keySet().forEach(each -> files.put(key(each), keyFiles.get(each)));
        return new ProjectFile(
                runner, FetchAccess.NONE, new CommitSigning(Map.of(), files), memory);
    }

    private ProjectFile.Read read() throws IOException {
        return file().read(repo.toString(), rows());
    }

    private Change change(final String holder, final String id) {
        return new Change(new Acting(holder, key(holder)), null, id);
    }

    private void refusedAs(final String reason, final ThrowingWrite write) {
        assertThatThrownBy(write::run)
                .isInstanceOfSatisfying(
                        Refused.class, refused -> assertThat(refused.reason()).isEqualTo(reason));
    }

    @FunctionalInterface
    private interface ThrowingWrite {
        void run() throws IOException;
    }

    @Test
    void aPlacedCheckoutMatchesAnIndependentFetchAndOwnsItsObjects() throws Exception {
        final String first = git("rev-parse", "HEAD");
        git("branch", "other");
        git("tag", "kept-away");
        Files.writeString(repo.resolve(".gitattributes"), "* text eol=crlf ident\n");
        Files.writeString(repo.resolve("run"), "#!/bin/sh\necho '$Id$'\n");
        git("config", "core.fileMode", "false");
        git("add", "run");
        git("update-index", "--chmod=+x", "run");
        final String tip = commit("project.yml", TEXT + "# $Id$\n", "alice");
        final Path expected = initializedCheckout("independent");
        checkoutGit(
                expected,
                "fetch",
                "-q",
                "--no-tags",
                "--",
                repo.toString(),
                "+refs/heads/main:refs/remotes/origin/main");
        finishCheckout(expected, tip);
        final Path actual = initializedCheckout("placed");
        final List<Path> scratch = new ArrayList<>();
        final List<Command> upstream = new ArrayList<>();
        final ProjectFile placing =
                new ProjectFile(
                        new OpeningRunner(
                                runner,
                                command -> {
                                    final CommandResult result = runner.run(command);
                                    if (command.arguments().contains("fetch")) {
                                        upstream.add(command);
                                        final Path temporary =
                                                java.util.Objects.requireNonNull(
                                                        command.workingDirectory());
                                        scratch.add(temporary);
                                        // A copy must transfer objects alone, never this local
                                        // configuration.
                                        checkoutGit(
                                                temporary,
                                                "--git-dir="
                                                        + temporary.resolve("organization.git"),
                                                "config",
                                                "porelo.scratch",
                                                "sentinel");
                                    }
                                    return result;
                                }),
                        FetchAccess.NONE,
                        CommitSigning.agent(""),
                        dir.resolve("placement-memory"));

        final ProjectFile.Read read =
                placing.read(
                        repo.toString(),
                        rows(),
                        (judged, copy) -> {
                            copy.fill(actual);
                            finishCheckout(
                                    actual, java.util.Objects.requireNonNull(judged.revision()));
                        });

        assertThat(read.state()).isEqualTo(ProjectFile.READ);
        assertThat(upstream).hasSize(1);
        assertThat(scratch).isNotEmpty().allSatisfy(path -> assertThat(path).doesNotExist());
        assertThat(checkoutState(actual)).isEqualTo(checkoutState(expected));
        assertThat(checkoutGit(actual, "ls-files", "--stage", "run")).startsWith("100755 ");
        assertThat(actual.resolve("project.yml"))
                .hasBinaryContent(Files.readAllBytes(expected.resolve("project.yml")));
        assertThat(actual.resolve("run"))
                .hasBinaryContent(Files.readAllBytes(expected.resolve("run")));
        assertThat(Files.isExecutable(actual.resolve("run")))
                .isEqualTo(Files.isExecutable(expected.resolve("run")));
        assertThat(actual.resolve(".git/FETCH_HEAD"))
                .hasContent(Files.readString(expected.resolve(".git/FETCH_HEAD")));
        assertThat(actual.resolve(".git/objects/info/alternates")).doesNotExist();
        assertThat(actual.resolve(".git/shallow")).doesNotExist();
        assertThat(checkoutGit(actual, "rev-list", "--count", "main")).isEqualTo("2");
        assertThat(checkoutGit(actual, "cat-file", "-t", first)).isEqualTo("commit");
        checkoutGit(actual, "fsck", "--full");
        if (actual.getFileSystem().supportedFileAttributeViews().contains("unix")) {
            try (var objects = Files.walk(actual.resolve(".git/objects"))) {
                for (final Path object : objects.filter(Files::isRegularFile).toList()) {
                    assertThat(Files.getAttribute(object, "unix:nlink")).isEqualTo(1);
                }
            }
        }
        final String later = commit("notes", "later\n", "carol");
        for (final Path checkout : List.of(actual, expected)) {
            checkoutGit(
                    checkout,
                    "fetch",
                    "-q",
                    "--no-tags",
                    "--",
                    repo.toString(),
                    "+refs/heads/main:refs/remotes/origin/main");
            assertThat(checkoutGit(checkout, "rev-parse", "refs/remotes/origin/main"))
                    .isEqualTo(later);
            assertThat(checkoutGit(checkout, "rev-parse", "HEAD")).isEqualTo(tip);
        }
    }

    @Test
    void aCheckoutFilledAgainTakesOnlyWhatIsNew() throws Exception {
        // Harm: each start would keep the project's whole history once more, until the disk is
        // full.
        final String first = commit("large", "x".repeat(4096) + "\n", "carol");
        final Path placed = initializedCheckout("placed");
        final ProjectFile placing =
                new ProjectFile(
                        runner,
                        FetchAccess.NONE,
                        CommitSigning.agent(""),
                        dir.resolve("placement-memory"));
        placing.read(repo.toString(), rows(), (judged, copy) -> copy.fill(placed));
        final java.util.Set<Path> before = packs(placed);
        placing.read(repo.toString(), rows(), (judged, copy) -> copy.fill(placed));
        assertThat(packs(placed)).as("nothing new, nothing kept").isEqualTo(before);

        final String later = commit("notes", "later\n", "carol");
        placing.read(repo.toString(), rows(), (judged, copy) -> copy.fill(placed));

        final List<Path> added = packs(placed).stream().filter(p -> !before.contains(p)).toList();
        assertThat(added).hasSize(1);
        assertThat(checkoutGit(placed, "verify-pack", "-v", added.getFirst().toString()))
                .contains(later)
                .doesNotContain(first);
        assertThat(checkoutGit(placed, "rev-parse", "refs/remotes/origin/main")).isEqualTo(later);
        checkoutGit(placed, "fsck", "--full");
    }

    @Test
    void aFolderThatIsNoCheckoutIsNotFilled() throws Exception {
        final Path none = Files.createDirectory(dir.resolve("none"));
        assertThatThrownBy(
                        () ->
                                new ProjectFile(
                                                runner,
                                                FetchAccess.NONE,
                                                CommitSigning.agent(""),
                                                dir.resolve("placement-memory"))
                                        .read(
                                                repo.toString(),
                                                rows(),
                                                (judged, copy) -> copy.fill(none)))
                .isInstanceOf(java.io.IOException.class)
                .hasMessageContaining("not an initialized checkout");
    }

    private static java.util.Set<Path> packs(final Path checkout) throws java.io.IOException {
        try (var files = Files.list(checkout.resolve(".git/objects/pack"))) {
            return files.filter(p -> p.toString().endsWith(".pack"))
                    .collect(java.util.stream.Collectors.toSet());
        }
    }

    @Test
    void anExistingCheckoutKeepsItsRemoteUpstreamAndHooksSettings() throws Exception {
        final Path actual = initializedCheckout("placed");
        final Path expected = initializedCheckout("independent");
        final String first = git("rev-parse", "HEAD");
        for (final Path checkout : List.of(actual, expected)) {
            checkoutGit(
                    checkout,
                    "fetch",
                    "-q",
                    "--no-tags",
                    "--",
                    repo.toString(),
                    "+refs/heads/main:refs/remotes/origin/main");
            finishCheckout(checkout, first);
            checkoutGit(checkout, "config", "remote.origin.url", repo.toString());
            checkoutGit(
                    checkout,
                    "config",
                    "remote.origin.fetch",
                    "+refs/heads/*:refs/remotes/origin/*");
            checkoutGit(checkout, "config", "branch.main.remote", "origin");
            checkoutGit(checkout, "config", "branch.main.merge", "refs/heads/main");
            checkoutGit(checkout, "config", "core.hooksPath", "hooks-kept-here");
            checkoutGit(checkout, "tag", "local");
            Files.writeString(checkout.resolve("project.yml"), "dirty\n");
            Files.writeString(checkout.resolve("untracked"), "left behind\n");
        }
        final String configuration = checkoutGit(actual, "config", "--local", "--list");
        final String tip = commit("notes", "a later start\n", "carol");

        file().read(
                        repo.toString(),
                        rows(),
                        (judged, copy) -> {
                            copy.fill(actual);
                            finishCheckout(
                                    actual, java.util.Objects.requireNonNull(judged.revision()));
                        });
        checkoutGit(
                expected,
                "fetch",
                "-q",
                "--no-tags",
                "--",
                repo.toString(),
                "+refs/heads/main:refs/remotes/origin/main");
        finishCheckout(expected, tip);

        assertThat(checkoutState(actual)).isEqualTo(checkoutState(expected));
        assertThat(checkoutGit(actual, "config", "--local", "--list")).isEqualTo(configuration);
        assertThat(checkoutGit(actual, "rev-parse", "@{upstream}")).isEqualTo(tip);
        assertThat(actual.resolve("project.yml")).hasContent(TEXT);
        assertThat(actual.resolve("notes")).hasContent("a later start\n");
        assertThat(actual.resolve("untracked")).doesNotExist();
    }

    @Test
    void aCommitBetweenJudgingAndPlacingStaysOutsideTheCheckout() throws Exception {
        final String tip = git("rev-parse", "HEAD");
        final Path checkout = initializedCheckout("placed");
        final List<String> arrived = new ArrayList<>();

        final ProjectFile.Read read =
                file().read(
                                repo.toString(),
                                rows(),
                                (judged, copy) -> {
                                    arrived.add(
                                            commit("notes", "arrived after judging\n", "carol"));
                                    copy.fill(checkout);
                                    finishCheckout(
                                            checkout,
                                            java.util.Objects.requireNonNull(judged.revision()));
                                });

        assertThat(read.revision()).isEqualTo(tip);
        assertThat(checkoutGit(checkout, "rev-parse", "HEAD")).isEqualTo(tip);
        assertThat(checkoutGit(checkout, "rev-parse", "refs/remotes/origin/main")).isEqualTo(tip);
        assertThat(checkout.resolve("notes")).doesNotExist();
        final Path independent = initializedCheckout("independent");
        checkoutGit(
                independent,
                "fetch",
                "-q",
                "--no-tags",
                "--",
                repo.toString(),
                "+refs/heads/main:refs/remotes/origin/main");
        finishCheckout(independent, tip);
        assertThat(checkoutGit(independent, "rev-parse", "HEAD")).isEqualTo(tip);
        assertThat(checkoutGit(independent, "rev-parse", "refs/remotes/origin/main"))
                .isEqualTo(arrived.getFirst());
    }

    @Test
    void aRefusedFileNeverPlacesAndAPlacementFailureRemovesTheScratchCopy() throws Exception {
        final Path checkout = dir.resolve("never-placed");
        final ProjectFile.Read refused =
                file().read(
                                repo.toString(),
                                List.of(row("carol", "admin")),
                                (judged, copy) -> {
                                    throw new AssertionError("a refused file must not place");
                                });
        assertThat(refused.state()).isEqualTo(ProjectFile.REFUSED);
        assertThat(checkout).doesNotExist();
        final Path partial = initializedCheckout("partial");
        final List<Path> scratch = new ArrayList<>();
        final ProjectFile failing =
                new ProjectFile(
                        new OpeningRunner(
                                runner,
                                command -> {
                                    if (command.arguments().contains("fetch")
                                            && command.arguments().contains(repo.toString())) {
                                        scratch.add(
                                                java.util.Objects.requireNonNull(
                                                        command.workingDirectory()));
                                    }
                                    return runner.run(command);
                                }),
                        FetchAccess.NONE,
                        CommitSigning.agent(""),
                        dir.resolve("failing-memory"));

        assertThatThrownBy(
                        () ->
                                failing.read(
                                        repo.toString(),
                                        rows(),
                                        (judged, copy) -> {
                                            copy.fill(partial);
                                            throw new IOException("placement failed");
                                        }))
                .isInstanceOf(IOException.class)
                .hasMessage("placement failed");

        assertThat(scratch).isNotEmpty().allSatisfy(path -> assertThat(path).doesNotExist());
        // A failed checkout retains its initialized repository, as a separate fetch does.
        assertThat(partial.resolve(".git")).isDirectory();
        assertThat(checkoutGit(partial, "rev-parse", "refs/remotes/origin/main"))
                .isEqualTo(git("rev-parse", "HEAD"));
        checkoutGit(partial, "fsck", "--full");
        final Path independent = initializedCheckout("independent-failure");
        checkoutGit(
                independent,
                "fetch",
                "-q",
                "--no-tags",
                "--",
                repo.toString(),
                "+refs/heads/main:refs/remotes/origin/main");
        assertThat(checkoutState(partial)).isEqualTo(checkoutState(independent));
    }

    @Test
    void aLocalCommandFailureIsNotReportedAsAnUnreachableUpstream() throws Exception {
        final Command command = Command.of("git", "checkout");
        final CommandException failed =
                new CommandException(command, new IOException("local failure"));

        assertThatThrownBy(
                        () ->
                                file().read(
                                                repo.toString(),
                                                rows(),
                                                (judged, copy) -> {
                                                    throw failed;
                                                }))
                .isInstanceOf(IOException.class)
                .hasCause(failed);
    }

    private Path initializedCheckout(final String name) throws IOException {
        final Path checkout = Files.createDirectory(dir.resolve(name));
        final Path template = Files.createDirectory(dir.resolve(name + "-template"));
        checkoutGit(checkout, "init", "-q", "--template=" + template, ".");
        Files.createDirectories(checkout.resolve(".git/info"));
        Files.writeString(
                checkout.resolve(".git/info/attributes"),
                "* -text -ident -working-tree-encoding -filter\n");
        return checkout;
    }

    private void finishCheckout(final Path checkout, final String revision) {
        checkoutGit(checkout, "checkout", "-q", "-f", "-B", "main", revision);
        checkoutGit(checkout, "clean", "-qfdx");
    }

    private String checkoutGit(final Path checkout, final String... arguments) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "git",
                                "--no-replace-objects",
                                "-c",
                                "core.hooksPath=/dev/null",
                                "-c",
                                "core.fsmonitor=false"));
        all.addAll(List.of(arguments));
        return runner.runOrFail(
                        Command.of(all)
                                .in(checkout)
                                .withChosenEnvironment(
                                        TreeRepository.environment(
                                                org.fuin.porelo.wire.HostSystem.current(),
                                                System::getenv,
                                                dir)))
                .trimmedOutput();
    }

    private List<String> checkoutState(final Path checkout) throws IOException {
        return List.of(
                checkoutGit(checkout, "show-ref"),
                checkoutGit(checkout, "symbolic-ref", "HEAD"),
                checkoutGit(checkout, "config", "--local", "--list"),
                checkoutGit(checkout, "ls-files", "--stage"),
                checkoutGit(checkout, "status", "--porcelain"),
                Files.readString(checkout.resolve(".git/info/attributes")));
    }

    @Test
    void anAdminsFileIsReadAtTheRepositorysTip() throws Exception {
        final ProjectFile.Read read = read();

        assertThat(read.state()).as(String.valueOf(read.why())).isEqualTo(ProjectFile.READ);
        assertThat(read.revision()).isEqualTo(git("rev-parse", "HEAD"));
        assertThat(read.project().repositories()).extracting("name").containsExactly("first");
    }

    @Test
    void aCheckedProjectMeasuresItsFetchCheckReadAndFloorWaitWithoutLoggingItsData() {
        final List<String> logged = new ArrayList<>();
        try (var journal =
                org.fuin.porelo.core.process.StepLog.install(
                        org.fuin.porelo.core.process.StepLog.of("porelo", logged::add))) {
            org.fuin.porelo.core.process.ReadTimings.command(
                    () -> {
                        try {
                            assertThat(read().state()).isEqualTo(ProjectFile.READ);
                            return 0;
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                    });
        }

        assertThat(logged)
                .singleElement()
                .asString()
                .contains("results=checked", "outcome=success exit=0")
                .doesNotContain(repo.toString(), "alice", "git@", key("alice"));
        for (final String phase : List.of("wait", "fetch", "check", "read")) {
            final var field =
                    java.util.regex.Pattern.compile("\\b" + phase + "_ns=(\\d+)")
                            .matcher(logged.getFirst());
            assertThat(field.find()).as(phase).isTrue();
            assertThat(Long.parseLong(field.group(1))).as(phase).isPositive();
        }
    }

    @Test
    void anotherFileByADeveloperLeavesTheAdminsProjectFileRead() throws Exception {
        final String tip = commit("notes.txt", "by a developer", "carol");

        final ProjectFile.Read read = read();

        assertThat(read.state()).isEqualTo(ProjectFile.READ);
        assertThat(read.revision()).isEqualTo(tip);
    }

    @Test
    void aFileADeveloperSignedIsRefused() throws Exception {
        commit("project.yml", TEXT.replace("first", "theirs"), "carol");

        final ProjectFile.Read read = read();

        assertThat(read.state()).isEqualTo(ProjectFile.REFUSED);
        assertThat(read.project()).as("nothing of it is read").isNull();
        assertThat(read.revision()).isNull();
        assertThat(read.why()).contains(PersonCard.fingerprint(key("carol")));
    }

    @Test
    void aFileAStrangerSignedIsRefused() throws Exception {
        commit("project.yml", TEXT.replace("first", "theirs"), "mallory");

        assertThat(read().state()).isEqualTo(ProjectFile.REFUSED);
    }

    @Test
    void aFileAnUnsignedCommitChangedIsRefused() throws Exception {
        Files.writeString(repo.resolve("project.yml"), TEXT.replace("first", "theirs"));
        git("add", "-A");
        git("commit", "-q", "-m", "unsigned");

        assertThat(read().state()).isEqualTo(ProjectFile.REFUSED);
    }

    @Test
    void anOlderSignedFileDoesNotHoldUpWhatARefusedOneChanged() throws Exception {
        commit("project.yml", TEXT.replace("first", "theirs"), "mallory");
        commit("notes.txt", "a later commit", "alice");

        assertThat(read().state())
                .as("signing an unrelated commit on top must not bless the file under it")
                .isEqualTo(ProjectFile.REFUSED);
    }

    @Test
    void aWithdrawnAdminsFileIsRefusedAndOutsideItsDaysToo() throws Exception {
        final List<SigningKey> revoked =
                List.of(
                        new SigningKey(
                                "alice",
                                "admin",
                                key("alice"),
                                LocalDate.of(2000, 1, 1),
                                LocalDate.of(2999, 1, 1),
                                "abc"));
        final List<SigningKey> before =
                List.of(
                        new SigningKey(
                                "alice",
                                "admin",
                                key("alice"),
                                LocalDate.of(2998, 1, 1),
                                LocalDate.of(2999, 1, 1),
                                null));
        final List<SigningKey> after =
                List.of(
                        new SigningKey(
                                "alice",
                                "admin",
                                key("alice"),
                                LocalDate.of(2000, 1, 1),
                                LocalDate.of(2001, 1, 1),
                                null));

        assertThat(file().read(repo.toString(), revoked).state()).isEqualTo(ProjectFile.REFUSED);
        assertThat(file().read(repo.toString(), before).state()).isEqualTo(ProjectFile.REFUSED);
        assertThat(file().read(repo.toString(), after).state()).isEqualTo(ProjectFile.REFUSED);
    }

    @Test
    void aFileRemovedOrNeverThereIsRefusedAndNotAnEmptyProject() throws Exception {
        Files.delete(repo.resolve("project.yml"));
        Files.writeString(repo.resolve("notes.txt"), "x");
        git("add", "-A");
        git("-c", "user.signingkey=" + keyFiles.get("alice"), "commit", "-q", "-S", "-m", "off");

        assertThat(read().state()).isEqualTo(ProjectFile.REFUSED);
    }

    @Test
    void aFileThatDoesNotReadIsRefusedWithoutQuotingIt() throws Exception {
        commit("project.yml", "hunter2: x\nproject: [hunter2\n", "alice");

        final ProjectFile.Read read = read();

        assertThat(read.state()).isEqualTo(ProjectFile.REFUSED);
        assertThat(read.why()).doesNotContain("hunter2").contains("at line 3");
    }

    @Test
    void aSignedFileThatDoesNotReadNamesTheKeyAPersonChanges() throws Exception {
        commit("project.yml", TEXT.replace("online\"", "online\"\n  review: \"maybe\""), "alice");

        final ProjectFile.Read read = read();

        assertThat(read.state()).isEqualTo(ProjectFile.REFUSED);
        assertThat(read.why()).contains("does not read").contains("project.review");
    }

    @Test
    void aRepositoryThatCannotBeReachedCannotSayAndIsNeverEmpty() throws Exception {
        final ProjectFile.Read read = file().read(dir.resolve("gone").toString(), rows());

        assertThat(read.state()).isEqualTo(ProjectFile.CANNOT_SAY);
        assertThat(read.project()).isNull();
    }

    private ProjectFile throughAgent(final Path socket) {
        return new ProjectFile(
                runner,
                FetchAccess.NONE,
                CommitSigning.agent(socket.toString()),
                dir.resolve("memory"));
    }

    @Test
    void aChangeIsSignedThroughTheAgentThatServesTheKey() throws Exception {
        final Path bare = empty();
        final Path socket = dir.resolve("agent.sock");
        try (org.fuin.porelo.vault.SshAgentServer agent =
                new org.fuin.porelo.vault.SshAgentServer(socket, List.of(keys.get("alice")))) {
            Thread.ofVirtual().start(agent);

            throughAgent(socket).found(change("alice", "one"), bare.toString(), TEXT);
        }

        final ProjectFile.Read read = file().read(bare.toString(), rows());
        assertThat(read.state())
                .as("a reader verifies what the agent signed")
                .isEqualTo(ProjectFile.READ);
        assertThat(read.project().repositories()).extracting("name").contains("first");
    }

    @Test
    void anAgentThatDoesNotServeTheKeyIsNoKeyAndNothingIsPushed() throws Exception {
        final Path bare = empty();
        final Path socket = dir.resolve("agent.sock");
        try (org.fuin.porelo.vault.SshAgentServer agent =
                new org.fuin.porelo.vault.SshAgentServer(socket, List.of(keys.get("carol")))) {
            Thread.ofVirtual().start(agent);

            refusedAs(
                    Refused.NO_KEY,
                    () ->
                            throughAgent(socket)
                                    .found(change("alice", "one"), bare.toString(), TEXT));
        }

        assertThat(
                        runner.run(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                bare.toString(),
                                                "rev-parse",
                                                "--verify",
                                                "-q",
                                                "HEAD"))
                                .successful())
                .as("nothing was pushed")
                .isFalse();
    }

    @Test
    void noAgentAtAllIsNoKey() {
        final Path bare = empty();
        refusedAs(
                Refused.NO_KEY,
                () ->
                        throughAgent(dir.resolve("no-agent.sock"))
                                .found(change("alice", "one"), bare.toString(), TEXT));
    }

    private Path empty() {
        final Path bare = dir.resolve("empty.git");
        runner.runOrFail(Command.of("git", "init", "-q", "--bare", "-b", "main", bare.toString()));
        return bare;
    }

    @Test
    void anEmptyRepositoryIsFoundedWithASignedFileAReaderBelieves() throws Exception {
        final Path bare = empty();

        final Written first = file().found(change("alice", "one"), bare.toString(), TEXT);

        assertThat(first.again()).isFalse();
        final ProjectFile.Read read = file().read(bare.toString(), rows());
        assertThat(read.state()).as(String.valueOf(read.why())).isEqualTo(ProjectFile.READ);
        assertThat(read.revision()).isEqualTo(first.revision());
    }

    @Test
    void foundingAskedAgainUnderItsIdAnswersWhatItMadeAndAnotherIdIsExists() throws Exception {
        final Path bare = empty();
        final Written first = file().found(change("alice", "one"), bare.toString(), TEXT);

        final Written again = file().found(change("alice", "one"), bare.toString(), TEXT);

        assertThat(again.revision()).as("the first answer").isEqualTo(first.revision());
        assertThat(again.again()).isTrue();
        refusedAs(
                Refused.EXISTS, () -> file().found(change("alice", "two"), bare.toString(), TEXT));
        refusedAs(
                Refused.EXISTS, () -> file().found(change("carol", "one"), bare.toString(), TEXT));
    }

    @Test
    void foundingWhatIsNotThereIsNoRepository() {
        refusedAs(
                Refused.NO_REPOSITORY,
                () -> file().found(change("alice", "one"), dir.resolve("none").toString(), TEXT));
    }

    private List<SigningKey> aliceGone() {
        return List.of(row("carol", "admin"));
    }

    private Change changeOn(final String holder, final String id, final String base) {
        return new Change(new Acting(holder, key(holder)), base, id);
    }

    private Written signed(final String holder, final String id) throws IOException {
        return file().sign(
                        changeOn(holder, id, git("rev-parse", "HEAD")),
                        repo.toString(),
                        aliceGone(),
                        "demo");
    }

    @Test
    void anAdminSinceRemovedLeavesARefusedFileACurrentAdminSignsAnew() throws Exception {
        assertThat(file().read(repo.toString(), aliceGone()).state())
                .isEqualTo(ProjectFile.REFUSED);

        final Written written = signed("carol", "again");

        assertThat(written.again()).isFalse();
        assertThat(written.revision()).isEqualTo(git("rev-parse", "HEAD"));
        final ProjectFile.Read read = file().read(repo.toString(), aliceGone());
        assertThat(read.state()).as(String.valueOf(read.why())).isEqualTo(ProjectFile.READ);
        assertThat(read.signer()).isEqualTo(key("carol"));
        assertThat(Files.readString(repo.resolve("project.yml")))
                .as("what the file said stays, every byte")
                .isEqualTo(TEXT);
        assertThat(git("diff-tree", "--no-commit-id", "--name-only", "-r", "HEAD~1", "HEAD"))
                .as("an empty commit")
                .isEmpty();
        assertThat(git("log", "-1", "--format=%(trailers:key=Porelo-Signs-Anew,valueonly)"))
                .isEqualTo("project.yml");
    }

    @Test
    void aSigningAnewByOneWhoIsNoAdminIsRefusedLikeTheirChange() throws Exception {
        emptyCommit("carol", SIGNS_ANEW);

        final ProjectFile.Read read = read();

        assertThat(read.state()).isEqualTo(ProjectFile.REFUSED);
        assertThat(read.why()).contains(PersonCard.fingerprint(key("carol")));
    }

    @Test
    void anUnsignedSigningAnewIsRefused() throws Exception {
        emptyCommit(null, SIGNS_ANEW);

        assertThat(read().state()).isEqualTo(ProjectFile.REFUSED);
    }

    @Test
    void aSigningAnewNamedTwiceIsJudgedAsOnce() throws Exception {
        emptyCommit(
                null,
                "a change\n\nPorelo-Signs-Anew: project.yml\nPorelo-Signs-Anew: project.yml\n");

        assertThat(read().state()).isEqualTo(ProjectFile.REFUSED);
    }

    @Test
    void onlyAValueThatIsTheWholePathSignsItAnew() throws Exception {
        commit("project.yml", TEXT + "# mallory's\n", "mallory");
        emptyCommit("alice", "a change\n\nPorelo-Signs-Anew: README.md,project.yml\n");
        emptyCommit("alice", "a change\n\nPorelo-Signs-Anew: project.\nPorelo-Signs-Anew: yml\n");

        assertThat(read().state()).isEqualTo(ProjectFile.REFUSED);
    }

    @Test
    void anEmptyCommitThatNamesNoSigningAnewLeavesTheFileRead() throws Exception {
        emptyCommit("mallory", "a change\n\nPorelo-Signs-Anew: README.md\n");
        emptyCommit(null, "nothing at all");

        assertThat(read().state()).isEqualTo(ProjectFile.READ);
    }

    @Test
    void aSigningAskedAgainUnderItsIdAnswersWhatItMade() throws Exception {
        final Written first = signed("carol", "again");

        final Written again =
                file().sign(
                                changeOn("carol", "again", "0".repeat(40)),
                                repo.toString(),
                                aliceGone(),
                                "demo");

        assertThat(again.revision()).as("the first answer").isEqualTo(first.revision());
        assertThat(again.again()).isTrue();
        assertThat(git("rev-parse", "HEAD")).isEqualTo(first.revision());
    }

    @Test
    void aPersonWhoIsNoAdminNowSignsNothing() throws Exception {
        final String tip = git("rev-parse", "HEAD");

        refusedAs(Refused.NOT_ALLOWED, () -> signed("mallory", "again"));
        refusedAs(Refused.NOT_ALLOWED, () -> signed("alice", "again"));

        assertThat(git("rev-parse", "HEAD")).isEqualTo(tip);
    }

    @Test
    void aSigningOfWhatIsNoLongerThereIsRefused() throws Exception {
        final String read = git("rev-parse", "HEAD");
        commit("project.yml", TEXT + "# changed since it was read\n", "mallory");
        final String tip = git("rev-parse", "HEAD");

        refusedAs(
                Refused.MOVED_ON,
                () ->
                        file().sign(
                                        changeOn("carol", "again", read),
                                        repo.toString(),
                                        aliceGone(),
                                        "demo"));

        assertThat(git("rev-parse", "HEAD")).isEqualTo(tip);
    }

    @Test
    void aFileThatReadsHereIsSignedForTheMachineThatRefusesItAsOlder() throws Exception {
        final ProjectFile host = file(dir.resolve("host-memory"));
        aChangeDated(TEXT.replace("first", "older"), "2020-01-01T00:00:00Z");
        final String older = git("rev-parse", "HEAD");
        aChangeDated(TEXT.replace("first", "newer"), "2021-01-01T00:00:00Z");
        assertThat(host.read(repo.toString(), rows()).state()).isEqualTo(ProjectFile.READ);
        servedOlderByAMerge(older, "mallory");
        assertThat(host.read(repo.toString(), rows()).state()).isEqualTo(ProjectFile.REFUSED);
        final String tip = git("rev-parse", "HEAD");
        assertThat(read().state())
                .as("this machine never accepted the newer one")
                .isEqualTo(ProjectFile.READ);

        final Written written =
                file().sign(changeOn("alice", "again", tip), repo.toString(), rows(), "demo");

        assertThat(written.again()).isFalse();
        assertThat(written.revision()).isNotEqualTo(tip);
        assertThat(host.read(repo.toString(), rows()).state()).isEqualTo(ProjectFile.READ);
    }

    @Test
    void aSigningGetsThisMachineOutOfAFileRefusedAsOlder() throws Exception {
        final String older = git("rev-parse", "HEAD");
        aLaterChange("2090-01-01T00:00:00Z");
        read();
        servedOlderByAMerge(older, "mallory");
        assertThat(read().state()).isEqualTo(ProjectFile.REFUSED);

        file().sign(
                        changeOn("alice", "again", git("rev-parse", "HEAD")),
                        repo.toString(),
                        rows(),
                        "demo");

        assertThat(read().state()).isEqualTo(ProjectFile.READ);
    }

    @Test
    void aFileAnAdminSignedThatNamesAnotherProjectIsNotAnsweredAsDone() throws Exception {
        commit("project.yml", TEXT.replace("\"demo\"", "\"other\""), "alice");
        final String tip = git("rev-parse", "HEAD");

        refusedAs(
                Refused.REFUSED_STATE,
                () ->
                        file().sign(
                                        changeOn("alice", "again", tip),
                                        repo.toString(),
                                        rows(),
                                        "demo"));
    }

    private void aSymlinkInsteadOfTheFile() throws IOException {
        Files.delete(repo.resolve("project.yml"));
        Files.createSymbolicLink(repo.resolve("project.yml"), Path.of("elsewhere"));
        git("add", "-A");
        git(
                "-c",
                "user.signingkey=" + keyFiles.get("mallory"),
                "commit",
                "-q",
                "-S",
                "-m",
                "a link");
    }

    @Test
    void aLookAtALinkInPlaceOfTheFileSaysSoAndASignatureIsRefused() throws Exception {
        aSymlinkInsteadOfTheFile();

        final ProjectFile.Look look = file().look(repo.toString(), rows(), "demo");

        assertThat(look.read().state()).isEqualTo(ProjectFile.REFUSED);
        assertThat(look.text()).isNull();
        assertThat(look.comparison()).as("nothing to compare, and never 'unchanged'").isNull();
        assertThat(look.blocked()).contains("does not read").contains("a symbolic link");
        refusedAs(
                Refused.REFUSED_STATE,
                () ->
                        file().sign(
                                        changeOn("alice", "again", git("rev-parse", "HEAD")),
                                        repo.toString(),
                                        rows(),
                                        "demo"));
    }

    @Test
    void aFileAtTheLimitIsSignedAnewWithNoByteAdded() throws Exception {
        final String padding = "# " + "x".repeat(1024 * 1024 - TEXT.length() - 3) + "\n";
        commit("project.yml", TEXT + padding, "mallory");
        final String tip = git("rev-parse", "HEAD");
        assertThat(Files.size(repo.resolve("project.yml"))).isEqualTo(1024 * 1024);

        assertThat(file().look(repo.toString(), rows(), "demo").blocked()).isNull();
        file().sign(changeOn("alice", "again", tip), repo.toString(), rows(), "demo");

        assertThat(Files.size(repo.resolve("project.yml"))).isEqualTo(1024 * 1024);
        assertThat(read().state()).isEqualTo(ProjectFile.READ);
    }

    @Test
    void aRefusalNamesTheVerbOnlyWhereASignatureWouldDo() throws Exception {
        commit("project.yml", TEXT + "# mallory's\n", "mallory");
        final ProjectFile.Look signable = file().look(repo.toString(), rows(), "demo");
        assertThat(signable.read().why()).contains("porelo project sign");
        assertThat(signable.blocked()).isNull();

        commit("project.yml", "not: [a project", "mallory");
        final ProjectFile.Look broken = file().look(repo.toString(), rows(), "demo");
        assertThat(broken.read().why()).doesNotContain("porelo project sign").contains("mends");
        assertThat(broken.blocked()).contains("does not read");
        assertThat(broken.text()).isEqualTo("not: [a project");

        commit("project.yml", TEXT.replace("\"demo\"", "\"other\""), "mallory");
        final ProjectFile.Look named = file().look(repo.toString(), rows(), "demo");
        assertThat(named.blocked()).contains("another project");
        assertThat(named.read().why())
                .as("a read does not know the name, so it promises no signature")
                .contains("shows an admin whether");
    }

    @Test
    void anUnsignedChangeTheAdminHasReadReadsOnceSigned() throws Exception {
        Files.writeString(repo.resolve("project.yml"), TEXT + "# nobody signed this\n");
        git("add", "-A");
        git("commit", "-q", "-m", "unsigned");
        assertThat(file().read(repo.toString(), rows()).state()).isEqualTo(ProjectFile.REFUSED);

        file().sign(
                        changeOn("alice", "again", git("rev-parse", "HEAD")),
                        repo.toString(),
                        rows(),
                        "demo");

        assertThat(file().read(repo.toString(), rows()).state()).isEqualTo(ProjectFile.READ);
    }

    @Test
    void aSignatureDoesNotMakeAFileReadThatCannotBeRead() throws Exception {
        commit("project.yml", "not: [a project", "alice");
        final String broken = git("rev-parse", "HEAD");
        refusedAs(Refused.REFUSED_STATE, () -> signed("carol", "again"));
        assertThat(git("rev-parse", "HEAD")).isEqualTo(broken);

        commit("project.yml", TEXT.replace("\"demo\"", "\"other\""), "alice");
        refusedAs(Refused.REFUSED_STATE, () -> signed("carol", "again"));

        Files.delete(repo.resolve("project.yml"));
        git("add", "-A");
        git("commit", "-q", "-m", "removed");
        refusedAs(Refused.REFUSED_STATE, () -> signed("carol", "again"));
    }

    @Test
    void aSignatureDoesNotBringBackASnippetFileThatIsGone() throws Exception {
        commit(
                "project.yml",
                TEXT.replace(
                        "from: \"ubuntu:24.04\"",
                        "from: \"ubuntu:24.04\"\n  run_file: \"gone.txt\""),
                "alice");
        final String tip = git("rev-parse", "HEAD");

        refusedAs(Refused.REFUSED_STATE, () -> signed("carol", "again"));

        assertThat(git("rev-parse", "HEAD")).isEqualTo(tip);
    }

    // Harm: on Windows a run file in a folder is reported absent, and the project cannot start.
    @Test
    void aRunFileInAFolderIsRead() throws Exception {
        final Path folder = Files.createDirectories(repo.resolve("scripts/build"));
        Files.writeString(folder.resolve("setup.txt"), "RUN true\n");
        commit(
                "project.yml",
                TEXT.replace(
                        "from: \"ubuntu:24.04\"",
                        "from: \"ubuntu:24.04\"\n  run_file: \"scripts/./build/setup.txt\""),
                "alice");

        final ProjectFile.Read read = read();
        assertThat(read.state()).as(String.valueOf(read.why())).isEqualTo(ProjectFile.READ);
    }

    @Test
    void aLookNamesTheSignerAndTheFileAndChangesNothing() throws Exception {
        final String tip = git("rev-parse", "HEAD");

        final ProjectFile.Look look = file().look(repo.toString(), aliceGone(), "demo");

        assertThat(look.read().state()).isEqualTo(ProjectFile.REFUSED);
        assertThat(look.read().signer()).isEqualTo(key("alice"));
        assertThat(look.read().why()).contains("no key of an admin");
        assertThat(look.revision()).isEqualTo(tip);
        assertThat(look.text()).isEqualTo(TEXT);
        assertThat(git("rev-parse", "HEAD")).isEqualTo(tip);
    }

    /** A commit by nobody: what anyone with write access can push. */
    private String unsigned(final String path, final String text) throws IOException {
        Files.writeString(repo.resolve(path), text);
        git("add", "-A");
        git("commit", "-q", "-m", "unsigned");
        return git("rev-parse", "HEAD");
    }

    private ProjectFiles.Comparison comparison(final List<SigningKey> keys) throws IOException {
        return java.util.Objects.requireNonNull(
                file().look(repo.toString(), keys, "demo").comparison());
    }

    /** The changed lines with their mark, and git's notes, without the unchanged ones. */
    private static List<String> changes(final ProjectFiles.Comparison comparison) {
        assertThat(comparison).isInstanceOf(ProjectFiles.Comparison.Changed.class);
        return ((ProjectFiles.Comparison.Changed) comparison)
                .blocks().stream()
                        .flatMap(block -> block.lines().stream())
                        .filter(line -> line.kind() != ProjectFiles.Kind.KEPT)
                        .map(
                                line ->
                                        switch (line.kind()) {
                                                    case REMOVED -> "-";
                                                    case ADDED -> "+";
                                                    default -> "";
                                                }
                                                + line.text())
                        .toList();
    }

    private static String comparedWith(final ProjectFiles.Comparison comparison) {
        assertThat(comparison).isInstanceOf(ProjectFiles.Comparison.Changed.class);
        return ((ProjectFiles.Comparison.Changed) comparison).revision();
    }

    // Harm: an admin signs a change of the first unsigned commit having been shown the second's.
    @Test
    void aLookShowsEveryChangeSinceTheLastSignedVersion() throws Exception {
        final String signed = git("rev-parse", "HEAD");
        final String first = TEXT.replace("security_class: \"online\"", "security_class: \"open\"");
        unsigned("project.yml", first);
        unsigned("other.txt", "another file\n");
        unsigned("project.yml", first + "  second:\n");

        final ProjectFiles.Comparison comparison = comparison(rows());

        assertThat(comparedWith(comparison)).as("the last signed version").isEqualTo(signed);
        assertThat(changes(comparison))
                .containsExactly(
                        "-  security_class: \"online\"",
                        "+  security_class: \"open\"",
                        "+  second:");
        final List<ProjectFiles.Block> blocks =
                ((ProjectFiles.Comparison.Changed) comparison).blocks();
        assertThat(blocks).extracting(ProjectFiles.Block::line).containsExactly(1, 10);
        assertThat(blocks.getFirst().lines().getFirst())
                .as("three unchanged lines stand around a change")
                .isEqualTo(new ProjectFiles.Line(ProjectFiles.Kind.KEPT, "project:"));
    }

    // Harm: what a person who lost the right put in counts as read and is never shown.
    @Test
    void aVersionSignedByAWithdrawnKeyOrAnOutsiderIsNotTheOneComparedWith() throws Exception {
        final String signed = git("rev-parse", "HEAD");
        commit("project.yml", TEXT + "# withdrawn\n", "gone");
        commit("project.yml", TEXT + "# withdrawn\n# developer\n", "carol");
        commit("project.yml", TEXT + "# withdrawn\n# developer\n# outsider\n", "mallory");
        final List<SigningKey> keys =
                List.of(
                        row("alice", "admin"),
                        row("carol", "developer"),
                        new SigningKey(
                                "gone",
                                "admin",
                                key("gone"),
                                LocalDate.of(2000, 1, 1),
                                LocalDate.of(2999, 1, 1),
                                "2026-01-01"));

        final ProjectFiles.Comparison comparison = comparison(keys);

        assertThat(comparedWith(comparison)).isEqualTo(signed);
        assertThat(changes(comparison))
                .containsExactly("+# withdrawn", "+# developer", "+# outsider");
    }

    // Harm: an admin reads again what one of them took on already, and overlooks what is new.
    @Test
    void aSignatureAnewIsTheVersionComparedWith() throws Exception {
        unsigned("project.yml", TEXT + "# taken on\n");
        final String anew = emptyCommit("alice", SIGNS_ANEW);
        emptyCommit("mallory", SIGNS_ANEW);
        unsigned("project.yml", TEXT + "# taken on\n# new\n");

        final ProjectFiles.Comparison comparison = comparison(rows());

        assertThat(comparedWith(comparison)).isEqualTo(anew);
        assertThat(changes(comparison)).containsExactly("+# new");
    }

    // Harm: a change is called none, or a file nobody changed is read as changed.
    @Test
    void aTextThatIsTheSignedOneAgainIsUnchanged() throws Exception {
        final String signed = git("rev-parse", "HEAD");
        assertThat(comparison(rows())).isEqualTo(new ProjectFiles.Comparison.Unchanged(signed));

        unsigned("project.yml", TEXT + "# came\n");
        unsigned("project.yml", TEXT);

        assertThat(comparison(rows())).isEqualTo(new ProjectFiles.Comparison.Unchanged(signed));
    }

    // Harm: a file nobody allowed ever signed is offered as if only a part of it were new.
    @Test
    void aFileNobodyWhoMaySignSignedHasNoVersionToCompareWith() throws Exception {
        unsigned("project.yml", TEXT + "# more\n");

        assertThat(comparison(aliceGone())).isEqualTo(new ProjectFiles.Comparison.NotFound());
    }

    // Harm: git's "Binary files differ" stands in for a line that grants something.
    @Test
    void noByteAndNoAttributeOfTheRepositoryHidesAChangedLine() throws Exception {
        unsigned(".gitattributes", "* -diff\n* binary\n");
        unsigned("project.yml", TEXT + "# a\u0000b\n# granted\n");

        assertThat(changes(comparison(rows()))).containsExactly("+# a\u0000b", "+# granted");
    }

    // Harm: an answer of git that names no change is read as "nothing changed".
    @Test
    void twoTextsGitNamesNoDifferenceOfAreUnreadableAndNotUnchanged() throws Exception {
        final String signed = git("rev-parse", "HEAD");
        unsigned("project.yml", TEXT + "# more\n");
        for (final String said :
                List.of("", "Binary files a/x and b/x differ\n", "@@ -1 +1 @@\n")) {
            final ProjectFile silent =
                    new ProjectFile(
                            new OpeningRunner(
                                    runner,
                                    command ->
                                            command.arguments().contains("diff")
                                                    ? new CommandResult(command, 0, said, "")
                                                    : runner.run(command)),
                            FetchAccess.NONE,
                            CommitSigning.agent(""),
                            dir.resolve("memory"));

            final ProjectFile.Look look = silent.look(repo.toString(), rows(), "demo");

            assertThat(look.comparison())
                    .as("git said: %s", said)
                    .isInstanceOfSatisfying(
                            ProjectFiles.Comparison.Unreadable.class,
                            unreadable -> assertThat(unreadable.revision()).isEqualTo(signed));
            assertThat(look.text()).as("the whole file is there to show").endsWith("# more\n");
        }
    }

    // Harm: a git that fails in the search ends the look, or reads as "never signed".
    @Test
    void aHistoryThatCannotBeReadLeavesTheWholeFile() throws Exception {
        final String signed = git("rev-parse", "HEAD");
        unsigned("project.yml", TEXT + "# more\n");

        final ProjectFile.Look search = lookWithout("--diff-merges=first-parent");
        assertThat(search.comparison())
                .isInstanceOfSatisfying(
                        ProjectFiles.Comparison.Unreadable.class,
                        unreadable -> assertThat(unreadable.revision()).isNull());
        assertThat(search.text()).endsWith("# more\n");

        final ProjectFile.Look comparing = lookWithout("diff");
        assertThat(comparing.comparison())
                .isInstanceOfSatisfying(
                        ProjectFiles.Comparison.Unreadable.class,
                        unreadable -> assertThat(unreadable.revision()).isEqualTo(signed));
        assertThat(comparing.text()).endsWith("# more\n");
    }

    /** A look for which git times out on every command with this argument. */
    private ProjectFile.Look lookWithout(final String argument) throws IOException {
        final List<String> failed = new ArrayList<>();
        final java.util.function.Consumer<Command> failing =
                command -> {
                    if (command.arguments().contains(argument)) {
                        failed.add(argument);
                        throw CommandException.timedOut(
                                command, java.time.Duration.ofSeconds(1), "");
                    }
                };
        final ProjectFile.Look look =
                new ProjectFile(
                                new OpeningRunner(
                                        runner,
                                        command -> {
                                            failing.accept(command);
                                            return runner.run(command);
                                        },
                                        failing),
                                FetchAccess.NONE,
                                CommitSigning.agent(""),
                                dir.resolve("memory"))
                        .look(repo.toString(), rows(), "demo");
        assertThat(failed).as("git was asked with %s", argument).isNotEmpty();
        return look;
    }

    // Harm: the last signed decision was to take the file out, and the same text put back by
    // anyone is called unchanged.
    @Test
    void aFilePutBackAfterASignedRemovalHasNoVersionToCompareWith() throws Exception {
        Files.delete(repo.resolve("project.yml"));
        git("add", "-A");
        emptyCommit("alice", "take it out");
        unsigned("project.yml", TEXT);

        assertThat(comparison(rows())).isEqualTo(new ProjectFiles.Comparison.NotFound());
    }

    // Harm: git's answer arrives in part, and what is missing is signed unseen.
    @Test
    void anAnswerOfGitThatDoesNotMakeTheLaterTextIsUnreadable() throws Exception {
        final String signed = git("rev-parse", "HEAD");
        unsigned("project.yml", "# first\n" + TEXT + "# a\n# last");
        final Map<String, java.util.function.UnaryOperator<String>> broken =
                Map.of(
                        "a block is missing",
                        said -> said.substring(0, said.lastIndexOf("\n@@ ") + 1),
                        "a block stands elsewhere",
                        said ->
                                said.replaceFirst(
                                        "(?s)(.*\n@@ -)[0-9]+(,[0-9]+ \\+)[0-9]+", "$15$25"),
                        "an added line is another",
                        said -> said.replace("+# a\n", "+# b\n"),
                        "an unchanged line is another",
                        said -> said.replace("\n project:\n", "\n projects:\n"),
                        "the missing last line end is not named",
                        said -> said.replace("\\ No newline at end of file\n", ""));
        final List<String> believed = new ArrayList<>();
        for (final Map.Entry<String, java.util.function.UnaryOperator<String>> each :
                broken.entrySet()) {
            final ProjectFile partly =
                    new ProjectFile(
                            new OpeningRunner(
                                    runner,
                                    command -> {
                                        final CommandResult result = runner.run(command);
                                        if (!command.arguments().contains("diff")) {
                                            return result;
                                        }
                                        final String said = result.standardOutput();
                                        final String changed = each.getValue().apply(said);
                                        assertThat(changed).as(each.getKey()).isNotEqualTo(said);
                                        return new CommandResult(command, 0, changed, "");
                                    }),
                            FetchAccess.NONE,
                            CommitSigning.agent(""),
                            dir.resolve("memory"));

            if (!(partly.look(repo.toString(), rows(), "demo").comparison()
                            instanceof ProjectFiles.Comparison.Unreadable unreadable)
                    || !signed.equals(unreadable.revision())) {
                believed.add(each.getKey());
            }
        }
        assertThat(believed).as("broken answers taken for whole").isEmpty();
        assertThat(changes(comparison(rows())))
                .as("git's own answer")
                .containsExactly("+# first", "+# a", "+# last", "\\ No newline at end of file");
    }

    // Harm: what came in by a merge stands in no commit of its own on the line and is not shown.
    @Test
    void whatAMergeBroughtInIsShown() throws Exception {
        final String signed = git("rev-parse", "HEAD");
        git("checkout", "-q", "-b", "side");
        unsigned("project.yml", TEXT + "# from the side\n");
        git("checkout", "-q", "main");
        git("merge", "-q", "--no-ff", "-m", "a merge", "side");

        final ProjectFiles.Comparison comparison = comparison(rows());

        assertThat(comparedWith(comparison)).isEqualTo(signed);
        assertThat(changes(comparison)).containsExactly("+# from the side");
    }

    // Harm: a change of white space or line ends, which can change what YAML means, is left out.
    @Test
    void whiteSpaceAndLineEndsAreCompared() throws Exception {
        commit("project.yml", TEXT + "# a\n# b\n# c\n", "alice");
        unsigned("project.yml", TEXT + "# a\r\n#  b\n# c");

        assertThat(changes(comparison(rows())))
                .containsExactly(
                        "-# a",
                        "-# b",
                        "-# c",
                        "+# a\r",
                        "+#  b",
                        "+# c",
                        "\\ No newline at end of file");
    }

    // Harm: a file put where a signed link stood is called unchanged, or the link's target
    // compared.
    @Test
    void aSignedLinkIsNamedAsWhatCannotBeComparedWith() throws Exception {
        Files.delete(repo.resolve("project.yml"));
        Files.createSymbolicLink(repo.resolve("project.yml"), Path.of("elsewhere"));
        git("add", "-A");
        final String link = emptyCommit("alice", "a link");
        Files.delete(repo.resolve("project.yml"));
        unsigned("project.yml", TEXT);

        assertThat(comparison(rows()))
                .isInstanceOfSatisfying(
                        ProjectFiles.Comparison.Unreadable.class,
                        unreadable -> {
                            assertThat(unreadable.revision()).isEqualTo(link);
                            assertThat(unreadable.why()).contains("a symbolic link");
                        });
    }

    @Test
    void aLookAtWhatCannotBeReachedSaysSo() throws Exception {
        final ProjectFile.Look look =
                file().look(dir.resolve("none").toString(), aliceGone(), "demo");

        assertThat(look.read().state()).isEqualTo(ProjectFile.CANNOT_SAY);
        assertThat(look.text()).isNull();
    }

    /**
     * A commit whose first parent is the older state and whose second is the tip: a plain
     * fast-forward anyone with write access can push, showing no change against its first parent.
     */
    private void servedOlderByAMerge(final String older, final String signer) {
        final String tip = git("rev-parse", "HEAD");
        final String tree = git("rev-parse", older + "^{tree}");
        final String merge =
                git(
                        "-c",
                        "user.signingkey=" + keyFiles.get(signer),
                        "commit-tree",
                        "-S",
                        "-p",
                        older,
                        "-p",
                        tip,
                        "-m",
                        "back",
                        tree);
        git("reset", "-q", "--hard", merge);
    }

    private void aLaterChange(final String seconds) throws IOException {
        aChangeDated(TEXT.replace("first", "later"), seconds);
    }

    private void aChangeDated(final String text, final String seconds) throws IOException {
        Files.writeString(repo.resolve("project.yml"), text);
        git("add", "-A");
        runner.runOrFail(
                Command.of(
                                "git",
                                "-c",
                                "user.signingkey=" + keyFiles.get("alice"),
                                "commit",
                                "-q",
                                "-S",
                                "-m",
                                "later")
                        .in(repo)
                        .withEnvironment(
                                Map.of(
                                        "GIT_CONFIG_GLOBAL",
                                        "/dev/null",
                                        "GIT_CONFIG_NOSYSTEM",
                                        "1",
                                        "GIT_COMMITTER_DATE",
                                        seconds)));
    }

    @Test
    void aRepositoryReachedOverSshKeepsTheFloorItsHttpsAddressSet() {
        // A person who switches to the organization's ssh form must not lose the newest
        // revision accepted, or an older file would be taken once.
        assertThat(ProjectFile.oneForm("git@forge.example:acme/foo.git"))
                .isEqualTo(ProjectFile.oneForm("https://forge.example/acme/foo.git"))
                .isEqualTo(ProjectFile.oneForm("ssh://git@forge.example/acme/foo.git"))
                .isEqualTo(ProjectFile.oneForm("ssh://git@forge.example:22/acme/foo.git"));
        assertThat(ProjectFile.oneForm("git@other.example:acme/foo.git"))
                .isNotEqualTo(ProjectFile.oneForm("https://forge.example/acme/foo.git"));
    }

    @Test
    void everySpellingOfOneRepositoryKeepsOneFloor() {
        // A forge answers to these as one repository; a floor kept per spelling is lost by a
        // respelling.
        final String one = ProjectFile.oneForm("https://forge.example/acme/foo.git");
        assertThat(ProjectFile.oneForm("git@FORGE.example:acme/foo.git")).isEqualTo(one);
        assertThat(ProjectFile.oneForm("https://Forge.Example:443/acme/foo/")).isEqualTo(one);
        assertThat(ProjectFile.oneForm("https://forge.example/acme/foo")).isEqualTo(one);
        assertThat(ProjectFile.oneForm("https://forge.example/acme/bar.git")).isNotEqualTo(one);
        assertThat(ProjectFile.oneForm("https://forge.example:8443/acme/foo.git"))
                .as("another port is another server")
                .isNotEqualTo(one);
    }

    @Test
    void aFloorKeptUnderTheAddressAsGivenBeforeStillHolds(@TempDir final Path memory)
            throws IOException {
        // Accepted over ssh before the floor was kept in one form: an upgrade must not drop it.
        final String address = "git@forge.example:acme/foo.git";
        Files.createDirectories(memory);
        Files.writeString(
                memory.resolve(TreeRepository.digest(address)),
                "2090-01-01T00:00:00Z\n",
                java.nio.charset.StandardCharsets.UTF_8);
        Files.writeString(
                memory.resolve(TreeRepository.digest(ProjectFile.oneForm(address))),
                "2080-01-01T00:00:00Z\n",
                java.nio.charset.StandardCharsets.UTF_8);

        assertThat(ProjectFile.accepted(memory, address))
                .isEqualTo(java.time.Instant.parse("2090-01-01T00:00:00Z"));
    }

    @Test
    void aFloorKeptUnderTheFiledAddressHoldsOnceTheRepositoryIsReachedOverSsh(
            @TempDir final Path memory) throws IOException {
        // A machine kept its floor under the https address as filed; the organization now reaches
        // the same repository over ssh, so that floor is read under another spelling.
        Files.createDirectories(memory);
        Files.writeString(
                memory.resolve(TreeRepository.digest("https://forge.example/acme/foo.git")),
                "2090-01-01T00:00:00Z\n",
                java.nio.charset.StandardCharsets.UTF_8);

        assertThat(ProjectFile.accepted(memory, "git@forge.example:acme/foo.git"))
                .isEqualTo(java.time.Instant.parse("2090-01-01T00:00:00Z"));
        assertThat(ProjectFile.accepted(memory, "ssh://git@forge.example:2222/acme/foo.git"))
                .isEqualTo(java.time.Instant.parse("2090-01-01T00:00:00Z"));
    }

    private static void floor(final Path memory, final String key, final String date)
            throws IOException {
        Files.createDirectories(memory);
        Files.writeString(
                memory.resolve(TreeRepository.digest(key)),
                date + "\n",
                java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test
    void everySpellingAForgeTakesFindsTheFloorKeptUnderThePlainHttpsForm(@TempDir final Path memory)
            throws IOException {
        // Whoever can change the filed spelling must not bring back an older signed file by it.
        floor(memory, "https://forge.example/acme/foo", "2090-01-01T00:00:00Z");

        for (final String spelling :
                List.of(
                        "https://forge.example/ACME/Foo.git",
                        "HTTPS://forge.example/acme/foo",
                        "http://forge.example/acme/foo",
                        "https://user@forge.example/acme/foo.git",
                        "ssh://other@forge.example/acme/foo.git",
                        "SSH://git@Forge.Example/Acme/Foo",
                        "git@forge.example:Acme/foo.git")) {
            assertThat(ProjectFile.accepted(memory, spelling))
                    .as(spelling)
                    .isEqualTo(java.time.Instant.parse("2090-01-01T00:00:00Z"));
        }
    }

    @Test
    void everyKeyAnOlderPoreloKeptTheFloorUnderIsFoundFromTheSshAddress(@TempDir final Path memory)
            throws IOException {
        // 0.5.0 kept the floor under the https address as filed; ssh carries its path as filed.
        final Map<String, String> filedAndReached =
                Map.of(
                        "https://forge.example/acme/foo", "git@forge.example:acme/foo.git",
                        "https://forge.example/acme/foo.git/", "git@forge.example:acme/foo.git",
                        "https://forge.example:443/acme/foo.git", "git@forge.example:acme/foo.git",
                        "https://forge.example/acme/foo/", "git@forge.example:acme/foo",
                        "https://forge.example/Acme/Foo.git",
                                "ssh://git@forge.example:2222/Acme/Foo.git");
        int each = 0;
        for (final Map.Entry<String, String> one : filedAndReached.entrySet()) {
            final Path apart = memory.resolve(String.valueOf(each++));
            floor(apart, one.getKey(), "2090-01-01T00:00:00Z");
            assertThat(ProjectFile.accepted(apart, one.getValue()))
                    .as(one.getKey() + " from " + one.getValue())
                    .isEqualTo(java.time.Instant.parse("2090-01-01T00:00:00Z"));
        }
    }

    @Test
    void aFloorKeptUnderTheOneFormBeforePathsWereFoldedStillHolds(@TempDir final Path memory)
            throws IOException {
        // The one form kept a path's case until now.
        floor(memory, "https://forge.example/Acme/Foo", "2090-01-01T00:00:00Z");

        assertThat(ProjectFile.accepted(memory, "https://forge.example/Acme/Foo.git"))
                .isEqualTo(java.time.Instant.parse("2090-01-01T00:00:00Z"));
    }

    @Test
    void twoSshPortsOfOneHostDoNotShareAFloor(@TempDir final Path memory) throws IOException {
        // Two ports are two servers, and may be two repositories under one path.
        final String one = "ssh://git@forge.example:2222/acme/foo.git";
        final String other = "ssh://git@forge.example:2223/acme/foo.git";
        assertThat(ProjectFile.oneForm(one)).isNotEqualTo(ProjectFile.oneForm(other));
        floor(memory, ProjectFile.oneForm(one), "2090-01-01T00:00:00Z");

        assertThat(ProjectFile.accepted(memory, other)).isNull();
        assertThat(ProjectFile.accepted(memory, one))
                .isEqualTo(java.time.Instant.parse("2090-01-01T00:00:00Z"));
    }

    @Test
    void aLookalikeHostIsNotFoldedIntoTheOneItLooksLike() {
        // The Kelvin sign is lower case 'k' to Java's lower-casing, but another name to DNS.
        assertThat(ProjectFile.oneForm("https://\u212Aforge.example/acme/foo"))
                .isNotEqualTo(ProjectFile.oneForm("https://kforge.example/acme/foo"));
    }

    @Test
    void aSigningAnewLowersTheFloorUnderEveryKeyItIsKeptUnder() throws Exception {
        // A later date kept under an older key would hold the floor up past the way out.
        final String ssh = "git@forge.example:acme/demo.git";
        final CommandRunner rewriting =
                new OpeningRunner(
                        runner,
                        command ->
                                runner.run(
                                        command.withEnvironment(
                                                Map.of(
                                                        "GIT_CONFIG_COUNT",
                                                        "1",
                                                        "GIT_CONFIG_KEY_0",
                                                        "url." + repo + ".insteadOf",
                                                        "GIT_CONFIG_VALUE_0",
                                                        ssh))));
        final Map<String, Path> files = new HashMap<>();
        keys.keySet().forEach(each -> files.put(key(each), keyFiles.get(each)));
        final Path memory = dir.resolve("memory");
        final ProjectFile overSsh =
                new ProjectFile(
                        rewriting, FetchAccess.NONE, new CommitSigning(Map.of(), files), memory);
        floor(memory, "https://forge.example/acme/demo.git/", "2090-01-01T00:00:00Z");
        assertThat(overSsh.read(ssh, rows()).state())
                .as("the floor kept under the filed address holds")
                .isEqualTo(ProjectFile.REFUSED);

        overSsh.sign(changeOn("alice", "again", git("rev-parse", "HEAD")), ssh, rows(), "demo");

        assertThat(overSsh.read(ssh, rows()).state()).isEqualTo(ProjectFile.READ);
        assertThat(ProjectFile.accepted(memory, ssh))
                .isBefore(java.time.Instant.parse("2090-01-01T00:00:00Z"));
    }

    @Test
    void twoReadsAtOnceCannotBothAcceptAFileOlderThanTheFirstAccepted() throws Exception {
        // The older read passed the floor before the newer one wrote it, and is held while the
        // file is read, between the floor's check and its write as they stood.
        final java.util.concurrent.CountDownLatch held = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicReference<Thread> slow =
                new java.util.concurrent.atomic.AtomicReference<>();
        final CommandRunner holding =
                new OpeningRunner(
                        runner,
                        runner,
                        command -> {
                            if (Thread.currentThread() == slow.get()
                                    && command.arguments().contains("cat-file")
                                    && held.getCount() > 0) {
                                held.countDown();
                                try {
                                    go.await();
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                        });
        final Map<String, Path> files = new HashMap<>();
        keys.keySet().forEach(each -> files.put(key(each), keyFiles.get(each)));
        final ProjectFile older =
                new ProjectFile(
                        holding,
                        FetchAccess.NONE,
                        new CommitSigning(Map.of(), files),
                        dir.resolve("memory"));
        final java.util.concurrent.CompletableFuture<ProjectFile.Read> first =
                new java.util.concurrent.CompletableFuture<>();
        final Thread reading =
                new Thread(
                        () -> {
                            try {
                                first.complete(older.read(repo.toString(), rows()));
                            } catch (IOException | RuntimeException ex) {
                                first.completeExceptionally(ex);
                            }
                        });
        slow.set(reading);
        reading.start();
        assertThat(held.await(60, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

        aLaterChange("2090-01-01T00:00:00Z");
        assertThat(read().state()).isEqualTo(ProjectFile.READ);
        go.countDown();

        final ProjectFile.Read late = first.get(60, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(late.state())
                .as("the older file was judged before the newer was accepted, and kept after")
                .isEqualTo(ProjectFile.REFUSED);
        assertThat(late.why()).contains("older");
        assertThat(ProjectFile.accepted(dir.resolve("memory"), repo.toString()))
                .isEqualTo(java.time.Instant.parse("2090-01-01T00:00:00Z"));
    }

    // Harm: a slow machine reads as a file not to be believed, and what was known of it is dropped.
    @Test
    void aGitThatRunsOutOfTimeWhileTheFileIsJudgedSaysNothingOfTheFile() throws Exception {
        final CommandRunner slow =
                new OpeningRunner(
                        runner,
                        runner,
                        command -> {
                            if (command.arguments().contains("cat-file")) {
                                throw org.fuin.porelo.core.process.CommandException.timedOut(
                                        command, java.time.Duration.ofSeconds(1), "");
                            }
                        });

        final ProjectFile.Read read =
                new ProjectFile(
                                slow,
                                FetchAccess.NONE,
                                new CommitSigning(Map.of(), Map.of()),
                                dir.resolve("memory"))
                        .read(repo.toString(), rows());

        assertThat(read.state()).isEqualTo(ProjectFile.CANNOT_SAY);
        assertThat(read.cause())
                .isEqualTo(org.fuin.porelo.organization.OrganizationUnreachable.Cause.TIMEOUT);
    }

    @Test
    void aMergeThatBringsBackAnOlderFileIsRefusedOnceANewerWasAccepted() throws Exception {
        final String older = git("rev-parse", "HEAD");
        aLaterChange("2090-01-01T00:00:00Z");
        assertThat(read().project().repositories()).extracting("name").containsExactly("later");

        servedOlderByAMerge(older, "mallory");

        final ProjectFile.Read read = read();
        assertThat(read.state())
                .as("a host's repositories and where a token is lent would go back with it")
                .isEqualTo(ProjectFile.REFUSED);
        assertThat(read.why()).contains("older");
    }

    @Test
    void anAdminSigningAnewGetsOutOfARefusedOlderFile() throws Exception {
        final String older = git("rev-parse", "HEAD");
        aLaterChange("2090-01-01T00:00:00Z");
        read();
        servedOlderByAMerge(older, "mallory");
        assertThat(read().state()).isEqualTo(ProjectFile.REFUSED);

        aLaterChange("2090-01-02T00:00:00Z");

        assertThat(read().state()).isEqualTo(ProjectFile.READ);
    }

    @Test
    void theSameFileReadAgainAndAnotherFilesChangeStayRead() throws Exception {
        assertThat(read().state()).isEqualTo(ProjectFile.READ);
        assertThat(read().state()).isEqualTo(ProjectFile.READ);

        commit("notes.txt", "by a developer", "carol");

        assertThat(read().state()).isEqualTo(ProjectFile.READ);
    }

    @Test
    void whatARefusalDidNotAcceptIsNotRemembered() throws Exception {
        aLaterChange("2090-01-01T00:00:00Z");

        final ProjectFile unknowing =
                new ProjectFile(
                        runner,
                        FetchAccess.NONE,
                        new CommitSigning(Map.of(), Map.of()),
                        dir.resolve("memory"));
        assertThat(unknowing.read(repo.toString(), List.of()).state())
                .isEqualTo(ProjectFile.REFUSED);

        assertThat(dir.resolve("memory")).doesNotExist();
    }

    @Test
    void aRepositoryIsRememberedApartFromAnother() throws Exception {
        aLaterChange("2090-01-01T00:00:00Z");
        read();
        final Path bare = empty();
        file().found(change("alice", "one"), bare.toString(), TEXT);

        assertThat(file().read(bare.toString(), rows()).state())
                .as("an older file in another repository goes back from nothing")
                .isEqualTo(ProjectFile.READ);
    }

    @Test
    void aKeyFileThatDoesNotOpenIsNoKey() throws Exception {
        final Path locked = dir.resolve("locked");
        runner.runOrFail(
                Command.of(
                        "ssh-keygen",
                        "-q",
                        "-t",
                        "ed25519",
                        "-N",
                        "secret",
                        "-f",
                        locked.toString()));
        final String key =
                Files.readString(dir.resolve("locked.pub")).strip().replaceAll(" [^ ]*$", "");
        final ProjectFile file =
                new ProjectFile(
                        runner,
                        FetchAccess.NONE,
                        new CommitSigning(Map.of(), Map.of(key, locked)),
                        dir.resolve("memory"));

        final Path bare = empty();
        refusedAs(
                Refused.NO_KEY,
                () ->
                        file.found(
                                new Change(new Acting("locked", key), null, "one"),
                                bare.toString(),
                                TEXT));
    }

    @Test
    void aRepositoryHoldingAnyOtherBranchIsNotEmpty() throws Exception {
        final Path bare = dir.resolve("other-branch.git");
        git("clone", "-q", "--bare", repo.toString(), bare.toString());
        runner.runOrFail(
                Command.of("git", "--git-dir=" + bare, "branch", "-q", "-m", "main", "master"));

        refusedAs(
                Refused.EXISTS, () -> file().found(change("alice", "one"), bare.toString(), TEXT));
    }

    @Test
    void aFoundingPushTheRepositoryRefusesIsNotAnsweredAsMade() throws Exception {
        final Path bare = empty();
        final Path hook = bare.resolve("hooks/pre-receive");
        Files.createDirectories(hook.getParent());
        Files.writeString(hook, "#!/bin/sh\nexit 1\n");
        hook.toFile().setExecutable(true);

        assertThatThrownBy(() -> file().found(change("alice", "one"), bare.toString(), TEXT))
                .isInstanceOf(OrganizationUnreachable.class);
    }

    @Test
    void aRepositoryMissingOverHttpsIsNoRepositoryAndNotAForgeThatDoesNotAnswer() throws Exception {
        // Git words it so over HTTPS only, and `project open` would then never make the repository.
        final CommandRunner answering =
                command ->
                        command.arguments().contains("ls-remote")
                                ? new CommandResult(
                                        command,
                                        128,
                                        "",
                                        "fatal: repository 'https://forge.example/acme/demo.git/'"
                                                + " not found\n")
                                : runner.run(command);
        final ProjectFile file =
                new ProjectFile(
                        answering,
                        FetchAccess.NONE,
                        new CommitSigning(Map.of(), Map.of()),
                        dir.resolve("memory"));

        refusedAs(
                Refused.NO_REPOSITORY,
                () -> file.found(change("alice", "one"), "https://forge.example/acme/demo", TEXT));
    }

    @Test
    void aFileIsReadWhereItStandsAndTheCopyIsLeftAlone() throws Exception {
        final Path git = repo.resolve(".git");
        final String tip = git("rev-parse", "HEAD");

        final ProjectFile.Read read =
                ProjectFile.standing(runner, git, List.of(row("alice", "admin")));

        assertThat(read.state()).isEqualTo(ProjectFile.READ);
        assertThat(read.revision()).isEqualTo(tip);
        assertThat(read.project().name()).isEqualTo("demo");
        assertThat(git("rev-parse", "HEAD")).isEqualTo(tip);
        assertThat(git).isDirectory();
    }

    @Test
    void aFileReadWhereItStandsSignedByNoSignerIsRefused() throws Exception {
        final ProjectFile.Read read =
                ProjectFile.standing(runner, repo.resolve(".git"), List.of(row("carol", "admin")));

        assertThat(read.state()).isEqualTo(ProjectFile.REFUSED);
        assertThat(read.project()).isNull();
    }

    @Test
    void aFileReadWhereItStandsWithABadValueNamesTheKey() throws Exception {
        commit("project.yml", TEXT.replace("online\"", "online\"\n  review: \"maybe\""), "alice");

        final ProjectFile.Read read =
                ProjectFile.standing(runner, repo.resolve(".git"), List.of(row("alice", "admin")));

        assertThat(read.state()).isEqualTo(ProjectFile.REFUSED);
        assertThat(read.why()).contains("project.review");
    }

    @Test
    void aFileReadWhereItStandsWhenThereIsNoRepositoryIsRefused() throws Exception {
        final ProjectFile.Read read =
                ProjectFile.standing(runner, dir.resolve("empty"), List.of(row("alice", "admin")));

        assertThat(read.state()).isNotEqualTo(ProjectFile.READ);
    }

    private ProjectFile.Read readBack() throws IOException {
        return file().read(repo.toString(), rows());
    }
}
