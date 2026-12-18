package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.model.SourceReleases;
import org.fuin.porelo.app.model.TaskSources;
import org.fuin.porelo.gate.SubtreeRelease;
import org.junit.jupiter.api.Test;

/** A person sees where each source stands and the command that sends what is left. */
class SourceLinesTest {

    private static final String COMMIT = "1".repeat(40);

    private static final TaskSources SOURCES =
            new TaskSources("c".repeat(40), List.of(source("docs"), source("lib")));

    @Test
    void eachSourceSaysWhereItStands() {
        final SourceReleases.Push pushed =
                new SourceReleases.Push(
                        "lib",
                        "/srv/lib.git",
                        "porelo/t",
                        SubtreeRelease.State.PUSHED,
                        COMMIT,
                        "2026-01-01T00:00:00Z",
                        "");

        assertThat(SourceLines.status("uc", null, "t", SOURCES, Map.of("lib", pushed), ""))
                .containsExactly(
                        "docs to /srv/docs.git  nothing released yet",
                        "lib to /srv/lib.git  pushed to porelo/t at 111111111111,"
                                + " 2026-01-01T00:00:00Z");
    }

    @Test
    void whatIsStillOpenNamesTheCommandThatSendsIt() {
        assertThat(SourceLines.status("uc", "app", "t", SOURCES, Map.of(), COMMIT).getLast())
                .endsWith(
                        "porelo gate approve --project uc --repository app --commit "
                                + COMMIT
                                + " -- t");
    }

    private static TaskSources.Source source(final String directory) {
        return new TaskSources.Source(
                directory,
                "/srv/" + directory + ".git",
                "porelo/t",
                true,
                "a".repeat(40),
                "b".repeat(40));
    }
}
