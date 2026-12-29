package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Tests the one way a {@code Project} is built. */
class ProjectBuilderTest {

    private static final RecordComponent[] COMPONENTS = Project.class.getRecordComponents();

    /** A record with every component set to a value its default is not. */
    private static Project full() {
        return Project.builder()
                .name(FULL.name())
                .description(FULL.description())
                .securityClass(SecurityClass.GUARDED)
                .baseImage(FULL.baseImage())
                .imageSnippet(FULL.imageSnippet())
                .upstream(FULL.upstream())
                .limits(FULL.limits())
                .egress(FULL.egress())
                .packageSources(FULL.packageSources())
                .mail(FULL.mail())
                .repositories(FULL.repositories())
                .credentials(FULL.credentials())
                .builds(FULL.builds())
                .imageVariant("backend")
                .parameters(FULL.parameters())
                .nickname(FULL.nickname())
                .branch(FULL.branch())
                .review(FULL.review())
                .imageEnv(FULL.imageEnv())
                .baseBranch(FULL.baseBranch())
                .providers(FULL.providers())
                .shortName(FULL.shortName())
                .toolRepositories(FULL.toolRepositories())
                .extensions(FULL.extensions())
                .secrets(FULL.secrets())
                .git(FULL.git())
                .reviews(FULL.reviews())
                .commits(FULL.commits())
                .mcpServers(FULL.mcpServers())
                .containerImages(FULL.containerImages())
                .view(FULL.view())
                .build();
    }

    /** A builder given every required component and nothing else, but without the one named. */
    private static Project.Builder requiredBut(final String left) {
        final Project.Builder builder = Project.builder();
        final java.util.Map<String, Consumer<Project.Builder>> each =
                new java.util.LinkedHashMap<>();
        each.put("name", b -> b.name(FULL.name()));
        each.put("description", b -> b.description(FULL.description()));
        each.put("securityClass", b -> b.securityClass(SecurityClass.GUARDED));
        each.put("baseImage", b -> b.baseImage(FULL.baseImage()));
        each.put("imageSnippet", b -> b.imageSnippet(FULL.imageSnippet()));
        each.forEach(
                (name, set) -> {
                    if (!name.equals(left)) {
                        set.accept(builder);
                    }
                });
        return builder;
    }

    static List<String> required() {
        return Project.Builder.REQUIRED;
    }

    @Test
    void everyComponentHasASetterOfItsOwnNameAndType() throws NoSuchMethodException {
        for (final RecordComponent component : COMPONENTS) {
            assertThat(
                            Project.Builder.class
                                    .getMethod(component.getName(), component.getType())
                                    .getReturnType())
                    .as(component.getName())
                    .isEqualTo(Project.Builder.class);
        }
    }

    @Test
    void theRequiredComponentsAreTheOnesTheShortestFormDemanded() {
        assertThat(Arrays.stream(COMPONENTS).map(RecordComponent::getName).toList())
                .containsAll(Project.Builder.REQUIRED);
    }

    @Test
    void onlyTheRequiredComponentsGiveEveryOtherItsDefault() {
        assertThat(requiredBut("").build())
                .isEqualTo(
                        new Project(
                                FULL.name(),
                                FULL.description(),
                                SecurityClass.GUARDED,
                                FULL.baseImage(),
                                FULL.imageSnippet(),
                                null,
                                Limits.defaults(),
                                Egress.none(),
                                null,
                                Mail.none(),
                                java.util.List.of(),
                                java.util.Map.of(),
                                null,
                                null,
                                Parameters.none(),
                                null,
                                null,
                                Repository.REVIEW_OPTIONAL,
                                java.util.Map.of(),
                                null,
                                java.util.Map.of(),
                                null,
                                java.util.List.of(),
                                java.util.Map.of(),
                                Project.SECRETS_WARN,
                                null,
                                null,
                                CommitTrailers.NONE,
                                java.util.Map.of(),
                                TaskRuntime.STANDARD,
                                java.util.List.of(),
                                null));
    }

    @ParameterizedTest
    @MethodSource("required")
    void aRequiredComponentLeftOutFailsAtBuildNamingIt(final String left) {
        assertThatThrownBy(() -> requiredBut(left).build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Project is missing: " + left);
    }

    @Test
    void nullForANonNullComponentFailsAtItsSetter() {
        assertThatThrownBy(() -> Project.builder().name(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("name");
        assertThatThrownBy(() -> Project.builder().description(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("description");
        assertThatThrownBy(() -> Project.builder().securityClass(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("securityClass");
        assertThatThrownBy(() -> Project.builder().baseImage(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("baseImage");
        assertThatThrownBy(() -> Project.builder().limits(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("limits");
        assertThatThrownBy(() -> Project.builder().egress(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("egress");
        assertThatThrownBy(() -> Project.builder().mail(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("mail");
        assertThatThrownBy(() -> Project.builder().credentials(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("credentials");
        assertThatThrownBy(() -> Project.builder().review(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("review");
        assertThatThrownBy(() -> Project.builder().runtime(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("runtime");
    }

    @Test
    void nullForANormalizedComponentGivesItsDefault() {
        assertThat(requiredBut("").repositories(null).build().repositories())
                .as("repositories")
                .isEqualTo(requiredBut("").build().repositories());
        assertThat(requiredBut("").toolRepositories(null).build().toolRepositories())
                .as("toolRepositories")
                .isEqualTo(requiredBut("").build().toolRepositories());
        assertThat(requiredBut("").extensions(null).build().extensions())
                .as("extensions")
                .isEqualTo(requiredBut("").build().extensions());
        assertThat(requiredBut("").secrets(null).build().secrets())
                .as("secrets")
                .isEqualTo(requiredBut("").build().secrets());
        assertThat(requiredBut("").parameters(null).build().parameters())
                .as("parameters")
                .isEqualTo(requiredBut("").build().parameters());
        assertThat(requiredBut("").providers(null).build().providers())
                .as("providers")
                .isEqualTo(requiredBut("").build().providers());
        assertThat(requiredBut("").imageEnv(null).build().imageEnv())
                .as("imageEnv")
                .isEqualTo(requiredBut("").build().imageEnv());
    }

    @Test
    void theFullRecordSetsEveryComponentApartFromItsDefault() throws ReflectiveOperationException {
        final Project full = full();
        final Project minimal = requiredBut("").build();
        for (final RecordComponent component : COMPONENTS) {
            // Only an offline project names another runtime; TaskRuntimeSettingTest carries it.
            if (Project.Builder.REQUIRED.contains(component.getName())
                    || component.getName().equals("runtime")) {
                continue;
            }
            assertThat(component.getAccessor().invoke(full))
                    .as(component.getName())
                    .isNotEqualTo(component.getAccessor().invoke(minimal));
        }
    }

    @Test
    void everyComponentHoldsTheValueGivenToItsSetter() {
        final Project full = full();
        assertThat(full.name()).as("name").isEqualTo(FULL.name());
        assertThat(full.description()).as("description").isEqualTo(FULL.description());
        assertThat(full.securityClass()).as("securityClass").isEqualTo(SecurityClass.GUARDED);
        assertThat(full.baseImage()).as("baseImage").isEqualTo(FULL.baseImage());
        assertThat(full.imageSnippet()).as("imageSnippet").isEqualTo(FULL.imageSnippet());
        assertThat(full.upstream()).as("upstream").isEqualTo(FULL.upstream());
        assertThat(full.limits()).as("limits").isEqualTo(FULL.limits());
        assertThat(full.egress()).as("egress").isEqualTo(FULL.egress());
        assertThat(full.packageSources()).as("packageSources").isEqualTo(FULL.packageSources());
        assertThat(full.mail()).as("mail").isEqualTo(FULL.mail());
        assertThat(full.repositories()).as("repositories").isEqualTo(FULL.repositories());
        assertThat(full.credentials()).as("credentials").isEqualTo(FULL.credentials());
        assertThat(full.builds()).as("builds").isEqualTo(FULL.builds());
        assertThat(full.imageVariant()).as("imageVariant").isEqualTo("backend");
        assertThat(full.parameters()).as("parameters").isEqualTo(FULL.parameters());
        assertThat(full.nickname()).as("nickname").isEqualTo(FULL.nickname());
        assertThat(full.branch()).as("branch").isEqualTo(FULL.branch());
        assertThat(full.review()).as("review").isEqualTo(FULL.review());
        assertThat(full.imageEnv()).as("imageEnv").isEqualTo(FULL.imageEnv());
        assertThat(full.baseBranch()).as("baseBranch").isEqualTo(FULL.baseBranch());
        assertThat(full.providers()).as("providers").isEqualTo(FULL.providers());
        assertThat(full.shortName()).as("shortName").isEqualTo(FULL.shortName());
        assertThat(full.toolRepositories())
                .as("toolRepositories")
                .isEqualTo(FULL.toolRepositories());
        assertThat(full.extensions()).as("extensions").isEqualTo(FULL.extensions());
        assertThat(full.secrets()).as("secrets").isEqualTo(FULL.secrets());
        assertThat(full.git()).as("git").isEqualTo(FULL.git());
        assertThat(full.reviews()).as("reviews").isEqualTo(FULL.reviews());
        assertThat(full.containerImages()).as("containerImages").isEqualTo(FULL.containerImages());
        assertThat(full.view()).as("view").isEqualTo(FULL.view());
    }

    @Test
    void toBuilderBuildsAnEqualCopy() {
        final Project full = full();
        assertThat(full.toBuilder().build()).isEqualTo(full);
        assertThat(requiredBut("").build().toBuilder().build()).isEqualTo(requiredBut("").build());
    }

    @Test
    void toBuilderCountsEveryRequiredComponentAsGivenAnExplicitNullIncluded() {
        final Project built = requiredBut("").imageSnippet(null).build();
        assertThat(built.toBuilder().build()).isEqualTo(built);
    }

    @Test
    void theSetterOrderDoesNotMatter() {
        final Project.Builder reversed = Project.builder();
        reversed.view(FULL.view());
        reversed.containerImages(FULL.containerImages());
        reversed.commits(FULL.commits());
        reversed.reviews(FULL.reviews());
        reversed.git(FULL.git());
        reversed.secrets(FULL.secrets());
        reversed.extensions(FULL.extensions());
        reversed.toolRepositories(FULL.toolRepositories());
        reversed.shortName(FULL.shortName());
        reversed.providers(FULL.providers());
        reversed.baseBranch(FULL.baseBranch());
        reversed.imageEnv(FULL.imageEnv());
        reversed.review(FULL.review());
        reversed.branch(FULL.branch());
        reversed.nickname(FULL.nickname());
        reversed.parameters(FULL.parameters());
        reversed.imageVariant("backend");
        reversed.builds(FULL.builds());
        reversed.credentials(FULL.credentials());
        reversed.mcpServers(FULL.mcpServers());
        reversed.repositories(FULL.repositories());
        reversed.mail(FULL.mail());
        reversed.packageSources(FULL.packageSources());
        reversed.egress(FULL.egress());
        reversed.limits(FULL.limits());
        reversed.upstream(FULL.upstream());
        reversed.imageSnippet(FULL.imageSnippet());
        reversed.baseImage(FULL.baseImage());
        reversed.securityClass(SecurityClass.GUARDED);
        reversed.description(FULL.description());
        reversed.name(FULL.name());

        assertThat(reversed.build()).isEqualTo(full());
    }

    /**
     * Every key a project file has, each set to a value its default is not, but for the runtime,
     * whose other value an online project may not name.
     */
    static final String EVERY_KEY =
            """
            project:
              name: "uc"
              description: "Every key set"
              security_class: "online"
              central: "git@forge.example:acme/uc.git"
              review: "required"
              nickname: "Ledger"
              short: "ucs"
              secrets: "refuse"
            image:
              from: "ubuntu:24.04"
              run: "RUN echo marker"
              env:
                MARKER: "marker"
            limits:
              memory: "4g"
            egress:
              domains: ["repo.example.org"]
            build:
              package_sources: ["http://mirror.corp.example/ubuntu/"]
            containers:
              images: ["postgres:16"]
            view:
              browser: true
            mail:
              peers:
                reviewer:
                  address: "local:/home/alice/.local/state/porelo/mail/porelo-p-r/inbound"
                  trust: "vouched"
            repositories:
              backend:
                upstream: "git@forge.example:acme/backend.git"
            credentials:
              search: brave-search
            mcp_servers:
              docs: vendor-docs
            builds:
              adapter: "forge"
              address: "https://forge.example/"
            parameters:
              type:
                values: ["feature", "bugfix"]
            branch:
              template: "{type}/porelo/{task}"
              pattern: "^(feature|bugfix)/porelo/[a-z0-9-]+$"
            commits:
              trailers:
                Customer: "{type}"
            base_branch: "develop"
            providers:
              provider-a:
                model: "model-a"
                label: "Model A"
            tool_repositories:
              - ecosystem: maven
                name: corp
                url: "https://repo.example.org/maven/"
            extensions:
              maven:
                mirrorOf:
                  corp: "*"
            git:
              adapter: "forge-a"
              address: "https://forge.example/"
            reviews:
              adapter: "forge-a"
              address: "https://forge.example/"
              credential: "robin-forge"
            """;

    private static final Project FULL =
            ProjectReader.read(new java.io.StringReader(EVERY_KEY), "test");

    @Test
    void aFileWithEveryKeySetIsReadIntoEveryComponentButTheImageVariantAndTheRuntime()
            throws ReflectiveOperationException {
        final Project minimal = requiredBut("").build();
        for (final RecordComponent component : COMPONENTS) {
            if (Project.Builder.REQUIRED.contains(component.getName())
                    || component.getName().equals("imageVariant")
                    || component.getName().equals("runtime")) {
                continue;
            }
            assertThat(component.getAccessor().invoke(FULL))
                    .as(component.getName())
                    .isNotEqualTo(component.getAccessor().invoke(minimal));
        }
        assertThat(FULL.toBuilder().build()).isEqualTo(FULL);
        assertThat(FULL.imageVariant()).as("no key names it: a copy for an image does").isNull();
    }

    @Test
    void aShortSpellingTheProjectRefusesIsRefusedThroughTheBuilder() {
        assertThatThrownBy(() -> requiredBut("").shortName("Not_Short").build())
                .isInstanceOf(ProjectException.class)
                .hasMessageStartingWith("project.short: ");
    }

    @Test
    void anImageCopySetsNoVariableApartFromItsLines() {
        final Project copy = FULL.forImage("debian:13", "RUN echo marker", "backend");
        assertThat(copy.imageEnv()).isEmpty();
        assertThat(copy.baseImage()).isEqualTo("debian:13");
        assertThat(copy.imageSnippet()).isEqualTo("RUN echo marker");
        assertThat(copy.imageVariant()).isEqualTo("backend");
        assertThat(
                        copy.toBuilder()
                                .baseImage(FULL.baseImage())
                                .imageSnippet(FULL.imageSnippet())
                                .imageVariant(null)
                                .imageEnv(FULL.imageEnv())
                                .build())
                .isEqualTo(FULL);
    }
}
