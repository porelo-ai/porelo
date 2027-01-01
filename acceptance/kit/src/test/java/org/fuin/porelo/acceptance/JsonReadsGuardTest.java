package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Guards that no kit step and no scenario of the suite reads a fact out of a porelo command's
 * printed text where the command answers {@code --json}.
 *
 * <p>It looks at every {@code porelo task status}, {@code task list}, {@code task start --detach},
 * {@code talk held}, {@code project default} (with or without {@code list}) and {@code agents} in
 * the suite's features and in the shell commands the kit's and the suite's Java builds, and flags
 * one without {@code --json} whose output goes into a pipe (of standard output or of both streams),
 * a command or process substitution, a redirect to a file, a pipeline continued on the next line,
 * or a following step that reads the output's text. A start without {@code --detach} answers no
 * JSON, so it is not looked at. A feature that asserts the printed form itself is named in {@link
 * #PRINTED_FORM} and says so in a comment of its own.
 */
class JsonReadsGuardTest {

    /** Every feature whose scenarios read the printed form of a listed command, and what of it. */
    static final Map<String, String> PRINTED_FORM =
            Map.ofEntries(
                    Map.entry("terminal.feature", "the task list a person reads"),
                    Map.entry(
                            "credentials/package-credentials.feature",
                            "the start's line on a repository"),
                    Map.entry(
                            "task/task-certified-by-the-person.feature",
                            "what a start that nobody certifies tells the person"),
                    Map.entry("task/task-commands.feature", "the commands' printed pages"),
                    Map.entry("task/task-list-watch.feature", "the list a person watches"),
                    Map.entry(
                            "task/task-restart.feature",
                            "what the list and status say after a restart"),
                    Map.entry(
                            "task/task-restart-conversation.feature",
                            "the list's restart notes and the start's session line"),
                    Map.entry("task/task-reboot-reproduced.feature", "the list's restart note"),
                    Map.entry("task/task-builds.feature", "the status page's build lines"),
                    Map.entry(
                            "task/task-records-exported.feature", "the status page's export line"),
                    Map.entry("machine/telemetry.feature", "that the list says nothing of it"),
                    Map.entry("task/task-mcp-servers.feature", "the status page's mcp tools line"),
                    Map.entry("task/task-hand-in.feature", "the status page's file line"),
                    Map.entry("task/task-unattended.feature", "the status page's ended line"),
                    Map.entry("task/task-memory-limit.feature", "the status page's ended line"),
                    Map.entry("task/task-forged.feature", "the note under the list's table"),
                    Map.entry("task/task-left-running.feature", "the status page's ended line"),
                    Map.entry("machine/apparmor-profile.feature", "the status page's ended line"),
                    Map.entry(
                            "task/task-guarded.feature",
                            "the supply chain and the start's notices"),
                    Map.entry(
                            "agents/agent-discovery.feature",
                            "the agents list's FROM column and note"),
                    Map.entry("agents/agent-login.feature", "the start's refusal"),
                    Map.entry("gate/gate-own-origin.feature", "the refusals of a start"),
                    Map.entry("gate/review-from-a-checkout.feature", "the start's refusal"),
                    Map.entry("project/bugfix-from-a-checkout.feature", "the start's refusals"),
                    Map.entry("project/project-default.feature", "the start's notices"),
                    Map.entry("task/task-host-directory.feature", "the start's refusal"),
                    Map.entry("task/task-network-block.feature", "the start's notices"),
                    Map.entry(
                            "task/task-network-interface.feature",
                            "the refusals of a start and a resume, and doctor's line"),
                    Map.entry(
                            "task/task-new-checkout.feature",
                            "the start's refusal and the approval's lines"),
                    Map.entry("task/task-parts-1.feature", "the start's refusal"),
                    Map.entry("task/task-parts-2.feature", "the start's refusal"),
                    Map.entry("task/task-refused.feature", "the start's refusal"),
                    Map.entry("task/task-repository-image.feature", "the start's notices"),
                    Map.entry(
                            "task/task-signs-for-a-listed-service.feature", "the start's refusal"),
                    Map.entry("task/task-source-builds.feature", "the status page's source lines"),
                    Map.entry("task/task-subtrees-1.feature", "the start's lines and refusal"),
                    Map.entry("task/task-subtrees-2.feature", "the start's lines and refusal"),
                    Map.entry("task/task-subtrees-3.feature", "the start's lines and refusal"),
                    Map.entry("task/task-subtrees-4.feature", "the start's lines and refusal"),
                    Map.entry("task/task-weaker.feature", "the list's mark"));

    /** The one-line comment a feature named in {@link #PRINTED_FORM} carries. */
    static final String FORM_COMMENT = "# Reads porelo's printed form";

    private static final String FEATURES = "suite/src/test/resources/org/fuin/porelo/acceptance";

    private static final Pattern COMMAND =
            Pattern.compile(
                    "porelo (task status|task list|task start|talk held"
                            + "|project default(?! (?:add|remove)\\b)(?: list)?|agents)(?![\\w-])");

    private static final Pattern STEP = Pattern.compile("^\\s*(Given|When|Then|And|But|\\*) ");

    private static final Pattern READS_TEXT =
            Pattern.compile(
                    "^\\s*(Then|And|But|\\*) its output (contains(?! no escape)"
                            + "|does not contain(?! the value of)|mentions one of|has a line matching)");

    private static final Pattern RUNNING =
            Pattern.compile("a script running ([\"'])(.*)\\1 mentions");

    private static final Pattern RUNS =
            Pattern.compile(
                    "a script runs ([\"'])(.*?)\\1( about the task| with the value of .*)?\\s*$");

    private static final Pattern LITERAL = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");

    /** Where a command's own words end: a list operator or a single pipe. */
    private static final Pattern SEGMENT_END = Pattern.compile(";|&&|\\|\\||(?<!\\|)\\|(?!\\|)");

    private static final Pattern REDIRECT =
            Pattern.compile("(?:^|[^0-9&>])>>?(?!\\s*/dev/null|\\s*&)|&>(?!\\s*/dev/null)");

    @Test
    void noStepAndNoScenarioCutsAFactOutOfPrintedText() {
        assertClean(acceptance());
    }

    @Test
    void everyFeatureOfPrintedFormIsThereAndSaysSo() throws IOException {
        for (final Map.Entry<String, String> named : PRINTED_FORM.entrySet()) {
            final Path feature = acceptance().resolve(FEATURES).resolve(named.getKey());
            assertThat(feature).as("%s, named as printed form", named.getKey()).isRegularFile();
            assertThat(Files.readString(feature))
                    .as("%s says that it reads the printed form", named.getKey())
                    .contains(FORM_COMMENT);
        }
    }

    @Test
    void aPlantedPipeIsFound() throws IOException {
        final Path root =
                planted(
                        "pipe",
                        """
                        Feature: planted
                            Scenario: planted
                                When a script runs "porelo task status {task} | grep marker" about the task
                                Then it exits zero
                        """);

        assertThatThrownBy(() -> assertClean(root))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("planted.feature:3: porelo task status: a pipe");
    }

    @Test
    void aPlantedCommandSubstitutionIsFound() throws IOException {
        final Path root =
                planted(
                        "substitution",
                        """
                        Feature: planted
                            Scenario: planted
                                When a script runs:
                                    \"""
                                    marker=$(porelo agents --verbose)
                                    echo "$marker"
                                    \"""
                                Then it exits zero
                        """);

        assertThatThrownBy(() -> assertClean(root))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("planted.feature:3: porelo agents: a command substitution");
    }

    @Test
    void aPlantedRedirectIsFound() throws IOException {
        final Path root =
                planted(
                        "redirect",
                        """
                        Feature: planted
                            Scenario: planted
                                When a script runs:
                                    \"""
                                    porelo task list > "$HOME/listed"
                                    grep marker "$HOME/listed"
                                    \"""
                                Then it exits zero
                        """);

        assertThatThrownBy(() -> assertClean(root))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("planted.feature:3: porelo task list: a redirect");
    }

    @Test
    void aPlantedPipelineContinuedOnTheNextLineIsFound() throws IOException {
        final Path root =
                planted(
                        "continued",
                        """
                        Feature: planted
                            Scenario: planted
                                When a script runs:
                                    \"""
                                    porelo talk held porelo-p_t \\
                                        | grep marker
                                    porelo project default list
                                        | grep marker
                                    \"""
                                Then it exits zero
                        """);

        assertThatThrownBy(() -> assertClean(root))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("planted.feature:3: porelo talk held: a pipe")
                .hasMessageContaining(
                        "planted.feature:3: porelo project default list: a pipeline continued");
    }

    @Test
    void aPlantedFollowingOutputStepIsFound() throws IOException {
        final Path root =
                planted(
                        "following",
                        """
                        Feature: planted
                            Scenario: planted
                                When a script runs "porelo task start marker --agent stub --detach"
                                Then its output contains "marker"
                                When a script runs "porelo task status marker --json"
                                Then its output contains "marker"
                                When a script runs "timeout 9 porelo task start marker --agent stub --prompt hi"
                                Then its output contains "marker"
                                Then a script running "porelo task list" mentions "marker"
                        """);

        assertThatThrownBy(() -> assertClean(root))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(
                        "planted.feature:3: porelo task start: a following output-text step")
                .hasMessageContaining(
                        "planted.feature:9: porelo task list: a following output-text step")
                .as("--json, and a start that cannot answer it, are no hits")
                .hasMessageNotContaining("planted.feature:5")
                .hasMessageNotContaining("planted.feature:7");
    }

    @Test
    void aPlantedListingOfDefaultWithoutItsListWordIsFound() throws IOException {
        // 'porelo project default' alone prints the same listing as 'project default list'.
        final Path root =
                planted(
                        "default",
                        """
                        Feature: planted
                            Scenario: planted
                                When a script runs "porelo project default | grep -c marker"
                                Then it exits zero
                                When a script runs "porelo project default add marker --name marker"
                                Then its output contains "marker"
                        """);

        assertThatThrownBy(() -> assertClean(root))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("planted.feature:3: porelo project default: a pipe")
                .as("adding to 'default' is no listing")
                .hasMessageNotContaining("planted.feature:5");
    }

    @Test
    void aPlantedProcessSubstitutionIsFound() throws IOException {
        final Path root =
                planted(
                        "process",
                        """
                        Feature: planted
                            Scenario: planted
                                When a script runs "grep -c marker <(porelo task list)"
                                Then it exits zero
                        """);

        assertThatThrownBy(() -> assertClean(root))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(
                        "planted.feature:3: porelo task list: a process substitution");
    }

    @Test
    void aPlantedPipeOfBothStreamsIsFound() throws IOException {
        final Path root =
                planted(
                        "both",
                        """
                        Feature: planted
                            Scenario: planted
                                When a script runs "porelo agents |& grep -c marker"
                                Then it exits zero
                        """);

        assertThatThrownBy(() -> assertClean(root))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("planted.feature:3: porelo agents: a pipe of both streams");
    }

    @Test
    void aPlantedPipeInAKitStepsShellCommandIsFound() throws IOException {
        final Path root = Path.of("target", "planted-json-reads", "java");
        final Path java = root.resolve("kit/src/main/java/org/fuin/porelo/acceptance/Planted.java");
        Files.createDirectories(java.getParent());
        Files.createDirectories(root.resolve(FEATURES));
        Files.writeString(
                java,
                """
                class Planted {
                    String command(String task) {
                        return "porelo task status "
                                + task
                                + " | awk '$1 == \\"marker\\" { print $2 }'";
                    }

                    String allowed(String task) {
                        return "porelo task status " + task + " --json";
                    }
                }
                """,
                StandardCharsets.UTF_8);

        assertThatThrownBy(() -> assertClean(root))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Planted.java:3: porelo task status: a pipe")
                .hasMessageNotContaining("Planted.java:9");
    }

    @Test
    void aPlantedHitInAFeatureOfPrintedFormIsLeftToIt() throws IOException {
        final Path root =
                planted(
                        "form",
                        """
                        Feature: planted
                            Scenario: planted
                                When a script runs "porelo task list | grep marker"
                                Then it exits zero
                        """);
        final Path named = root.resolve(FEATURES).resolve("terminal.feature");
        Files.move(root.resolve(FEATURES).resolve("planted.feature"), named);

        assertClean(root);
    }

    private static Path acceptance() {
        final Path kit = Path.of("").toAbsolutePath();
        final Path acceptance = kit.getParent();
        if (acceptance == null || !Files.isDirectory(acceptance.resolve(FEATURES))) {
            throw new IllegalStateException(
                    "the guard runs in the kit module, beside the suite: " + kit);
        }
        return acceptance;
    }

    private static Path planted(String name, String feature) throws IOException {
        final Path root = Path.of("target", "planted-json-reads", name);
        final Path file = root.resolve(FEATURES).resolve("planted.feature");
        Files.createDirectories(file.getParent());
        Files.deleteIfExists(root.resolve(FEATURES).resolve("terminal.feature"));
        Files.writeString(file, feature, StandardCharsets.UTF_8);
        return root;
    }

    /**
     * Fails listing every hit under an acceptance directory.
     *
     * @param root The directory holding {@code kit} and {@code suite}.
     */
    static void assertClean(Path root) {
        final List<String> hits = new ArrayList<>();
        final Path features = root.resolve(FEATURES);
        for (final Path feature : files(features, ".feature")) {
            final String relative = features.relativize(feature).toString();
            if (!PRINTED_FORM.containsKey(relative)) {
                featureHits(read(feature)).forEach(hit -> hits.add(relative + ":" + hit));
            }
        }
        for (final String tree : List.of("kit/src/main/java", "suite/src/test/java")) {
            for (final Path java : files(root.resolve(tree), ".java")) {
                javaHits(read(java)).forEach(hit -> hits.add(java.getFileName() + ":" + hit));
            }
        }
        assertThat(hits)
                .as(
                        "a fact read from printed text, where the command answers --json; read the"
                                + " field (its JSON answer steps, or --json and python3), or name the"
                                + " feature in PRINTED_FORM if it asserts the printed form itself")
                .isEmpty();
    }

    /**
     * Finds the hits in a feature.
     *
     * @param text The feature.
     * @return Each hit as {@code line: command: why}, the line the step begins on.
     */
    static List<String> featureHits(String text) {
        final String[] lines = text.split("\n", -1);
        final List<String> hits = new ArrayList<>();
        int at = 0;
        while (at < lines.length) {
            final String line = lines[at];
            if (!STEP.matcher(line).find()) {
                at++;
                continue;
            }
            final int step = at;
            final Matcher running = RUNNING.matcher(line);
            final Matcher runs = RUNS.matcher(line);
            String script = null;
            int end = at;
            if (running.find()) {
                script = running.group(2);
            } else if (runs.find()) {
                script = runs.group(2);
            } else if (at + 1 < lines.length && lines[at + 1].strip().equals("\"\"\"")) {
                int close = at + 2;
                while (close < lines.length && !lines[close].strip().equals("\"\"\"")) {
                    close++;
                }
                script = String.join("\n", List.of(lines).subList(at + 2, close));
                end = close;
            }
            if (script != null && COMMAND.matcher(script).find()) {
                final List<String> found = new ArrayList<>(shellHits(script));
                int next = end + 1;
                while (next < lines.length && !STEP.matcher(lines[next]).find()) {
                    next++;
                }
                final boolean readsText =
                        running.find(0)
                                || next < lines.length && READS_TEXT.matcher(lines[next]).find();
                if (readsText) {
                    final Matcher command = COMMAND.matcher(script);
                    while (command.find()) {
                        if (looked(command.group(), ownWords(script.substring(command.start())))) {
                            found.add(command.group() + ": a following output-text step");
                        }
                    }
                }
                for (final String hit : found) {
                    hits.add((step + 1) + ": " + hit);
                }
            }
            at = end + 1;
        }
        return hits;
    }

    /**
     * Finds the hits in a Java source: the shell command each statement's string literals make.
     *
     * @param text The source.
     * @return Each hit as {@code line: command: why}, the line its statement begins on.
     */
    static List<String> javaHits(String text) {
        final String[] lines = text.split("\n", -1);
        final List<String> hits = new ArrayList<>();
        int at = 0;
        boolean block = false;
        while (at < lines.length) {
            final String line = lines[at];
            final String stripped = line.strip();
            if (stripped.startsWith("*")
                    || stripped.startsWith("/*")
                    || stripped.startsWith("//")) {
                at++;
                continue;
            }
            if (count(line, "\"\"\"") % 2 == 1) {
                // A text block: its lines are the shell text as they stand.
                block = !block;
                if (block) {
                    int close = at + 1;
                    while (close < lines.length && !lines[close].contains("\"\"\"")) {
                        close++;
                    }
                    final String script = String.join("\n", List.of(lines).subList(at + 1, close));
                    for (final String hit : shellHits(script)) {
                        hits.add((at + 1) + ": " + hit);
                    }
                    at = close;
                    continue;
                }
                at++;
                continue;
            }
            if (!COMMAND.matcher(line).find() || !line.contains("\"")) {
                at++;
                continue;
            }
            int end = at;
            while (end < lines.length - 1 && !lines[end].strip().matches(".*[;{}]$")) {
                end++;
            }
            final StringBuilder shell = new StringBuilder();
            for (int each = at; each <= end; each++) {
                final Matcher literal = LITERAL.matcher(lines[each]);
                while (literal.find()) {
                    shell.append(literal.group(1).replace("\\\"", "\"").replace("\\\\", "\\"));
                }
            }
            for (final String hit : shellHits(shell.toString())) {
                hits.add((at + 1) + ": " + hit);
            }
            at = end + 1;
        }
        return hits;
    }

    /**
     * Finds the listed commands in a shell script whose output goes on into something that reads
     * its text.
     *
     * @param script The script.
     * @return Each hit as {@code command: why}.
     */
    static List<String> shellHits(String script) {
        final List<String> logical = new ArrayList<>();
        final StringBuilder current = new StringBuilder();
        for (final String line : script.split("\n", -1)) {
            current.append(current.isEmpty() ? line : " " + line.strip());
            if (current.toString().stripTrailing().endsWith("\\")) {
                final String joined = current.toString().stripTrailing();
                current.setLength(0);
                current.append(joined, 0, joined.length() - 1);
                continue;
            }
            logical.add(current.toString());
            current.setLength(0);
        }
        if (!current.isEmpty()) {
            logical.add(current.toString());
        }
        final List<String> hits = new ArrayList<>();
        for (int index = 0; index < logical.size(); index++) {
            final String line = logical.get(index);
            if (line.strip().startsWith("#")) {
                continue;
            }
            final Matcher command = COMMAND.matcher(line);
            while (command.find()) {
                final String rest = line.substring(command.start());
                final String words = ownWords(rest);
                if (!looked(command.group(), words)) {
                    continue;
                }
                final String before = line.substring(0, command.start());
                final List<String> why = new ArrayList<>();
                final int opened = count(before, "$(") + count(before, "<(") + count(before, ">(");
                if (opened > count(before, ")")) {
                    final int process =
                            Math.max(before.lastIndexOf("<("), before.lastIndexOf(">("));
                    why.add(
                            process > before.lastIndexOf("$(")
                                    ? "a process substitution"
                                    : "a command substitution");
                } else if (count(before, "`") % 2 == 1) {
                    why.add("a command substitution");
                }
                final String after = rest.substring(words.length());
                if (after.matches("(?s)\\s*\\|&.*")) {
                    why.add("a pipe of both streams");
                } else if (after.matches("(?s)\\s*\\|(?!\\|).*")) {
                    why.add("a pipe");
                }
                if (REDIRECT.matcher(words).find()) {
                    why.add("a redirect");
                }
                final String trimmed = line.stripTrailing();
                if (trimmed.endsWith("|") && !trimmed.endsWith("||")
                        || index + 1 < logical.size()
                                && logical.get(index + 1).strip().startsWith("|")) {
                    why.add("a pipeline continued");
                }
                if (!why.isEmpty()) {
                    hits.add(command.group() + ": " + String.join(", ", why));
                }
            }
        }
        return hits;
    }

    /**
     * Says whether a command is one the guard looks at: one without {@code --json}, and a start
     * only where it could answer JSON, detached.
     */
    private static boolean looked(String command, String words) {
        if (words.contains("--json")) {
            return false;
        }
        return !command.equals("porelo task start") || words.contains("--detach");
    }

    /** The command's own words, up to a list operator, a pipe or the end of its line. */
    private static String ownWords(String rest) {
        final String line = rest.split("\n", 2)[0];
        final Matcher end = SEGMENT_END.matcher(line);
        return end.find() ? line.substring(0, end.start()) : line;
    }

    private static int count(String text, String part) {
        int count = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + part.length())) {
            count++;
        }
        return count;
    }

    private static List<Path> files(Path directory, String suffix) {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> all = Files.walk(directory)) {
            return all.filter(path -> path.toString().endsWith(suffix)).sorted().toList();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
