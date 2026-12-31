package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.runtime.ImageLayers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests the one way a {@code StartSpec} is built. */
class StartSpecTest {

    private static final Project PROJECT =
            ProjectReader.read(
                    new StringReader(
                            """
                project:
                  name: local
                  security_class: guarded
                image:
                  from: ubuntu:24.04
                repositories:
                  backend:
                """),
                    "local.yml");

    private static final PrintWriter OUT = new PrintWriter(new StringWriter(), true);

    private static final String CONTAINER = "porelo-local-backend";

    private static final TaskRunner.StartProgress PROGRESS =
            new TaskRunner.StartProgress() {
                /** {@inheritDoc} */
                @Override
                public void imageStarted() {}

                /** {@inheritDoc} */
                @Override
                public void imageDone() {}

                /** {@inheritDoc} */
                @Override
                public void containerStarted() {}

                /** {@inheritDoc} */
                @Override
                public void containerDone() {}
            };

    private static StartSpec.Builder required() {
        return StartSpec.builder().project(PROJECT).container(CONTAINER).out(OUT);
    }

    /** A gate other than the open one, kept once so two specs naming it are equal. */
    private static final TaskRunner.StartGate GATE = start -> start.run();

    /** A directory of this host, opened once and let go of: no test here uses it. */
    private static final StartSpec.Exchange EXCHANGE = exchange();

    private static StartSpec.Exchange exchange() {
        final java.nio.file.Path none = java.nio.file.Path.of("/dev/null");
        final HostDirectories directories =
                new HostDirectories(
                        none,
                        () -> new org.fuin.porelo.core.hardening.ClosedDirectories(List.of(), none),
                        org.fuin.porelo.core.hardening.DirectoryAccess.ofSystem(),
                        0,
                        id -> false);
        try (HostDirectories.Pinned pinned =
                directories.open(System.getProperty("java.io.tmpdir"))) {
            return new StartSpec.Exchange(pinned, java.time.Instant.EPOCH);
        } catch (final java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static StartSpec full() {
        return required()
                .repository(PROJECT.repository("backend"))
                .commit("0123456789abcdef0123456789abcdef01234567")
                .layers(new ImageLayers(List.of("RUN echo marker"), List.of()))
                .environment(Map.of("PORELO_MARKER", "marker"))
                .allowedDomains(List.of("forge.example"))
                .wiring(new TaskWiring("192.0.2.5", 9418, null))
                .progress(PROGRESS)
                .task("explicit")
                .shortName("bk")
                .containerImages(List.of("docker.io/library/postgres:16"))
                .startGate(GATE)
                .exchange(EXCHANGE)
                .build();
    }

    @Test
    void everyComponentHasASetterOfItsOwnNameAndType() throws NoSuchMethodException {
        for (final RecordComponent component : StartSpec.class.getRecordComponents()) {
            assertThat(
                            StartSpec.Builder.class
                                    .getMethod(component.getName(), component.getType())
                                    .getReturnType())
                    .as(component.getName())
                    .isEqualTo(StartSpec.Builder.class);
        }
    }

    @Test
    void theRequiredComponentsAreTheOnesTheShortestFormDemanded() {
        assertThat(
                        Arrays.stream(StartSpec.class.getRecordComponents())
                                .map(RecordComponent::getName)
                                .toList())
                .containsAll(StartSpec.Builder.REQUIRED);
    }

    @Test
    void onlyTheRequiredComponentsGiveEveryOtherWhatTheShortestStartGave() {
        final StartSpec spec = required().build();

        assertThat(spec.repository()).isEqualTo(PROJECT.ownRepository());
        assertThat(spec.commit()).isEmpty();
        assertThat(spec.layers()).isEqualTo(ImageLayers.none());
        assertThat(spec.environment()).isEmpty();
        assertThat(spec.allowedDomains()).isEmpty();
        assertThat(spec.wiring()).isEqualTo(TaskWiring.none());
        assertThat(spec.progress()).isNotNull();
        assertThat(spec.task()).isEqualTo(ContainerName.taskIn(PROJECT.name(), CONTAINER));
        assertThat(spec.shortName()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"project", "container", "out"})
    void aRequiredComponentLeftOutFailsAtBuildNamingIt(final String left) {
        final StartSpec.Builder builder = StartSpec.builder();
        if (!left.equals("project")) builder.project(PROJECT);
        if (!left.equals("container")) builder.container(CONTAINER);
        if (!left.equals("out")) builder.out(OUT);

        assertThatThrownBy(builder::build)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("StartSpec is missing: " + left);
    }

    @Test
    void nullFailsAtTheSetterOfEveryComponentButTheShortSpelling() {
        assertThatThrownBy(() -> StartSpec.builder().repository(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("repository");
        assertThatThrownBy(() -> StartSpec.builder().task(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("task");
        assertThatThrownBy(() -> StartSpec.builder().project(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("project");
        assertThat(required().shortName(null).build().shortName()).isNull();
    }

    @Test
    void aCommitWithoutTheRepositoryItIsOfIsRefused() {
        assertThatThrownBy(() -> required().commit("0123456789abcdef").build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("0123456789abcdef");
        assertThat(
                        required()
                                .repository(PROJECT.ownRepository())
                                .commit("0123456789abcdef")
                                .build()
                                .commit())
                .isEqualTo("0123456789abcdef");
    }

    @Test
    void anExplicitTaskWinsOverTheOneTheContainerNamesTheEmptyOneIncluded() {
        assertThat(required().task("explicit").build().task()).isEqualTo("explicit");
        assertThat(required().task("").build().task()).isEmpty();
    }

    @Test
    void theSetterOrderDoesNotMatter() {
        final StartSpec reversed =
                StartSpec.builder()
                        .exchange(EXCHANGE)
                        .shortName("bk")
                        .startGate(GATE)
                        .task("explicit")
                        .progress(PROGRESS)
                        .out(OUT)
                        .wiring(new TaskWiring("192.0.2.5", 9418, null))
                        .allowedDomains(List.of("forge.example"))
                        .containerImages(List.of("docker.io/library/postgres:16"))
                        .environment(Map.of("PORELO_MARKER", "marker"))
                        .layers(new ImageLayers(List.of("RUN echo marker"), List.of()))
                        .container(CONTAINER)
                        .commit("0123456789abcdef0123456789abcdef01234567")
                        .repository(PROJECT.repository("backend"))
                        .project(PROJECT)
                        .build();

        assertThat(reversed).isEqualTo(full());
    }

    @Test
    void theFullSpecSetsEveryOptionalComponentApartFromItsDefault()
            throws ReflectiveOperationException {
        final StartSpec full = full();
        final StartSpec minimal = required().build();
        for (final RecordComponent component : StartSpec.class.getRecordComponents()) {
            if (StartSpec.Builder.REQUIRED.contains(component.getName())) {
                continue;
            }
            assertThat(component.getAccessor().invoke(full))
                    .as(component.getName())
                    .isNotEqualTo(component.getAccessor().invoke(minimal));
        }
    }

    @Test
    void toBuilderBuildsAnEqualCopy() {
        assertThat(full().toBuilder().build()).isEqualTo(full());
        assertThat(required().build().toBuilder().build()).isEqualTo(required().build());
    }
}
