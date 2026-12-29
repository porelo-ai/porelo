package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.project.file.ProjectFileReader;
import org.fuin.porelo.core.project.file.ProjectFileWriter;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.core.project.file.ProjectReader.WithRepository;
import org.fuin.porelo.core.project.file.RepositorySettings;
import org.fuin.porelo.core.project.file.RepositorySettings.Asked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@code view}: whether a project's tasks have a virtual screen, and that a repository
 * never brings one unasked.
 */
class ViewSettingTest {

    private static final String PROJECT =
            """
            project:
              name: "p"
              security_class: "guarded"
            image:
              from: "ubuntu:24.04"
            repositories:
              shop: {}
            """;

    @Test
    void theSectionAloneAsksForAViewAndABrowserOnlyWhenItSaysSo() {
        assertThat(read("view: {}\n").view()).isEqualTo(new View(false));
        assertThat(read("view:\n  browser: false\n").view()).isEqualTo(new View(false));
        assertThat(read("view:\n  browser: true\n").view()).isEqualTo(new View(true));
        assertThat(read("view:\n").view()).as("a null value asks for none").isNull();
        assertThat(read("").view()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"view: true\n", "view: []\n", "view:\n  browser: \"often\"\n"})
    void aValueOfAnotherTypeIsRefused(final String view) {
        assertThatThrownBy(() -> read(view))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'view")
                .hasMessageNotContaining("not a setting");
    }

    @Test
    void aKeyItDoesNotHoldIsRefusedByItsPath() {
        assertThatThrownBy(() -> read("view:\n  password: \"marker\"\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("project.yml:9: 'view.password' is not a setting");
    }

    @ParameterizedTest
    @ValueSource(strings = {"view: {}\n", "view:\n  browser: true\n", "view:\n  browser: false\n"})
    void aFileWithItIsWrittenAsItWasRead(final String view) {
        final var file =
                ProjectFileReader.read(new StringReader(PROJECT + view), "project.yml", null);

        final String written = ProjectFileWriter.write(file);

        assertThat(written).contains("view:");
        assertThat(ProjectFileReader.read(new StringReader(written), "written", null))
                .isEqualTo(file);
    }

    @Test
    void aRepositorysEmptyViewIsAskedForAndNoOtherEmptySectionIs() {
        final WithRepository read = merged("", "egress: {}\nlimits: {}\nview: {}\n");

        assertThat(read.project().view()).isEqualTo(new View(false));
        assertThat(read.asked())
                .as("a screen nobody was asked about is one nobody allowed")
                .containsExactly(new Asked("view", "{}", "", false));
        assertThat(read.sources()).containsEntry("view", "porelo.yml of shop");
    }

    @Test
    void aRepositorysBrowserIsAskedForBesideTheView() {
        assertThat(merged("", "view:\n  browser: true\n").asked())
                .containsExactly(
                        new Asked("view", "{}", "", false),
                        new Asked("view.browser", "true", "", false));
        assertThat(merged("view: {}\n", "view:\n  browser: true\n").asked())
                .as("a view the project has is not asked for again")
                .containsExactly(new Asked("view.browser", "true", "", false));
        assertThat(merged("view:\n  browser: true\n", "view: {}\n").asked()).isEmpty();
    }

    @Test
    void aViewTakenAwayWithNullIsAskedForAsARemoval() {
        final WithRepository read = merged("view:\n  browser: true\n", "view: null\n");

        assertThat(read.project().view()).isNull();
        assertThat(read.asked())
                .containsExactly(
                        new Asked("view", "", "{}", true),
                        new Asked("view.browser", "", "true", true));
    }

    private static Project read(final String view) {
        return ProjectReader.read(new StringReader(PROJECT + view), "project.yml");
    }

    private static WithRepository merged(final String project, final String repository) {
        return ProjectReader.plain()
                .read(
                        new StringReader(PROJECT + project),
                        "project.yml",
                        SnippetFiles.beside(Path.of("project.yml")),
                        List.of(new RepositorySettings.Layer("porelo.yml of shop", repository)));
    }
}
