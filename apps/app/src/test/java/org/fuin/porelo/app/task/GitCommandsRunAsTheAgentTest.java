package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Keeps every git Porelo runs in a workspace the agent writes behind {@code TaskCommands.ask} and
 * {@code TaskCommands.execute}, which exec as the container's agent user.
 *
 * <p>The commands are the workspace's clone, its pinned-head fetch, the rescue's push and the
 * census of what it holds. Handed to any other method, such as one that execs as the container's
 * root, a hook, filter, fsmonitor, sshCommand or credential helper the agent planted would run with
 * more rights than the agent has. A source scan, since what it follows is the call a command is
 * handed to.
 */
class GitCommandsRunAsTheAgentTest {

    private static final Pattern GIT_COMMAND =
            Pattern.compile(
                    "TaskWorkspace\\.pushCommand\\(|TaskWorkspace\\.pinnedHeadCommand\\(|"
                            + "workspace\\.cloneCommand\\(|\\bCENSUS\\b");

    private static final Pattern AS_THE_AGENT = Pattern.compile("\\.(ask|execute)\\(");

    @Test
    void everyCallSiteHandsItsCommandToAskOrExecute() throws IOException {
        final Path root = repository();
        final List<String> found = new ArrayList<>();
        final List<String> wrong = new ArrayList<>();
        for (final Path source : sources(root)) {
            final String text = Files.readString(source, StandardCharsets.UTF_8);
            for (final String site : callSites(text)) {
                found.add(root.relativize(source) + ": " + site.strip());
                if (!AS_THE_AGENT.matcher(site).find()) {
                    wrong.add(root.relativize(source) + ": " + site.strip());
                }
            }
        }

        assertThat(found)
                .as("the call sites of the clone, the pinned head, the rescue push and the census")
                .hasSize(4)
                .anyMatch(site -> site.contains("pushCommand"))
                .anyMatch(site -> site.contains("pinnedHeadCommand"))
                .anyMatch(site -> site.contains("cloneCommand"))
                .anyMatch(site -> site.contains("CENSUS"));
        assertThat(wrong).as("call sites that hand a git command to another method").isEmpty();
    }

    @Test
    void theScanFindsACommandHandedToAnotherMethod() {
        assertThat(
                        callSites(
                                "podman.ask(c, Map.of(), TaskWorkspace.pushCommand());\n"
                                        + "podman.rootExec(c, TaskWorkspace.pushCommand());\n"))
                .hasSize(2)
                .satisfies(
                        sites -> {
                            assertThat(AS_THE_AGENT.matcher(sites.get(0)).find()).isTrue();
                            assertThat(AS_THE_AGENT.matcher(sites.get(1)).find()).isFalse();
                        });
    }

    /** The statements that name a git command, each from the statement before it. */
    private static List<String> callSites(final String text) {
        final List<String> sites = new ArrayList<>();
        final var matcher = GIT_COMMAND.matcher(text);
        while (matcher.find()) {
            final int line = text.lastIndexOf('\n', matcher.start());
            final String own = text.substring(line + 1, text.indexOf('\n', matcher.end()));
            final String stripped = own.strip();
            if (stripped.startsWith("*")
                    || stripped.startsWith("//")
                    || stripped.contains(" static ")
                    || stripped.contains("final String CENSUS")
                    || stripped.contains("public java.util.List<String> cloneCommand")) {
                continue;
            }
            final int begin = Math.max(statementStart(text, matcher.start()), 0);
            sites.add(text.substring(begin, text.indexOf(';', matcher.end()) + 1));
        }
        return sites;
    }

    private static int statementStart(final String text, final int at) {
        int start = at;
        while (start > 0 && ";{}".indexOf(text.charAt(start - 1)) < 0) {
            start--;
        }
        return start;
    }

    private static Path repository() {
        Path here = Path.of("").toAbsolutePath();
        while (here != null && !Files.isDirectory(here.resolve("apps/app-task"))) {
            here = here.getParent();
        }
        assertThat(here).as("the repository's root, above the working directory").isNotNull();
        return here;
    }

    private static List<Path> sources(final Path root) throws IOException {
        final List<Path> sources = new ArrayList<>();
        for (final String module : List.of("apps/app-task", "apps/app-model")) {
            try (Stream<Path> walk = Files.walk(root.resolve(module))) {
                walk.filter(path -> path.toString().endsWith(".java"))
                        .filter(path -> path.toString().contains("/src/main/java/"))
                        .forEach(sources::add);
            }
        }
        return sources;
    }
}
