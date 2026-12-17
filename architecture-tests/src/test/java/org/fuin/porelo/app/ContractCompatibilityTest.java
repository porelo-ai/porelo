package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** A changed wire contract must not ship to adapters under an incompatible version. */
class ContractCompatibilityTest {

    /** The baseline's function table: the one function {@link #contract} has at every version. */
    private static final String READ = "# function: read mandatory 0 Read\n";

    private static final String ORIGINAL =
            """
            interface org.fuin.porelo.Example1
            method Read(id: string, note: ?string) -> (value: string)
            """;

    @ParameterizedTest(name = "{0}")
    @MethodSource("versionedChanges")
    void rejectsEachChangeAtTheReleasedVersion(
            String description, String changed, String diagnostic, int major, int minor) {
        assertThatThrownBy(() -> check(changed, contract(1, 0)))
                .as("%s must fail with its own diagnostic", description)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(diagnostic)
                .hasMessageContaining("raise the");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("versionedChanges")
    void acceptsEachChangeWithTheRequiredVersion(
            String description, String changed, String diagnostic, int major, int minor) {
        assertThatNoException()
                .as("%s is allowed at %s.%s", description, major, minor)
                .isThrownBy(
                        () ->
                                check(
                                        changed.replace("Example1", "Example" + major),
                                        contract(major, minor)));
    }

    static Stream<Arguments> versionedChanges() {
        return Stream.of(
                Arguments.of(
                        "field removed",
                        ORIGINAL.replace("id: string, ", ""),
                        "method Read request.id: field removed",
                        2,
                        0),
                Arguments.of(
                        "optional made mandatory",
                        ORIGINAL.replace("note: ?string", "note: string"),
                        "method Read request.note: optional made mandatory",
                        2,
                        0),
                Arguments.of(
                        "optional field added",
                        ORIGINAL.replace("value: string", "value: string, extra: ?string"),
                        "method Read reply.extra: optional field added",
                        1,
                        1),
                Arguments.of(
                        "optional function added",
                        ORIGINAL + "method Extra() -> ()\n",
                        "method Extra: optional function extra added",
                        1,
                        1));
    }

    @Test
    void acceptsAnUnchangedContract() {
        assertThatNoException()
                .as("the released contract remains valid without a version change")
                .isThrownBy(() -> check(ORIGINAL, contract(1, 0)));
    }

    @Test
    void ignoresCommentsWhitespaceAndDeclarationOrder() {
        final String original = ORIGINAL + "error Failed(message: string)\n";
        final String changed =
                """
                # method Removed() -> () is only a comment.
                interface org.fuin.porelo.Example1
                error Failed ( message : string )
                method Read (note: ? string, id: string) -> (value: string) # comment
                """;
        assertThatNoException()
                .as("comments and declaration or field order have no wire meaning")
                .isThrownBy(() -> verify(original, changed, contract(1, 0)));
    }

    @Test
    void aMinorIncreaseCannotPermitABreakingChange() {
        assertThatThrownBy(() -> check(ORIGINAL.replace("id: string, ", ""), contract(1, 1)))
                .as("a minor increase cannot hide a removed request member")
                .isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("request.id: field removed", "raise the major");
    }

    @Test
    void aNewMandatoryFunctionNeedsANewMajor() {
        final String changed = ORIGINAL + "method Extra() -> ()\n";
        final List<Function> functions =
                List.of(Function.mandatory("read", "Read"), Function.mandatory("extra", "Extra"));
        assertThatThrownBy(
                        () ->
                                check(
                                        changed,
                                        new ServiceContract("example", "Example", 1, 1, functions)))
                .as("all adapters would have to implement a new mandatory function")
                .hasMessageContainingAll(
                        "method Extra: mandatory function extra added", "raise the major");
        assertThatNoException()
                .as("a new major permits a mandatory function")
                .isThrownBy(
                        () ->
                                check(
                                        changed.replace("Example1", "Example2"),
                                        new ServiceContract(
                                                "example", "Example", 2, 0, functions)));
    }

    @Test
    void refusesAMethodWithoutFunctionMetadata() {
        assertThatThrownBy(() -> check(ORIGINAL + "method Unknown() -> ()", contract(2, 0)))
                .as("even a major increase cannot silently classify an unmapped method")
                .hasMessageContainingAll("method Unknown", "no function");
    }

    @Test
    void requiresTheNewOptionalFunctionsIntroductionMinor() {
        final String changed = ORIGINAL + "method Extra() -> ()\n";
        final ServiceContract wrong =
                new ServiceContract(
                        "example",
                        "Example",
                        1,
                        1,
                        List.of(
                                Function.mandatory("read", "Read"),
                                Function.optional("extra", "Extra")));
        assertThatThrownBy(() -> check(changed, wrong))
                .as("the adapter kit must describe when its new function became available")
                .hasMessageContainingAll("extra", "sinceMinor", "released minor 0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"request", "reply"})
    void anOptionalMemberAdditionNeedsAMinorInEitherDirection(String direction) {
        final String original = "interface org.fuin.porelo.Example1\nmethod Read() -> ()";
        final String changed =
                direction.equals("request")
                        ? original.replace("Read()", "Read(extra: ?string)")
                        : original.replace("-> ()", "-> (extra: ?string)");
        assertThatThrownBy(() -> verify(original, changed, contract(1, 0)))
                .as("%s additions must be advertised by a minor", direction)
                .hasMessageContainingAll(
                        direction + ".extra: optional field added", "raise the minor");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("breakingChanges")
    void classifiesOtherBreakingChanges(String original, String changed, String diagnostic) {
        assertThatThrownBy(() -> verify(original, changed, contract(1, 1)))
                .as("the unchanged major must reject %s", diagnostic)
                .hasMessageContainingAll(diagnostic, "raise the major");
        assertThatNoException()
                .as("a new major permits %s", diagnostic)
                .isThrownBy(
                        () ->
                                verify(
                                        original,
                                        changed.replace("Example1", "Example2"),
                                        contract(2, 0)));
    }

    static Stream<Arguments> breakingChanges() {
        final String prefix = "interface org.fuin.porelo.Example1\n";
        return Stream.of(
                Arguments.of(ORIGINAL, prefix, "method Read: removed"),
                Arguments.of(ORIGINAL, ORIGINAL.replace("Read(", "Extra("), "method Read: removed"),
                Arguments.of(
                        ORIGINAL,
                        ORIGINAL.replace("id: string", "key: string"),
                        "request.id: field removed"),
                Arguments.of(
                        ORIGINAL,
                        ORIGINAL.replace("id: string", "id: int"),
                        "request.id: type changed"),
                Arguments.of(
                        ORIGINAL,
                        ORIGINAL.replace("note: ?string", "note: ?[]string"),
                        "request.note: type changed"),
                Arguments.of(
                        ORIGINAL,
                        ORIGINAL.replace("id: string", "id: string, extra: bool"),
                        "request.extra: mandatory field added"),
                Arguments.of(prefix + "type Row (id: string)", prefix, "type Row: removed"),
                Arguments.of(
                        prefix + "type Row (id: string)",
                        prefix + "type Entry (id: string)",
                        "type Row: removed"),
                Arguments.of(
                        prefix + "error Failed(message: string)", prefix, "error Failed: removed"),
                Arguments.of(
                        prefix + "error Failed(message: string)",
                        prefix + "error Broken(message: string)",
                        "error Failed: removed"),
                Arguments.of(
                        prefix + "error Failed(message: string)",
                        prefix + "error Failed(message: int)",
                        "error Failed.message: type changed"),
                Arguments.of(
                        prefix + "type Row (id: string, note: ?string)",
                        prefix + "type Row (id: string)",
                        "type Row.note: field removed"),
                Arguments.of(
                        prefix + "type Row (note: ?string)",
                        prefix + "type Row (note: string)",
                        "type Row.note: optional made mandatory"),
                Arguments.of(
                        prefix + "method Read(id: string) -> ()",
                        prefix + "method Read(id: ?string) -> ()",
                        "request.id: mandatory made optional"),
                Arguments.of(
                        prefix + "type Row (child: (id: string, note: ?string))",
                        prefix + "type Row (child: (id: string))",
                        "type Row.child.note: field removed"),
                Arguments.of(
                        prefix + "type Row (items: [](id: string))",
                        prefix + "type Row (items: [](id: int))",
                        "type Row.items[].id: type changed"),
                Arguments.of(
                        prefix + "type Row (items: [string](id: string))",
                        prefix + "type Row (items: [string](id: int))",
                        "type Row.items[string].id: type changed"),
                Arguments.of(
                        prefix + "type State (open, closed)",
                        prefix + "type State (open)",
                        "type State: enum value closed removed"),
                Arguments.of(
                        prefix + "method Read(state: (open, closed)) -> ()",
                        prefix + "method Read(state: (open, closed, pending)) -> ()",
                        "request.state: type changed: enum value pending added"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("additiveChanges")
    void classifiesOtherAdditions(String addition, String diagnostic) {
        final String original =
                "interface org.fuin.porelo.Example1\n"
                        + "type Row (id: string)\n"
                        + "type State (open, closed)";
        final String changed = original + addition;
        assertThatThrownBy(() -> verify(original, changed, contract(1, 0)))
                .as("an addition cannot retain the released minor")
                .hasMessageContainingAll(diagnostic, "raise the minor");
        assertThatNoException()
                .as("a minor increase permits the addition")
                .isThrownBy(() -> verify(original, changed, contract(1, 1)));
    }

    static Stream<Arguments> additiveChanges() {
        return Stream.of(
                Arguments.of("\ntype Added (id: string)", "type Added: added"),
                Arguments.of("\nerror Added()", "error Added: added"));
    }

    @Test
    void aNewMethodOfAnExistingOptionalFunctionNeedsANewMajor() {
        final String original = ORIGINAL + "method Extra() -> ()\n";
        final String changed = original + "method More() -> ()\n";
        final List<Function> functions =
                List.of(
                        Function.mandatory("read", "Read"),
                        Function.optional("extra", "Extra", "More"));
        assertThatThrownBy(
                        () ->
                                verify(
                                        original,
                                        changed,
                                        new ServiceContract("example", "Example", 1, 1, functions)))
                .as("an older adapter already advertising extra cannot be called for More")
                .hasMessageContainingAll("method More", "sinceMinor 0", "raise the major");
        assertThatNoException()
                .as("a new major permits extending an existing function")
                .isThrownBy(
                        () ->
                                verify(
                                        original,
                                        changed.replace("Example1", "Example2"),
                                        new ServiceContract(
                                                "example", "Example", 2, 0, functions)));
    }

    @Test
    void reportsEveryViolationOnItsOwnLine() {
        final String changed =
                ORIGINAL.replace("id: string, ", "")
                        .replace("value: string", "value: string, extra: ?bool");
        assertThatThrownBy(() -> check(changed, contract(1, 0)))
                .as("one change cannot hide another version violation")
                .satisfies(
                        error ->
                                assertThat(
                                                error.getMessage()
                                                        .lines()
                                                        .filter(line -> line.contains("raise the")))
                                        .as("both incompatible changes are named")
                                        .hasSize(2));
    }

    @Test
    void reportsUnmappedMethodsAlongsideVersionViolations() {
        final String changed = ORIGINAL.replace("id: string, ", "") + "method Unknown() -> ()\n";
        assertThatThrownBy(() -> check(changed, contract(1, 0)))
                .as("an unmapped addition cannot hide a breaking removal")
                .isInstanceOf(AssertionError.class)
                .hasMessageContainingAll(
                        "method Unknown: no function",
                        "request.id: field removed",
                        "raise the major");
    }

    @Test
    void rejectsAFileNameOrInterfaceThatDisagreesWithTheContract() {
        final ContractCompatibility.Baseline baseline = baseline(ORIGINAL);
        assertThatThrownBy(
                        () ->
                                ContractCompatibility.verify(
                                        baseline,
                                        "org.fuin.porelo.Example2.varlink",
                                        ORIGINAL,
                                        contract(1, 0)))
                .as("the IDL filename carries the major")
                .hasMessageContainingAll("filename", "Example2.varlink", "Example1.varlink");
        assertThatThrownBy(() -> check(ORIGINAL.replace("Example1", "Example2"), contract(1, 0)))
                .as("the interface carries the same major as ServiceContract")
                .hasMessageContainingAll(
                        "interface", "org.fuin.porelo.Example2", "org.fuin.porelo.Example1");
    }

    @Test
    void rejectsVersionRegressionAndAnUnrelatedContract() {
        final ContractCompatibility.Baseline released =
                ContractCompatibility.Baseline.read(
                        "# baseline-version: 1.2 released\n" + READ + ORIGINAL);
        assertThatThrownBy(
                        () ->
                                ContractCompatibility.verify(
                                        released,
                                        "org.fuin.porelo.Example1.varlink",
                                        ORIGINAL,
                                        contract(1, 1)))
                .as("an old minor cannot replace the last release")
                .hasMessageContaining("below baseline version 1.2");
        final ContractCompatibility.Baseline newer =
                ContractCompatibility.Baseline.read(
                        "# baseline-version: 2.0 released\n"
                                + READ
                                + ORIGINAL.replace("Example1", "Example2"));
        assertThatThrownBy(
                        () ->
                                ContractCompatibility.verify(
                                        newer,
                                        "org.fuin.porelo.Example1.varlink",
                                        ORIGINAL,
                                        contract(1, 0)))
                .as("an old major cannot replace the last release")
                .hasMessageContaining("below baseline version 2.0");
        assertThatThrownBy(
                        () ->
                                ContractCompatibility.verify(
                                        baseline(ORIGINAL.replace("Example1", "Other1")),
                                        "org.fuin.porelo.Example1.varlink",
                                        ORIGINAL,
                                        contract(1, 0)))
                .as("a baseline for another contract must not validate this one")
                .hasMessageContainingAll("baseline interface", "Other1");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "# baseline-version: 1.x released\n# function: read mandatory 0 Read\n",
                "# baseline-version: 2.0 released\n# function: read mandatory 0 Read\n",
                "# baseline-version: 0.0 released\n# function: read mandatory 0 Read\n",
                "# baseline-version: 1.0\n# function: read mandatory 0 Read\n",
                "# baseline-version: 1.0 released\n",
                "# baseline-version: 1.0 released\n# function: read always 0 Read\n",
                "# released-version: 1.0\n# function: read mandatory 0 Read\n"
            })
    void refusesAMissingOrInvalidBaselineHeader(String header) {
        assertThatThrownBy(() -> ContractCompatibility.Baseline.read(header + ORIGINAL))
                .as("a baseline version and a function table are required and match the IDL")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("baseline");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("functionChanges")
    void rejectsAFunctionTableChangeAtTheBaselineMajor(
            String description, List<Function> functions, String diagnostic) {
        final ServiceContract changed = new ServiceContract("example", "Example", 1, 1, functions);
        assertThatThrownBy(() -> check(ORIGINAL, changed))
                .as(description)
                .hasMessageContaining(diagnostic)
                .hasMessageContaining("raise the major above 1");
        final ServiceContract raised = new ServiceContract("example", "Example", 2, 0, functions);
        assertThatNoException()
                .as("%s at a new major", description)
                .isThrownBy(() -> check(ORIGINAL.replace("Example1", "Example2"), raised));
    }

    static Stream<Arguments> functionChanges() {
        return Stream.of(
                Arguments.of(
                        "a function renamed",
                        List.of(Function.mandatory("fetch", "Read")),
                        "function read: removed or renamed"),
                Arguments.of(
                        "a method moved to another function",
                        List.of(
                                Function.mandatory("read", "Other"),
                                Function.mandatory("fetch", "Read")),
                        "function read: methods changed from [Read] to [Other]"));
    }

    @Test
    void rejectsAnOptionalFunctionMadeMandatoryOrALoweredSinceMinor() {
        final String baseline =
                "# baseline-version: 1.2 released\n"
                        + READ
                        + "# function: extra optional 2 Extra\n"
                        + ORIGINAL;
        final ServiceContract mandatory =
                new ServiceContract(
                        "example",
                        "Example",
                        1,
                        2,
                        List.of(
                                Function.mandatory("read", "Read"),
                                Function.mandatory("extra", "Extra")));
        assertThatThrownBy(
                        () ->
                                ContractCompatibility.verify(
                                        ContractCompatibility.Baseline.read(baseline),
                                        "org.fuin.porelo.Example1.varlink",
                                        ORIGINAL,
                                        mandatory))
                .hasMessageContaining("function extra: made mandatory; raise the major above 1");
        final ServiceContract lowered =
                new ServiceContract(
                        "example",
                        "Example",
                        1,
                        2,
                        List.of(
                                Function.mandatory("read", "Read"),
                                Function.optionalSince(1, "extra", "Extra")));
        assertThatThrownBy(
                        () ->
                                ContractCompatibility.verify(
                                        ContractCompatibility.Baseline.read(baseline),
                                        "org.fuin.porelo.Example1.varlink",
                                        ORIGINAL,
                                        lowered))
                .hasMessageContaining(
                        "function extra: sinceMinor changed from 2 to 1; raise the major above 1");
    }

    @Test
    void acceptsAMandatoryFunctionMadeOptionalAtAHigherMinor() {
        final ServiceContract optional =
                new ServiceContract(
                        "example", "Example", 1, 1, List.of(Function.optional("read", "Read")));
        assertThatNoException().isThrownBy(() -> check(ORIGINAL, optional));
        assertThatThrownBy(
                        () ->
                                check(
                                        ORIGINAL,
                                        new ServiceContract(
                                                "example",
                                                "Example",
                                                1,
                                                0,
                                                List.of(Function.optional("read", "Read")))))
                .hasMessageContaining("function read: made optional; raise the minor above 0");
    }

    private static ServiceContract contract(int major, int minor) {
        return new ServiceContract(
                "example",
                "Example",
                major,
                minor,
                List.of(
                        Function.mandatory("read", "Read"),
                        Function.optionalSince(minor, "extra", "Extra")));
    }

    private static ContractCompatibility.Baseline baseline(String original) {
        return ContractCompatibility.Baseline.read(
                "# baseline-version: 1.0 released\n" + READ + original);
    }

    private static void check(String changed, ServiceContract contract) {
        verify(ORIGINAL, changed, contract);
    }

    private static void verify(String original, String changed, ServiceContract contract) {
        ContractCompatibility.verify(
                baseline(original), contract.varlinkInterface() + ".varlink", changed, contract);
    }
}
