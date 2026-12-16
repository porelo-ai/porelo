package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.util.List;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;

/** The CI paths a project file names reach the ranking, and the ranking holds none of its own. */
class ReviewRankingProjectFileTest {

    private static final String PROJECT =
            """
            project:
              name: "uc"
              security_class: "online"
              upstream: "git@forge.example:example/uc.git"
            image:
              from: "ubuntu:24.04"
            """;

    private static final String REVIEWS =
            """
            reviews:
              adapter: "acme"
              address: "https://forge.example/"
            """;

    private static ReviewRanking.Change modified(final String path) {
        return new ReviewRanking.Change(path, "M", "100644", "100644", 1, 1, 1, 1, false, "text");
    }

    private static List<String> ciPaths(final String more) {
        final Project project = ProjectReader.read(new StringReader(PROJECT + more), "test.yml");
        return project.reviews().ciPaths();
    }

    // Harm: a CI definition of a build system porelo has never heard of is reviewed as any other
    // file, or one porelo guessed at is flagged for a project that does not use it.
    @Test
    void aProjectListingAFileUnderCiPathsHasItRankedAsACiDefinitionAndWithoutTheEntryOrdinary() {
        final List<String> listed = ciPaths(REVIEWS + "  ci_paths: [\"Jenkinsfile\"]\n");
        final List<String> unlisted = ciPaths(REVIEWS);

        assertThat(ReviewRanking.rank(List.of(modified("Jenkinsfile")), listed).getFirst().rank())
                .as("named by the project file")
                .isEqualTo(ReviewRanking.Rank.DANGEROUS);
        assertThat(ReviewRanking.dangerByPath("Jenkinsfile", listed)).contains("CI definition");
        assertThat(ReviewRanking.rank(List.of(modified("Jenkinsfile")), unlisted).getFirst().rank())
                .as("not named by the project file")
                .isEqualTo(ReviewRanking.Rank.ORDINARY);
        assertThat(
                        ReviewRanking.rank(List.of(modified("Jenkinsfile")), List.<String>of())
                                .getFirst()
                                .rank())
                .as("no paths at all")
                .isEqualTo(ReviewRanking.Rank.ORDINARY);
    }
}
