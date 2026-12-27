package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Keeps a direct print to standard error out of the main sources, and everything but fixed words
 * out of what a line of the log sends to a collector. Harm guarded: a line no trace ever shows, and
 * a secret, a path or a chosen name that leaves this machine with one.
 */
class StandardErrorScanTest {

    private static final String PERSON =
            "a person at the terminal reads it: a prompt, a refusal or an ending of the command line";

    private static final String OWN_MAIN =
            "a program's entry point hands its streams on, before any telemetry is open";

    private static final String HOST = "porelo-host and the hooks open no telemetry";

    private static final String TO = "/src/main/java/org/fuin/porelo/";

    /** Each file that names standard error, how often, and why it may. The list only shrinks. */
    private static final Map<String, Allowed> ALLOWED =
            Map.ofEntries(
                    Map.entry(
                            "agents/api" + TO + "agent/api/AgentMain.java",
                            new Allowed(2, OWN_MAIN)),
                    Map.entry(
                            "builds/api" + TO + "build/api/BuildMain.java",
                            new Allowed(2, OWN_MAIN)),
                    Map.entry(
                            "ecosystems/api" + TO + "ecosystem/api/EcosystemMain.java",
                            new Allowed(2, OWN_MAIN)),
                    Map.entry("client" + TO + "client/PoreloClient.java", new Allowed(1, OWN_MAIN)),
                    Map.entry("daemon" + TO + "daemon/PoreloDaemon.java", new Allowed(1, OWN_MAIN)),
                    Map.entry("hooks" + TO + "hooks/NftHook.java", new Allowed(1, HOST)),
                    Map.entry("hooks" + TO + "hooks/ReaderHook.java", new Allowed(1, HOST)),
                    Map.entry("hooks" + TO + "hooks/SupervisorHook.java", new Allowed(1, HOST)),
                    Map.entry("host" + TO + "host/HostPush.java", new Allowed(1, HOST)),
                    Map.entry("host" + TO + "host/PoreloHost.java", new Allowed(1, HOST)),
                    Map.entry(
                            "wire-adapter" + TO + "wire/ChosenEnvironment.java",
                            new Allowed(
                                    1, "a published module names no telemetry; fixed words alone")),
                    Map.entry(
                            "builds/api" + TO + "build/api/AdapterOutput.java",
                            new Allowed(
                                    1,
                                    "a published module names no telemetry; the adapter's own words")),
                    Map.entry(
                            "apps/app-gate" + TO + "app/gate/SignedMerging.java",
                            new Allowed(1, "a leftover folder, which goes at the next start")),
                    Map.entry("apps/app" + TO + "app/PoreloCli.java", new Allowed(5, PERSON)),
                    Map.entry(
                            "apps/app-messaging" + TO + "app/messaging/TransportRun.java",
                            new Allowed(1, PERSON)),
                    Map.entry(
                            "apps/app-account" + TO + "app/account/FollowCredential.java",
                            new Allowed(1, PERSON)),
                    Map.entry(
                            "apps/app-identity" + TO + "app/identity/ConsoleTerminal.java",
                            new Allowed(1, PERSON)),
                    Map.entry(
                            "apps/app-organization" + TO + "app/organization/OrgCreateCommand.java",
                            new Allowed(1, PERSON)),
                    Map.entry(
                            "core-process" + TO + "core/process/RunningTelemetry.java",
                            new Allowed(4, "where the log's lines are printed")));

    /** The sum of the list, which may only fall. */
    private static final int BOUND = 29;

    private static final Pattern PRINT =
            Pattern.compile(
                    "System\\s*\\.\\s*(?:err\\b|getLogger\\s*\\()|\\.printStackTrace\\(\\s*\\)");

    private static final Pattern LOG =
            Pattern.compile("ProgramLog\\s*\\.\\s*(line|lines|failed|writer)\\(");

    /** What hands the log on as a function, or hides its name: no words stand there to judge. */
    private static final Pattern HANDED_ON =
            Pattern.compile("ProgramLog\\s*::|import\\s+static\\s+[\\w.]*\\bProgramLog\\b");

    private static final String LITERAL = "\"(?:[^\"\\\\]|\\\\.)*\"";

    private static final String PART = "(?:" + LITERAL + "|[A-Z][A-Z0-9_]*|\\d[\\d_]*L?)";

    private static final String PARTS = PART + "(?:\\s*\\+\\s*" + PART + ")*";

    /** Literals and constants, joined. */
    private static final Pattern FIXED = Pattern.compile(PARTS);

    private static final Pattern NAME = Pattern.compile("[A-Z][A-Z0-9_]*");

    private record Allowed(int times, String reason) {}

    @Test
    void standardErrorIsNamedOnlyWhereTheListSaysWhy() throws IOException {
        final Map<String, Integer> found = new TreeMap<>();
        for (final Map.Entry<String, String> source : sources().entrySet()) {
            final int times = (int) PRINT.matcher(source.getValue()).results().count();
            if (times > 0) {
                found.put(source.getKey(), times);
            }
        }

        final Map<String, Integer> allowed = new TreeMap<>();
        ALLOWED.forEach((file, each) -> allowed.put(file, each.times()));
        assertThat(found)
                .as("a line of the log goes through ProgramLog; what is gone leaves the list")
                .isEqualTo(allowed);
        assertThat(allowed.values().stream().mapToInt(Integer::intValue).sum())
                .as("the list only shrinks: lower the bound with it")
                .isEqualTo(BOUND);
    }

    @Test
    void whatALineSendsToACollectorIsFixedWordsAlone() throws IOException {
        final List<String> wrong = new ArrayList<>();
        int calls = 0;
        for (final Map.Entry<String, String> source : sources().entrySet()) {
            final Matcher call = LOG.matcher(source.getValue());
            while (call.find()) {
                calls++;
                final String words = words(call.group(1), source.getValue(), call.end());
                if (!fixed(words, source.getValue())) {
                    wrong.add(source.getKey() + ": " + words);
                }
            }
            HANDED_ON
                    .matcher(source.getValue())
                    .results()
                    .forEach(each -> wrong.add(source.getKey() + ": " + each.group()));
        }

        assertThat(calls).as("the scan finds the calls").isGreaterThan(40);
        assertThat(wrong).as("words that are more than literals and constants").isEmpty();
    }

    @Test
    void aPlantedMessageInTheWordsIsFound() {
        for (final String call :
                List.of(
                        "line(ex.getMessage())",
                        "line(\"a, (b\", \"c: \" + ex.getMessage())",
                        "failed(\"a\", what, ex)",
                        "lines(\"a\", String.valueOf(TASK))",
                        "writer(task + \" said\")")) {
            final int open = call.indexOf('(');
            assertThat(fixed(words(call.substring(0, open), call, open + 1), call))
                    .as(call)
                    .isFalse();
        }
    }

    @Test
    void aConstantIsFixedOnlyWhereItsOwnValueIs() {
        final String code =
                """
                static final int LIMIT = 4;
                private static final String WAIT = "messages; wait for " + LIMIT;
                static final String HOME = System.getProperty("user.home");
                static final String BELOW = "in " + HOME;
                static final String SELF = "a" + SELF;
                """;

        assertThat(fixed("\"b \" + LIMIT", code)).isTrue();
        assertThat(fixed("WAIT", code)).isTrue();
        for (final String computed : List.of("HOME", "\"b \" + BELOW", "SELF", "ELSEWHERE")) {
            assertThat(fixed(computed, code)).as(computed).isFalse();
        }
    }

    @Test
    void aLogHandedOnAndALoggerOfTheSystemAreFound() {
        assertThat("lines.forEach(ProgramLog::line)").containsPattern(HANDED_ON);
        assertThat("import static org.fuin.porelo.core.process.ProgramLog.line;")
                .containsPattern(HANDED_ON);
        assertThat("lines.map(TerminalText::line)").doesNotContainPattern(HANDED_ON);
        assertThat("System.getLogger(\"a\").log(level, text)").containsPattern(PRINT);
        assertThat("System\n    .err.println(text)").containsPattern(PRINT);
    }

    /** Whether words are literals and constants of the same file whose own values are fixed. */
    private static boolean fixed(final String words, final String code) {
        return fixed(words, code, Set.of());
    }

    private static boolean fixed(final String words, final String code, final Set<String> within) {
        if (!FIXED.matcher(words).matches()) {
            return false;
        }
        return NAME.matcher(words.replaceAll(LITERAL, ""))
                .results()
                .map(MatchResult::group)
                .allMatch(
                        name -> {
                            final Matcher value =
                                    Pattern.compile(
                                                    "static\\s+final\\s+(?:String|int|long)\\s+"
                                                            + name
                                                            + "\\s*=\\s*("
                                                            + PARTS
                                                            + ")\\s*;")
                                            .matcher(code);
                            final Set<String> inside = new HashSet<>(within);
                            return inside.add(name)
                                    && value.find()
                                    && fixed(value.group(1), code, inside);
                        });
    }

    /** The argument that leaves this machine: the only one, or the second. */
    private static String words(final String method, final String code, final int start) {
        final List<String> arguments = new ArrayList<>();
        int depth = 0;
        int from = start;
        for (int at = start; ; at++) {
            final char c = code.charAt(at);
            if (c == '"' || c == '\'') {
                at++;
                while (code.charAt(at) != c) {
                    at += code.charAt(at) == '\\' ? 2 : 1;
                }
            } else if (c == '(') {
                depth++;
            } else if (c == ',' && depth == 0) {
                arguments.add(code.substring(from, at).strip());
                from = at + 1;
            } else if (c == ')' && depth-- == 0) {
                arguments.add(code.substring(from, at).strip());
                break;
            }
        }
        return arguments.get(method.equals("writer") || arguments.size() == 1 ? 0 : 1);
    }

    /** The product's main sources by path, without their comments. */
    private static Map<String, String> sources() throws IOException {
        final Path root = RepositoryFiles.root();
        final Map<String, String> sources = new TreeMap<>();
        for (final Path file : RepositoryFiles.of(root)) {
            final String name = root.relativize(file).toString();
            if (name.endsWith(".java")
                    && name.contains("/src/main/java/")
                    && !name.startsWith("acceptance/")
                    && !name.startsWith("apps/app-test-support/")
                    && !name.startsWith("testing/")
                    && !name.endsWith("/core/process/ProgramLog.java")) {
                sources.put(name, JavaSource.withoutComments(Files.readString(file)));
            }
        }
        return sources;
    }
}
