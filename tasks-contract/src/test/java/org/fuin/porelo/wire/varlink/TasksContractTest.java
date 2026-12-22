package org.fuin.porelo.wire.varlink;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The daemon's contract, carried by porelo-tasks-contract for a client outside porelo to read. */
class TasksContractTest {

    private static final String FOLDER = "varlink/org.fuin.porelo.Tasks1/";

    @TempDir Path dir;

    private static String read(final String name) throws IOException {
        try (InputStream in = TasksContractTest.class.getResourceAsStream("/" + FOLDER + name)) {
            assertThat(in).as("%s on porelo-tasks-contract's class path", name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** A class path of its own: each map one folder, each entry a file in the contract's place. */
    @SafeVarargs
    private ClassLoader loader(final Map<String, String>... roots) throws IOException {
        final URL[] urls = new URL[roots.length];
        for (int i = 0; i < roots.length; i++) {
            final Path root = dir.resolve("root" + i);
            for (final Map.Entry<String, String> file : roots[i].entrySet()) {
                final Path path = root.resolve(FOLDER + file.getKey());
                Files.createDirectories(path.getParent());
                Files.writeString(path, file.getValue());
            }
            urls[i] = root.toUri().toURL();
        }
        return new URLClassLoader(urls, null);
    }

    @Test
    void everyPartTheListNamesIsCarriedAndTheHeaderComesFirst() throws IOException {
        final List<String> parts = TasksContract.parts();

        assertThat(parts).first().isEqualTo("00-header");
        for (final String part : parts) {
            assertThat(read(part + ".varlink")).as(part).isNotBlank();
        }
        assertThat(TasksContract.description())
                .startsWith(read("00-header.varlink"))
                .contains("interface org.fuin.porelo.Tasks1");
    }

    @Test
    void everyPartCarriedIsNamedOnceInTheListAndEndsItsLastLine() throws IOException {
        // A part left off the list would ship and never be served; a part named twice would serve
        // the interface twice.
        final Path folder;
        try {
            folder =
                    Path.of(TasksContractTest.class.getResource("/" + FOLDER + "parts").toURI())
                            .getParent();
        } catch (final java.net.URISyntaxException ex) {
            throw new IllegalStateException(ex);
        }
        final TreeSet<String> carried;
        try (Stream<Path> files = Files.list(folder)) {
            carried =
                    files.map(file -> file.getFileName().toString())
                            .filter(name -> name.endsWith(".varlink"))
                            .map(name -> name.substring(0, name.length() - ".varlink".length()))
                            .collect(Collectors.toCollection(TreeSet::new));
        }
        final List<String> parts = TasksContract.parts();

        assertThat(parts).doesNotHaveDuplicates();
        assertThat(new TreeSet<>(parts)).isEqualTo(carried);
        for (final String part : parts) {
            assertThat(read(part + ".varlink")).as(part).endsWith("\n");
        }
    }

    @Test
    void aCommentAfterAPartsNameIsNotPartOfIt() throws IOException {
        final ClassLoader loader =
                loader(
                        Map.of(
                                "parts", "# the parts\n00-header   # the interface\n10-a\n",
                                "00-header.varlink", "interface org.fuin.porelo.Tasks1\n",
                                "10-a.varlink", "method A() -> ()\n"));

        assertThat(TasksContract.parts(loader)).containsExactly("00-header", "10-a");
        assertThat(TasksContract.description(loader))
                .isEqualTo("interface org.fuin.porelo.Tasks1\nmethod A() -> ()\n");
    }

    @Test
    void aListNamingAPartTwiceIsRefused() throws IOException {
        final ClassLoader loader =
                loader(
                        Map.of(
                                "parts", "00-header\n10-a\n00-header\n",
                                "00-header.varlink", "interface org.fuin.porelo.Tasks1\n",
                                "10-a.varlink", "method A() -> ()\n"));

        assertThatThrownBy(() -> TasksContract.parts(loader))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'00-header'")
                .hasMessageContaining("twice");
    }

    @Test
    void aPartWithoutItsLastLinesEndStillEndsBeforeTheNextPart() throws IOException {
        final ClassLoader loader =
                loader(
                        Map.of(
                                "parts", "00-header\n10-a\n",
                                "00-header.varlink", "interface org.fuin.porelo.Tasks1",
                                "10-a.varlink", "method A() -> ()\n"));

        assertThat(TasksContract.description(loader))
                .isEqualTo("interface org.fuin.porelo.Tasks1\nmethod A() -> ()\n");
    }

    @Test
    void aContractCarriedTwiceOnTheClassPathIsRefused() throws IOException {
        // An old porelo-wire that still carries them, or parts left in a module's classes from
        // before they moved, would otherwise be served in place of the current contract without
        // anybody seeing it.
        final Map<String, String> contract =
                Map.of(
                        "parts", "00-header\n",
                        "00-header.varlink", "interface org.fuin.porelo.Tasks1\n");
        final ClassLoader loader =
                loader(Map.of("00-header.varlink", "interface org.fuin.porelo.Tasks1\n"), contract);

        assertThatThrownBy(() -> TasksContract.description(loader))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("00-header.varlink")
                .hasMessageContaining("more than once");
    }

    private static String block(final String opener) {
        final java.util.regex.Matcher found =
                java.util.regex.Pattern.compile(
                                "(?ms)^" + java.util.regex.Pattern.quote(opener) + "\\n?(.*?)^\\)")
                        .matcher(TasksContract.description());

        assertThat(found.find()).as("'%s' is carried", opener).isTrue();
        return found.group(1);
    }

    @Test
    void aTasksRecordHoldsTheValuesItWasStartedWith() {
        assertThat(block("type TaskRecord ("))
                .as("the values it was started with, as Task.parameters")
                .contains("parameters: ?[string]ParameterValue")
                .as("its task's own name beside its container's")
                .contains("  task: string,\n")
                .contains("  name: string,\n")
                .as("no pair of issue and phase")
                .doesNotContain("work: ?[](issue: string, phase: string)");
    }

    @Test
    void aParameterValueHoldsOneFormForOneValueAndForAList() {
        assertThat(block("type ParameterValue ("))
                .contains("values: []string")
                .contains("origin: string")
                .doesNotContain("value: string");
    }

    @Test
    void aStartTakesNoWorkAndTakesTheScreeningSwitchAndNamesTheFileRefused() {
        final String description = TasksContract.description();

        assertThat(description)
                .contains("screenGiven: ?bool")
                .contains("givenRefused: ?string")
                .contains("\"given_withheld\" (65)")
                .contains("\"given_unscreened\" (69)")
                .contains("\"central_behind\" (69): a new task on a host")
                .doesNotContain("work: ?[](issue: string, phase: string)")
                .doesNotContain("WORK_REFUSED")
                .doesNotContain("issue_unreadable")
                .doesNotContain("issue_withheld");
        assertThat(block("method CanStart("))
                .as("CanStart screens nothing")
                .doesNotContain("screenGiven");
    }

    @Test
    void aStartMayAskForItsAttendedSessionAtOnce() {
        assertThat(block("method Start("))
                .contains("openSession: ?bool,")
                .contains("Taken only with mode AGENT");
        assertThat(block("method CanStart(")).doesNotContain("openSession");
    }

    @Test
    void aToolCallNamesItsSubAgentNotAnIssue() {
        assertThat(block("type ToolCall ("))
                .contains("subAgent: ?string")
                .doesNotContain("issue: ?string");
    }

    /**
     * The core every daemon offers: the methods a client needs to start and follow a task, and the
     * one that says what else the daemon offers.
     */
    private static final List<String> CORE =
            List.of(
                    "CanStart",
                    "Start",
                    "List",
                    "Watch",
                    "Show",
                    "Screen",
                    "Tail",
                    "Result",
                    "Stop",
                    "Remove",
                    "Projects",
                    "Agents",
                    "Describe");

    @Test
    void everyMethodBelongsToExactlyOneFunctionAndTheCoreIsTheThirteen() {
        final Map<String, List<String>> functions = TasksContract.functions();
        final java.util.regex.Matcher declared =
                java.util.regex.Pattern.compile("(?m)^method\\s+([A-Za-z0-9]+)\\s*\\(")
                        .matcher(TasksContract.description());
        final List<String> methods = new java.util.ArrayList<>();
        while (declared.find()) {
            methods.add(declared.group(1));
        }
        final List<String> placed =
                functions.values().stream().flatMap(List::stream).sorted().toList();

        assertThat(placed).as("each method under one function").doesNotHaveDuplicates();
        assertThat(placed).isEqualTo(methods.stream().sorted().toList());
        assertThat(functions.get("TaskControl")).containsExactlyInAnyOrderElementsOf(CORE);
        assertThat(functions.get("TaskFiles"))
                .containsExactlyInAnyOrder("HandIn", "HandIns", "TakeBack");
        assertThat(functions.get("TaskReports"))
                .containsExactlyInAnyOrder("Done", "Report", "Reports", "Shown", "ShownContent");
        assertThat(functions.get("TaskHistory"))
                .containsExactlyInAnyOrder(
                        "Logs",
                        "LogArchive",
                        "LogBefore",
                        "ScreenBefore",
                        "Usage",
                        "Records",
                        "RecordCalls");
        assertThat(functions.get("TaskCertificates"))
                .containsExactlyInAnyOrder(
                        "SignFor",
                        "VerifySignature",
                        "Certify",
                        "KeyStock",
                        "CertifyStock",
                        "EndStock",
                        "StockLeft");
        assertThat(functions.get("TaskCare"))
                .containsExactlyInAnyOrder(
                        "RefreshTask",
                        "WorkHeld",
                        "Label",
                        "Prepare",
                        "ImageSettings",
                        "Panic",
                        "LiftStartsHold");
        assertThat(functions)
                .containsOnlyKeys(
                        "TaskControl",
                        "TaskFiles",
                        "TaskReports",
                        "TaskHistory",
                        "TaskCertificates",
                        "TaskCare",
                        "Projects",
                        "Egress",
                        "Vault",
                        "Gate",
                        "Agents",
                        "Messaging",
                        "Machine",
                        "Events");
    }

    @Test
    void aPartWithMethodsAndNoFunctionIsRefused() throws IOException {
        final ClassLoader loader =
                loader(
                        Map.of(
                                "parts", "00-header\n10-a\n",
                                "00-header.varlink", "interface org.fuin.porelo.Tasks1\n",
                                "10-a.varlink", "method A() -> ()\n"));

        assertThatThrownBy(() -> TasksContract.functions(loader))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'10-a'")
                .hasMessageContaining("names no function");
    }

    @Test
    void aFunctionNamedByTwoPartsIsRefused() throws IOException {
        final ClassLoader loader =
                loader(
                        Map.of(
                                "parts", "00-header\n10-a Alpha\n20-b Alpha\n",
                                "00-header.varlink", "interface org.fuin.porelo.Tasks1\n",
                                "10-a.varlink", "method A() -> ()\n",
                                "20-b.varlink", "method B() -> ()\n"));

        assertThatThrownBy(() -> TasksContract.functions(loader))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'Alpha'")
                .hasMessageContaining("twice");
    }

    @Test
    void aFunctionBesideAPartIsNoPartOfItsName() throws IOException {
        final ClassLoader loader =
                loader(
                        Map.of(
                                "parts", "00-header\n10-a Alpha  # the first\n",
                                "00-header.varlink", "interface org.fuin.porelo.Tasks1\n",
                                "10-a.varlink", "method A() -> ()\nmethod B() -> ()\n"));

        assertThat(TasksContract.parts(loader)).containsExactly("00-header", "10-a");
        assertThat(TasksContract.functions(loader))
                .containsExactly(Map.entry("Alpha", List.of("A", "B")));
    }

    @Test
    void aTypeTwoFunctionsUseLiesInTheCommonPart() throws IOException {
        final Map<String, String> parts = new java.util.LinkedHashMap<>();
        for (final String part : TasksContract.parts()) {
            parts.put(part, read(part + ".varlink"));
        }

        assertThat(sharedOutsideCommon(TasksContract.functionsOfParts(), parts)).isEmpty();
    }

    @Test
    void aTypeReachedThroughAnotherTypeOrAnErrorCountsForEachFunctionThatReachesIt() {
        final Map<String, String> parts =
                Map.of(
                        "10-common", "type Shared (a: string)\n",
                        "20-a",
                                "type Inner (b: string)\ntype Outer (c: Inner)\n"
                                        + "method A() -> (y: Outer)\n",
                        "30-b", "error Failed (inner: Inner)\nmethod B() -> ()\n");

        assertThat(sharedOutsideCommon(Map.of("20-a", "Alpha", "30-b", "Beta"), parts))
                .containsExactly("Inner in 20-a: Alpha, Beta");
    }

    @Test
    void theCommonPartNamesNoTypeOfAFunction() {
        final Map<String, String> parts =
                Map.of(
                        "10-common", "error Failed (inner: Mine)\n",
                        "20-a", "type Mine (b: string)\nmethod A() -> (y: Mine)\n");

        assertThat(sharedOutsideCommon(Map.of("20-a", "Alpha"), parts))
                .containsExactly("Mine in 20-a: 10-common, Alpha");
    }

    @Test
    void aTypeDeclaredTwiceIsFound() {
        final Map<String, String> parts =
                Map.of(
                        "10-common", "type Twice (a: string)\n",
                        "20-a", "type Twice (b: string)\nmethod A() -> (y: Twice)\n");

        assertThatThrownBy(() -> sharedOutsideCommon(Map.of("20-a", "Alpha"), parts))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Twice");
    }

    @Test
    void aTypeTwoFunctionsUseOutsideTheCommonPartIsFound() {
        final Map<String, String> parts =
                Map.of(
                        "10-common", "type Shared (a: string)\n",
                        "20-a", "type Mine (b: string)\nmethod A(x: Mine) -> (y: Shared)\n",
                        "30-b", "method B() -> (z: Mine)\n");

        assertThat(sharedOutsideCommon(Map.of("20-a", "Alpha", "30-b", "Beta"), parts))
                .containsExactly("Mine in 20-a: Alpha, Beta");
    }

    /**
     * The types outside {@code 10-common} that the methods of more than one function reach, through
     * other types too, each as "type in part: functions".
     */
    private static List<String> sharedOutsideCommon(
            final Map<String, String> functionOfPart, final Map<String, String> parts) {
        final java.util.regex.Pattern declaration =
                java.util.regex.Pattern.compile(
                        "(?ms)^(method|type|error)\\s+([A-Za-z0-9_]+)\\s*(.*?)(?=^(?:method|type|error)\\s|\\z)");
        final java.util.regex.Pattern word =
                java.util.regex.Pattern.compile("\\b[A-Z][A-Za-z0-9_]*\\b");
        final Map<String, String> typePart = new java.util.HashMap<>();
        final Map<String, java.util.Set<String>> typeRefs = new java.util.HashMap<>();
        final Map<String, java.util.Set<String>> functionRefs = new java.util.TreeMap<>();
        for (final Map.Entry<String, String> part : parts.entrySet()) {
            final java.util.regex.Matcher found = declaration.matcher(part.getValue());
            while (found.find()) {
                final java.util.Set<String> refs = new java.util.TreeSet<>();
                for (final String line : found.group(3).lines().toList()) {
                    final int comment = line.indexOf('#');
                    final java.util.regex.Matcher name =
                            word.matcher(comment < 0 ? line : line.substring(0, comment));
                    while (name.find()) {
                        refs.add(name.group());
                    }
                }
                if ("type".equals(found.group(1))) {
                    assertThat(typePart.put(found.group(2), part.getKey()))
                            .as("the type %s declared once", found.group(2))
                            .isNull();
                    typeRefs.put(found.group(2), refs);
                } else if ("method".equals(found.group(1))) {
                    final String function = functionOfPart.get(part.getKey());
                    assertThat(function).as("the function of %s", part.getKey()).isNotNull();
                    functionRefs
                            .computeIfAbsent(function, key -> new java.util.TreeSet<>())
                            .addAll(refs);
                } else {
                    // An error is answered by the function of its part; one in the common part
                    // by several, so what it names counts as the common part's.
                    functionRefs
                            .computeIfAbsent(
                                    functionOfPart.getOrDefault(part.getKey(), part.getKey()),
                                    key -> new java.util.TreeSet<>())
                            .addAll(refs);
                }
            }
        }
        final Map<String, java.util.Set<String>> users = new java.util.TreeMap<>();
        for (final Map.Entry<String, java.util.Set<String>> function : functionRefs.entrySet()) {
            final java.util.Deque<String> todo = new java.util.ArrayDeque<>(function.getValue());
            final java.util.Set<String> seen = new java.util.HashSet<>();
            while (!todo.isEmpty()) {
                final String type = todo.pop();
                if (typePart.containsKey(type) && seen.add(type)) {
                    if ("10-common".equals(typePart.get(type))
                            && !"10-common".equals(function.getKey())) {
                        // What a common type names is reached by every function that uses it.
                        todo.addAll(typeRefs.get(type));
                        continue;
                    }
                    users.computeIfAbsent(type, key -> new java.util.TreeSet<>())
                            .add(function.getKey());
                    todo.addAll(typeRefs.get(type));
                }
            }
        }
        return users.entrySet().stream()
                .filter(type -> type.getValue().size() > 1)
                .filter(type -> !"10-common".equals(typePart.get(type.getKey())))
                .map(
                        type ->
                                type.getKey()
                                        + " in "
                                        + typePart.get(type.getKey())
                                        + ": "
                                        + String.join(", ", type.getValue()))
                .toList();
    }
}
