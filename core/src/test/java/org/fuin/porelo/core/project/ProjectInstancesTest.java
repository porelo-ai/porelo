package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import org.fuin.porelo.core.project.file.ProjectFileReader;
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

    // Harm: a start cannot read its order from a tracker the project does not name.
    @Test
    void namesTheIssueTrackerItsTasksReadTheirOrderFrom() {
        final Project project =
                read(
                        """
                        issues:
                          adapter: "jira"
                          address: "https://tracker.example/"
                          credential: "robin-tracker"
                          scope: "PROJ"
                        """);

        assertThat(project.issues())
                .isEqualTo(
                        new IssuesInstance(
                                "jira", "https://tracker.example/", "robin-tracker", "PROJ"));
        assertThat(read("").issues()).isNull();
    }

    @Test
    void refusesAnIssueTrackerWithoutItsAdapterAddressOrScopeByName() {
        assertThatThrownBy(
                        () -> read("issues:\n  address: \"https://t.example/\"\n  scope: \"P\"\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'issues.adapter' must name an adapter");
        assertThatThrownBy(
                        () ->
                                read(
                                        "issues:\n  adapter: \"jira\"\n  address: \"https://t.example/x\"\n  scope: \"P\"\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'issues.address' must be the instance's");
        assertThatThrownBy(
                        () ->
                                read(
                                        "issues:\n  adapter: \"jira\"\n  address: \"https://t.example/\"\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'issues.scope' names the tracker's container");
        assertThatThrownBy(
                        () ->
                                read(
                                        "issues:\n  adapter: \"jira\"\n  address: \"https://t.example/\"\n  scope: \"P\"\n  comments: \"trusted\"\n"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("issues.comments");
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
                          adapter: "github"
                          address: "https://github.com/"
                          credential: "robin-github"
                        """;
        final var file = ProjectFileReader.read(new StringReader(text), "test.yml");
        final String written = org.fuin.porelo.core.project.file.ProjectFileWriter.write(file);

        final var again = ProjectFileReader.read(new StringReader(written), "again.yml");
        assertThat(again.git()).isEqualTo(file.git());
        assertThat(again.reviews()).isEqualTo(file.reviews());
    }
}
