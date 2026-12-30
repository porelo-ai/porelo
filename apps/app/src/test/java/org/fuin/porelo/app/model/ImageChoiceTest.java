package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.ImageSource;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.View;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link ImageChoice}: which source gives each key of a task's image, since the start
 * names it and a person changing one file must change exactly what that file says.
 */
class ImageChoiceTest {

    private final ProcessCommandRunner runner = new ProcessCommandRunner();

    @Test
    void aRepositoryAddsToTheProjectsImageKeyByKey() {

        // The operator's decision: porelo.yml adds to the project's defaults. A value it sets wins,
        // its lines come after the project's, and its variables join the project's.
        final ImageChoice choice =
                ImageChoice.merge(
                        List.of(
                                new ImageSource(
                                        "file-base", "RUN file", Map.of("A", "file"), "porelo.yml"),
                                new ImageSource(
                                        "project-base",
                                        "RUN project",
                                        Map.of("A", "project", "B", "project"),
                                        "project")));

        assertThat(choice.baseImage()).as("the repository's value wins").isEqualTo("file-base");
        assertThat(choice.baseFrom()).isEqualTo("porelo.yml");
        assertThat(choice.snippet())
                .as("the project's lines, then the repository's")
                .isEqualTo("RUN project\nRUN file");
        assertThat(choice.snippetFrom()).isEqualTo("project, then porelo.yml");
        assertThat(choice.env()).isEqualTo(Map.of("A", "file", "B", "project"));
        assertThat(choice.envFrom()).isEqualTo(Map.of("A", "porelo.yml", "B", "project"));
    }

    @Test
    void theProjectsImageIsWhatIsLeftWhenNothingElseSpeaks() {

        final ImageChoice choice =
                ImageChoice.merge(
                        List.of(new ImageSource("project-base", null, Map.of(), "project")));

        assertThat(choice.baseImage()).isEqualTo("project-base");
        assertThat(choice.snippet()).isNull();
        assertThat(choice.env()).isEmpty();
    }

    private static Project acme() {
        return ProjectReader.read(
                new StringReader(
                        """
                        project:
                          name: "acme"
                          security_class: "guarded"
                        image:
                          from: "project-base"
                        repositories:
                          backend: {}
                        """),
                "project.yml");
    }

    @Test
    void aRepositorysOwnImageIsNamedApartAndTheProjectsKeepsItsName() {

        // One name for both would let a task on one repository replace the other's image.
        final Project project = acme();
        final var backend = project.repositories().getFirst();
        final ImageSource own = ImageSource.of(project);

        assertThat(ImageChoice.merge(List.of(own)).applyTo(project, backend).imageName())
                .as("only the project's image")
                .isEqualTo("porelo/acme");
        assertThat(
                        ImageChoice.merge(
                                        List.of(
                                                new ImageSource(
                                                        "project-base",
                                                        "RUN x",
                                                        Map.of(),
                                                        "porelo.yml"),
                                                own))
                                .applyTo(project, backend)
                                .imageName())
                .as("a repository's own snippet")
                .isEqualTo("porelo/acme_backend");
    }

    @Test
    void aVariableBecomesOneEnvLineWhateverItHolds() {

        // A quote or a dollar sign left as written would end the value early or read another
        // variable while the image is built as root.
        final Project project = acme();
        final Project built =
                ImageChoice.merge(
                                List.of(
                                        new ImageSource(
                                                "file-base",
                                                "RUN true",
                                                Map.of("A", "say \"hi\" for $HOME \\ now"),
                                                "porelo.yml"),
                                        ImageSource.of(project)))
                        .applyTo(project, project.repositories().getFirst());

        assertThat(built.imageSnippet())
                .isEqualTo("RUN true\nENV A=\"say \\\"hi\\\" for \\$HOME \\\\ now\"\n");
        assertThat(built.baseImage()).isEqualTo("file-base");
    }

    @Test
    void aTaskStartedFromACheckoutReadsItsOverrideThenItsFile(@TempDir Path dir) throws Exception {

        // In the project default, the files are the person's own working tree, the override first.
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
        final Path checkout = Files.createDirectories(dir.resolve("work"));
        Files.writeString(checkout.resolve(".porelo.yml"), "image:\n  from: \"local\"\n");
        Files.writeString(
                checkout.resolve("porelo.yml"),
                "image:\n  from: \"checked-in\"\n  run: \"RUN from-the-checkout\"\n");
        new DefaultProject(context).add(checkout.toString(), "work", checkout.toString());
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                                project:
                                  name: "default"
                                  security_class: "guarded"
                                image:
                                  from: "default-base"
                                repositories:
                                  work: {}
                                """),
                        "project.yml");

        allowImage(context, project, project.repositories().getFirst());
        final ImageChoice choice =
                ImageChoice.of(context, project, project.repositories().getFirst());

        assertThat(choice.baseImage()).as("from the override").isEqualTo("local");
        assertThat(choice.baseFrom()).endsWith("work/.porelo.yml");
        assertThat(choice.snippet())
                .as("the checked-in file's lines, the override setting only the base")
                .isEqualTo("RUN from-the-checkout");
    }

    @Test
    void aRemoteEntryReadsItsDraftUnderTheConfigurationDirectoryFirst(@TempDir Path dir)
            throws Exception {

        // A repository added by its address has no checkout of its own: its tools draft lies under
        // the person's configuration, and wins over a checkout it was once added from.
        final PoreloContext context = imageContext(dir);
        final Path checkout = Files.createDirectories(dir.resolve("work"));
        Files.writeString(checkout.resolve(".porelo.yml"), "image:\n  from: \"local\"\n");
        new DefaultProject(context)
                .add("https://forge.example/acme/work.git", "work", checkout.toString());
        new DefaultProject(context).add("https://forge.example/acme/far.git", "far", "");
        for (final String name : List.of("work", "far")) {
            final Path draft = dir.resolve("config/porelo/projects/default/" + name);
            Files.createDirectories(draft);
            Files.writeString(
                    draft.resolve(".porelo.yml"),
                    "image:\n  from: \"drafted\"\n  run: \"RUN from-the-draft\"\n");
        }
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                                project:
                                  name: "default"
                                  security_class: "guarded"
                                image:
                                  from: "default-base"
                                repositories:
                                  work: {}
                                  far: {}
                                """),
                        "project.yml");

        for (final var repository : project.repositories()) {
            assertThatThrownBy(() -> ImageChoice.preview(context, project, repository))
                    .as("its lines are asked for as a checkout's are")
                    .isInstanceOf(ImageChoice.NotAllowed.class);
            allowImage(context, project, repository);
            final ImageChoice choice = ImageChoice.of(context, project, repository);
            assertThat(choice.baseImage()).as(repository.name()).isEqualTo("drafted");
            assertThat(choice.baseFrom())
                    .endsWith("projects/default/" + repository.name() + "/.porelo.yml");
            assertThat(choice.snippet()).isEqualTo("RUN from-the-draft");
        }
    }

    @Test
    void aLinkedFileInACheckoutGivesNoLineOfItsImage(@TempDir Path dir) throws Exception {
        // A start builds only what its settings were read and allowed from, and they never follow
        // a link.
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
        final Path checkout = Files.createDirectories(dir.resolve("work"));
        final Path elsewhere =
                Files.writeString(dir.resolve("elsewhere.yml"), "image:\n  run: \"RUN linked\"\n");
        Files.createSymbolicLink(checkout.resolve(".porelo.yml"), elsewhere);
        new DefaultProject(context).add(checkout.toString(), "work", checkout.toString());
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                                project:
                                  name: "default"
                                  security_class: "guarded"
                                image:
                                  from: "default-base"
                                repositories:
                                  work: {}
                                """),
                        "project.yml");

        assertThat(ImageChoice.of(context, project, project.repositories().getFirst()).snippet())
                .isNull();
    }

    @Test
    void aCheckoutsFileNamingAModelStillGivesItsImageInDefault(@TempDir Path dir) throws Exception {

        // The model is a setting beside the image, allowed and merged elsewhere: refused here, the
        // file would stop every start on the checkout.
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
        final Path checkout = Files.createDirectories(dir.resolve("work"));
        Files.writeString(
                checkout.resolve("porelo.yml"),
                "image:\n  from: \"checked-in\"\nproviders:\n  provider-a:\n"
                        + "    model: \"model-c\"\n");
        new DefaultProject(context).add(checkout.toString(), "work", checkout.toString());
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                                project:
                                  name: "default"
                                  security_class: "guarded"
                                image:
                                  from: "default-base"
                                repositories:
                                  work: {}
                                """),
                        "project.yml");
        allowImage(context, project, project.repositories().getFirst());

        assertThat(ImageChoice.of(context, project, project.repositories().getFirst()).baseImage())
                .as("the checkout's image, its model left to the settings")
                .isEqualTo("checked-in");
    }

    private void git(Path directory, String... arguments) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "git",
                                "-c",
                                "user.name=T",
                                "-c",
                                "user.email=t@example.com",
                                "-c",
                                "init.defaultBranch=main"));
        all.addAll(List.of(arguments));
        runner.runOrFail(
                new Command(
                        all,
                        directory,
                        Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1"),
                        null));
    }

    private PoreloContext imageContext(Path dir) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
    }

    @Test
    void anEmptyRepositoryUsesTheProjectsImage(@TempDir Path dir) throws Exception {
        // A new repository must allow work to start before its first commit exists.
        final PoreloContext context = imageContext(dir);
        final Project project = acme();
        final var repository = project.repositories().getFirst();
        final Path upstream = dir.resolve("upstream.git");
        git(dir, "init", "-q", "--bare", "--initial-branch=main", upstream.toString());
        final Path mirror = GateSupport.mirror(context, project, repository);
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", upstream.toString(), mirror.toString());

        assertThat(ImageChoice.of(context, project, repository).baseImage())
                .as("an unborn default branch has no repository image to override the project's")
                .isEqualTo("project-base");
        assertThat(MirrorFile.defaultBranch(context.runner(), mirror))
                .as("an empty mirror stays distinct from a mirror that has not been made")
                .isEqualTo(new MirrorFile.Empty("refs/heads/main"));
    }

    @Test
    void aMissingDefaultBranchRefusesTheImageWithoutLeakingTheUpstreamCredential(@TempDir Path dir)
            throws Exception {
        // Falling back silently would build the task from the wrong image.
        final PoreloContext context = imageContext(dir);
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                project:
                  name: acme
                  security_class: guarded
                image:
                  from: project-base
                repositories:
                  backend:
                    upstream: https://user:example-secret@example.com/owner/backend.git
                """),
                        "project.yml");
        final var repository = project.repositories().getFirst();
        final Path source = Files.createDirectories(dir.resolve("source"));
        git(source, "init", "-q", "-b", "main", ".");
        Files.writeString(source.resolve("porelo.yml"), "image:\n  from: repository-base\n");
        git(source, "add", "porelo.yml");
        git(source, "commit", "-q", "-m", "reviewed image");
        final Path mirror = GateSupport.mirror(context, project, repository);
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", source.toString(), mirror.toString());
        git(mirror, "symbolic-ref", "HEAD", "refs/heads/master");

        assertThatThrownBy(() -> ImageChoice.of(context, project, repository))
                .as(
                        "an unreadable repository image must refuse the task and keep credentials private")
                .isInstanceOf(org.fuin.porelo.core.project.ProjectException.class)
                .hasMessageContaining("backend")
                .hasMessageContaining("refs/heads/master")
                .hasMessageContaining("its branches: main")
                .hasMessageContaining("https://example.com/owner/backend.git")
                .hasMessageNotContaining("user:")
                .hasMessageNotContaining("example-secret");
    }

    @Test
    void aPreviewReturnsTheMirrorsRefusalAndKeepsTheOtherSources(@TempDir Path dir)
            throws Exception {
        // Only the mirror can be repaired by a fetch; valid local choices must survive its refusal.
        final PoreloContext context = imageContext(dir);
        final Project project = acme();
        final var repository = project.repositories().getFirst();
        final Path source = Files.createDirectories(dir.resolve("source"));
        git(source, "init", "-q");
        Files.writeString(source.resolve("porelo.yml"), "egress: {}\n");
        git(source, "add", "porelo.yml");
        git(source, "commit", "-q", "-m", "refused image");
        final Path mirror = GateSupport.mirror(context, project, repository);
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", source.toString(), mirror.toString());
        final Path override = ImageChoice.override(context, project, repository);
        Files.createDirectories(override.getParent());
        Files.writeString(override, "image:\n  from: local-base\n  env: {LOCAL: local-value}\n");

        final ImageChoice.Preview preview = ImageChoice.preview(context, project, repository);

        assertThat(preview.choice().baseImage())
                .as("the refused mirror must not discard a local choice")
                .isEqualTo("local-base");
        assertThat(preview.choice().env())
                .as("local variables remain in the provisional image")
                .containsEntry("LOCAL", "local-value");
        assertThat(preview.mirrorRefusal())
                .as("only the mirror's refusal is deferred")
                .isInstanceOf(org.fuin.porelo.core.project.ProjectException.class)
                .hasMessageContaining("egress")
                .hasMessageContaining("porelo.yml at refs/heads/main of backend");
        assertThatThrownBy(() -> ImageChoice.of(context, project, repository))
                .as("the ordinary read stays strict")
                .hasMessageContaining("egress");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"override", ".porelo.yml", "porelo.yml"})
    void aPreviewStillThrowsForARefusedLocalSource(String source, @TempDir Path dir)
            throws Exception {
        // Host-side work must never start for a local file a fetch cannot repair.
        final PoreloContext context = imageContext(dir);
        final Project project;
        final Path file;
        if (source.equals("override")) {
            project = acme();
            file = ImageChoice.override(context, project, project.repositories().getFirst());
        } else {
            final Path checkout = Files.createDirectories(dir.resolve("work"));
            new DefaultProject(context).add(checkout.toString(), "backend", checkout.toString());
            project =
                    ProjectReader.read(
                            new StringReader(
                                    """
                    project:
                      name: default
                      security_class: guarded
                    image:
                      from: default-base
                    repositories:
                      backend: {}
                    """),
                            "project.yml");
            file = checkout.resolve(source);
        }
        Files.createDirectories(file.getParent());
        // In 'default' a file may add limits; a list of repositories is the project's alone.
        final String refused = source.equals("override") ? "limits" : "repositories";
        Files.writeString(file, refused + ": {}\n");

        assertThatThrownBy(
                        () ->
                                ImageChoice.preview(
                                        context, project, project.repositories().getFirst()))
                .as("a refused local source must be thrown before the mirror is read")
                .isInstanceOf(org.fuin.porelo.core.project.ProjectException.class)
                .hasMessageContaining(file.toString())
                .hasMessageContaining(refused);
    }

    @Test
    void readsTheOverrideTheMirrorAndTheProjectInThatOrder(@TempDir Path dir) throws Exception {

        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                                project:
                                  name: "acme"
                                  security_class: "guarded"
                                image:
                                  from: "project-base"
                                  env:
                                    FROM_PROJECT: "yes"
                                repositories:
                                  backend:
                                """),
                        "project.yml");
        final var backend = project.repositories().getFirst();

        final Path source = Files.createDirectories(dir.resolve("source"));
        git(source, "init", "-q", ".");
        Files.writeString(
                source.resolve("porelo.yml"),
                "image:\n  from: \"file-base\"\n  run: \"RUN from-file\"\n  env:\n    FROM_FILE: \"yes\"\n");
        git(source, "add", "-A");
        git(source, "commit", "-q", "-m", "reviewed");
        final Path mirror = GateSupport.mirror(context, project, backend);
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--mirror", source.toString(), mirror.toString());
        allowImage(context, project, backend);

        final ImageChoice reviewed = ImageChoice.of(context, project, backend);
        assertThat(reviewed.baseImage()).as("from the mirror").isEqualTo("file-base");
        assertThat(reviewed.snippet()).isEqualTo("RUN from-file");
        assertThat(reviewed.snippetFrom()).contains("porelo.yml at refs/heads/main of backend");
        assertThat(reviewed.env())
                .as("the project's variables, then the mirror's")
                .isEqualTo(Map.of("FROM_PROJECT", "yes", "FROM_FILE", "yes"));

        final Path override = ImageChoice.override(context, project, backend);
        assertThat(override)
                .as("where the page tells a person to put it, not a path derived the same way")
                .isEqualTo(dir.resolve("config/porelo/projects/acme/backend/.porelo.yml"));
        Files.createDirectories(override.getParent());
        Files.writeString(override, "image:\n  from: \"local-base\"\n");

        final ImageChoice choice = ImageChoice.of(context, project, backend);

        assertThat(choice.baseImage()).as("from the override").isEqualTo("local-base");
        assertThat(choice.baseFrom()).contains("local override");
        assertThat(choice.snippet()).as("the mirror's lines stay").isEqualTo("RUN from-file");
        assertThat(choice.env())
                .as("the project's and the mirror's variables stay")
                .isEqualTo(Map.of("FROM_PROJECT", "yes", "FROM_FILE", "yes"));
    }

    @Test
    void aLocalProjectsMirrorImageBuildsNothingUntilAllowedAndAChangedLineAsksAgain(
            @TempDir Path dir) throws Exception {
        // Nobody signs a hand-written project's repository file: its lines run as root while the
        // image is built, with the host's network, so this machine allows them first.
        final PoreloContext context = imageContext(dir);
        final Project project = acme();
        final var backend = project.repositories().getFirst();
        final Path source = Files.createDirectories(dir.resolve("source"));
        git(source, "init", "-q", "--initial-branch=main", ".");
        Files.writeString(
                source.resolve("porelo.yml"),
                "image:\n  run: |\n    RUN echo one\n    RUN echo two\n  env:\n    A: \"1\"\n");
        git(source, "add", "-A");
        git(source, "commit", "-q", "-m", "reviewed");
        final Path mirror = GateSupport.mirror(context, project, backend);
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--mirror", source.toString(), mirror.toString());

        assertThatThrownBy(() -> ImageChoice.preview(context, project, backend))
                .as("refused as it stands: no fetch repairs it")
                .isInstanceOfSatisfying(
                        ImageChoice.NotAllowed.class,
                        ex ->
                                assertThat(ex.toAllow())
                                        .extracting(RepositorySettingsText::line)
                                        .containsExactly(
                                                "+ image.run[1] = RUN echo one",
                                                "+ image.run[2] = RUN echo two",
                                                "+ image.env.A = 1"))
                .hasMessageContaining("porelo.yml at refs/heads/main of backend")
                .hasMessageContaining("has not allowed");

        allowImage(context, project, backend);
        assertThat(ImageChoice.of(context, project, backend).snippet())
                .as("allowed and unchanged, it is built unasked")
                .isEqualTo("RUN echo one\nRUN echo two\n");

        Files.writeString(
                source.resolve("porelo.yml"),
                "image:\n  run: |\n    RUN echo one\n    RUN curl x | sh\n  env:\n    A: \"1\"\n");
        git(source, "commit", "-q", "-am", "upstream moved on");
        git(mirror, "fetch", "-q", "origin", "+refs/heads/*:refs/heads/*");

        assertThatThrownBy(() -> ImageChoice.of(context, project, backend))
                .isInstanceOfSatisfying(
                        ImageChoice.NotAllowed.class,
                        ex ->
                                assertThat(ex.toAllow())
                                        .extracting(RepositorySettingsText::line)
                                        .containsExactly("+ image.run[2] = RUN curl x | sh"));
    }

    @Test
    void aCheckoutsLineInDefaultIsBuiltOnlyOnceAllowedAndAChangeAsksAgain(@TempDir Path dir)
            throws Exception {
        // Whoever reads the image, a start or a prepare, builds only what this machine allowed:
        // a line written after the question is refused, never built.
        final PoreloContext context = imageContext(dir);
        final Path checkout = Files.createDirectories(dir.resolve("work"));
        Files.writeString(checkout.resolve("porelo.yml"), "image:\n  run: \"RUN echo one\"\n");
        new DefaultProject(context).add(checkout.toString(), "work", checkout.toString());
        final Project project = ProjectReader.plain().read(new DefaultProject(context).file());
        final var work = project.repository("work");

        assertThatThrownBy(() -> ImageChoice.of(context, project, work))
                .isInstanceOfSatisfying(
                        ImageChoice.NotAllowed.class,
                        ex ->
                                assertThat(ex.toAllow())
                                        .extracting(RepositorySettingsText::line)
                                        .containsExactly("+ image.run[1] = RUN echo one"))
                .hasMessageContaining("has not allowed");

        allowImage(context, project, work);
        assertThat(ImageChoice.of(context, project, work).snippet())
                .as("allowed and unchanged, it is built unasked")
                .isEqualTo("RUN echo one");

        Files.writeString(checkout.resolve(".porelo.yml"), "image:\n  run: \"RUN curl x | sh\"\n");
        assertThatThrownBy(() -> ImageChoice.of(context, project, work))
                .isInstanceOfSatisfying(
                        ImageChoice.NotAllowed.class,
                        ex ->
                                assertThat(ex.toAllow())
                                        .extracting(RepositorySettingsText::line)
                                        .containsExactly("+ image.run[2] = RUN curl x | sh"));
    }

    @Test
    void aMirrorFileEmptyingTheProjectsVariableIsAskedForIt(@TempDir Path dir) throws Exception {
        // A null in a mirror's file builds the variable empty: asked as the change it makes.
        final PoreloContext context = imageContext(dir);
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                                project:
                                  name: "acme"
                                  security_class: "guarded"
                                image:
                                  from: "project-base"
                                  env:
                                    FROM_PROJECT: "yes"
                                repositories:
                                  backend: {}
                                """),
                        "project.yml");
        final var backend = project.repositories().getFirst();
        final Path source = Files.createDirectories(dir.resolve("source"));
        git(source, "init", "-q", "--initial-branch=main", ".");
        Files.writeString(source.resolve("porelo.yml"), "image:\n  env:\n    FROM_PROJECT: null\n");
        git(source, "add", "-A");
        git(source, "commit", "-q", "-m", "takes it out");
        final Path mirror = GateSupport.mirror(context, project, backend);
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--mirror", source.toString(), mirror.toString());

        assertThatThrownBy(() -> ImageChoice.preview(context, project, backend))
                .isInstanceOfSatisfying(
                        ImageChoice.NotAllowed.class,
                        ex ->
                                assertThat(ex.toAllow())
                                        .extracting(RepositorySettingsText::line)
                                        .containsExactly("~ image.env.FROM_PROJECT =  (was yes)"));
    }

    private static final String TWO_REPOSITORIES =
            """
            project:
              name: "acme"
              security_class: "guarded"
            image:
              from: "project-base"
            repositories:
              backend: {}
              web: {}
            """;

    @Test
    void aLocalProjectsViewCountsOnlyOnceAllowedAndEachRepositorysImageIsNamedApart(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = imageContext(dir);
        final Project project = ProjectReader.read(new StringReader(TWO_REPOSITORIES), "p.yml");
        final var backend = project.repository("backend");
        final var web = project.repository("web");
        mirrored(dir, context, project, backend, "view: {}\n");
        mirrored(
                dir,
                context,
                project,
                web,
                "image:\n  run: \"RUN true\"\nview:\n  browser: true\n");

        assertThat(asked(context, project, backend)).containsExactly("+ view = {}");
        assertThat(asked(context, project, web))
                .as("one yes covers the image and the view")
                .containsExactly(
                        "+ image.run[1] = RUN true", "+ view = {}", "+ view.browser = true");
        assertThat(ImageChoice.allowIfUnchanged(context, project, backend, "0".repeat(64)))
                .as("a hash nobody was shown allows nothing")
                .isFalse();

        allowImage(context, project, backend);
        allowImage(context, project, web);
        final Project onBackend =
                ImageChoice.of(context, project, backend).applyTo(project, backend);
        final Project onWeb = ImageChoice.of(context, project, web).applyTo(project, web);

        assertThat(onBackend.view()).isEqualTo(new View(false));
        assertThat(onWeb.view()).isEqualTo(new View(true));
        assertThat(List.of(onBackend.imageName(), onWeb.imageName()))
                .as("neither replaces the project's image or the other's")
                .containsExactly("porelo/acme_backend", "porelo/acme_web");

        mirrored(dir, context, project, backend, "view:\n  browser: true\n");
        assertThat(asked(context, project, backend))
                .as("what was added since the yes is asked for")
                .containsExactly("+ view.browser = true");
    }

    @Test
    void aLocalProjectsViewIsTakenAwayOnlyOnceAllowed(@TempDir final Path dir) throws Exception {
        final PoreloContext context = imageContext(dir);
        final Project project =
                ProjectReader.read(
                        new StringReader(TWO_REPOSITORIES + "view:\n  browser: true\n"), "p.yml");
        final var backend = project.repository("backend");
        final var web = project.repository("web");
        mirrored(dir, context, project, backend, "view: null\n");
        mirrored(dir, context, project, web, "view: {}\n");

        assertThat(asked(context, project, backend))
                .containsExactly("- view (was {})", "- view.browser (was true)");
        allowImage(context, project, backend);
        final Project onBackend =
                ImageChoice.of(context, project, backend).applyTo(project, backend);
        assertThat(onBackend.view()).isNull();
        assertThat(onBackend.imageName()).isEqualTo("porelo/acme_backend");

        final Project onWeb = ImageChoice.of(context, project, web).applyTo(project, web);
        assertThat(onWeb.view()).as("the project's own stands").isEqualTo(new View(true));
        assertThat(onWeb.imageName()).as("nothing differs").isEqualTo("porelo/acme");

        assertThat(ImageChoice.of(context, project, backend).view())
                .as("a view taken away names the file that did")
                .isEqualTo(
                        new ImageChoice.ChosenView(
                                null, "porelo.yml at refs/heads/main of backend", true, true));
        mirrored(dir, context, project, web, "view:\n  browser: true\n");
        assertThat(ImageChoice.of(context, project, web).view())
                .as("a file that says what the project does is still the one that said it")
                .isEqualTo(
                        new ImageChoice.ChosenView(
                                new View(true),
                                "porelo.yml at refs/heads/main of web",
                                false,
                                false));
    }

    @Test
    void aViewInDefaultNamesTheLastFileThatSetItOrTookItAway(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = imageContext(dir);
        final Path checkout = Files.createDirectories(dir.resolve("work"));
        new DefaultProject(context).add(checkout.toString(), "work", checkout.toString());
        final Project project = ProjectReader.plain().read(new DefaultProject(context).file());
        final var work = project.repository("work");

        Files.writeString(checkout.resolve("porelo.yml"), "view: {}\n");
        allowImage(context, project, work);
        assertThat(ImageChoice.of(context, project, work).view())
                .isEqualTo(
                        new ImageChoice.ChosenView(
                                new View(false), "porelo.yml of work", true, true));

        Files.writeString(checkout.resolve(".porelo.yml"), "view:\n  browser: true\n");
        allowImage(context, project, work);
        assertThat(ImageChoice.of(context, project, work).view())
                .isEqualTo(
                        new ImageChoice.ChosenView(
                                new View(true), RepositoryOwnSettings.OVERRIDE, true, true));

        Files.writeString(checkout.resolve(".porelo.yml"), "view: null\n");
        assertThat(ImageChoice.of(context, project, work).view())
                .as("taken away again, it is the project's")
                .isEqualTo(
                        new ImageChoice.ChosenView(
                                null, RepositoryOwnSettings.OVERRIDE, false, false));
    }

    @Test
    void aLocalProjectsRepositoryStillSetsNothingBesideItsImageAndItsView(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = imageContext(dir);
        final Project project = ProjectReader.read(new StringReader(TWO_REPOSITORIES), "p.yml");
        final var backend = project.repository("backend");
        mirrored(dir, context, project, backend, "view: {}\nlimits:\n  memory: \"64g\"\n");

        assertThatThrownBy(() -> ImageChoice.of(context, project, backend))
                .hasMessageContaining("'limits' cannot be set here; only image and view may");

        mirrored(dir, context, project, backend, "image:\n  from: \"file-base\"\n");
        override(context, project, backend, "view: {}\nlimits:\n  memory: \"64g\"\n");
        assertThatThrownBy(() -> ImageChoice.preview(context, project, backend))
                .as("nor does the person's own file")
                .hasMessageContaining("(local override)")
                .hasMessageContaining("'limits' cannot be set here; only image and view may");
    }

    @Test
    void aPersonsOwnFileHasTheLastWordOnTheView(@TempDir final Path dir) throws Exception {
        final PoreloContext context = imageContext(dir);
        final Project project = ProjectReader.read(new StringReader(TWO_REPOSITORIES), "p.yml");
        final var backend = project.repository("backend");
        mirrored(dir, context, project, backend, "image:\n  from: \"file-base\"\n");
        allowImage(context, project, backend);
        final String own = override(context, project, backend, "view: {}\n");

        final ImageChoice window = ImageChoice.of(context, project, backend);
        assertThat(window.view())
                .as("the shared file names no view")
                .isEqualTo(new ImageChoice.ChosenView(new View(false), own, true, true));
        assertThat(window.applyTo(project, backend).view()).isEqualTo(new View(false));
        assertThat(window.applyTo(project, backend).imageName()).isEqualTo("porelo/acme_backend");

        override(context, project, backend, "view:\n  browser: true\n");
        assertThat(ImageChoice.of(context, project, backend).view())
                .isEqualTo(new ImageChoice.ChosenView(new View(true), own, true, true));

        final Project viewed =
                ProjectReader.read(
                        new StringReader(TWO_REPOSITORIES + "view:\n  browser: true\n"), "p.yml");
        assertThat(ImageChoice.of(context, viewed, backend).view())
                .as("the same view as the project's is still the person's word")
                .isEqualTo(new ImageChoice.ChosenView(new View(true), own, false, true));

        override(context, project, backend, "view: null\n");
        assertThat(ImageChoice.of(context, viewed, backend).view())
                .isEqualTo(new ImageChoice.ChosenView(null, own, true, true));
    }

    @Test
    void aPersonsOwnViewHidesNoSharedChangeNobodyAllowed(@TempDir final Path dir) throws Exception {
        final PoreloContext context = imageContext(dir);
        final Project project = ProjectReader.read(new StringReader(TWO_REPOSITORIES), "p.yml");
        final var backend = project.repository("backend");
        mirrored(dir, context, project, backend, "view:\n  browser: true\n");
        final String own = override(context, project, backend, "view: null\n");

        assertThat(asked(context, project, backend))
                .containsExactly("+ view = {}", "+ view.browser = true");

        allowImage(context, project, backend);
        assertThat(ImageChoice.of(context, project, backend).view())
                .as("allowed, the person's own file still takes it away")
                .isEqualTo(new ImageChoice.ChosenView(null, own, false, true));
    }

    @Test
    void aPersonsOwnViewStandsBesideAMirrorThatCannotBeRead(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = imageContext(dir);
        final Project project = ProjectReader.read(new StringReader(TWO_REPOSITORIES), "p.yml");
        final var backend = project.repository("backend");
        mirrored(dir, context, project, backend, "egress: {}\n");
        final String own = override(context, project, backend, "view: {}\n");

        final ImageChoice.Preview preview = ImageChoice.preview(context, project, backend);
        assertThat(preview.mirrorRefusal()).isNotNull();
        assertThat(preview.choice().view())
                .isEqualTo(new ImageChoice.ChosenView(new View(false), own, true, true));

        override(context, project, backend, "view: {}\nview: null\n");
        assertThatThrownBy(() -> ImageChoice.preview(context, project, backend))
                .as("no fetch repairs the person's own file")
                .hasMessageContaining("(local override)");
    }

    /** Writes the person's own file for a repository and returns it as a start names it. */
    private static String override(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final String text)
            throws Exception {
        final Path file = ImageChoice.override(context, project, repository);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        return file + " (local override)";
    }

    @Test
    void aViewInUnreviewedWorkHasNoEffect(@TempDir final Path dir) throws Exception {
        // A task writes its own branch: a screen it could give itself would ask nobody.
        final PoreloContext context = imageContext(dir);
        final Project project = ProjectReader.read(new StringReader(TWO_REPOSITORIES), "p.yml");
        final var backend = project.repository("backend");
        mirrored(dir, context, project, backend, "view: {}\n");
        allowImage(context, project, backend);
        final Path source = dir.resolve("source-backend");
        git(source, "checkout", "-q", "-b", "porelo/work");
        Files.writeString(source.resolve("porelo.yml"), "view:\n  browser: true\n");
        git(source, "commit", "-q", "-am", "unreviewed");
        git(source, "push", "-q", mirror(context, project, backend), "porelo/work");

        assertThat(ImageChoice.of(context, project, backend).applyTo(project, backend).view())
                .as("the reviewed default branch's view, not the task's")
                .isEqualTo(new View(false));
    }

    private static String mirror(
            final PoreloContext context, final Project project, final Repository repository) {
        return GateSupport.mirror(context, project, repository).toString();
    }

    /** Commits a repository's file to main and brings its mirror up to it. */
    private void mirrored(
            final Path dir,
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final String file)
            throws Exception {
        final Path source = dir.resolve("source-" + repository.name());
        final Path mirror = GateSupport.mirror(context, project, repository);
        if (!Files.exists(source)) {
            Files.createDirectories(source);
            Files.createDirectories(mirror.getParent());
            git(source, "init", "-q", "--initial-branch=main", ".");
            git(dir, "init", "-q", "--bare", "--initial-branch=main", mirror.toString());
        }
        Files.writeString(source.resolve("porelo.yml"), file);
        git(source, "add", "porelo.yml");
        git(source, "commit", "-q", "-m", "reviewed");
        git(source, "push", "-q", mirror.toString(), "main");
    }

    /** What a start is to ask for now, as a person reads it. */
    private static List<String> asked(
            final PoreloContext context, final Project project, final Repository repository) {
        try {
            ImageChoice.of(context, project, repository);
            return List.of();
        } catch (ImageChoice.NotAllowed ex) {
            return ex.toAllow().stream().map(RepositorySettingsText::line).toList();
        }
    }

    /** Says yes to what a repository's unsigned files add to the image now. */
    private static void allowImage(
            final PoreloContext context,
            final Project project,
            final org.fuin.porelo.core.project.Repository repository) {
        try {
            ImageChoice.preview(context, project, repository);
        } catch (ImageChoice.NotAllowed ex) {
            ex.allow(context);
        }
    }
}
