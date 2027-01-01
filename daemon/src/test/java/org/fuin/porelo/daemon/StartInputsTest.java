package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.daemon.taskcontrol.CanStartRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Which inputs a start is refused for on a daemon that does not offer their function.
 *
 * <p>The harm guarded: an input that is ignored where its function is missing, so a task starts
 * without the gate, the credentials or the limits its caller asked for; and a start refused for an
 * input that asks for nothing.
 */
class StartInputsTest {

    /** A document of the test's own, each form a mark can stand in beside a member. */
    private static final String DOCUMENT =
            """
            {"components": {"schemas": {
              "Place": {"type": "object", "x-porelo-function": "Vault"},
              "StartRequest": {"properties": {
                "task": {"type": "string"},
                "upstream": {"type": "string", "x-porelo-function": "Gate"},
                "credentials": {"type": "object", "x-porelo-function": "Vault"},
                "noGate": {"type": "boolean"},
                "readOnly": {"type": "boolean", "x-porelo-function": "Projects"},
                "allRepositories": {"type": "boolean", "x-porelo-function": "Projects"},
                "place": {"$ref": "#/components/schemas/Place", "x-porelo-function": "Gate"},
                "checkout": {"allOf": [{"$ref": "#/components/schemas/Place"}],
                             "x-porelo-function": "Projects"},
                "mode": {"$ref": "#/components/schemas/Place"}}},
              "CanStartRequest": {"properties": {
                "credentials": {"type": "object", "x-porelo-function": "Vault"},
                "upstream": {"type": "string", "x-porelo-function": "Gate"},
                "noGate": {"type": "boolean"}}}}}}
            """;

    /** The inputs that belong to the core: a new one is added here or marked in the contract. */
    private static final Set<String> CORE =
            Set.of(
                    "task",
                    "display",
                    "short",
                    "project",
                    "repository",
                    "agent",
                    "provider",
                    "noAgent",
                    "prompt",
                    "openSession",
                    "model",
                    "effort",
                    "maxTurns",
                    "subagents",
                    "mode",
                    "minutes",
                    "now",
                    "rm",
                    "runtimeNoticeShown",
                    "dryRun",
                    "steps",
                    "result",
                    "stopOnExit",
                    "endWithAgent",
                    "callerKey",
                    "noGate",
                    "rights",
                    "toolGrants");

    @SuppressWarnings("unchecked")
    private static StartInputs.Marks marks(final String document) {
        return DaemonDocument.startMarks((Map<String, Object>) Json.parse(document));
    }

    private static StartInputs offering(final String... functions) {
        return new StartInputs(
                new StartInputs.Parts(new OfferedFunctions(Set.of(functions)), marks(DOCUMENT)));
    }

    private static void start(final StartInputs inputs, final Map<String, Object> members) {
        inputs.judge(StartRequest.read(members).orThrow());
    }

    private static void canStart(final StartInputs inputs, final Map<String, Object> members) {
        inputs.judge(CanStartRequest.read(members).orThrow());
    }

    // Harm: a daemon without a gate takes a start as online, whose pushes nothing could pass on.
    @Test
    void anOnlineStartNeedsTheGateAtTheStartAndItsCheck() {
        final StartInputs all = offering("Gate", "Vault", "Projects");
        start(all, Map.of("task", "t", "online", true));
        canStart(all, Map.of("online", true));

        final StartInputs gateless = offering("Vault", "Projects");
        refuses("noGate", () -> start(gateless, Map.of("task", "t", "online", true)));
        refuses("noGate", () -> canStart(gateless, Map.of("online", true)));
    }

    private static void refuses(
            final String input, final org.assertj.core.api.ThrowableAssert.ThrowingCallable asked) {
        assertThatThrownBy(asked)
                .isInstanceOfSatisfying(
                        InvalidParameter.class,
                        refused -> assertThat(refused.parameter()).isEqualTo(input));
    }

    private static Map<String, Object> fields(final Object... pairs) {
        final Map<String, Object> fields = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            fields.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return fields;
    }

    @Test
    void aMarkIsReadAtTheMemberItselfAndNeverFromTheTypeItRefersTo() {
        assertThat(marks(DOCUMENT).start())
                .containsExactly(
                        Map.entry("upstream", "Gate"),
                        Map.entry("credentials", "Vault"),
                        Map.entry("readOnly", "Projects"),
                        Map.entry("allRepositories", "Projects"),
                        Map.entry("place", "Gate"),
                        Map.entry("checkout", "Projects"));
        assertThat(marks(DOCUMENT).canStart())
                .containsExactly(Map.entry("credentials", "Vault"), Map.entry("upstream", "Gate"));
    }

    @Test
    void aDocumentWithoutTheRequestsOrWithAMarkThatNamesNoFunctionIsNeverReadAsUnmarked() {
        assertThatThrownBy(() -> marks("{}")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> marks(DOCUMENT.replace("\"Gate\"", "true")))
                .isInstanceOf(IllegalStateException.class);
        final StartInputs.Marks unknown = marks(DOCUMENT.replace("\"Gate\"", "\"Gates\""));
        assertThatThrownBy(
                        () -> new StartInputs(new StartInputs.Parts(OfferedFunctions.ALL, unknown)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Gates");
    }

    @Test
    void theFirstInputInTheContractsOrderIsNamedWhateverTheCallsOrder() {
        final StartInputs coreAlone = offering();

        refuses(
                "upstream",
                () -> start(coreAlone, fields("credentials", Map.of("a", "b"), "upstream", "x")));
        refuses(
                "credentials",
                () ->
                        canStart(
                                coreAlone,
                                fields("upstream", "x", "credentials", Map.of("a", "b"))));
    }

    @Test
    void anEmptyValueIsGivenAndOneLeftOutNullOrFalseIsNot() {
        final StartInputs inputs = offering();

        refuses("upstream", () -> start(inputs, fields("noGate", true, "upstream", "")));
        refuses(
                "credentials",
                () -> start(inputs, fields("noGate", true, "credentials", Map.of())));
        refuses("readOnly", () -> start(inputs, fields("noGate", true, "readOnly", true)));
        assertThatCode(
                        () ->
                                start(
                                        inputs,
                                        fields(
                                                "noGate",
                                                true,
                                                "upstream",
                                                null,
                                                "credentials",
                                                null,
                                                "readOnly",
                                                false)))
                .doesNotThrowAnyException();
    }

    @Test
    void anInputOfAnOfferedFunctionIsNotRefusedForAnotherOneMissing() {
        assertThatCode(() -> start(offering("Gate"), fields("upstream", "x")))
                .doesNotThrowAnyException();
        assertThatCode(() -> canStart(offering("Gate"), fields("upstream", "x")))
                .doesNotThrowAnyException();
    }

    @Test
    void withoutAGateAStartSaysSoUnlessItHasNoneAnyway() {
        final StartInputs inputs = offering("Projects");

        refuses("noGate", () -> start(inputs, fields("task", "t1")));
        refuses("noGate", () -> start(inputs, fields("noGate", false, "readOnly", false)));
        refuses("noGate", () -> canStart(inputs, fields()));
        refuses("upstream", () -> start(inputs, fields("upstream", "x")));
        for (final String without : List.of("noGate", "readOnly", "allRepositories")) {
            assertThatCode(() -> start(inputs, fields(without, true)))
                    .as("a start with %s", without)
                    .doesNotThrowAnyException();
            assertThatCode(() -> canStart(inputs, fields(without, true)))
                    .as("the question about a start with %s", without)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void aFunctionTheDaemonDoesNotKnowIsRefusedAndTheCoreCannotBeLeftOut() {
        assertThatThrownBy(() -> new OfferedFunctions(Set.of("Gates")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Gates");
        assertThat(new OfferedFunctions(Set.of()).offered()).containsExactly("TaskControl");
    }

    // From here on over the contract's own document.

    @Test
    void everyInputOfTheContractIsTheCoresOrMarkedAndNeverBoth() {
        final StartInputs.Marks marks = DaemonDocument.startMarks();
        for (final Map.Entry<Set<String>, Map<String, String>> each :
                List.of(
                        Map.entry(members("Start"), marks.start()),
                        Map.entry(members("CanStart"), marks.canStart()))) {
            final Set<String> unmarked = new TreeSet<>(each.getKey());
            unmarked.removeAll(each.getValue().keySet());

            assertThat(CORE).as("the inputs without a mark").containsAll(unmarked);
            assertThat(each.getValue().keySet())
                    .as("the marked inputs")
                    .isNotEmpty()
                    .doesNotContainAnyElementsOf(CORE);
        }
        assertThat(members("Start")).as("every input of the core is one").containsAll(CORE);
    }

    @Test
    void eachCallNamesTheFirstInputInTheOrderOfItsOwnRequest() {
        final StartInputs coreAlone =
                new StartInputs(StartInputs.Parts.of(new OfferedFunctions(Set.of())));
        final Map<String, Object> both = fields("allRepositories", true, "upstream", "x");

        refuses("upstream", () -> start(coreAlone, both));
        refuses("allRepositories", () -> canStart(coreAlone, both));
    }

    @Test
    void anEmptyListOfLandedWorkToReadIsRefusedWithoutTheGate() {
        final StartInputs inputs = new StartInputs(StartInputs.Parts.of(without("Gate")));
        final Map<String, Object> empty = fields("noGate", true, "readLanded", List.of());

        refuses("readLanded", () -> start(inputs, empty));
        refuses("readLanded", () -> canStart(inputs, empty));
    }

    @Test
    void anInputOfBothRequestsHasTheSameMarkInBoth() {
        final StartInputs.Marks marks = DaemonDocument.startMarks();

        assertThat(marks.canStart()).isNotEmpty();
        assertThat(marks.start()).containsAllEntriesOf(marks.canStart());
    }

    @Test
    void everyMarkNamesAFunctionTheDaemonServesAndNeverTheCore(
            @TempDir final java.nio.file.Path dir) {
        final StartInputs.Marks marks = DaemonDocument.startMarks();
        final Set<String> named = new TreeSet<>(marks.start().values());
        named.addAll(marks.canStart().values());

        assertThat(named).isNotEmpty().doesNotContain("TaskControl").isSubsetOf(served(dir));
    }

    @Test
    void theKnownFunctionsAreExactlyThoseTheDaemonServes(@TempDir final java.nio.file.Path dir) {
        assertThat(OfferedFunctions.ALL.offered()).containsExactlyInAnyOrderElementsOf(served(dir));
    }

    static Stream<String> functionsBesideTheCore() {
        return OfferedFunctions.ALL.offered().stream()
                .filter(function -> !"TaskControl".equals(function))
                .sorted();
    }

    @ParameterizedTest
    @MethodSource("functionsBesideTheCore")
    void aFunctionLeftOutTakesItsContractWithItAndNoOther(
            final String missing, @TempDir final java.nio.file.Path dir) {
        final List<String> expected = new ArrayList<>(served(dir));
        expected.removeAll(goingWith(missing, registered(dir, OfferedFunctions.ALL)));

        assertThat(served(dir, without(missing))).containsExactlyElementsOf(expected);
    }

    /**
     * What goes with a function: all of its contract when that is never without it, else itself.
     */
    static List<String> goingWith(final String missing, final List<ContractRoutes> contracts) {
        return contracts.stream()
                .map(contract -> contract.contract().functions())
                .filter(
                        functions ->
                                functions.stream()
                                        .anyMatch(
                                                each ->
                                                        each.mandatory()
                                                                && each.name().equals(missing)))
                .findFirst()
                .map(
                        functions ->
                                functions.stream()
                                        .map(org.fuin.porelo.contracts.base.Function::name)
                                        .toList())
                .orElse(List.of(missing));
    }

    /** Every function but one. */
    static OfferedFunctions without(final String missing) {
        final Set<String> rest = new TreeSet<>(OfferedFunctions.ALL.offered());
        assertThat(rest.remove(missing)).as("%s is a function", missing).isTrue();
        return new OfferedFunctions(rest);
    }

    private static List<String> served(final java.nio.file.Path dir) {
        return served(dir, OfferedFunctions.ALL);
    }

    /** The functions of the contracts a daemon registers, in their order. */
    private static List<String> served(
            final java.nio.file.Path dir, final OfferedFunctions functions) {
        return Offers.functions(registered(dir, functions), functions);
    }

    private static List<ContractRoutes> registered(
            final java.nio.file.Path dir, final OfferedFunctions functions) {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final DaemonContracts contracts =
                new DaemonContracts(DaemonContracts.Rules.NONE, functions);
        try (ReadingSweep sweep = new ReadingSweep(java.time.Duration.ofMinutes(1))) {
            PoreloDaemon.register(
                    contracts,
                    context,
                    org.fuin.porelo.app.model.TaskInventory.deriving(context),
                    new org.fuin.porelo.app.task.TaskControl(context),
                    org.fuin.porelo.app.vault.AgentSignInRuns.of(context),
                    sweep,
                    ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()),
                    null);
        }
        return contracts.routes();
    }

    private static Set<String> members(final String call) {
        return Stream.of(org.fuin.porelo.contracts.daemon.taskcontrol.Operation.values())
                .filter(operation -> operation.call().equals(call))
                .findFirst()
                .orElseThrow()
                .members();
    }
}
