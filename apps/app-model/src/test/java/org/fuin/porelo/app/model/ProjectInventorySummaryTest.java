package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Tests the one way a {@code ProjectInventory.Summary} is built. */
class ProjectInventorySummaryTest {

    private static final RecordComponent[] COMPONENTS =
            ProjectInventory.Summary.class.getRecordComponents();

    /** A record with every component set to a value its default is not. */
    private static ProjectInventory.Summary full() {
        return ProjectInventory.Summary.builder()
                .name("uc")
                .securityClass("guarded")
                .file("/p/uc.yml")
                .mirror("/m/uc")
                .pending(1)
                .tasks(2)
                .running(3)
                .prepared(true)
                .readiness(ProjectInventory.Readiness.READY)
                .behind(
                        new org.fuin.porelo.gate.UpstreamDistance.Distance(
                                2,
                                null,
                                org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED,
                                null))
                .repositories(
                        java.util.List.of(
                                new ProjectInventory.RepositorySummary(
                                        "backend",
                                        true,
                                        "git@forge.example:a/b.git",
                                        "/m/b",
                                        0,
                                        org.fuin.porelo.gate.UpstreamDistance.Distance
                                                .neverChecked())))
                .lastUsed("2026-01-01T00:00:00Z")
                .carried(true)
                .hostState("taking")
                .hostWhy("why")
                .hostTakingDone(4)
                .hostTakingTotal(5)
                .hostTakingSince("2026-01-01T00:00:01Z")
                .hostFileError("bad host file")
                .hostedHere(true)
                .fileError("bad file")
                .build();
    }

    /** A builder given every required component and nothing else, but without the one named. */
    private static ProjectInventory.Summary.Builder requiredBut(final String left) {
        final ProjectInventory.Summary.Builder builder = ProjectInventory.Summary.builder();
        final java.util.Map<String, Consumer<ProjectInventory.Summary.Builder>> each =
                new java.util.LinkedHashMap<>();
        each.put("name", b -> b.name("uc"));
        each.put("securityClass", b -> b.securityClass("guarded"));
        each.put("file", b -> b.file("/p/uc.yml"));
        each.put("mirror", b -> b.mirror("/m/uc"));
        each.put("pending", b -> b.pending(1));
        each.put("tasks", b -> b.tasks(2));
        each.put("running", b -> b.running(3));
        each.forEach(
                (name, set) -> {
                    if (!name.equals(left)) {
                        set.accept(builder);
                    }
                });
        return builder;
    }

    static List<String> required() {
        return ProjectInventory.Summary.Builder.REQUIRED;
    }

    @Test
    void everyComponentHasASetterOfItsOwnNameAndType() throws NoSuchMethodException {
        for (final RecordComponent component : COMPONENTS) {
            assertThat(
                            ProjectInventory.Summary.Builder.class
                                    .getMethod(component.getName(), component.getType())
                                    .getReturnType())
                    .as(component.getName())
                    .isEqualTo(ProjectInventory.Summary.Builder.class);
        }
    }

    @Test
    void theRequiredComponentsAreTheOnesTheShortestFormDemanded() {
        assertThat(Arrays.stream(COMPONENTS).map(RecordComponent::getName).toList())
                .containsAll(ProjectInventory.Summary.Builder.REQUIRED);
    }

    @Test
    void onlyTheRequiredComponentsGiveEveryOtherItsDefault() {
        assertThat(requiredBut("").build())
                .isEqualTo(
                        new ProjectInventory.Summary(
                                "uc",
                                "guarded",
                                "/p/uc.yml",
                                "/m/uc",
                                1,
                                2,
                                3,
                                false,
                                ProjectInventory.Readiness.ABSENT,
                                org.fuin.porelo.gate.UpstreamDistance.Distance.neverChecked(),
                                List.of(),
                                "",
                                false,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                false,
                                null));
    }

    @ParameterizedTest
    @MethodSource("required")
    void aRequiredComponentLeftOutFailsAtBuildNamingIt(final String left) {
        assertThatThrownBy(() -> requiredBut(left).build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("ProjectInventory.Summary is missing: " + left);
    }

    @Test
    void nullForANonNullComponentFailsAtItsSetter() {
        assertThatThrownBy(() -> ProjectInventory.Summary.builder().name(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("name");
        assertThatThrownBy(() -> ProjectInventory.Summary.builder().readiness(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("readiness");
        assertThatThrownBy(() -> ProjectInventory.Summary.builder().behind(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("behind");
        assertThatThrownBy(() -> ProjectInventory.Summary.builder().repositories(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("repositories");
        assertThatThrownBy(() -> ProjectInventory.Summary.builder().lastUsed(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("lastUsed");
    }

    @Test
    void theFullRecordSetsEveryComponentApartFromItsDefault() throws ReflectiveOperationException {
        final ProjectInventory.Summary full = full();
        final ProjectInventory.Summary minimal = requiredBut("").build();
        for (final RecordComponent component : COMPONENTS) {
            if (ProjectInventory.Summary.Builder.REQUIRED.contains(component.getName())) {
                continue;
            }
            assertThat(component.getAccessor().invoke(full))
                    .as(component.getName())
                    .isNotEqualTo(component.getAccessor().invoke(minimal));
        }
    }

    @Test
    void everyComponentHoldsTheValueGivenToItsSetter() {
        final ProjectInventory.Summary full = full();
        assertThat(full.name()).as("name").isEqualTo("uc");
        assertThat(full.securityClass()).as("securityClass").isEqualTo("guarded");
        assertThat(full.file()).as("file").isEqualTo("/p/uc.yml");
        assertThat(full.mirror()).as("mirror").isEqualTo("/m/uc");
        assertThat(full.pending()).as("pending").isEqualTo(1);
        assertThat(full.tasks()).as("tasks").isEqualTo(2);
        assertThat(full.running()).as("running").isEqualTo(3);
        assertThat(full.prepared()).as("prepared").isEqualTo(true);
        assertThat(full.readiness()).as("readiness").isEqualTo(ProjectInventory.Readiness.READY);
        assertThat(full.behind())
                .as("behind")
                .isEqualTo(
                        new org.fuin.porelo.gate.UpstreamDistance.Distance(
                                2,
                                null,
                                org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED,
                                null));
        assertThat(full.repositories())
                .as("repositories")
                .isEqualTo(
                        java.util.List.of(
                                new ProjectInventory.RepositorySummary(
                                        "backend",
                                        true,
                                        "git@forge.example:a/b.git",
                                        "/m/b",
                                        0,
                                        org.fuin.porelo.gate.UpstreamDistance.Distance
                                                .neverChecked())));
        assertThat(full.lastUsed()).as("lastUsed").isEqualTo("2026-01-01T00:00:00Z");
        assertThat(full.carried()).as("carried").isEqualTo(true);
        assertThat(full.hostState()).as("hostState").isEqualTo("taking");
        assertThat(full.hostWhy()).as("hostWhy").isEqualTo("why");
        assertThat(full.hostTakingDone()).as("hostTakingDone").isEqualTo(4);
        assertThat(full.hostTakingTotal()).as("hostTakingTotal").isEqualTo(5);
        assertThat(full.hostTakingSince()).as("hostTakingSince").isEqualTo("2026-01-01T00:00:01Z");
        assertThat(full.hostFileError()).as("hostFileError").isEqualTo("bad host file");
        assertThat(full.hostedHere()).as("hostedHere").isEqualTo(true);
        assertThat(full.fileError()).as("fileError").isEqualTo("bad file");
    }

    @Test
    void toBuilderBuildsAnEqualCopy() {
        final ProjectInventory.Summary full = full();
        assertThat(full.toBuilder().build()).isEqualTo(full);
        assertThat(requiredBut("").build().toBuilder().build()).isEqualTo(requiredBut("").build());
    }

    @Test
    void toBuilderCountsEveryRequiredComponentAsGivenAnExplicitNullIncluded() {
        final ProjectInventory.Summary built =
                requiredBut("").securityClass(null).file(null).mirror(null).build();
        assertThat(built.toBuilder().build()).isEqualTo(built);
    }

    @Test
    void theSetterOrderDoesNotMatter() {
        final ProjectInventory.Summary.Builder reversed = ProjectInventory.Summary.builder();
        reversed.fileError("bad file");
        reversed.hostedHere(true);
        reversed.hostFileError("bad host file");
        reversed.hostTakingSince("2026-01-01T00:00:01Z");
        reversed.hostTakingTotal(5);
        reversed.hostTakingDone(4);
        reversed.hostWhy("why");
        reversed.hostState("taking");
        reversed.carried(true);
        reversed.lastUsed("2026-01-01T00:00:00Z");
        reversed.repositories(
                java.util.List.of(
                        new ProjectInventory.RepositorySummary(
                                "backend",
                                true,
                                "git@forge.example:a/b.git",
                                "/m/b",
                                0,
                                org.fuin.porelo.gate.UpstreamDistance.Distance.neverChecked())));
        reversed.behind(
                new org.fuin.porelo.gate.UpstreamDistance.Distance(
                        2, null, org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED, null));
        reversed.readiness(ProjectInventory.Readiness.READY);
        reversed.prepared(true);
        reversed.running(3);
        reversed.tasks(2);
        reversed.pending(1);
        reversed.mirror("/m/uc");
        reversed.file("/p/uc.yml");
        reversed.securityClass("guarded");
        reversed.name("uc");

        assertThat(reversed.build()).isEqualTo(full());
    }

    private static final HostCentral.Status STATUS =
            new HostCentral.Status(
                    "taken", "elsewhere", Map.of(), true, 6, 7, "2026-03-03T00:00:00Z");

    @Test
    void classedNamesItsClassAndLeavesAnUnclassedOneAsItIs() {
        final ProjectInventory.Summary full = full();
        assertThat(full.classed("online"))
                .isEqualTo(
                        new ProjectInventory.Summary(
                                "uc",
                                "online",
                                "/p/uc.yml",
                                "/m/uc",
                                1,
                                2,
                                3,
                                true,
                                ProjectInventory.Readiness.READY,
                                new org.fuin.porelo.gate.UpstreamDistance.Distance(
                                        2,
                                        null,
                                        org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED,
                                        null),
                                java.util.List.of(
                                        new ProjectInventory.RepositorySummary(
                                                "backend",
                                                true,
                                                "git@forge.example:a/b.git",
                                                "/m/b",
                                                0,
                                                org.fuin.porelo.gate.UpstreamDistance.Distance
                                                        .neverChecked())),
                                "2026-01-01T00:00:00Z",
                                true,
                                "taking",
                                "why",
                                4,
                                5,
                                "2026-01-01T00:00:01Z",
                                "bad host file",
                                true,
                                "bad file"));
        assertThat(full.classed(null)).isSameAs(full);
    }

    @Test
    void preparedSetsItsImageState() {
        final ProjectInventory.Summary full = full();
        assertThat(full.prepared(false, ProjectInventory.Readiness.ABSENT))
                .isEqualTo(
                        new ProjectInventory.Summary(
                                "uc",
                                "guarded",
                                "/p/uc.yml",
                                "/m/uc",
                                1,
                                2,
                                3,
                                false,
                                ProjectInventory.Readiness.ABSENT,
                                new org.fuin.porelo.gate.UpstreamDistance.Distance(
                                        2,
                                        null,
                                        org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED,
                                        null),
                                java.util.List.of(
                                        new ProjectInventory.RepositorySummary(
                                                "backend",
                                                true,
                                                "git@forge.example:a/b.git",
                                                "/m/b",
                                                0,
                                                org.fuin.porelo.gate.UpstreamDistance.Distance
                                                        .neverChecked())),
                                "2026-01-01T00:00:00Z",
                                true,
                                "taking",
                                "why",
                                4,
                                5,
                                "2026-01-01T00:00:01Z",
                                "bad host file",
                                true,
                                "bad file"));
    }

    @Test
    void repositoriesSetsItsRepositories() {
        final ProjectInventory.Summary full = full();
        assertThat(full.repositories(List.of()))
                .isEqualTo(
                        new ProjectInventory.Summary(
                                "uc",
                                "guarded",
                                "/p/uc.yml",
                                "/m/uc",
                                1,
                                2,
                                3,
                                true,
                                ProjectInventory.Readiness.READY,
                                new org.fuin.porelo.gate.UpstreamDistance.Distance(
                                        2,
                                        null,
                                        org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED,
                                        null),
                                List.of(),
                                "2026-01-01T00:00:00Z",
                                true,
                                "taking",
                                "why",
                                4,
                                5,
                                "2026-01-01T00:00:01Z",
                                "bad host file",
                                true,
                                "bad file"));
    }

    @Test
    void lastUsedSetsItsLastUse() {
        final ProjectInventory.Summary full = full();
        assertThat(full.lastUsed("2026-02-02T00:00:00Z"))
                .isEqualTo(
                        new ProjectInventory.Summary(
                                "uc",
                                "guarded",
                                "/p/uc.yml",
                                "/m/uc",
                                1,
                                2,
                                3,
                                true,
                                ProjectInventory.Readiness.READY,
                                new org.fuin.porelo.gate.UpstreamDistance.Distance(
                                        2,
                                        null,
                                        org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED,
                                        null),
                                java.util.List.of(
                                        new ProjectInventory.RepositorySummary(
                                                "backend",
                                                true,
                                                "git@forge.example:a/b.git",
                                                "/m/b",
                                                0,
                                                org.fuin.porelo.gate.UpstreamDistance.Distance
                                                        .neverChecked())),
                                "2026-02-02T00:00:00Z",
                                true,
                                "taking",
                                "why",
                                4,
                                5,
                                "2026-01-01T00:00:01Z",
                                "bad host file",
                                true,
                                "bad file"));
    }

    @Test
    void asCarriedDropsItsFileAndIsCarried() {
        final ProjectInventory.Summary full = full();
        assertThat(full.toBuilder().carried(false).build().asCarried())
                .isEqualTo(
                        new ProjectInventory.Summary(
                                "uc",
                                "guarded",
                                null,
                                "/m/uc",
                                1,
                                2,
                                3,
                                true,
                                ProjectInventory.Readiness.READY,
                                new org.fuin.porelo.gate.UpstreamDistance.Distance(
                                        2,
                                        null,
                                        org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED,
                                        null),
                                java.util.List.of(
                                        new ProjectInventory.RepositorySummary(
                                                "backend",
                                                true,
                                                "git@forge.example:a/b.git",
                                                "/m/b",
                                                0,
                                                org.fuin.porelo.gate.UpstreamDistance.Distance
                                                        .neverChecked())),
                                "2026-01-01T00:00:00Z",
                                true,
                                "taking",
                                "why",
                                4,
                                5,
                                "2026-01-01T00:00:01Z",
                                "bad host file",
                                true,
                                "bad file"));
    }

    @Test
    void behindSetsItsDistance() {
        final ProjectInventory.Summary full = full();
        assertThat(
                        full.behind(
                                new org.fuin.porelo.gate.UpstreamDistance.Distance(
                                        9,
                                        null,
                                        org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED,
                                        null)))
                .isEqualTo(
                        new ProjectInventory.Summary(
                                "uc",
                                "guarded",
                                "/p/uc.yml",
                                "/m/uc",
                                1,
                                2,
                                3,
                                true,
                                ProjectInventory.Readiness.READY,
                                new org.fuin.porelo.gate.UpstreamDistance.Distance(
                                        9,
                                        null,
                                        org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED,
                                        null),
                                java.util.List.of(
                                        new ProjectInventory.RepositorySummary(
                                                "backend",
                                                true,
                                                "git@forge.example:a/b.git",
                                                "/m/b",
                                                0,
                                                org.fuin.porelo.gate.UpstreamDistance.Distance
                                                        .neverChecked())),
                                "2026-01-01T00:00:00Z",
                                true,
                                "taking",
                                "why",
                                4,
                                5,
                                "2026-01-01T00:00:01Z",
                                "bad host file",
                                true,
                                "bad file"));
    }

    @Test
    void hostFileErrorSetsIt() {
        final ProjectInventory.Summary full = full();
        assertThat(full.hostFileError(null))
                .isEqualTo(
                        new ProjectInventory.Summary(
                                "uc",
                                "guarded",
                                "/p/uc.yml",
                                "/m/uc",
                                1,
                                2,
                                3,
                                true,
                                ProjectInventory.Readiness.READY,
                                new org.fuin.porelo.gate.UpstreamDistance.Distance(
                                        2,
                                        null,
                                        org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED,
                                        null),
                                java.util.List.of(
                                        new ProjectInventory.RepositorySummary(
                                                "backend",
                                                true,
                                                "git@forge.example:a/b.git",
                                                "/m/b",
                                                0,
                                                org.fuin.porelo.gate.UpstreamDistance.Distance
                                                        .neverChecked())),
                                "2026-01-01T00:00:00Z",
                                true,
                                "taking",
                                "why",
                                4,
                                5,
                                "2026-01-01T00:00:01Z",
                                null,
                                true,
                                "bad file"));
    }

    @Test
    void hostedHereSetsItAndTheWireRowAlwaysCarriesIt() {
        final ProjectInventory.Summary full = full();
        final ProjectInventory.Summary elsewhere = full.hostedHere(false);
        assertThat(elsewhere.hostedHere()).isFalse();
        assertThat(elsewhere.hostedHere(true)).as("nothing else changed").isEqualTo(full);
        assertThat(full.asMap()).containsEntry("hostedHere", true);
        assertThat(elsewhere.asMap()).containsEntry("hostedHere", false);
    }

    @Test
    void fileErrorSetsIt() {
        final ProjectInventory.Summary full = full();
        assertThat(full.fileError(null))
                .isEqualTo(
                        new ProjectInventory.Summary(
                                "uc",
                                "guarded",
                                "/p/uc.yml",
                                "/m/uc",
                                1,
                                2,
                                3,
                                true,
                                ProjectInventory.Readiness.READY,
                                new org.fuin.porelo.gate.UpstreamDistance.Distance(
                                        2,
                                        null,
                                        org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED,
                                        null),
                                java.util.List.of(
                                        new ProjectInventory.RepositorySummary(
                                                "backend",
                                                true,
                                                "git@forge.example:a/b.git",
                                                "/m/b",
                                                0,
                                                org.fuin.porelo.gate.UpstreamDistance.Distance
                                                        .neverChecked())),
                                "2026-01-01T00:00:00Z",
                                true,
                                "taking",
                                "why",
                                4,
                                5,
                                "2026-01-01T00:00:01Z",
                                "bad host file",
                                true,
                                null));
    }

    @Test
    void hostStatusTakesTheHostsWordsAndCarriesOnlyWhereItPermits() {
        final ProjectInventory.Summary full = full();
        assertThat(full.hostStatus(STATUS))
                .isEqualTo(
                        new ProjectInventory.Summary(
                                "uc",
                                "guarded",
                                "/p/uc.yml",
                                "/m/uc",
                                1,
                                2,
                                3,
                                true,
                                ProjectInventory.Readiness.READY,
                                new org.fuin.porelo.gate.UpstreamDistance.Distance(
                                        2,
                                        null,
                                        org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED,
                                        null),
                                full().repositories().stream()
                                        .map(each -> each.hostStatus(STATUS))
                                        .toList(),
                                "2026-01-01T00:00:00Z",
                                false,
                                "taken",
                                "elsewhere",
                                6,
                                7,
                                "2026-03-03T00:00:00Z",
                                "bad host file",
                                true,
                                "bad file"));
        assertThat(full.hostStatus(null)).isSameAs(full);
    }

    @Test
    void theBuilderIsReachedFromThisPackageOnly() throws NoSuchMethodException {
        assertThat(
                        java.lang.reflect.Modifier.isPublic(
                                ProjectInventory.Summary.class
                                        .getDeclaredMethod("builder")
                                        .getModifiers()))
                .isFalse();
        assertThat(
                        java.lang.reflect.Modifier.isPublic(
                                ProjectInventory.Summary.Builder.class.getModifiers()))
                .isFalse();
    }
}
