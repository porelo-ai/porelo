package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.DynamicContainer.dynamicContainer;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.daemon.ContractParameters.Parameter;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/**
 * Calls every method of the contract with one malformed field at a time and holds that each call is
 * refused with {@code org.varlink.service.InvalidParameter} naming that field before the method
 * acts: a required field left out or sent as null, and any field sent as a value of another type
 * than the contract's.
 *
 * <p>Harm: a malformed call that a lenient reader turns into a default acts for real; a dry run
 * sent as text runs the change it was meant to preview. Every other field of the call is
 * well-formed, built from the contract's own types, so only the one field can be what is refused. A
 * field of a named or inline type with fields is also sent with one of its own required fields left
 * out or wrongly typed, which is refused naming the outer field.
 *
 * <p>Each case runs against a daemon of its own over a socket in a fresh folder, with a recording
 * command runner: that no command ran is what shows a method that runs commands did not act; a
 * method that runs none is judged by its answer alone. A method the daemon answers only as a stream
 * is called again with {@code more}, and no reply may come before its refusal.
 */
class StrictRequestsTest {

    private static final String INVALID = TypedMethods.INVALID_PARAMETER;

    private static final String STREAM_REQUIRED = PoreloDaemon.INTERFACE + ".StreamRequired";

    /** Long enough for any refusal; a method that acts on a lenient read may wait on something. */
    private static final Duration ANSWER_WITHIN = Duration.ofSeconds(5);

    /** A well-formed text, harmless wherever it lands: a name, a path, an argument. */
    private static final String MARKER = "marker";

    @TempDir Path dir;

    /** What one case sends: the method, the field it makes malformed, how, and the call. */
    record Case(String method, String field, String how, Map<String, @Nullable Object> call) {

        String name() {
            return field + " " + how;
        }
    }

    @TestFactory
    Stream<DynamicContainer> everyMalformedFieldIsRefusedNamingItBeforeTheMethodActs() {
        final Map<String, List<Case>> cases = cases(PoreloDaemon.description());
        return cases.entrySet().stream()
                .map(
                        method ->
                                dynamicContainer(
                                        method.getKey(),
                                        method.getValue().stream()
                                                .map(
                                                        one ->
                                                                dynamicTest(
                                                                        one.name(),
                                                                        () -> run(one)))));
    }

    /**
     * The methods no call of this test reaches, each with why; each case of one is reported skipped
     * by name.
     */
    static final Map<String, String> SKIPPED =
            Map.of(
                    "SignFor",
                    "served on a task's own socket alone, which a running task opens; the"
                            + " person's socket answers MethodNotFound, and McpTaskSocketsTest"
                            + " holds its fields to strict reading there");

    private void run(final Case one) throws Exception {
        final String skipped = SKIPPED.get(one.method());
        if (skipped != null) {
            Assumptions.abort(one.method() + " " + skipped);
        }
        refusedBeforeActing(one);
    }

    // Harm: a contract method or field the cases leave out is never held to strict reading.
    @Test
    void theCasesCoverEveryMethodWithParametersAndEachOfItsFields() {
        final String description = PoreloDaemon.description();
        final Map<String, List<Parameter>> contract = ContractParameters.read(description);
        final Map<String, List<Case>> cases = cases(description);

        final List<String> withParameters =
                contract.entrySet().stream()
                        .filter(method -> !method.getValue().isEmpty())
                        .map(Map.Entry::getKey)
                        .toList();
        assertThat(cases.keySet()).containsExactlyElementsOf(withParameters);
        assertThat(withParameters).containsAll(SKIPPED.keySet());
        for (final String method : withParameters) {
            for (final Parameter parameter : contract.get(method)) {
                final List<String> named = cases.get(method).stream().map(Case::name).toList();
                assertThat(named)
                        .as(method)
                        .anyMatch(name -> name.startsWith(parameter.name() + " as "));
                if (!parameter.optional()) {
                    assertThat(named)
                            .as(method)
                            .contains(parameter.name() + " missing", parameter.name() + " null");
                }
            }
        }
        assertThat(cases.get("Tighten"))
                .extracting(Case::name)
                .containsExactly("dryRun missing", "dryRun null", "dryRun as a string");
        assertThat(cases.get("Tighten").get(2).call()).isEqualTo(Map.of("dryRun", MARKER));
        assertThat(cases.get("NarrowTask"))
                .extracting(Case::name)
                .contains("scope as a number", "dryRun as a string");
        assertThat(cases.get("CredentialDeclare"))
                .extracting(Case::name)
                .contains("instance.adapter missing", "instance.address as a number");
    }

    // Harm: a well-formed value the cases build is itself malformed, so a refusal of it passes
    // for the refusal of the field under test.
    @Test
    void aWellFormedCallIsBuiltFromTheContractsTypes() {
        final String description = PoreloDaemon.description();
        final Values values = new Values(ContractTypes.read(description));

        assertThat(values.wellFormed("?[]?string")).isEqualTo(List.of(MARKER));
        assertThat(values.wellFormed("[string]int")).isEqualTo(Map.of(MARKER, 1L));
        assertThat(values.wellFormed("(DONE, BLOCKED)")).isEqualTo("DONE");
        assertThat(values.wellFormed("Scope")).isEqualTo("RUN");
        assertThat(values.wellFormed("CredentialInstance"))
                .isEqualTo(Map.of("adapter", MARKER, "address", MARKER));
        assertThat(values.wellFormed("Place")).isEqualTo(Map.of());
        assertThat(values.wellFormed("Need"))
                .isEqualTo(Map.of("service", MARKER, "holder", Map.of("kind", MARKER)));
    }

    /**
     * Every case of every method that has parameters, in the contract's order.
     *
     * @param description The interface description.
     * @return The cases by method.
     */
    static Map<String, List<Case>> cases(final String description) {
        final Values values = new Values(ContractTypes.read(description));
        final Map<String, List<Case>> cases = new LinkedHashMap<>();
        for (final Map.Entry<String, List<Parameter>> method :
                ContractParameters.read(description).entrySet()) {
            if (method.getValue().isEmpty()) {
                continue;
            }
            cases.put(method.getKey(), casesOf(method.getKey(), method.getValue(), values));
        }
        return cases;
    }

    private static List<Case> casesOf(
            final String method, final List<Parameter> parameters, final Values values) {
        final Map<String, @Nullable Object> wellFormed = new LinkedHashMap<>();
        for (final Parameter parameter : parameters) {
            if (!parameter.optional()) {
                wellFormed.put(parameter.name(), values.wellFormed(parameter));
            } else if (parameter.name().equals("dryRun")) {
                // A dry run wherever one can be asked for: what a red case may do stays a preview.
                wellFormed.put(parameter.name(), true);
            }
        }
        final List<Case> cases = new ArrayList<>();
        for (final Parameter parameter : parameters) {
            final String field = parameter.name();
            if (!parameter.optional()) {
                final Map<String, @Nullable Object> missing = new LinkedHashMap<>(wellFormed);
                missing.remove(field);
                cases.add(new Case(method, field, "missing", missing));
                final Map<String, @Nullable Object> sentNull = new LinkedHashMap<>(wellFormed);
                sentNull.put(field, null);
                cases.add(new Case(method, field, "null", sentNull));
            }
            final Wrong wrong = values.wrong(parameter.type());
            final Map<String, @Nullable Object> typed = new LinkedHashMap<>(wellFormed);
            typed.put(field, wrong.value());
            cases.add(new Case(method, field, "as " + wrong.what(), typed));
            final Map<String, @Nullable Object> fields = values.fieldsOf(parameter.type());
            if (fields != null) {
                for (final Parameter inner : values.parametersOf(parameter.type())) {
                    if (!inner.optional()) {
                        final Map<String, @Nullable Object> value = new LinkedHashMap<>(fields);
                        value.remove(inner.name());
                        final Map<String, @Nullable Object> call = new LinkedHashMap<>(wellFormed);
                        call.put(field, value);
                        cases.add(new Case(method, field + "." + inner.name(), "missing", call));
                    }
                    final Wrong innerWrong = values.wrong(inner.type());
                    final Map<String, @Nullable Object> value = new LinkedHashMap<>(fields);
                    value.put(inner.name(), innerWrong.value());
                    final Map<String, @Nullable Object> call = new LinkedHashMap<>(wellFormed);
                    call.put(field, value);
                    cases.add(
                            new Case(
                                    method,
                                    field + "." + inner.name(),
                                    "as " + innerWrong.what(),
                                    call));
                }
            }
        }
        return cases;
    }

    /** The outer field a case's refusal must name. */
    private static String outer(final Case one) {
        final int dot = one.field().indexOf('.');
        return dot < 0 ? one.field() : one.field().substring(0, dot);
    }

    private void refusedBeforeActing(final Case one) throws Exception {
        final Path home = Files.createTempDirectory(dir, "m");
        final FakeCommandRunner runner = new FakeCommandRunner();
        final String answer;
        final int ranBefore;
        try (VarlinkServer server =
                PoreloDaemon.serving(context(home, runner), home.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            ranBefore = runner.invocations().size();
            answer = answer(server.socketPath(), one);
        }
        final List<String> ran =
                runner.invocations().stream()
                        .skip(ranBefore)
                        .map(command -> String.join(" ", command.arguments()))
                        .toList();
        final String expected = INVALID + " " + Map.of("parameter", outer(one));
        final String got = answer + (ran.isEmpty() ? "" : "; ran " + ran);
        assertThat(got).as(one.method() + " " + one.name() + ": " + one.call()).isEqualTo(expected);
    }

    /**
     * What a daemon answers a case: an error with its parameters, or the fields of a reply.
     *
     * @param socket The daemon's socket.
     * @param one The case.
     * @return The answer, in a line.
     */
    private static String answer(final Path socket, final Case one) {
        final String method = PoreloDaemon.INTERFACE + "." + one.method();
        try (VarlinkClient client = new VarlinkClient(socket)) {
            try {
                return "answered " + client.call(method, one.call(), ANSWER_WITHIN).keySet();
            } catch (final VarlinkException refused) {
                if (!STREAM_REQUIRED.equals(refused.getErrorName())) {
                    return shown(refused);
                }
            }
        } catch (final Exception closing) {
            return "failed " + closing;
        }
        final List<String> replies = new ArrayList<>();
        try (VarlinkClient client = new VarlinkClient(socket)) {
            client.callMore(
                    method,
                    one.call(),
                    reply -> {
                        replies.add(reply.keySet().toString());
                        return false;
                    },
                    ANSWER_WITHIN);
            return "streamed " + replies;
        } catch (final VarlinkException refused) {
            // A reply before the refusal is a method that began to act on the malformed call.
            return (replies.isEmpty() ? "" : "streamed " + replies + " then ") + shown(refused);
        } catch (final Exception closing) {
            return "failed " + closing;
        }
    }

    private static String shown(final VarlinkException refused) {
        return refused.getErrorName() == null
                ? "failed " + refused.getMessage()
                : refused.getErrorName() + " " + refused.getParameters();
    }

    private static PoreloContext context(final Path home, final FakeCommandRunner runner) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> home.resolve("state").toString();
                                    case "XDG_DATA_HOME" -> home.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> home.resolve("config").toString();
                                    case "XDG_RUNTIME_DIR" -> home.resolve("run").toString();
                                    default -> null;
                                },
                        home);
        return new PoreloContext(runner, new PoreloPaths(xdg, home.resolve("bin")), args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    /** A value of another type than the contract's, and how a case names it. */
    record Wrong(Object value, String what) {}

    /** Builds a field's values from its contract type, named types read from their declaration. */
    static final class Values {

        private final Map<String, String> types;

        Values(final Map<String, String> types) {
            this.types = types;
        }

        @Nullable Object wellFormed(final Parameter parameter) {
            final Object known = knownGood(parameter.name());
            return known != null ? known : wellFormed(parameter.type());
        }

        /**
         * A value a field of this name must have beyond its type, so that no method refuses it
         * before the field under test: a task's container name, a time, one of a fixed set of
         * words, a place that names exactly one thing.
         */
        private static @Nullable Object knownGood(final String field) {
            return switch (field) {
                case "dryRun" -> true;
                case "task" -> "porelo-marker-marker";
                case "since" -> "2026-01-01";
                case "until" -> java.time.Instant.now().plus(Duration.ofHours(1)).toString();
                case "part" -> "files";
                case "choice" -> "TOOLS";
                case "against" -> "";
                case "place" -> Map.of("ownPullRequest", true);
                default -> null;
            };
        }

        /**
         * A value of the type that refuses nothing on its own: text "marker", 1, false, one
         * element, an enum's first value, a type's required fields alone.
         */
        Object wellFormed(final String written) {
            final String type = bare(written);
            if (type.startsWith("[]")) {
                return List.of(wellFormed(type.substring(2)));
            }
            if (type.startsWith("[string]")) {
                return Map.of(MARKER, wellFormed(type.substring("[string]".length())));
            }
            switch (type) {
                case "string":
                    return MARKER;
                case "bool":
                    return false;
                case "int":
                    return 1L;
                case "float":
                    return 1.0;
                case "object":
                    return Map.of();
                default:
                    break;
            }
            final List<String> values = enumValues(type);
            if (values != null) {
                return values.get(0);
            }
            final Map<String, @Nullable Object> fields = fieldsOf(type);
            if (fields == null) {
                throw new AssertionError("no well-formed value for contract type " + written);
            }
            return fields;
        }

        /** A value of another type, as the contract's type would never be sent. */
        Wrong wrong(final String written) {
            final String type = bare(written);
            if (type.startsWith("[]")) {
                return new Wrong(MARKER, "a string");
            }
            if (type.startsWith("[string]")) {
                return new Wrong(List.of(MARKER), "a list");
            }
            return switch (type) {
                case "string" -> new Wrong(5L, "a number");
                case "bool", "int", "float", "object" -> new Wrong(MARKER, "a string");
                default ->
                        enumValues(type) != null
                                ? new Wrong(5L, "a number")
                                : new Wrong(MARKER, "a string");
            };
        }

        /** A type with fields, filled with its required ones; {@code null} for any other type. */
        @Nullable Map<String, @Nullable Object> fieldsOf(final String written) {
            final List<Parameter> parameters = parametersOf(written);
            if (parameters.isEmpty()) {
                return null;
            }
            final Map<String, @Nullable Object> fields = new LinkedHashMap<>();
            for (final Parameter parameter : parameters) {
                if (!parameter.optional()) {
                    fields.put(parameter.name(), wellFormed(parameter));
                }
            }
            return fields;
        }

        /** A type's fields; empty for a type without fields, an enum among them. */
        List<Parameter> parametersOf(final String written) {
            final String body = body(bare(written));
            if (body == null || enumValues(bare(written)) != null) {
                return List.of();
            }
            return ContractParameters.read("method T(" + body + ") -> ()\n").get("T");
        }

        private @Nullable List<String> enumValues(final String type) {
            final String body = body(type);
            if (body == null || body.isBlank() || body.contains(":")) {
                return null;
            }
            return Stream.of(body.split(",")).map(String::trim).toList();
        }

        private @Nullable String body(final String type) {
            if (type.startsWith("(")) {
                return type.substring(1, type.length() - 1);
            }
            return types.get(type);
        }

        private static String bare(final String written) {
            final String type = written.trim();
            return type.startsWith("?") ? type.substring(1).trim() : type;
        }
    }

    /** Reads each named type's body out of an interface description. */
    static final class ContractTypes {

        private static final Pattern TYPE =
                Pattern.compile("(?m)^\\s*type\\s+([A-Za-z][A-Za-z0-9]*)\\s*\\(");

        private ContractTypes() {}

        /**
         * Reads every type declaration.
         *
         * @param description The interface description.
         * @return Each type's body between its parentheses, whitespace collapsed, by name.
         */
        static Map<String, String> read(final String description) {
            final String text = description.replaceAll("#[^\\n]*", "");
            final Map<String, String> types = new LinkedHashMap<>();
            final Matcher matcher = TYPE.matcher(text);
            while (matcher.find()) {
                final int open = matcher.end() - 1;
                int depth = 0;
                int close = -1;
                for (int at = open; at < text.length() && close < 0; at++) {
                    final char c = text.charAt(at);
                    if (c == '(') {
                        depth++;
                    } else if (c == ')' && --depth == 0) {
                        close = at;
                    }
                }
                if (close < 0) {
                    throw new IllegalArgumentException(
                            "type " + matcher.group(1) + " never closes");
                }
                types.put(
                        matcher.group(1),
                        text.substring(open + 1, close).replaceAll("\\s+", " ").trim());
            }
            return types;
        }
    }
}
