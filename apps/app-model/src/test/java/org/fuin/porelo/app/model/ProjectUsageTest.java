package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link ProjectUsage}, what the durable records say of each project's use. */
class ProjectUsageTest {

    @TempDir Path dir;

    private PoreloContext context() {
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(
                        new XdgPaths(
                                dir.resolve("config"),
                                dir.resolve("data"),
                                dir.resolve("state"),
                                dir.resolve("run"),
                                dir),
                        dir.resolve("bin")),
                arguments -> 0);
    }

    private ProjectUsage usage() {
        final PoreloContext context = context();
        return new ProjectUsage(context.paths(), context.runner());
    }

    @Test
    void theLatestUseOfEachProjectIsKeptWhateverOrderTheyComeIn() {
        final Map<String, Instant> used = new LinkedHashMap<>();

        ProjectUsage.recordUse(used, "uc", "2026-01-02T00:00:00Z");
        ProjectUsage.recordUse(used, "uc", "2026-01-01T00:00:00Z");
        ProjectUsage.recordUse(used, "web", "2026-01-01T00:00:00Z");
        ProjectUsage.recordUse(used, "uc", "2026-01-03T00:00:00Z");

        assertThat(used)
                .containsExactly(
                        Map.entry("uc", Instant.parse("2026-01-03T00:00:00Z")),
                        Map.entry("web", Instant.parse("2026-01-01T00:00:00Z")));
    }

    @Test
    void aTimeThatDoesNotParseRecordsNothing() {
        final Map<String, Instant> used = new LinkedHashMap<>();

        ProjectUsage.recordUse(used, "uc", "yesterday");

        assertThat(used).isEmpty();
    }

    @Test
    void anEventLineRecordsItsTimeAndAnIncompleteOneIsPassedOver() {
        final Map<String, Instant> used = new LinkedHashMap<>();

        ProjectUsage.recordEventUse(used, "uc", "{\"at\":\"2026-01-02T00:00:00Z\",\"kind\":\"x\"}");
        ProjectUsage.recordEventUse(used, "uc", "{\"at\":\"2026-01-0");
        ProjectUsage.recordEventUse(used, "uc", "{\"kind\":\"no time\"}");
        ProjectUsage.recordEventUse(used, "uc", "[\"at\"]");

        assertThat(used).containsExactly(Map.entry("uc", Instant.parse("2026-01-02T00:00:00Z")));
    }

    @Test
    void noTaskRecordsMeanNoUse() {
        assertThat(usage().lastUses()).isEmpty();
    }

    @Test
    void theMirroredNamesAreTheBareMirrorsSorted() throws Exception {
        final ProjectUsage usage = usage();
        Files.createDirectories(usage.mirrorOf("web"));
        Files.createDirectories(usage.mirrorOf("uc"));
        final Path mirrors = usage.mirrorOf("uc").getParent();
        Files.createDirectories(mirrors.resolve("not-a-mirror"));
        Files.writeString(mirrors.resolve("file.git"), "not a directory");

        assertThat(usage.mirroredNames()).containsExactly("uc", "web");
        assertThat(usage.mirrorOf("uc").getFileName()).hasToString("uc.git");
    }

    @Test
    void aProjectWithoutMirrorsHasNothingPending() {
        final ProjectUsage usage = usage();

        assertThat(usage.pendingIn("uc")).isZero();
        assertThat(usage.pendingInMirror(usage.mirrorOf("uc"))).isZero();
    }
}
