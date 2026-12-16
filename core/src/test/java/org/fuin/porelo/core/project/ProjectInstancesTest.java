package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import org.fuin.porelo.core.project.file.ProjectFileReader;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;

class ProjectInstancesTest {

    private static final String PROJECT =
            """
            project:
              name: "uc"
              security_class: "online"
              upstream: "git@forge.example:example/uc.git"
            image:
              from: "ubuntu:24.04"
            """;

    private static Project read(final String more) {
        return ProjectReader.read(new StringReader(PROJECT + more), "test.yml");
    }

    // Harm: a project on a forge two adapters could serve cannot say which one reads it.
    @Test
    void namesTheInstanceItsGitAndItsReviewsAreAtAndTheCredentialAPersonSettled() {
        final Project project =
                read(
                        """
                        git:
                          adapter: "acme"
                          address: "https://forge.example/"
                        reviews:
                          adapter: "acme"
                          address: "https://forge.example/"
                          credential: "robin-forge"
                        """);

        assertThat(project.git())
                .isEqualTo(new ServiceInstance("acme", "https://forge.example/", null));
        assertThat(project.reviews())
                .isEqualTo(new ServiceInstance("acme", "https://forge.example/", "robin-forge"));
    }

    // Harm: a CI definition the project's forge adapter does not know is read as an ordinary file.
    @Test
    void namesTheCiPathsItsReviewsAreRankedDangerousBy() {
        final Project project =
                read(
                        """
                        reviews:
                          adapter: "acme"
                          address: "https://forge.example/"
                          ci_paths: ["Jenkinsfile", ".ci/"]
                        """);

        assertThat(project.reviews().ciPaths()).containsExactly("Jenkinsfile", ".ci/");
        assertThat(read("").reviews()).isNull();
    }

    @Test
    void aProjectNamingNeitherLeavesThemToItsUpstream() {
        final Project project = read("");

        assertThat(project.git()).isNull();
        assertThat(project.reviews()).isNull();
    }

    // Harm: a mistyped instance sends a credential somewhere nobody meant.
    @Test
    void refusesAnAddressThatIsNoInstancesAndAGitCredential() {
        assertThatThrownBy(
                        () ->
                                read(
                                        "git:\n  adapter: \"acme\"\n  address: \"https://forge.example/example/uc\"\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'git.address' must be the instance's");
        assertThatThrownBy(
                        () ->
                                read(
                                        "reviews:\n  adapter: \"acme\"\n  address: \"http://forge.example/\"\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'reviews.address' must be the instance's");
        assertThatThrownBy(
                        () ->
                                read(
                                        "git:\n  adapter: \"acme\"\n  address: \"https://forge.example/\"\n  credential: \"x\"\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("git.credential");
        assertThatThrownBy(() -> read("reviews:\n  address: \"https://forge.example/\"\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'reviews.adapter' must name an adapter");
    }

    @Test
    void aLoopbackForgeIsAnInstanceOverHttp() {
        assertThat(read("git:\n  adapter: \"acme\"\n  address: \"http://127.0.0.1:3000/\"\n").git())
                .isEqualTo(new ServiceInstance("acme", "http://127.0.0.1:3000/", null));
    }

    @Test
    void writesBothSectionsBackAsItReadThem() throws Exception {
        final String text =
                PROJECT
                        + """
                        git:
                          adapter: "acme"
                          address: "https://forge.example/"
                        reviews:
                          adapter: "forge-a"
                          address: "https://forge.example/"
                          credential: "robin-forge"
                        """;
        final var file = ProjectFileReader.read(new StringReader(text), "test.yml");
        final String written = org.fuin.porelo.core.project.file.ProjectFileWriter.write(file);

        final var again = ProjectFileReader.read(new StringReader(written), "again.yml");
        assertThat(again.git()).isEqualTo(file.git());
        assertThat(again.reviews()).isEqualTo(file.reviews());
    }
}
