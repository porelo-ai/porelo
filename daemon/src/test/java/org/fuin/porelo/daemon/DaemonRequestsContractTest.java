package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.reflect.AnnotatedParameterizedType;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fuin.porelo.app.agents.ModelsRequest;
import org.fuin.porelo.app.task.NoParameter;
import org.fuin.porelo.daemon.ContractParameters.Parameter;
import org.fuin.porelo.daemon.TypedMethods.RequestType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Holds every request record in {@link Requests#ALL} against its method's parameters in the
 * contract: names and count, optionality and type.
 *
 * <p>A record field the contract does not declare is one no client sends; a parameter the record
 * lacks is one the daemon silently ignores; an optional parameter read into a field that is not
 * {@code @Nullable} is a {@code null} the handler does not expect. Each is a call that does
 * something other than what the contract says, found here rather than by a client.
 *
 * <p>Order is not compared: a varlink call is a JSON object whose fields are read by name, so the
 * order of a record's components says nothing about the wire, and requiring it would fail a
 * harmless reordering while catching nothing a name comparison misses.
 */
class DaemonRequestsContractTest {

    @Test
    void everyRequestRecordMatchesItsMethodsParametersInTheContract() {
        assertThat(Requests.ALL).extracting(RequestType::method).contains("Models", "Tighten");

        assertMatches(Requests.ALL, PoreloDaemon.description());
    }

    @Test
    void theRegistryHoldsEveryMethodOfTheContractOnce() {
        // A method left out of the registry, or one added to the contract later, would read its
        // call by name again and escape the comparison.
        final Set<String> contract = ContractParameters.read(PoreloDaemon.description()).keySet();

        assertThat(contract)
                .as("the whole contract is read, one method of each part")
                .contains(
                        "List",
                        "HostKeys",
                        "Sets",
                        "Credentials",
                        "PushToCentral",
                        "Agents",
                        "MessageKey",
                        "Doctor",
                        "Events");
        assertThat(unregistered(Requests.ALL, PoreloDaemon.description()))
                .as("contract methods the registry does not hold exactly once")
                .isEmpty();
        assertThat(Requests.ALL).hasSameSizeAs(contract);
    }

    @Test
    void aContractMethodWithoutARecordIsFound() {
        final String planted =
                PoreloDaemon.description() + "\nmethod Planted(marker: string) -> ()\n";

        assertThat(unregistered(Requests.ALL, planted))
                .containsExactly("Planted: a contract method without a record");
    }

    @Test
    void aMethodRegisteredTwiceIsFound() {
        final List<RequestType<?>> twice = new ArrayList<>(Requests.ALL);
        twice.add(MachineRequests.DOCTOR);

        assertThat(unregistered(twice, PoreloDaemon.description()))
                .containsExactly("Doctor: registered twice");
    }

    /**
     * Returns each contract method the registry holds no record for, and each method it holds
     * twice; a record of no contract method is one of {@link #faults}.
     *
     * @param requests The methods and their records.
     * @param description The interface description.
     * @return Each difference, naming the method.
     */
    static List<String> unregistered(
            final List<RequestType<?>> requests, final String description) {
        final Set<String> registered = new TreeSet<>();
        final List<String> faults = new ArrayList<>();
        for (final RequestType<?> request : requests) {
            if (!registered.add(request.method())) {
                faults.add(request.method() + ": registered twice");
            }
        }
        for (final String method : ContractParameters.read(description).keySet()) {
            if (!registered.contains(method)) {
                faults.add(method + ": a contract method without a record");
            }
        }
        return faults;
    }

    private record SettledByPorelo(
            String provider,
            @Nullable String agent,
            @Nullable Boolean fresh,
            @NoParameter @Nullable String note) {}

    @Test
    void aComponentPoreloSetsIsNoParameterAndOnlyItIsLeftOut() {
        assertThat(faults(planted("Models", SettledByPorelo.class), PoreloDaemon.description()))
                .isEmpty();
        assertThat(faults(planted("Models", ModelsNoted.class), PoreloDaemon.description()))
                .containsExactly("Models: record field note is no parameter");
    }

    private record ModelsNoted(
            String provider,
            @Nullable String agent,
            @Nullable Boolean fresh,
            @Nullable String note) {}

    @Test
    void onlyAJavaKeywordWithOneUnderscoreStandsForTheContractFieldOfThatName() {
        assertThat(contractName("new_")).isEqualTo("new");
        assertThat(contractName("short_")).isEqualTo("short");
        assertThat(contractName("agent_")).as("no keyword").isEqualTo("agent_");
        assertThat(contractName("agent")).isEqualTo("agent");
    }

    @Test
    void jspecifysNullableIsSeenAtRunTimeOnARecordComponentsType() {
        // The optionality comparison reads it there; were it not retained, every optional
        // parameter would read as a fault and none could be proven missing.
        final Map<String, Boolean> nullable = new LinkedHashMap<>();
        for (final RecordComponent component : ModelsRequest.class.getRecordComponents()) {
            nullable.put(
                    component.getName(),
                    component.getAnnotatedType().isAnnotationPresent(Nullable.class));
        }

        assertThat(nullable)
                .containsExactly(
                        Map.entry("provider", false),
                        Map.entry("agent", true),
                        Map.entry("fresh", true));
    }

    // Planted against Models(provider: string, agent: ?string, fresh: ?bool).

    private record ModelsNamedWrong(
            String provider, @Nullable String agentName, @Nullable Boolean fresh) {}

    private record ModelsTypedWrong(
            String provider, @Nullable String agent, @Nullable String fresh) {}

    private record ModelsRequiredWrong(String provider, String agent, @Nullable Boolean fresh) {}

    private record ModelsShort(String provider, @Nullable String agent) {}

    @Test
    void aFieldNamedOtherThanItsParameterFailsNamingMethodAndBoth() {
        assertThatThrownBy(() -> assertMatches(planted("Models", ModelsNamedWrong.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Models: record field agentName is no parameter")
                .hasMessageContaining("Models: parameter agent is no field");
    }

    @Test
    void aFieldOfAnotherTypeFailsNamingMethodAndField() {
        assertThatThrownBy(() -> assertMatches(planted("Models", ModelsTypedWrong.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(
                        "Models.fresh: contract type bool, record type @Nullable String");
    }

    @Test
    void aRequiredFieldForAnOptionalParameterFailsNamingMethodAndField() {
        assertThatThrownBy(() -> assertMatches(planted("Models", ModelsRequiredWrong.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Models.agent: optional in the contract, not @Nullable");
    }

    @Test
    void aMissingFieldFailsNamingMethodAndParameter() {
        assertThatThrownBy(() -> assertMatches(planted("Models", ModelsShort.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Models: parameter fresh is no field");
    }

    @Test
    void aMethodTheContractDoesNotDeclareFails() {
        assertThatThrownBy(() -> assertMatches(planted("Modells", ModelsRequest.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Modells: not a method of the contract");
    }

    @Test
    void aNullableFieldForARequiredParameterFails() {
        assertThat(
                        faults(
                                planted("Tighten", ModelsNamedWrong.class),
                                "method Tighten(provider: string, agentName: string, fresh: ?bool)"
                                        + " -> ()\n"))
                .containsExactly("Tighten.agentName: required in the contract, but @Nullable");
    }

    private enum Choice {
        ONE,
        TWO
    }

    private record Thing(String name) {}

    private record Wide(
            String a,
            boolean b,
            Boolean b2,
            long c,
            Integer c2,
            double d,
            List<String> e,
            Map<String, Integer> f,
            Thing g,
            Object h,
            @Nullable List<@Nullable String> i,
            Choice j,
            Thing k) {}

    private static final String WIDE =
            """
            method Wide(
              a: string, b: bool, b2: bool, c: int, c2: int, d: float, e: []string,
              f: [string]int, g: Thing, h: object, i: ?[]?string, j: (ONE, TWO),
              k: (name: string)
            ) -> ()
            """;

    @Test
    void eachJavaTypeMatchesItsContractType() {
        assertThat(faults(planted("Wide", Wide.class), WIDE)).isEmpty();
    }

    @Test
    void aMismatchInsideAListOrMapIsFoundToo() {
        final String contract =
                WIDE.replace("e: []string", "e: []int")
                        .replace("f: [string]int", "f: [string]string")
                        .replace("i: ?[]?string", "i: ?[]string")
                        .replace("g: Thing", "g: string");

        assertThat(faults(planted("Wide", Wide.class), contract))
                .containsExactly(
                        "Wide.e: contract type []int, record type List<String>",
                        "Wide.f: contract type [string]string, record type Map<String, Integer>",
                        "Wide.g: contract type string, record type Thing",
                        "Wide.i: contract type []string, record type @Nullable List<@Nullable String>");
    }

    /**
     * Fails, listing every fault, when a record differs from its method's parameters.
     *
     * @param requests The methods and their records.
     */
    private static void assertMatches(final List<RequestType<?>> requests) {
        assertMatches(requests, PoreloDaemon.description());
    }

    private static void assertMatches(
            final List<RequestType<?>> requests, final String description) {
        assertThat(faults(requests, description))
                .as("request records that differ from the contract")
                .isEmpty();
    }

    /**
     * Compares each record with its method's parameters.
     *
     * @param requests The methods and their records.
     * @param description The interface description.
     * @return Each difference, naming the method and the field.
     */
    static List<String> faults(final List<RequestType<?>> requests, final String description) {
        final Map<String, List<Parameter>> contract = ContractParameters.read(description);
        final List<String> faults = new ArrayList<>();
        for (final RequestType<?> request : requests) {
            final String method = request.method();
            final List<Parameter> parameters = contract.get(method);
            if (parameters == null) {
                faults.add(method + ": not a method of the contract");
                continue;
            }
            final Map<String, Parameter> byName = new LinkedHashMap<>();
            parameters.forEach(parameter -> byName.put(parameter.name(), parameter));
            final Set<String> fields = new TreeSet<>();
            for (final RecordComponent component : request.type().getRecordComponents()) {
                if (component.isAnnotationPresent(NoParameter.class)) {
                    continue;
                }
                final String field = contractName(component.getName());
                fields.add(field);
                final Parameter parameter = byName.get(field);
                if (parameter == null) {
                    faults.add(
                            method + ": record field " + component.getName() + " is no parameter");
                    continue;
                }
                compare(method, parameter, component.getAnnotatedType(), faults);
            }
            for (final Parameter parameter : parameters) {
                if (!fields.contains(parameter.name())) {
                    faults.add(
                            method
                                    + ": parameter "
                                    + parameter.name()
                                    + " is no field of "
                                    + request.type().getSimpleName());
                }
            }
        }
        return faults;
    }

    /**
     * The contract field a record component stands for: its own name, or for a Java keyword the
     * contract uses as a field ({@code new}, {@code short}, {@code for}), the keyword with one
     * underscore after it, which is the only name a component can have for it.
     */
    static String contractName(final String component) {
        if (component.endsWith("_")) {
            final String bare = component.substring(0, component.length() - 1);
            if (javax.lang.model.SourceVersion.isKeyword(bare)) {
                return bare;
            }
        }
        return component;
    }

    private static void compare(
            final String method,
            final Parameter parameter,
            final AnnotatedType field,
            final List<String> faults) {
        final String where = method + "." + parameter.name();
        final boolean nullable = field.isAnnotationPresent(Nullable.class);
        if (parameter.optional() && !nullable) {
            faults.add(where + ": optional in the contract, not @Nullable in the record");
        } else if (!parameter.optional() && nullable) {
            faults.add(where + ": required in the contract, but @Nullable");
        }
        if (!matches(parameter.type(), field)) {
            faults.add(
                    where
                            + ": contract type "
                            + parameter.type()
                            + ", record type "
                            + shown(field));
        }
    }

    /**
     * Whether a Java type is the contract's type, element types and their optionality included.
     *
     * @param type The contract's type without a leading {@code ?} of its own.
     * @param java The record's type, with its annotations.
     * @return Whether they match.
     */
    private static boolean matches(final String type, final AnnotatedType java) {
        final Class<?> raw = raw(java.getType());
        if (type.startsWith("[]")) {
            return raw == List.class && element(type.substring(2), argument(java, 0));
        }
        if (type.startsWith("[string]")) {
            return raw == Map.class
                    && argument(java, 0).getType() == String.class
                    && element(type.substring("[string]".length()), argument(java, 1));
        }
        return switch (type) {
            case "string" -> raw == String.class;
            case "bool" -> raw == boolean.class || raw == Boolean.class;
            case "int" ->
                    raw == long.class
                            || raw == int.class
                            || raw == Long.class
                            || raw == Integer.class;
            case "float" -> raw == double.class || raw == Double.class;
            case "object" -> raw == Object.class;
            default ->
                    (type.startsWith("(") || Character.isUpperCase(type.charAt(0)))
                            && (raw.isRecord() || raw.isEnum());
        };
    }

    /** An element type, whose own {@code ?} must meet a {@code @Nullable} on the type argument. */
    private static boolean element(final String type, final AnnotatedType java) {
        final boolean optional = type.startsWith("?");
        return optional == java.isAnnotationPresent(Nullable.class)
                && matches(optional ? type.substring(1) : type, java);
    }

    private static AnnotatedType argument(final AnnotatedType java, final int index) {
        if (!(java instanceof AnnotatedParameterizedType parameterized)) {
            throw new AssertionError("a raw " + java.getType() + " says nothing of its elements");
        }
        return parameterized.getAnnotatedActualTypeArguments()[index];
    }

    private static Class<?> raw(final Type type) {
        if (type instanceof Class<?> c) {
            return c;
        }
        if (type instanceof ParameterizedType parameterized) {
            return (Class<?>) parameterized.getRawType();
        }
        throw new AssertionError("a request field of type " + type + " has no contract type");
    }

    private static String shown(final AnnotatedType java) {
        final String annotation = java.isAnnotationPresent(Nullable.class) ? "@Nullable " : "";
        final String name = raw(java.getType()).getSimpleName();
        if (!(java instanceof AnnotatedParameterizedType parameterized)) {
            return annotation + name;
        }
        return annotation
                + name
                + Stream.of(parameterized.getAnnotatedActualTypeArguments())
                        .map(DaemonRequestsContractTest::shown)
                        .collect(Collectors.joining(", ", "<", ">"));
    }

    private static <R extends Record> List<RequestType<?>> planted(
            final String method, final Class<R> type) {
        return List.of(
                new RequestType<>(
                        method,
                        type,
                        fields -> {
                            throw new AssertionError("a planted record is never read");
                        }));
    }

    // Every field a record's reading takes out of a call is a parameter of its method.

    /**
     * A name passed to a RequestFields reader, or to {@code fields.get}; a field refused as gone is
     * no field the method takes.
     */
    private static final Pattern READ =
            Pattern.compile(
                    "RequestFields\\.(?!gone\\b)[a-zA-Z]+\\(\\s*fields\\s*,\\s*\"([^\"]+)\""
                            + "|\\bfields\\.get\\(\\s*\"([^\"]+)\"\\s*\\)");

    @Test
    void everyFieldARecordsReadingTakesIsAParameterOfItsMethod() throws IOException {
        final Map<String, List<Parameter>> contract =
                ContractParameters.read(PoreloDaemon.description());
        final Map<String, Set<String>> readByMethod = new LinkedHashMap<>();
        final List<String> faults = new ArrayList<>();
        for (final RequestType<?> request : Requests.ALL) {
            final Set<String> read = reads(source(request.type()));
            readByMethod.put(request.method(), read);
            if (request.type().getRecordComponents().length > 0) {
                assertThat(read).as(request.type().getSimpleName() + " reads a field").isNotEmpty();
            }
            faults.addAll(unknownReads(request.method(), read, contract));
        }

        assertThat(readByMethod.get("Models")).containsExactly("agent", "fresh", "provider");
        assertThat(readByMethod.get("Ecosystems")).containsExactly("checkout");
        assertThat(readByMethod.get("Doctor")).isEmpty();
        assertThat(faults).as("fields read that are no parameter of their method").isEmpty();
    }

    @Test
    void aReadingThatTakesAFieldItsMethodLacksIsFound() {
        final String source =
                """
                RequestFields.gone(fields, "role");
                return new ModelsRequest(
                        RequestFields.text(fields, "provider"),
                        RequestFields.optionalText(fields, "agentName"),
                        fields.get("fresh") == null ? null : RequestFields.optionalFlag(fields, "frech"));
                """;

        assertThat(
                        unknownReads(
                                "Models",
                                reads(source),
                                ContractParameters.read(PoreloDaemon.description())))
                .containsExactly(
                        "Models: reads agentName, no parameter",
                        "Models: reads frech, no parameter");
    }

    private static Set<String> reads(final String source) {
        final Set<String> names = new TreeSet<>();
        final Matcher matcher = READ.matcher(source);
        while (matcher.find()) {
            names.add(matcher.group(1) == null ? matcher.group(2) : matcher.group(1));
        }
        return names;
    }

    private static List<String> unknownReads(
            final String method,
            final Set<String> read,
            final Map<String, List<Parameter>> contract) {
        final List<Parameter> parameters = contract.get(method);
        if (parameters == null) {
            return List.of(method + ": not a method of the contract");
        }
        final Set<String> declared = new TreeSet<>();
        parameters.forEach(parameter -> declared.add(parameter.name()));
        return read.stream()
                .filter(name -> !declared.contains(name))
                .map(name -> method + ": reads " + name + ", no parameter")
                .toList();
    }

    /**
     * Returns the source of the file that declares a record, found in this module or an app module.
     *
     * @param type The record.
     * @return Its file's text.
     * @throws IOException If it cannot be read.
     */
    private static String source(final Class<?> type) throws IOException {
        Class<?> outer = type;
        while (outer.getEnclosingClass() != null) {
            outer = outer.getEnclosingClass();
        }
        final String file = outer.getName().replace('.', '/') + ".java";
        final List<Path> roots = new ArrayList<>(List.of(Path.of("src/main/java")));
        try (Stream<Path> modules = Files.list(Path.of("../apps"))) {
            modules.map(module -> module.resolve("src/main/java")).sorted().forEach(roots::add);
        }
        final List<Path> found =
                roots.stream()
                        .map(root -> root.resolve(file))
                        .filter(Files::isRegularFile)
                        .toList();
        assertThat(found).as("the source of " + type.getName()).hasSize(1);
        return Files.readString(found.get(0));
    }
}
