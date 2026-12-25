package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.project.file.ProjectFile;
import org.fuin.porelo.core.project.file.ProjectFileReader;
import org.fuin.porelo.core.project.file.ProjectFileWriter;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.core.project.file.RepositorySettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests for {@code project.runtime}: whose kernel a project's tasks run on. */
class TaskRuntimeSettingTest {

    private static final String GVISOR = "  runtime: \"gvisor\"\n";

    private static String file(final String securityClass, final String project) {
        return "project:\n  name: \"p\"\n  security_class: \""
                + securityClass
                + "\"\n"
                + ("online".equals(securityClass)
                        ? "  central: \"git@forge.example:acme/p.git\"\n"
                        : "")
                + project
                + "image:\n  from: \"ubuntu:24.04\"\n";
    }

    private static Project read(final String securityClass, final String project) {
        return ProjectReader.read(new StringReader(file(securityClass, project)), "project.yml");
    }

    @Test
    void aFileWithoutTheKeyIsStandardAndIsWrittenWithoutIt() {
        final ProjectFile file =
                ProjectFileReader.read(new StringReader(file("offline", "")), "project.yml");

        assertThat(read("offline", "").runtime()).isEqualTo(TaskRuntime.STANDARD);
        assertThat(ProjectFileWriter.write(file)).doesNotContain("runtime");
    }

    @ParameterizedTest
    @ValueSource(strings = {"offline", "guarded", "online"})
    void everyClassMayNameTheStandardRuntime(final String securityClass) {
        assertThat(read(securityClass, "  runtime: \"standard\"\n").runtime())
                .isEqualTo(TaskRuntime.STANDARD);
    }

    @Test
    void anOfflineProjectMayNameGvisorAndEveryCopyOfItKeepsIt() {
        final Project project = read("offline", GVISOR);

        assertThat(project.runtime()).isEqualTo(TaskRuntime.GVISOR);
        assertThat(project.toBuilder().build()).isEqualTo(project);
        assertThat(project.forImage("debian:13", null, "backend").runtime())
                .isEqualTo(TaskRuntime.GVISOR);
    }

    @Test
    void aFileThatNamesGvisorStillDoesAfterItIsWrittenAndRead() {
        final ProjectFile file =
                ProjectFileReader.read(new StringReader(file("offline", GVISOR)), "project.yml");

        final String written = ProjectFileWriter.write(file);

        assertThat(ProjectFileReader.read(new StringReader(written), "project.yml"))
                .isEqualTo(file);
        assertThat(ProjectReader.read(new StringReader(written), "project.yml").runtime())
                .isEqualTo(TaskRuntime.GVISOR);
    }

    @ParameterizedTest
    @ValueSource(strings = {"guarded", "online"})
    void gvisorIsRefusedForEveryOtherClass(final String securityClass) {
        assertThatThrownBy(() -> read(securityClass, GVISOR))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("Project 'p' is " + securityClass)
                .hasMessageContaining("'project.runtime'")
                .hasMessageContaining("gvisor")
                .hasMessageContaining("offline");
    }

    @Test
    void theProjectItselfRefusesGvisorForAnotherClass() {
        final Project.Builder guarded = read("guarded", "").toBuilder().runtime(TaskRuntime.GVISOR);

        assertThatThrownBy(guarded::build)
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("Project 'p' is guarded")
                .hasMessageContaining("'project.runtime'");
    }

    @ParameterizedTest
    @ValueSource(strings = {"runc", "GVISOR", ""})
    void anUnknownValueIsRefusedNamingTheTwoThatExist(final String value) {
        assertThatThrownBy(() -> read("offline", "  runtime: \"" + value + "\"\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining(
                        "'project.runtime' is standard or gvisor, not '" + value + "'");
    }

    @ParameterizedTest
    @ValueSource(strings = {"standard", "gvisor"})
    void aRepositorysOwnFileCannotSayIt(final String value) {
        // The repository is what the agent pushes to: it would otherwise choose its own kernel.
        assertThatThrownBy(
                        () ->
                                ProjectReader.plain()
                                        .read(
                                                new StringReader(
                                                        file("offline", GVISOR)
                                                                + "repositories:\n  shop: {}\n"),
                                                "project.yml",
                                                SnippetFiles.beside(Path.of("project.yml")),
                                                List.of(
                                                        new RepositorySettings.Layer(
                                                                "porelo.yml of shop",
                                                                "project:\n  runtime: \""
                                                                        + value
                                                                        + "\"\n"))))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("porelo.yml of shop")
                .hasMessageContaining("'project.runtime' is the project's to say");
    }

    @Test
    void theDescribedKeyNamesTheWordsTheReaderTakes() {
        assertThat(ProjectReader.keys())
                .filteredOn(each -> each.section().equals("project"))
                .filteredOn(each -> each.name().equals("runtime"))
                .singleElement()
                .satisfies(
                        each -> {
                            assertThat(each.values()).containsExactly("standard", "gvisor");
                            assertThat(each.defaultValue()).isEqualTo("standard");
                            assertThat(each.required()).isFalse();
                        });
    }
}
