package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.fuin.porelo.app.FilterFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm guarded: a file given to a task that the installed filter withholds is handed over, or one
 * nobody could screen is handed over as if it had passed.
 */
class GivenScreenInstalledTest {

    @TempDir Path dir;

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                "XDG_DATA_HOME".equals(name)
                                        ? dir.resolve("data").toString()
                                        : null,
                        dir);
        return new PoreloContext(
                new ProcessCommandRunner(Duration.ofSeconds(20)),
                new PoreloPaths(xdg, dir.resolve("bin")),
                arguments -> 0);
    }

    private java.util.Optional<GivenScreen.Stopped> screen(final PoreloContext context)
            throws IOException {
        return GivenScreen.screen(
                GivenScreen.installed(context), Map.of("notes", "fine", "plan", "BAD text"));
    }

    @Test
    void aFileTheInstalledFilterRejectsIsWithheldAndNamedByItsGivenNameAlone() throws IOException {
        final PoreloContext context = context();
        FilterFixture.installScreening(
                context.paths().adapters().roots().getFirst(), "any-filter", 0);

        final GivenScreen.Stopped stopped = screen(context).orElseThrow();

        assertThat(stopped.reason()).isEqualTo(StartRefusal.GIVEN_WITHHELD);
        assertThat(stopped.file()).isEqualTo("plan");
        assertThat(stopped.line()).doesNotContain("BAD");
    }

    @Test
    void filesTheFilterAcceptsAreGiven() throws IOException {
        final PoreloContext context = context();
        FilterFixture.installScreening(
                context.paths().adapters().roots().getFirst(), "any-filter", 0);

        assertThat(GivenScreen.screen(GivenScreen.installed(context), Map.of("notes", "fine")))
                .isEmpty();
    }

    @Test
    void noInstalledFilterLeavesTheFilesUnscreened() throws IOException {
        assertThat(screen(context()).orElseThrow().reason())
                .isEqualTo(StartRefusal.GIVEN_UNSCREENED);
    }

    @Test
    void anExitOtherThanZeroOrOneLeavesTheFilesUnscreened() throws IOException {
        final PoreloContext context = context();
        FilterFixture.installScreening(
                context.paths().adapters().roots().getFirst(), "any-filter", 2);

        assertThat(
                        GivenScreen.screen(GivenScreen.installed(context), Map.of("notes", "fine"))
                                .orElseThrow()
                                .reason())
                .isEqualTo(StartRefusal.GIVEN_UNSCREENED);
    }

    @Test
    void aTextWithANulNeverReachesTheFilter() throws IOException {
        final PoreloContext context = context();
        FilterFixture.installScreening(
                context.paths().adapters().roots().getFirst(), "any-filter", 0);

        assertThat(
                        GivenScreen.screen(GivenScreen.installed(context), Map.of("a", "x\0y"))
                                .orElseThrow()
                                .reason())
                .isEqualTo(StartRefusal.GIVEN_UNSCREENED);
    }
}
