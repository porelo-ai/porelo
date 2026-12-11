package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.task.TaskLaunch;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a person's start through the daemon takes for its run length from a project's mcp values.
 */
class PersonStartMinutesTest {

    private static final String HEAD =
            "project:\n  name: \"uc\"\n  security_class: \"guarded\"\nimage:\n  from:"
                    + " \"ubuntu:24.04\"\n";

    private static final String SECTION =
            "mcp:\n"
                    + "  methods: [\"Start\"]\n"
                    + "  agents:\n"
                    + "    alpha:\n"
                    + "  tasks: 1\n"
                    + "  minutes: 60\n";

    @TempDir Path dir;

    private PoreloContext context(final String file) throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final Path project = dir.resolve("project.yml");
        Files.writeString(project, file);
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(dir.resolve("data/porelo/projects/uc"), project + "\n");
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private static Map<String, Object> asked(final Object minutes, final String agent) {
        final Map<String, Object> asked = new HashMap<>();
        asked.put("project", "uc");
        asked.put("repository", "uc");
        asked.put("agent", agent);
        asked.put("prompt", "echo marker");
        if (minutes != null) {
            asked.put("minutes", minutes);
        }
        return asked;
    }

    @Test
    void aPersonsStartOverTheFilesLongestRunIsTakenAsGiven() throws IOException {
        final PoreloContext context = context(HEAD + SECTION);

        assertThat(
                        TaskRequestMapper.request(asked(500, "alpha"), context, Callers.PERSON)
                                .minutes())
                .as("above the file's mcp.minutes")
                .isEqualTo(500);
        assertThat(TaskRequestMapper.request(asked(5, "alpha"), context, Callers.PERSON).minutes())
                .as("below it")
                .isEqualTo(5);
    }

    @Test
    void aPersonsStartWithNoMinutesTakesWhatTheFileNames() throws IOException {
        final PoreloContext context = context(HEAD + SECTION);

        assertThat(
                        TaskRequestMapper.request(asked(null, "alpha"), context, Callers.PERSON)
                                .minutes())
                .isEqualTo(60);
    }

    @Test
    void aStartWithNoMinutesTakesThirtyWhereTheFileNamesNone() throws IOException {
        final PoreloContext without = context(HEAD + SECTION.replace("  minutes: 60\n", ""));

        assertThat(
                        TaskRequestMapper.request(asked(null, "alpha"), without, Callers.PERSON)
                                .minutes())
                .as("an mcp section without minutes is not its 240")
                .isEqualTo(TaskLaunch.DEFAULT_MINUTES);
        assertThat(
                        TaskRequestMapper.request(asked(500, "alpha"), without, Callers.PERSON)
                                .minutes())
                .isEqualTo(500);
    }

    @Test
    void aStartInAProjectWithNoMcpSectionTakesThirtyOrItsOwn() throws IOException {
        final PoreloContext none = context(HEAD);

        assertThat(TaskRequestMapper.request(asked(null, "alpha"), none, Callers.PERSON).minutes())
                .isEqualTo(TaskLaunch.DEFAULT_MINUTES);
        assertThat(TaskRequestMapper.request(asked(400, "alpha"), none, Callers.PERSON).minutes())
                .isEqualTo(400);
    }

    @Test
    void aStartInTheDefaultProjectTakesThirtyOrItsOwn() throws IOException {
        final PoreloContext context = context(HEAD);
        final Map<String, Object> none = asked(null, "alpha");
        none.put("project", "default");
        none.remove("repository");
        final Map<String, Object> own = asked(400, "alpha");
        own.put("project", "default");
        own.remove("repository");

        assertThat(TaskRequestMapper.request(none, context, Callers.PERSON).minutes())
                .isEqualTo(TaskLaunch.DEFAULT_MINUTES);
        assertThat(TaskRequestMapper.request(own, context, Callers.PERSON).minutes())
                .isEqualTo(400);
    }

    @Test
    void aPersonsStartNamingAnAgentTheFileDoesNotListIsNotRefusedForIt() throws IOException {
        final PoreloContext context = context(HEAD + SECTION);

        assertThat(
                        TaskRequestMapper.request(asked(null, "gamma"), context, Callers.PERSON)
                                .agentName())
                .isEqualTo("gamma");
    }

    @Test
    void aChildsStartWithNoMinutesKeepsThirtyWhateverTheFileNames() throws IOException {
        final PoreloContext context = context(HEAD + SECTION.replace("minutes: 60", "minutes: 90"));

        final int[] minutes = new int[1];
        minutes[0] =
                TaskRequestMapper.request(
                                asked(null, "alpha"), context, Callers.task("porelo-uc-lead"))
                        .minutes();

        assertThat(minutes[0]).isEqualTo(TaskLaunch.DEFAULT_MINUTES);
    }
}
