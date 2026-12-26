package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What a start says and does about sources that moved past the person's checkout. */
class MovedSourcesOfferTest {

    private static final String REMOTE = "https://forge.example/acme/app.git";

    @TempDir Path dir;

    private final StringWriter said = new StringWriter();

    private final List<String> asked = new ArrayList<>();

    private final List<List<String>> pulled = new ArrayList<>();

    private List<String> moved = List.of("lib");

    private boolean pulls = true;

    private Path checkout;

    @BeforeEach
    void aCheckout() throws Exception {
        checkout = Files.createDirectories(dir.resolve("app"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"y", "Yes", " y "})
    void aYesPullsWhatMovedAndTheStartGoesOn(final String answer) throws Exception {
        moved = List.of("lib", "vendor/docs");

        assertThat(goesOn("guarded", checkout.toString(), answer)).isTrue();

        assertThat(pulled).containsExactly(List.of("lib", "vendor/docs"));
        assertThat(asked)
                .singleElement()
                .asString()
                .contains("'lib', 'vendor/docs'")
                .contains("newer commits")
                .endsWith("[y/N]");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "n", "no", "later"})
    void anythingElsePullsNothingAndTheStartGoesOn(final String answer) throws Exception {
        assertThat(goesOn("guarded", checkout.toString(), answer)).isTrue();

        assertThat(pulled).isEmpty();
        assertThat(asked).hasSize(1);
    }

    @Test
    void whereNobodyAnswersTheCommandIsNamedAndTheStartGoesOn() throws Exception {
        assertThat(goesOn("guarded", checkout.toString(), null)).isTrue();

        assertThat(pulled).isEmpty();
        assertThat(said.toString())
                .startsWith("porelo: 'lib': its source has newer commits")
                .contains("porelo task subtrees pull -C '" + checkout + "' 'lib'");
    }

    @Test
    void aPullAskedForThatFailsEndsTheStart() throws Exception {
        pulls = false;

        assertThat(goesOn("guarded", checkout.toString(), "y")).isFalse();
    }

    @Test
    void whereTheTaskStartsFromAnUpstreamThePullIsNamedWithThePushAndNotAsked() throws Exception {
        assertThat(
                        offer("y")
                                .goesOn(
                                        PoreloContext.UNSET,
                                        project("guarded", checkout.toString()),
                                        new Repository("app", REMOTE, ""),
                                        new TaskBase("main", "CHECKOUT", checkout)))
                .isTrue();

        assertThat(asked).isEmpty();
        assertThat(pulled).isEmpty();
        assertThat(said.toString())
                .contains("porelo task subtrees pull -C")
                .contains("push the branch first");
    }

    @Test
    void whereARepositoryHasNoUpstreamTheMirrorFollowsTheCheckoutAndThePullIsOffered()
            throws Exception {
        assertThat(
                        offer("y")
                                .goesOn(
                                        PoreloContext.UNSET,
                                        project("guarded", checkout.toString()),
                                        new Repository("app", null, ""),
                                        new TaskBase("main", "CHECKOUT", checkout)))
                .isTrue();

        assertThat(pulled).containsExactly(List.of("lib"));
    }

    @Test
    void nothingIsSaidWhereNothingMoved() throws Exception {
        moved = List.of();

        assertThat(goesOn("guarded", checkout.toString(), "y")).isTrue();

        assertThat(asked).isEmpty();
        assertThat(said.toString()).isEmpty();
    }

    @Test
    void anOfflineProjectAsksNoSource() throws Exception {
        assertThat(goesOn("offline", checkout.toString(), "y")).isTrue();

        assertThat(asked).isEmpty();
        assertThat(pulled).isEmpty();
    }

    @Test
    void aStartFromANamedBranchOrWithoutOneAsksNothing() throws Exception {
        final Project project = project("guarded", checkout.toString());

        assertThat(offer("y").goesOn(PoreloContext.UNSET, project, repository(project), null))
                .isTrue();
        assertThat(
                        offer("y")
                                .goesOn(
                                        PoreloContext.UNSET,
                                        project,
                                        repository(project),
                                        TaskBase.named("main")))
                .isTrue();

        assertThat(asked).isEmpty();
    }

    private boolean goesOn(final String securityClass, final String upstream, final String answer)
            throws Exception {
        final Project project = project(securityClass, upstream);
        return offer(answer)
                .goesOn(
                        PoreloContext.UNSET,
                        project,
                        repository(project),
                        new TaskBase("main", "CHECKOUT", checkout));
    }

    private MovedSourcesOffer offer(final String answer) {
        final Offer.Asker asker =
                question -> {
                    if (answer != null) {
                        asked.add(question);
                    }
                    return answer;
                };
        return new MovedSourcesOffer(
                new MovedSources() {
                    @Override
                    public List<String> moved(final PoreloContext context, final Path at) {
                        assertThat(at).isEqualTo(checkout);
                        return moved;
                    }

                    @Override
                    public boolean pull(
                            final PoreloContext context,
                            final Path at,
                            final List<String> directories,
                            final PrintWriter out) {
                        pulled.add(directories);
                        return pulls;
                    }
                },
                asker,
                new PrintWriter(said, true));
    }

    private static Repository repository(final Project project) {
        return project.allRepositories().getFirst();
    }

    private Project project(final String securityClass, final String upstream) throws Exception {
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: shop
                  security_class: %s
                image:
                  from: ubuntu:24.04
                repositories:
                  app:
                    %s
                """
                        .formatted(
                                securityClass,
                                // An offline project takes no address at all.
                                securityClass.equals("offline")
                                        ? "nickname: App"
                                        : "upstream: \"" + upstream + "\""));
        return ProjectReader.read(new java.io.StringReader(Files.readString(file)), "project.yml");
    }
}
