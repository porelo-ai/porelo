package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;

/** List parameters, upper-case names and the commit trailers a project declares. */
class ProjectListParametersTest {

    private static final String HEAD =
            """
            project:
              name: "acme"
              security_class: "guarded"
            image:
              from: "ubuntu:24.04"
            """;

    private static Project read(final String rest) {
        return ProjectReader.read(new StringReader(HEAD + rest), "project.yml");
    }

    private static final String DECLARED =
            """
            parameters:
              CUSTOMER:
                list: true
                pattern: "[a-z]+"
              region:
                values: [eu, us]
            commits:
              trailers:
                Customer: '{CUSTOMER}'
                Region: '{region}'
            """;

    @Test
    void aNameMayHoldUpperCaseLettersAndLowerCaseStaysAllowed() {
        final Parameters parameters = read(DECLARED).parameters();

        assertThat(parameters.declared()).containsOnlyKeys("CUSTOMER", "region");
        assertThat(parameters.declared().get("CUSTOMER").list()).isTrue();
        assertThat(parameters.declared().get("CUSTOMER").env()).isEqualTo("PORELO_PARAM_CUSTOMER");
    }

    @Test
    void twoNamesOnOneVariableAreRefusedNamingIt() {
        assertThatThrownBy(
                        () ->
                                read(
                                        """
                                        parameters:
                                          CUSTOMER: {}
                                          customer: {}
                                        """))
                .hasMessageContaining("PORELO_PARAM_CUSTOMER");
    }

    @Test
    void aListTakesOneToSixteenValuesEachOnceAndAnyOtherExactlyOne() {
        final Parameters parameters = read(DECLARED).parameters();
        final Parameter list = parameters.declared().get("CUSTOMER");
        final Parameter single = parameters.declared().get("region");

        assertThat(list.refusal(List.of("a", "b"))).isNull();
        assertThat(list.refusal(List.of())).contains("no value");
        assertThat(list.refusal(List.of("a", "a"))).contains("names 'a' twice");
        assertThat(
                        list.refusal(
                                java.util.stream.IntStream.range(0, 17)
                                        .mapToObj(i -> "v")
                                        .toList()))
                .isNotNull();
        assertThat(single.refusal(List.of("eu", "us"))).contains("is no list and takes one value");
        assertThat(single.refusal(List.of("eu"))).isNull();
        assertThat(list.refusal(List.of("a\nb"))).contains("control character");
    }

    @Test
    void aListValueIsCheckedAgainstTheDeclarationOnItsOwn() {
        final Parameters parameters = read(DECLARED).parameters();

        assertThatThrownBy(
                        () ->
                                parameters.resolve(
                                        Map.of(
                                                "CUSTOMER",
                                                new Parameters.Given(
                                                        List.of("a", "B"), "command line"))))
                .hasMessageContaining("[a-z]+");
    }

    @Test
    void aListsValuesReachTheTaskAsOneTextJoinedByNewlines() {
        assertThat(new Parameters.Given(List.of("a", "b"), "command line").joined())
                .isEqualTo("a\nb");
    }

    @Test
    void aDefaultOfAListParameterIsAListAndOtherwiseOneValue() {
        final Project project =
                read(
                        """
                        parameters:
                          CUSTOMER:
                            list: true
                            default: [a, b]
                          one:
                            default: x
                        """);

        assertThat(project.parameters().declared().get("CUSTOMER").defaultValues())
                .containsExactly("a", "b");
        assertThat(project.parameters().declared().get("one").defaultValues()).containsExactly("x");
        assertThatThrownBy(
                        () ->
                                read(
                                        """
                                        parameters:
                                          one:
                                            default: [x, y]
                                        """))
                .hasMessageContaining("parameters.one.default");
    }

    @Test
    void trailersAreFilledOncePerValueOfTheListTheyNameAndNotAtAllWithoutAValue() {
        final Project project = read(DECLARED);
        final Map<String, Parameters.Given> values =
                project.parameters()
                        .resolve(
                                Map.of(
                                        "CUSTOMER",
                                        new Parameters.Given(List.of("a", "b"), "command line")));

        assertThat(project.commits().filled(project.parameters(), values, "fix", "acme", "web"))
                .as("Region has no value and is not filled")
                .containsOnlyKeys("Customer")
                .containsEntry("Customer", List.of("a", "b"));
    }

    @Test
    void aTrailerWithNoParameterValueAtAllIsNotCheckedAndOneWithFixedPlacesIsFilled() {
        final Project project =
                read(
                        """
                        commits:
                          trailers:
                            Task: '{project}/{task}'
                        """);

        assertThat(project.commits().filled(project.parameters(), Map.of(), "fix", "acme", "web"))
                .containsEntry("Task", List.of("acme/fix"));
    }

    @Test
    void aFilledValueThatIsNotOneLineIsRefusedNamingTheTrailer() {
        final Project project =
                read(
                        """
                        parameters:
                          note: {}
                        commits:
                          trailers:
                            Note: '{note}'
                        """);

        assertThatThrownBy(
                        () ->
                                project.commits()
                                        .filled(
                                                project.parameters(),
                                                Map.of(
                                                        "note",
                                                        new Parameters.Given("a\nb", "test")),
                                                "fix",
                                                "acme",
                                                "web"))
                .hasMessageContaining("trailer 'Note'");
    }

    @Test
    void aProjectFileNamingTwoListsInOneTrailerOrAnUndeclaredPlaceIsRefused() {
        final String lists =
                """
                parameters:
                  A: {list: true}
                  B: {list: true}
                commits:
                  trailers:
                    Both: '{A} {B}'
                """;
        assertThatThrownBy(() -> read(lists)).hasMessageContaining("more than one list");
        assertThatThrownBy(
                        () ->
                                read(
                                        """
                                        commits:
                                          trailers:
                                            X: '{nothing}'
                                        """))
                .hasMessageContaining("'commits.trailers.X'")
                .hasMessageContaining("{nothing}");
    }

    @Test
    void moreThanSixteenTrailersOrABadNameAreRefused() {
        final StringBuilder many = new StringBuilder("commits:\n  trailers:\n");
        for (int i = 0; i < 17; i++) {
            many.append("    T").append(i).append(": 'x'\n");
        }
        assertThatThrownBy(() -> read(many.toString())).hasMessageContaining("more than 16");
        assertThatThrownBy(
                        () ->
                                read(
                                        """
                                        commits:
                                          trailers:
                                            'bad name': 'x'
                                        """))
                .hasMessageContaining("is no trailer name");
    }

    @Test
    void aBranchTemplateNamingAListParameterIsRefusedWhenTheFileIsRead() {
        assertThatThrownBy(
                        () ->
                                read(
                                        """
                                        parameters:
                                          CUSTOMER: {list: true}
                                        branch:
                                          template: 'f/{CUSTOMER}'
                                          pattern: 'f/.*'
                                        """))
                .hasMessageContaining("branch.template")
                .hasMessageContaining("list parameter");
    }

    @Test
    void aPlaceMayNameUpperCaseParameters() {
        final Project project =
                read(
                        """
                        parameters:
                          CUSTOMER: {}
                        """);

        assertThat(
                        project.parameters()
                                .fill(
                                        "x/{CUSTOMER}",
                                        Map.of("CUSTOMER", new Parameters.Given("7", "test")),
                                        "t",
                                        "acme",
                                        "web"))
                .isEqualTo("x/7");
    }

    @Test
    void aBranchTemplateMayNameAnUpperCasePlaceholder() {
        final Project project =
                read(
                        """
                        parameters:
                          TICKET: {}
                        branch:
                          template: 'f/{TICKET}'
                          pattern: '^f/.+$'
                        """);

        assertThat(project.branch().template()).isEqualTo("f/{TICKET}");
        assertThat(
                        project.parameters()
                                .fill(
                                        project.branch().template(),
                                        Map.of("TICKET", new Parameters.Given("7", "test")),
                                        "t",
                                        "acme",
                                        "web"))
                .isEqualTo("f/7");
    }

    @Test
    void oneValueRuleHoldsForTheStartsFillingAndTheGatesCheck() {
        for (final String bad :
                List.of("", " a", "a ", "a\u0085b", "a\u009fb", "a\tb", "a\nb", "a\u007fb")) {
            assertThat(CommitTrailers.refusal("Key", bad)).as("'%s'", bad).isNotNull();
        }
        assertThat(CommitTrailers.refusal("Key", "a b")).isNull();
        final Project project =
                read(
                        """
                        parameters:
                          note: {}
                        commits:
                          trailers:
                            Note: '{note}'
                        """);
        for (final String bad : List.of(" a", "a ", "a\u0085b", "a\u009fb")) {
            assertThatThrownBy(
                            () ->
                                    project.commits()
                                            .filled(
                                                    project.parameters(),
                                                    Map.of(
                                                            "note",
                                                            new Parameters.Given(bad, "test")),
                                                    "t",
                                                    "acme",
                                                    "web"))
                    .as("'%s'", bad)
                    .hasMessageContaining("trailer 'Note'");
        }
    }
}
