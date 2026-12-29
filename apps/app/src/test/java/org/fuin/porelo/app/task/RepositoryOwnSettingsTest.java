package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.egress.EgressControl;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.app.model.ModelChoice;
import org.fuin.porelo.app.model.RepositoryAllowance;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.app.model.RepositorySettingsText;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link RepositoryOwnSettings} and the start check that answers with it: what a
 * repository's own files in 'default' ask of this machine, allowed once and asked again when it
 * changes.
 */
class RepositoryOwnSettingsTest {

    private static final StartCheck.Result READY =
            new StartCheck.Result(StartCheck.Outcome.READY, "an-agent", "", "", "");

    @TempDir Path dir;

    @Test
    void aSettingTheRepositoryAsksForIsRefusedUntilAllowed() throws Exception {
        final PoreloContext context = context();
        final Path projectFile =
                shop(context, "egress:\n  domains:\n    - \"build.example.org\"\n");

        final StartCheck.Result refused =
                StartCheck.withSettings(context, READY, projectFile, "shop");

        assertThat(refused.outcome()).isEqualTo(StartCheck.Outcome.SETTINGS_NOT_ALLOWED);
        assertThat(refused.agent()).as("what was settled stays").isEqualTo("an-agent");
        assertThat(refused.detail())
                .contains("porelo.yml of shop")
                .contains("+ egress.domains[build.example.org] = build.example.org");
        assertThat(refused.settingsToAllow())
                .containsExactly(
                        Map.of(
                                "key",
                                "egress.domains[build.example.org]",
                                "value",
                                "build.example.org",
                                "was",
                                "",
                                "removed",
                                false));
        assertThat(refused.settingsHash()).hasSize(64);

        assertThat(RepositoryOwnSettings.allowIfUnchanged(context, "shop", "0".repeat(64)))
                .as("a hash nobody was shown allows nothing")
                .isFalse();
        assertThat(RepositoryOwnSettings.allowIfUnchanged(context, "shop", refused.settingsHash()))
                .isTrue();
        assertThat(StartCheck.withSettings(context, READY, projectFile, "shop").outcome())
                .isEqualTo(StartCheck.Outcome.READY);
    }

    @Test
    void aContainerImageARepositoryNamesIsNotAllowedBeforeAYes() throws Exception {
        final PoreloContext context = context();
        final Path projectFile =
                shop(context, "containers:\n  images:\n    - \"strangers/tool:1\"\n");
        Files.writeString(
                checkout().resolve(".porelo.yml"), "containers:\n  images: [\"redis:7\"]\n");

        final StartCheck.Result refused =
                StartCheck.withSettings(context, READY, projectFile, "shop");

        assertThat(refused.outcome())
                .as("a stranger's program starts on this machine only after a yes")
                .isEqualTo(StartCheck.Outcome.SETTINGS_NOT_ALLOWED);
        assertThat(refused.settingsToAllow())
                .extracting(each -> each.get("key"))
                .containsExactly(
                        "containers.images[strangers/tool:1]", "containers.images[redis:7]");
        assertThat(RepositoryOwnSettings.allowIfUnchanged(context, "shop", refused.settingsHash()))
                .isTrue();
        assertThat(StartCheck.withSettings(context, READY, projectFile, "shop").outcome())
                .isEqualTo(StartCheck.Outcome.READY);

        Files.writeString(
                checkout().resolve(".porelo.yml"), "containers:\n  images: [\"redis:8\"]\n");
        assertThat(StartCheck.withSettings(context, READY, projectFile, "shop").settingsToAllow())
                .as("another tag is another image")
                .extracting(each -> each.get("key"))
                .containsExactly("containers.images[redis:8]");
    }

    @Test
    void aRefusalWithoutATerminalNamesTheStartCommandToRunAtOne() throws Exception {
        final PoreloContext context = context();
        final Path projectFile = shop(context, "egress:\n  domains:\n    - \"example.org\"\n");

        final StartCheck.Result refused =
                StartCheck.withSettings(context, READY, projectFile, "shop");

        assertThat(refused.detail())
                .as("the setting is named, and the command that asks for it")
                .contains("+ egress.domains[example.org] = example.org")
                .contains("Run 'porelo task start' at a terminal to be asked")
                .contains("or allow them in the window");
        assertThat(
                        RepositorySettingsText.imageNotAllowed(
                                "porelo.yml of shop",
                                "uc",
                                java.util.List.of(
                                        new org.fuin.porelo.core.project.file.RepositorySettings
                                                .Asked("image.run[1]", "RUN true", "", false))))
                .as("image lines are refused in the same words")
                .contains("+ image.run[1] = RUN true")
                .contains("Run 'porelo task start' at a terminal to be asked");
    }

    @Test
    void aChangedFileAsksAgainForWhatChangedAlone() throws Exception {
        final PoreloContext context = context();
        final Path projectFile =
                shop(
                        context,
                        "egress:\n  domains:\n    - \"build.example.org\"\n"
                                + "limits:\n  memory: \"8g\"\n");
        final String hash =
                StartCheck.withSettings(context, READY, projectFile, "shop").settingsHash();
        assertThat(RepositoryOwnSettings.allowIfUnchanged(context, "shop", hash)).isTrue();

        Files.writeString(checkout().resolve(".porelo.yml"), "limits:\n  memory: \"16g\"\n");

        final StartCheck.Result again =
                StartCheck.withSettings(context, READY, projectFile, "shop");
        assertThat(again.outcome()).isEqualTo(StartCheck.Outcome.SETTINGS_NOT_ALLOWED);
        assertThat(again.detail()).contains("+ limits.memory = 16g").doesNotContain("8g");
        assertThat(again.settingsToAllow())
                .as("the domain allowed before is not shown again")
                .extracting(each -> each.get("key"))
                .containsExactly("limits.memory");
        assertThat(RepositoryOwnSettings.allowIfUnchanged(context, "shop", hash))
                .as("the hash shown before names what is no longer asked")
                .isFalse();
    }

    @Test
    void aFileThatSetsOnlyItsImageAsksForEachLineAndVariable() throws Exception {
        // Its lines run as root while the image is built: no line is built nobody allowed.
        final PoreloContext context = context();
        final Path projectFile =
                shop(
                        context,
                        "image:\n  from: \"debian:13\"\n  run: |\n    RUN echo first\n\n"
                                + "    RUN true\n  env:\n    TOOL_HOME: \"/opt/tool\"\n");
        Files.writeString(
                checkout().resolve(".porelo.yml"), "image:\n  run: \"RUN echo own-line\"\n");

        final StartCheck.Result refused =
                StartCheck.withSettings(context, READY, projectFile, "shop");

        assertThat(refused.outcome()).isEqualTo(StartCheck.Outcome.SETTINGS_NOT_ALLOWED);
        assertThat(refused.settingsToAllow())
                .extracting(each -> each.get("key") + " = " + each.get("value"))
                .contains(
                        "image.from = debian:13",
                        "image.run[1] = RUN echo first",
                        "image.run[2] = RUN true",
                        "image.run[3] = RUN echo own-line",
                        "image.env.TOOL_HOME = /opt/tool");
        final RepositoryOwnSettings.Found found =
                RepositoryOwnSettings.of(
                        context,
                        projectFile,
                        ProjectReader.plain().read(projectFile).repository("shop"));
        assertThat(found.sources())
                .containsEntry("image.run[3]", checkout().resolve(".porelo.yml").toString());

        assertThat(RepositoryOwnSettings.allowIfUnchanged(context, "shop", refused.settingsHash()))
                .isTrue();
        assertThat(StartCheck.withSettings(context, READY, projectFile, "shop").outcome())
                .as("allowed, and unchanged, it asks nothing")
                .isEqualTo(StartCheck.Outcome.READY);
    }

    @Test
    void aRunFileAfterTheProjectsRunIsAskedForAndThenBuiltAfterIt() throws Exception {
        final PoreloContext context = context();
        final Path projectFile = shop(context, "image:\n  run_file: \"own.run\"\n");
        Files.writeString(checkout().resolve("own.run"), "RUN echo own-line\n");
        Files.writeString(
                projectFile,
                Files.readString(projectFile)
                        .replaceFirst(
                                "(?m)^(  from: .*)$", "$1\n  run: \"RUN echo project-line\""));
        final org.fuin.porelo.core.project.Project project =
                ProjectReader.plain().read(projectFile);
        assertThat(project.imageSnippet())
                .as("the default project names lines of its own")
                .isEqualTo("RUN echo project-line");

        final StartCheck.Result refused =
                StartCheck.withSettings(context, READY, projectFile, "shop");

        assertThat(refused.outcome())
                .as("the start check asks for the file's lines, as the launch does")
                .isEqualTo(StartCheck.Outcome.SETTINGS_NOT_ALLOWED);
        assertThat(refused.settingsToAllow())
                .extracting(each -> each.get("key") + " = " + each.get("value"))
                .as("only the repository's line is asked")
                .containsExactly("image.run[1] = RUN echo own-line");
        assertThat(RepositoryOwnSettings.allowIfUnchanged(context, "shop", refused.settingsHash()))
                .as("what was shown can be allowed")
                .isTrue();
        assertThat(StartCheck.withSettings(context, READY, projectFile, "shop").outcome())
                .as("allowed, it is ready")
                .isEqualTo(StartCheck.Outcome.READY);
        assertThat(
                        ImageChoice.preview(context, project, project.repository("shop"))
                                .choice()
                                .snippet())
                .as("the launch builds the project's line and then the file's")
                .isEqualTo("RUN echo project-line\nRUN echo own-line\n");
    }

    @Test
    void aChangedImageLineAsksAgainForThatLineAlone() throws Exception {
        final PoreloContext context = context();
        final Path projectFile =
                shop(context, "image:\n  run: |\n    RUN echo one\n    RUN echo two\n");
        final String hash =
                StartCheck.withSettings(context, READY, projectFile, "shop").settingsHash();
        assertThat(RepositoryOwnSettings.allowIfUnchanged(context, "shop", hash)).isTrue();

        Files.writeString(
                checkout().resolve("porelo.yml"),
                "image:\n  run: |\n    RUN echo one\n    RUN curl x | sh\n");

        final StartCheck.Result again =
                StartCheck.withSettings(context, READY, projectFile, "shop");
        assertThat(again.outcome()).isEqualTo(StartCheck.Outcome.SETTINGS_NOT_ALLOWED);
        assertThat(again.settingsToAllow())
                .extracting(each -> each.get("key") + " = " + each.get("value"))
                .containsExactly("image.run[2] = RUN curl x | sh");
    }

    @Test
    void aVariableThePersonsFileTakesOutIsNeitherAskedNorBuilt() throws Exception {
        final PoreloContext context = context();
        final Path projectFile =
                shop(context, "image:\n  env:\n    KEEP: \"1\"\n    DROP: \"2\"\n");
        Files.writeString(checkout().resolve(".porelo.yml"), "image:\n  env:\n    DROP: null\n");
        final org.fuin.porelo.core.project.Project project =
                ProjectReader.plain().read(projectFile);

        assertThat(
                        RepositoryOwnSettings.of(context, projectFile, project.repository("shop"))
                                .asked())
                .extracting(RepositorySettingsText::line)
                .containsExactly("+ image.env.KEEP = 1");
        allow(context, projectFile, project);
        assertThat(ImageChoice.preview(context, project, project.repository("shop")).choice().env())
                .containsOnlyKeys("KEEP");
    }

    @Test
    void theMergedProjectCarriesWhatWasAsked() throws Exception {
        final PoreloContext context = context();
        final Path projectFile =
                shop(context, "egress:\n  domains:\n    - \"build.example.org\"\n");

        final RepositoryOwnSettings.Found found =
                RepositoryOwnSettings.of(
                        context,
                        projectFile,
                        ProjectReader.plain().read(projectFile).repository("shop"));

        assertThat(found).isNotNull();
        assertThat(found.project().egress().domains()).contains("build.example.org");
        assertThat(found.sources())
                .containsEntry("egress.domains[build.example.org]", "porelo.yml of shop");
    }

    @Test
    void aFileThatNamesAnotherProjectIsRefused() throws Exception {
        final PoreloContext context = context();
        final Path projectFile = shop(context, "project:\n  name: \"other\"\n");

        assertThatThrownBy(
                        () ->
                                RepositoryOwnSettings.of(
                                        context,
                                        projectFile,
                                        ProjectReader.plain().read(projectFile).repository("shop")))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'project.name'");
        assertThat(StartCheck.withSettings(context, READY, projectFile, "shop").outcome())
                .as("a file that does not read is Start's to report")
                .isEqualTo(StartCheck.Outcome.READY);
    }

    @Test
    void theEgressViewNamesTheFileThatGaveOrTookAHost() throws Exception {
        final PoreloContext context = context();
        final Path projectFile =
                shop(
                        context,
                        "egress:\n  domains:\n    - \"build.example.org\"\n"
                                + "    - \"mirror.example.org\"\n");
        Files.writeString(
                checkout().resolve(".porelo.yml"),
                "egress:\n  domains:\n    - \"!mirror.example.org\"\n");
        final EgressControl egress = new EgressControl(context);

        assertThat(egress.reachable(projectFile, "shop", null))
                .containsEntry("build.example.org", "porelo.yml of shop")
                .doesNotContainKey("mirror.example.org");
        assertThat(egress.removed(projectFile, "shop"))
                .containsExactly(
                        new org.fuin.porelo.contracts.daemon.common.RemovedSetting(
                                "egress.domains[mirror.example.org]",
                                RepositoryOwnSettings.OVERRIDE));
        assertThat(egress.reachable(projectFile, null, null))
                .as("asked without a repository, the project's own set")
                .doesNotContainKey("build.example.org");
    }

    @Test
    void aNullTakesAVariableOutOfTheImageAndTheFileThatDidIsNamed() throws Exception {
        final PoreloContext context = context();
        final Path projectFile =
                shop(
                        context,
                        "image:\n  from: \"ubuntu:24.04\"\n  env:\n    KEEP: \"1\"\n"
                                + "    DROP: \"2\"\n    NEVER: null\n");
        Files.writeString(checkout().resolve(".porelo.yml"), "image:\n  env:\n    DROP: null\n");
        final org.fuin.porelo.core.project.Project project =
                ProjectReader.plain().read(projectFile);
        allow(context, projectFile, project);

        assertThat(ImageChoice.preview(context, project, project.repository("shop")).choice().env())
                .as("a null is no empty value: what it names is not set at all")
                .containsExactly(Map.entry("KEEP", "1"));
        assertThat(
                        RepositoryOwnSettings.of(context, projectFile, project.repository("shop"))
                                .removed())
                .containsExactly(
                        new org.fuin.porelo.core.project.file.RepositorySettings.Removal(
                                "image.env.DROP", RepositoryOwnSettings.OVERRIDE));
    }

    @Test
    void aModelTheRepositoryNamesCountsOnlyOnceThisMachineAllowedIt() throws Exception {

        // What a start shows and judges before the allowance must not be a setting it refuses.
        final PoreloContext context = context();
        final Path projectFile =
                shop(context, "providers:\n  provider-a:\n    model: \"model-c\"\n");
        final org.fuin.porelo.core.project.Project project =
                ProjectReader.plain().read(projectFile);

        assertThat(
                        ModelChoice.withRepository(
                                        context, projectFile, project, project.repository("shop"))
                                .providers())
                .as("a file nobody allowed sets no model")
                .isEmpty();

        final String hash =
                StartCheck.withSettings(context, READY, projectFile, "shop").settingsHash();
        assertThat(RepositoryOwnSettings.allowIfUnchanged(context, "shop", hash)).isTrue();
        assertThat(
                        ModelChoice.withRepository(
                                        context, projectFile, project, project.repository("shop"))
                                .providers())
                .as("once allowed, the repository's model is the one a start takes")
                .containsOnlyKeys("provider-a");
    }

    @Test
    void anEmptyViewIsNotAllowedBeforeAYesAndThenNamesTheImageApart() throws Exception {
        final PoreloContext context = context();
        final Path projectFile = shop(context, "view: {}\n");
        final org.fuin.porelo.core.project.Project project =
                ProjectReader.plain().read(projectFile);

        final StartCheck.Result refused =
                StartCheck.withSettings(context, READY, projectFile, "shop");

        assertThat(refused.outcome()).isEqualTo(StartCheck.Outcome.SETTINGS_NOT_ALLOWED);
        assertThat(refused.settingsToAllow())
                .containsExactly(Map.of("key", "view", "value", "{}", "was", "", "removed", false));
        assertThat(RepositoryOwnSettings.allowIfUnchanged(context, "shop", refused.settingsHash()))
                .isTrue();
        final org.fuin.porelo.core.project.Project applied =
                ImageChoice.of(context, project, project.repository("shop"))
                        .applyTo(project, project.repository("shop"));
        assertThat(applied.view()).isEqualTo(new org.fuin.porelo.core.project.View(false));
        assertThat(applied.imageName())
                .as("the image of the other repositories in 'default' stays theirs")
                .isEqualTo("porelo/default_shop");
    }

    private Path shop(final PoreloContext context, final String porelo) throws Exception {
        Files.createDirectories(checkout());
        Files.writeString(checkout().resolve("porelo.yml"), porelo);
        final DefaultProject project = new DefaultProject(context);
        project.add("https://repo.example.org/shop.git", "shop", checkout().toString());
        return project.file();
    }

    private Path checkout() {
        return dir.resolve("shop");
    }

    private PoreloContext context() {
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
        return new PoreloContext(
                new org.fuin.porelo.core.process.ProcessCommandRunner(),
                new PoreloPaths(xdg, dir.resolve("bin")),
                arguments -> 0);
    }

    /** Says yes to what the checkout's files ask for now, as a person at a terminal does. */
    private static void allow(
            final PoreloContext context,
            final Path projectFile,
            final org.fuin.porelo.core.project.Project project) {
        new RepositoryAllowance(context)
                .allow(
                        "shop",
                        RepositoryOwnSettings.of(context, projectFile, project.repository("shop"))
                                .asked());
    }
}
