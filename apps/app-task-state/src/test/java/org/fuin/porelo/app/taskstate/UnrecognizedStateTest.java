package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.StateScan.UnrecognizedState;
import org.fuin.porelo.app.taskstate.StateScan.UnrecognizedState.Finding;
import org.fuin.porelo.app.taskstate.StateScan.UnrecognizedState.Kind;
import org.fuin.porelo.core.config.XdgPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests for {@link StateScan.UnrecognizedState}, the walk over the transport records' layout. */
class UnrecognizedStateTest {

    private static final String NAME = "porelo-web-x";

    @TempDir Path dir;

    private PoreloPaths paths() {
        return new PoreloPaths(
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir),
                dir.resolve("bin"));
    }

    private Path transport() {
        return dir.resolve("state/transport");
    }

    private static Path written(final Path file, final String text) throws IOException {
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }

    @Test
    void noTransportRecordsAtAllAreNothingUnrecognized() {
        assertThat(UnrecognizedState.transport(paths())).isEmpty();
        assertThat(UnrecognizedState.first(paths(), NAME)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"addresses", "displays", "enrolled"})
    void anOlderLayoutsFileForAWholeProjectIsUnrecognizedAndLeftAsItIs(final String kind)
            throws IOException {
        final Path old =
                written(
                        transport().resolve("scheme").resolve(kind).resolve("web.json"),
                        "{\"porelo-web-y\":\"a\"}");

        assertThat(UnrecognizedState.transport(paths()))
                .containsExactly(new Finding(old, Kind.UNRECOGNIZED));
        assertThat(UnrecognizedState.first(paths(), NAME))
                .isEqualTo(new Finding(old, Kind.UNRECOGNIZED));
        assertThat(old).as("nothing is moved or rewritten").hasContent("{\"porelo-web-y\":\"a\"}");
    }

    @Test
    void everyShapeTheLayoutDoesNotKeepIsListed() throws IOException {
        final Path scheme = written(transport().resolve("file-scheme"), "x");
        final Path kind = written(transport().resolve("room/displays"), "x");
        final Path notJson = written(transport().resolve("room/addresses/web/plan-1.json"), "{");
        final Path noMap = written(transport().resolve("room/addresses/web/plan-2.json"), "[]");
        final Path directory =
                Files.createDirectories(transport().resolve("room/enrolled/web/plan-3.json"));

        assertThat(UnrecognizedState.transport(paths()))
                .extracting(Finding::path)
                .containsExactlyInAnyOrder(scheme, kind, notJson, noMap, directory);
        assertThat(UnrecognizedState.transport(paths()))
                .extracting(Finding::kind)
                .containsOnly(Kind.UNRECOGNIZED);
    }

    @Test
    void aTransportRootThatIsNoDirectoryIsUnrecognized() throws IOException {
        final Path root = written(transport(), "x");

        assertThat(UnrecognizedState.transport(paths()))
                .containsExactly(new Finding(root, Kind.UNRECOGNIZED));
    }

    @Test
    void aCurrentRecordIsNeverListedAndKeepsOnlyTheNameItNames() throws IOException {
        written(transport().resolve("room/addresses/web/plan-1.json"), "{\"porelo-web-y\":\"a\"}");

        assertThat(UnrecognizedState.transport(paths())).isEmpty();
        assertThat(UnrecognizedState.first(paths(), NAME)).as("another task's record").isNull();
        final Path named =
                written(
                        transport().resolve("room/enrolled/web/plan-1.json"),
                        "{\"" + NAME + "\":\"" + NAME + "\"}");
        assertThat(UnrecognizedState.first(paths(), NAME))
                .isEqualTo(new Finding(named, Kind.NAMES));
        assertThat(UnrecognizedState.transport(paths())).as("the doctor never lists it").isEmpty();
    }

    @Test
    void aRecordOverOneMebibyteIsUnrecognizedAndNeverRead() throws IOException {
        final Path record = transport().resolve("room/addresses/web/plan-1.json");
        final String padding = " ".repeat(1024 * 1024);
        written(record, "{\"porelo-web-y\":\"a\"" + padding + "}");

        assertThat(UnrecognizedState.transport(paths()))
                .containsExactly(new Finding(record, Kind.UNRECOGNIZED));
        assertThat(UnrecognizedState.first(paths(), NAME))
                .isEqualTo(new Finding(record, Kind.UNRECOGNIZED));
    }

    @Test
    void aRecordOfExactlyOneMebibyteIsStillRead() throws IOException {
        final String start = "{\"porelo-web-y\":\"a\"";
        final Path record = transport().resolve("room/addresses/web/plan-1.json");
        written(record, start + " ".repeat(1024 * 1024 - start.length() - 1) + "}");

        assertThat(Files.size(record)).isEqualTo(1024 * 1024);
        assertThat(UnrecognizedState.transport(paths())).isEmpty();
    }

    @Test
    void aStagedWriteOrALockBesideTheRecordsIsNoRecord() throws IOException {
        written(transport().resolve("room/addresses/web/.plan-1.json123.tmp"), "{");
        written(transport().resolve("room/addresses/web/.plan-1.json.lock"), "");

        assertThat(UnrecognizedState.transport(paths())).isEmpty();
    }

    @Test
    void aLinkIsNamedAsItselfAndNeverFollowed() throws IOException {
        final Path outside =
                written(dir.resolve("outside/records/plan-1.json"), "{\"" + NAME + "\":\"a\"}");
        final Path project = transport().resolve("room/addresses/web");
        Files.createDirectories(project.getParent());
        Files.createSymbolicLink(project, outside.getParent());
        final Path record = transport().resolve("room/displays/web/plan-1.json");
        Files.createDirectories(record.getParent());
        Files.createSymbolicLink(record, outside);

        assertThat(UnrecognizedState.transport(paths()))
                .containsExactlyInAnyOrder(
                        new Finding(project, Kind.UNRECOGNIZED),
                        new Finding(record, Kind.UNRECOGNIZED));
        assertThat(UnrecognizedState.first(paths(), NAME))
                .as("the record it points to is never read")
                .extracting(Finding::kind)
                .isEqualTo(Kind.UNRECOGNIZED);
        assertThat(outside).hasContent("{\"" + NAME + "\":\"a\"}");
    }

    @Test
    void aDirectoryThatCannotBeListedIsNamedAsUnreadable() throws IOException {
        final Path project = Files.createDirectories(transport().resolve("room/addresses/web"));
        written(project.resolve("plan-1.json"), "{}");
        assertThat(project.toFile().setReadable(false)).isTrue();
        try {
            // An account that reads everything, as root does, cannot show this.
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isReadable(project));
            assertThat(UnrecognizedState.transport(paths()))
                    .containsExactly(new Finding(project, Kind.UNREADABLE));
            assertThat(UnrecognizedState.first(paths(), NAME))
                    .isEqualTo(new Finding(project, Kind.UNREADABLE));
        } finally {
            assertThat(project.toFile().setReadable(true)).isTrue();
        }
    }

    @Test
    void aPathIsShownOnOneLineAndWithoutWhatSteersATerminal() {
        final Path quoted = Path.of("/state/it's here.json");
        final Path newline = Path.of("/state/one\nline.json");
        final Path escape = Path.of("/state/\u001b[31mred.json");
        final Path bidi = Path.of("/state/a\u202eb.json");

        assertThat(UnrecognizedState.shown(quoted)).isEqualTo("/state/it's here.json");
        assertThat(UnrecognizedState.showsAsItIs(quoted)).isTrue();
        for (final Path each : List.of(newline, escape, bidi)) {
            assertThat(UnrecognizedState.showsAsItIs(each)).as(each.toString()).isFalse();
            assertThat(UnrecognizedState.shown(each))
                    .as(each.toString())
                    .doesNotContain("\n", "\u001b", "\u202e")
                    .contains("?");
        }
    }
}
