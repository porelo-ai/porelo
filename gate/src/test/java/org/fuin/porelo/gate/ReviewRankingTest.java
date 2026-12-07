package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Tests for {@link ReviewRanking}: what a person reads first, without git. */
class ReviewRankingTest {

    private static final List<String> NO_CI = List.of();

    private static ReviewRanking.Change modified(String path) {
        return new ReviewRanking.Change(path, "M", "100644", "100644", 1, 1, 1, 1, false, "text");
    }

    @Test
    void namesTheKindsThatAreDangerousWhoeverMadeThem() {
        assertThat(ReviewRanking.dangerByPath("ci/build.yml", List.of("ci/")))
                .contains("CI definition");
        assertThat(ReviewRanking.dangerByPath("sub/pipeline.yml", List.of("pipeline.yml")))
                .contains("CI definition");
        assertThat(ReviewRanking.dangerByPath("services/api/pom.xml", NO_CI))
                .contains("build script");
        assertThat(ReviewRanking.dangerByPath("Makefile", NO_CI)).contains("build script");
        assertThat(ReviewRanking.dangerByPath("web/package-lock.json", NO_CI)).contains("lockfile");
        assertThat(ReviewRanking.dangerByPath("requirements-dev.txt", NO_CI)).contains("lockfile");
        assertThat(ReviewRanking.dangerByPath(".husky/pre-commit", NO_CI)).contains("checked out");
        assertThat(ReviewRanking.dangerByPath(".gitattributes", NO_CI)).contains("checked out");
        assertThat(ReviewRanking.dangerByPath("docker-compose.override.yml", NO_CI))
                .contains("build script");
        // The image it chooses is built as root outside the task's firewall: a task changing it
        // changes what the next task runs in.
        assertThat(ReviewRanking.dangerByPath("porelo.yml", NO_CI))
                .contains("image a task is built from");
        assertThat(ReviewRanking.dangerByPath(".porelo.yml", NO_CI))
                .contains("never to be checked in");
    }

    @Test
    void holdsNoCiNameOfItsOwn() {
        for (final String path :
                List.of(
                        ".github/workflows/ci.yml",
                        ".github/actions/x/action.yml",
                        ".gitlab/ci.yml",
                        ".gitlab-ci.yml",
                        "bitbucket-pipelines.yml",
                        ".circleci/config.yml",
                        ".buildkite/pipeline.yml",
                        ".woodpecker/a.yml",
                        "Jenkinsfile",
                        ".travis.yml",
                        "azure-pipelines.yml",
                        ".drone.yml",
                        ".woodpecker.yml",
                        "appveyor.yml",
                        ".cirrus.yml")) {
            assertThat(ReviewRanking.dangerByPath(path, NO_CI)).as(path).isNull();
        }
    }

    @Test
    void aWorkflowIsOrdinaryUnlessTheGivenPathsNameIt() {
        final ReviewRanking.Change workflow = modified(".github/workflows/ci.yml");

        assertThat(ReviewRanking.rank(List.of(workflow), NO_CI).getFirst().rank())
                .isEqualTo(ReviewRanking.Rank.ORDINARY);
        assertThat(
                        ReviewRanking.rank(List.of(workflow), List.of(".github/workflows/"))
                                .getFirst()
                                .rank())
                .isEqualTo(ReviewRanking.Rank.DANGEROUS);
    }

    @Test
    void ranksAPathAsCiOnlyWhenTheGivenPathsNameIt() {
        assertThat(ReviewRanking.dangerByPath("Jenkinsfile", List.of("Jenkinsfile")))
                .contains("CI definition");
        assertThat(ReviewRanking.dangerByPath("app/Jenkinsfile", List.of("Jenkinsfile")))
                .contains("CI definition");
        assertThat(ReviewRanking.dangerByPath("app/Jenkinsfile.txt", List.of("Jenkinsfile")))
                .isNull();
        assertThat(ReviewRanking.dangerByPath("x/.ci/run.yml", List.of(".ci/")))
                .contains("CI definition");
        assertThat(ReviewRanking.dangerByPath("a.ci/run.yml", List.of(".ci/"))).isNull();
        assertThat(ReviewRanking.dangerByPath("ci/run.yml", List.of("other/"))).isNull();
    }

    @Test
    void leavesAnOrdinaryFileOrdinary() {
        assertThat(ReviewRanking.dangerByPath("src/main/java/App.java", NO_CI)).isNull();
        assertThat(ReviewRanking.dangerByPath("docs/workflows.md", NO_CI)).isNull();
        assertThat(ReviewRanking.dangerByPath("my-pom.xml.txt", NO_CI)).isNull();
    }

    @Test
    void aFileMadeExecutableOrALinkIsDangerousWhereverItIs() {
        assertThat(
                        ReviewRanking.danger(
                                new ReviewRanking.Change(
                                        "tools/run",
                                        "M",
                                        "100644",
                                        "100755",
                                        0,
                                        0,
                                        0,
                                        0,
                                        false,
                                        "x"),
                                NO_CI))
                .isEqualTo("made executable");
        assertThat(
                        ReviewRanking.danger(
                                new ReviewRanking.Change(
                                        "data",
                                        "A",
                                        "000000",
                                        "120000",
                                        1,
                                        0,
                                        1,
                                        0,
                                        false,
                                        "/etc/passwd"),
                                NO_CI))
                .contains("symbolic link");
    }

    @Test
    void aDangerousFileIsNeverFiledAsReformattingOrGenerated() {
        // A workflow reformatted, or one that calls itself generated, is still a workflow.
        final List<ReviewRanking.File> files =
                ReviewRanking.rank(
                        List.of(
                                new ReviewRanking.Change(
                                        ".github/workflows/ci.yml",
                                        "M",
                                        "100644",
                                        "100644",
                                        3,
                                        3,
                                        3,
                                        3,
                                        true,
                                        "# DO NOT EDIT")),
                        List.of(".github/workflows/"));

        assertThat(files.getFirst().rank()).isEqualTo(ReviewRanking.Rank.DANGEROUS);
    }

    @Test
    void ordersDangerousThenOrdinaryThenGeneratedThenReformatting() {
        final List<ReviewRanking.File> files =
                ReviewRanking.rank(
                        List.of(
                                new ReviewRanking.Change(
                                        "a.txt", "M", "100644", "100644", 400, 400, 400, 400, true,
                                        "x"),
                                new ReviewRanking.Change(
                                        "b.js",
                                        "M",
                                        "100644",
                                        "100644",
                                        1,
                                        0,
                                        1,
                                        0,
                                        false,
                                        "/* @generated */"),
                                modified("c.txt"),
                                modified("go.mod")),
                        NO_CI);

        assertThat(files)
                .extracting(ReviewRanking.File::path)
                .containsExactly("go.mod", "c.txt", "b.js", "a.txt");
    }

    @Test
    void knowsTheGeneratedMarkersOfTheCommonGenerators() {
        // Dart's build_runner, measured: "// GENERATED CODE - DO NOT MODIFY BY HAND".
        for (final String head :
                List.of(
                        "// GENERATED CODE - DO NOT MODIFY BY HAND",
                        "// Code generated by x. DO NOT EDIT.",
                        "/* @generated */")) {
            assertThat(
                            ReviewRanking.rank(
                                            List.of(
                                                    new ReviewRanking.Change(
                                                            "lib/money.g.dart",
                                                            "A",
                                                            "000000",
                                                            "100644",
                                                            9,
                                                            0,
                                                            9,
                                                            0,
                                                            false,
                                                            head)),
                                            NO_CI)
                                    .getFirst()
                                    .rank())
                    .as(head)
                    .isEqualTo(ReviewRanking.Rank.GENERATED);
        }
    }

    @Test
    void aSignerListIsDangerousByKind() {
        // One line added, and it decides whose signatures are believed.
        assertThat(ReviewRanking.dangerByPath("allowed_signers", NO_CI)).contains("signer list");
        assertThat(ReviewRanking.dangerByPath("sub/allowed_signers", NO_CI))
                .contains("signer list");
    }
}
