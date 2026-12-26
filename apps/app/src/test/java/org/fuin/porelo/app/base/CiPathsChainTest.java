package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.fuin.porelo.app.account.ForgeFactsView;
import org.fuin.porelo.core.project.ServiceInstance;
import org.fuin.porelo.gate.ReviewRanking;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.junit.jupiter.api.Test;

/**
 * The CI paths a gate review ranks by come from the installed adapters' describe and the project's
 * review instance, through the list the review command builds.
 */
class CiPathsChainTest {

    private static final ForgeFactsView DECLARED =
            ForgeFactsView.of(
                    List.of(
                            new AdapterDescription(
                                            "acme", List.of(), List.of("https://forge.example/"))
                                    .withFacts(
                                            new ForgeFacts(
                                                    List.of(".ci/"),
                                                    List.of(),
                                                    null,
                                                    null,
                                                    List.of(),
                                                    null,
                                                    null,
                                                    null,
                                                    null,
                                                    null))));

    private static ServiceInstance reviews(final List<String> ciPaths) {
        return new ServiceInstance(
                "acme", "https://forge.example/", null, ServiceInstance.Comments.EXTENDED, ciPaths);
    }

    // Harm: a CI definition is reviewed as an ordinary file because its path was declared in one
    // place only, or a file is flagged that nobody declared.
    @Test
    void anAdaptersAndAProjectsCiPathsBothRankAChangeAsACiDefinitionAndOtherFilesAreOrdinary() {
        final List<String> ranked = DECLARED.ciPaths(reviews(List.of("Jenkinsfile")));

        assertThat(ReviewRanking.dangerByPath("x/.ci/run.yml", ranked))
                .as("declared by the adapter")
                .contains("CI definition");
        assertThat(ReviewRanking.dangerByPath("Jenkinsfile", ranked))
                .as("named by the project's reviews")
                .contains("CI definition");
        assertThat(ReviewRanking.dangerByPath("src/Main.java", ranked))
                .as("an ordinary file")
                .isNull();
        assertThat(ReviewRanking.dangerByPath("Jenkinsfile", DECLARED.ciPaths(reviews(List.of()))))
                .as("without the project's entry")
                .isNull();
    }
}
