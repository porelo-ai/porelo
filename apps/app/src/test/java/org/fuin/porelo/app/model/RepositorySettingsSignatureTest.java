package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.StartCheck;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** An organization's repository file counts at a start only when every change to it is signed. */
class RepositorySettingsSignatureTest {

    private static final String KEY =
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIPoreloTestKeyThatSignedNothingHereAtAll0";

    @TempDir Path dir;

    @Test
    void anUnsignedChangeIsRefusedNamingTheFileAndItsCommit() throws Exception {
        final PoreloContext context = context();
        place(context);
        final String commit = mirror(context, "uc", "web", "egress:\n  domains: []\n");

        assertThatThrownBy(() -> check(context))
                .isInstanceOfSatisfying(
                        RepositorySettingsSignature.Unsigned.class,
                        unsigned -> {
                            assertThat(unsigned.file()).isEqualTo("porelo.yml");
                            assertThat(unsigned.commit()).isEqualTo(commit);
                        })
                .hasMessageContaining("without a signature")
                .hasMessageContaining("uc");
    }

    // Harm: a person's own file that takes the view away would let an unsigned change pass unseen.
    @Test
    void aPersonsOwnViewHidesNoUnsignedChange() throws Exception {
        final PoreloContext context = context();
        place(context);
        mirror(context, "uc", "web", "view: {}\n");
        final org.fuin.porelo.core.project.Project project =
                ProjectReader.read(new java.io.StringReader(PROJECT), "project.yml");
        final Path own = ImageChoice.override(context, project, project.repository("web"));
        Files.createDirectories(own.getParent());
        Files.writeString(own, "view: null\n");

        assertThatThrownBy(() -> ImageChoice.preview(context, project, project.repository("web")))
                .isInstanceOf(RepositorySettingsSignature.Unsigned.class);
    }

    @Test
    void aProjectThisMachineDidNotTakeFromAnOrganizationIsNotJudgedHere() throws Exception {
        final PoreloContext context = context();
        mirror(context, "uc", "web", "egress:\n  domains: []\n");

        assertThatNoException().isThrownBy(() -> check(context));
    }

    @Test
    void theStartsCheckAnswersSettingsUnsignedWithTheFileAndCommit() throws Exception {
        final PoreloContext context = context();
        place(context);
        final String commit = mirror(context, "uc", "web", "egress:\n  domains: []\n");
        final Path projectFile = dir.resolve("project.yml");
        Files.writeString(
                projectFile,
                "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "repositories:\n  web: {}\n");

        final StartCheck.Result answer =
                StartCheck.withSettings(
                        context,
                        new StartCheck.Result(StartCheck.Outcome.READY, "", "", "", ""),
                        projectFile,
                        "web");

        assertThat(answer.outcome()).isEqualTo(StartCheck.Outcome.SETTINGS_UNSIGNED);
        assertThat(answer.file()).isEqualTo("porelo.yml");
        assertThat(answer.commit()).isEqualTo(commit);
    }

    @Test
    void aSignedFileAddsItsHostsToAnOrganizationsProjectAndNamesItself() throws Exception {
        final PoreloContext context = context();
        final Path key = key();
        // The organization's state keeps a key as type and body, without its comment.
        final String[] line =
                Files.readString(key.resolveSibling(key.getFileName() + ".pub")).strip().split(" ");
        place(context, line[0] + " " + line[1]);
        mirror(context, "uc", "web", "egress:\n  domains:\n    - \"repo.example.org\"\n", key);

        final RepositoryOwnSettings.Found found = organization(context);

        assertThat(found).isNotNull();
        assertThat(found.project().egress().domains()).contains("repo.example.org");
        assertThat(found.sources().values())
                .as("the setting names the file and the branch it came from")
                .anyMatch(source -> source.startsWith("porelo.yml at refs/heads/main of web"));
    }

    @Test
    void anUnsignedChangeAfterATakeIsTakenOnceAPersonWhoMaySignSignsTheFileAnew() throws Exception {
        final PoreloContext context = context();
        final Path key = key();
        final String[] line =
                Files.readString(key.resolveSibling(key.getFileName() + ".pub")).strip().split(" ");
        place(context, line[0] + " " + line[1]);
        mirror(context, "uc", "web", "egress:\n  domains: []\n", key);
        check(context);
        final Path work = dir.resolve("work-web");
        final Path mirror = GateSupport.mirror(context, "uc", "web");

        Files.writeString(
                work.resolve("porelo.yml"), "egress:\n  domains:\n    - \"repo.example.org\"\n");
        git(work, "commit", "-q", "-am", "Unsigned");
        git(work, "push", "-q", mirror.toString(), "HEAD:main");
        assertThatThrownBy(() -> check(context))
                .as("an unsigned change after the take")
                .isInstanceOf(RepositorySettingsSignature.Unsigned.class);

        git(
                work,
                "-c",
                "gpg.format=ssh",
                "-c",
                "user.signingkey=" + key,
                "commit",
                "-q",
                "-S",
                "--allow-empty",
                "-m",
                "Sign porelo.yml anew",
                "-m",
                "Porelo-Signs-Anew: porelo.yml");
        git(work, "push", "-q", mirror.toString(), "HEAD:main");

        assertThatNoException()
                .as("the signature anew takes on the file as it stands")
                .isThrownBy(() -> check(context));
    }

    @Test
    void anUnsignedFileGivesNoSettingsToAnOrganizationsProject() throws Exception {
        final PoreloContext context = context();
        place(context);
        mirror(context, "uc", "web", "egress:\n  domains:\n    - \"repo.example.org\"\n");

        assertThatThrownBy(() -> organization(context))
                .isInstanceOf(RepositorySettingsSignature.Unsigned.class);
    }

    @Test
    void aLocalProjectsRepositoryFileGivesItsImageAloneAsBefore() throws Exception {
        final PoreloContext context = context();
        mirror(context, "uc", "web", "egress:\n  domains:\n    - \"repo.example.org\"\n");

        assertThat(organization(context)).isNull();
    }

    @Test
    void aSignedFileNamesItsOwnModelAndTheImageIsStillTakenFromIt() throws Exception {

        // The model is a setting beside the image: refused by the image's reading, the
        // repository's file would stop every start of it.
        final PoreloContext context = context();
        final Path key = key();
        final String[] line =
                Files.readString(key.resolveSibling(key.getFileName() + ".pub")).strip().split(" ");
        place(context, line[0] + " " + line[1]);
        mirror(
                context,
                "uc",
                "web",
                "image:\n  from: \"web-base\"\nproviders:\n  provider-a:\n"
                        + "    model: \"model-c\"\n",
                key);

        final RepositoryOwnSettings.Found found = organization(context);

        assertThat(found).isNotNull();
        assertThat(found.project().providers().get("provider-a"))
                .as("the signed file's model is the repository's own")
                .isEqualTo(
                        new org.fuin.porelo.core.project.ModelDefault(
                                "model-c",
                                "",
                                org.fuin.porelo.core.project.ModelDefault.REPOSITORY));
        final org.fuin.porelo.core.project.Project project =
                ProjectReader.plain().read(dir.resolve("project.yml"));
        assertThat(ImageChoice.of(context, project, project.repository("web")).baseImage())
                .as("the image is read from the same file, its other settings left to the merge")
                .isEqualTo("web-base");
    }

    @Test
    void aSignedFilesViewReachesTheProjectAndItsImageIsNamedApart() throws Exception {
        final PoreloContext context = context();
        final Path key = key();
        final String[] line =
                Files.readString(key.resolveSibling(key.getFileName() + ".pub")).strip().split(" ");
        place(context, line[0] + " " + line[1]);
        mirror(context, "uc", "web", "view:\n  browser: true\n", key);

        final RepositoryOwnSettings.Found found = organization(context);

        assertThat(found).isNotNull();
        final var web = found.project().repository("web");
        final org.fuin.porelo.core.project.Project project =
                ProjectReader.plain().read(dir.resolve("project.yml"));
        final ImageChoice choice = ImageChoice.of(context, project, web);
        assertThat(choice.applyTo(found.project(), web))
                .as("a start on the settled project and a prepare on the declared one build alike")
                .satisfies(
                        each -> {
                            assertThat(each.view())
                                    .isEqualTo(new org.fuin.porelo.core.project.View(true));
                            assertThat(each.imageName()).isEqualTo("porelo/uc_web");
                        })
                .isEqualTo(choice.applyTo(project, web));
    }

    // Harm: settings nobody who may sign them signed run a task, since a fetch moved the branch
    // between the judgment and the reading.
    @Test
    void theSettingsAreThoseOfTheCommitWhoseSignatureWasJudged() throws Exception {
        final PoreloContext context =
                movedOnceJudged("egress:\n  domains:\n    - \"signed.example.org\"\n");

        final RepositoryOwnSettings.Found found = organization(context);

        assertThat(moved()).as("the branch moved between the two").isTrue();
        assertThat(found).isNotNull();
        assertThat(found.project().egress().domains())
                .contains("signed.example.org")
                .doesNotContain("unsigned.example.org");
    }

    // Harm: lines nobody signed run as root while the image is built.
    @Test
    void theImageItsSnippetAndTheViewAreThoseOfTheCommitWhoseSignatureWasJudged() throws Exception {
        final PoreloContext context =
                movedOnceJudged("image:\n  from: \"signed-base\"\n  run_file: \"image.sh\"\n");
        final Path projectFile = dir.resolve("project.yml");
        Files.writeString(projectFile, PROJECT);
        final org.fuin.porelo.core.project.Project project =
                ProjectReader.plain().read(projectFile);

        final ImageChoice choice = ImageChoice.of(context, project, project.repository("web"));

        assertThat(moved()).as("the branch moved between the two").isTrue();
        assertThat(choice.baseImage()).isEqualTo("signed-base");
        assertThat(choice.snippet()).contains("echo signed").doesNotContain("echo moved");
        assertThat(choice.applyTo(project, project.repository("web")).view()).isNull();
    }

    private static final String PROJECT =
            "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                    + "image:\n  from: \"ubuntu:24.04\"\n"
                    + "repositories:\n  web: {}\n";

    /** What a judgment that took a file leaves behind, and nothing before it. */
    private Path judged() {
        return dir.resolve("state/porelo/organization/settings-taken/uc/web");
    }

    private boolean moved() throws Exception {
        final Path mirror = GateSupport.mirror(context(), "uc", "web");
        return git(mirror, "log", "-1", "--format=%s", "main").strip().equals("Unsigned");
    }

    /**
     * A machine whose mirror holds the file signed, and whose branch another fetch moves to an
     * unsigned commit right after the file was judged.
     */
    private PoreloContext movedOnceJudged(final String signed) throws Exception {
        final PoreloContext plain = context();
        final Path key = key();
        final String[] line =
                Files.readString(key.resolveSibling(key.getFileName() + ".pub")).strip().split(" ");
        place(plain, line[0] + " " + line[1]);
        final Path work = dir.resolve("work-web");
        Files.createDirectories(work);
        git(work, "init", "-q", "-b", "main");
        Files.writeString(work.resolve("image.sh"), "RUN echo signed\n");
        git(work, "add", "image.sh");
        git(work, "commit", "-q", "-m", "Snippet");
        mirror(plain, "uc", "web", signed, key);
        final Path mirror = GateSupport.mirror(plain, "uc", "web");
        Files.writeString(work.resolve("image.sh"), "RUN echo moved\n");
        Files.writeString(
                work.resolve("porelo.yml"),
                "egress:\n  domains:\n    - \"unsigned.example.org\"\n"
                        + "image:\n  from: \"unsigned-base\"\n  run_file: \"image.sh\"\n"
                        + "view:\n  browser: true\n");
        git(work, "commit", "-q", "-am", "Unsigned");
        final java.util.concurrent.atomic.AtomicBoolean done =
                new java.util.concurrent.atomic.AtomicBoolean();
        return context(
                new org.fuin.porelo.core.process.ProcessCommandRunner() {
                    @Override
                    public org.fuin.porelo.core.process.CommandResult run(
                            final org.fuin.porelo.core.process.Command command) {
                        if (Files.exists(judged()) && done.compareAndSet(false, true)) {
                            try {
                                git(work, "push", "-q", mirror.toString(), "HEAD:main");
                            } catch (final Exception ex) {
                                throw new IllegalStateException(ex);
                            }
                        }
                        return super.run(command);
                    }
                });
    }

    private RepositoryOwnSettings.@org.jspecify.annotations.Nullable Found organization(
            final PoreloContext context) throws IOException {
        final Path projectFile = dir.resolve("project.yml");
        Files.writeString(
                projectFile,
                "project:\n  name: \"uc\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n"
                        + "repositories:\n  web: {}\n");
        return RepositoryOwnSettings.ofOrganization(
                context,
                projectFile,
                "uc",
                ProjectReader.plain().read(projectFile).repository("web"));
    }

    /** A key of its own, made for this test alone. */
    private Path key() throws Exception {
        final Path key = dir.resolve("developer");
        final Process process =
                new ProcessBuilder(
                                "ssh-keygen",
                                "-q",
                                "-t",
                                "ed25519",
                                "-N",
                                "",
                                "-C",
                                "developer",
                                "-f",
                                key.toString())
                        .redirectErrorStream(true)
                        .start();
        assertThat(process.waitFor()).isZero();
        return key;
    }

    private void check(final PoreloContext context) {
        final Path mirror = GateSupport.mirror(context, "uc", "web");
        RepositorySettingsSignature.check(
                context,
                "uc",
                "web",
                mirror,
                (MirrorFile.Found) MirrorFile.defaultBranch(context.runner(), mirror));
    }

    /** Takes the project as a follow would, with one admin's key that signed nothing here. */
    private static void place(final PoreloContext context) throws IOException {
        place(context, KEY);
    }

    /** Takes the project as a follow would, with one developer holding the key given. */
    private static void place(final PoreloContext context, final String key) throws IOException {
        OrganizationProjects.of(context)
                .write(
                        new OrganizationProjects.Placed(
                                "uc",
                                "0".repeat(40),
                                "https://repo.example.org/uc/settings",
                                null,
                                List.of(
                                        new OrganizationProjects.Key(
                                                "admin-person",
                                                "developer",
                                                key,
                                                LocalDate.of(2026, 1, 1),
                                                LocalDate.of(2099, 1, 1),
                                                null)),
                                null));
    }

    /** A bare mirror whose main branch changed porelo.yml in one unsigned commit. */
    private String mirror(
            final PoreloContext context,
            final String project,
            final String repository,
            final String porelo)
            throws Exception {
        return mirror(context, project, repository, porelo, null);
    }

    /** As above, the commit signed with the key given, when one is. */
    private String mirror(
            final PoreloContext context,
            final String project,
            final String repository,
            final String porelo,
            final @org.jspecify.annotations.Nullable Path key)
            throws Exception {
        final Path work = dir.resolve("work-" + repository);
        Files.createDirectories(work);
        git(work, "init", "-q", "-b", "main");
        Files.writeString(work.resolve("porelo.yml"), porelo, StandardCharsets.UTF_8);
        git(work, "add", "porelo.yml");
        if (key == null) {
            git(work, "commit", "-q", "-m", "Settings");
        } else {
            git(
                    work,
                    "-c",
                    "gpg.format=ssh",
                    "-c",
                    "user.signingkey=" + key,
                    "commit",
                    "-q",
                    "-S",
                    "-m",
                    "Settings");
        }
        final String commit = git(work, "rev-parse", "HEAD").strip();
        final Path mirror = GateSupport.mirror(context, project, repository);
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", work.toString(), mirror.toString());
        return commit;
    }

    private static String git(final Path in, final String... arguments) throws Exception {
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                "git",
                                "-c",
                                "user.name=Someone",
                                "-c",
                                "user.email=someone@repo.example.org",
                                "-c",
                                "commit.gpgsign=false"));
        command.addAll(List.of(arguments));
        final Process process =
                new ProcessBuilder(command)
                        .directory(in.toFile())
                        .redirectErrorStream(true)
                        .start();
        final String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as(output).isZero();
        return output;
    }

    private PoreloContext context() {
        return context(new org.fuin.porelo.core.process.ProcessCommandRunner());
    }

    private PoreloContext context(final org.fuin.porelo.core.process.CommandRunner runner) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
    }
}
