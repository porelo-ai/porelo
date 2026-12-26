package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.ProjectPaths;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A checkout Porelo made is found in its project on this machine, and in no project file. */
class MadeCheckoutsTest {

    @TempDir Path dir;

    private MadeCheckouts made;

    private Path both;

    @BeforeEach
    void aCheckout() throws IOException {
        made = new MadeCheckouts(this::paths);
        both = Files.createDirectory(dir.resolve("both"));
    }

    private ProjectPaths paths() {
        return new PoreloPaths(
                        new XdgPaths(
                                dir.resolve("config"),
                                dir.resolve("data"),
                                dir.resolve("state"),
                                dir.resolve("run"),
                                dir),
                        dir.resolve("bin"))
                .projects();
    }

    private Path record() {
        return paths().subtreeSources().resolveSibling("made-checkouts.json");
    }

    private static Project project(final String name, final String repositories) {
        return ProjectReader.read(
                new StringReader(
                        "project:\n  name: "
                                + name
                                + "\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\n"
                                + "repositories:\n"
                                + repositories),
                "project.yml");
    }

    private Project shop() {
        return project("shop", "  app:\n    upstream: https://forge.example/you/app.git\n");
    }

    @Test
    void itsProjectGetsItAsARepositoryAndNoOtherDoes() {
        made.keep(new MadeCheckouts.Made(both.toString(), "shop", "both"));

        final Repository row =
                made.placed(shop()).repositories().stream()
                        .filter(each -> each.name().equals("both"))
                        .findFirst()
                        .orElseThrow();
        assertThat(row.made()).isTrue();
        assertThat(row.upstream()).isEqualTo(both.toString());
        assertThat(made.placed(shop()).repositories())
                .filteredOn(each -> each.name().equals("app"))
                .noneMatch(Repository::made);
        final Project other =
                project("other", "  app:\n    upstream: https://forge.example/you/app.git\n");
        assertThat(made.placed(other)).isEqualTo(other);
    }

    @Test
    void defaultsOwnRowIsMarkedAndOneTakenOutOfItComesNotBack() {
        made.keep(new MadeCheckouts.Made(both.toString(), DefaultProject.NAME, "both"));

        assertThat(
                        made.placed(
                                        project(
                                                DefaultProject.NAME,
                                                "  both:\n    upstream: " + both + "\n"))
                                .repositories())
                .filteredOn(each -> each.name().equals("both"))
                .singleElement()
                .matches(Repository::made);
        assertThat(
                        made.placed(
                                        project(
                                                DefaultProject.NAME,
                                                "  app:\n    upstream: /elsewhere\n"))
                                .repositories())
                .noneMatch(each -> each.name().equals("both"));
    }

    @Test
    void aFilesRepositoryOfThatNameIsRefusedSinceBothWouldShareAMirror() {
        made.keep(new MadeCheckouts.Made(both.toString(), "shop", "app"));

        assertThatThrownBy(() -> made.placed(shop()))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("'app'")
                .hasMessageContaining(both.toString());
    }

    @Test
    void aNameIsTakenOnceWhileItsFolderIsThere() throws IOException {
        made.keep(new MadeCheckouts.Made(both.toString(), "shop", "both"));
        final Path second = Files.createDirectory(dir.resolve("second"));
        final MadeCheckouts.Made again = new MadeCheckouts.Made(second.toString(), "shop", "both");

        assertThatThrownBy(() -> made.keep(again)).isInstanceOf(ProjectException.class);
        assertThat(made.all()).hasSize(1);

        Files.delete(both);
        assertThat(made.placed(shop()).repositories())
                .as("a removed checkout is offered no more")
                .noneMatch(each -> each.name().equals("both"));
        made.keep(again);
        assertThat(made.all()).containsExactly(again);
    }

    @Test
    void aFolderMadeAgainWhereOneWasRemovedIsTheNewOne() {
        made.keep(new MadeCheckouts.Made(both.toString(), "other", "old"));
        final MadeCheckouts.Made again = new MadeCheckouts.Made(both.toString(), "shop", "both");

        made.keep(again);

        assertThat(made.all()).containsExactly(again);
    }

    @Test
    void aForgottenOneIsGoneAndTheRecordIsTheAccountsAlone() throws IOException {
        made.keep(new MadeCheckouts.Made(both.toString(), "shop", "both"));

        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(record())))
                .isEqualTo("rw-------");
        assertThat(made.of("shop", "both")).isNotNull();
        assertThat(made.forget(both.toString())).isTrue();
        assertThat(made.forget(both.toString())).isFalse();
        assertThat(made.of("shop", "both")).isNull();
    }

    @Test
    void aRecordThatDoesNotReadIsSaidAndNeverReadAsNone() throws IOException {
        made.keep(new MadeCheckouts.Made(both.toString(), "shop", "both"));
        Files.writeString(record(), "{\"version\":1,\"checkouts\":[{\"path\":\"both\"}]}");

        assertThatThrownBy(() -> made.placed(shop()))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining(record().toString());
    }

    @Test
    void aMachineThatMadeNoneWritesNothing() {
        assertThat(made.placed(shop())).isEqualTo(shop());
        assertThat(made.forget(both.toString())).isFalse();
        assertThat(record().getParent()).doesNotExist();
    }
}
