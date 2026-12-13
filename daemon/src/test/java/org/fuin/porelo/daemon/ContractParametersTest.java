package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.daemon.ContractParameters.Parameter;
import org.junit.jupiter.api.Test;

/**
 * Holds the reading of a method's parameters out of the contract, which the request records are
 * compared against: a misread parameter would let a record and the contract drift apart unseen.
 */
class ContractParametersTest {

    @Test
    void readsNameTypeAndOptionalityInOrderAndNotTheReply() {
        final Map<String, List<Parameter>> methods =
                ContractParameters.read(
                        "method Plain(task: string, limit: ?int) -> (rows: []Row)\n");

        assertThat(methods)
                .containsExactly(
                        Map.entry(
                                "Plain",
                                List.of(
                                        new Parameter("task", "string", false),
                                        new Parameter("limit", "int", true))));
    }

    @Test
    void readsAMultiLineListWhoseCommentsHoldCommasColonsAndParentheses() {
        final String description =
                """
                # method Commented(ghost: string) -> ()
                method Spread(
                  # The checkout, by path: (absolute), never relative, unless empty.
                  checkout: ?string, # trailing: words, (more)
                  # A second one) with an unbalanced parenthesis.
                  force: bool
                ) -> (
                  done: bool
                )
                """;

        assertThat(ContractParameters.read(description))
                .containsExactly(
                        Map.entry(
                                "Spread",
                                List.of(
                                        new Parameter("checkout", "string", true),
                                        new Parameter("force", "bool", false))));
    }

    @Test
    void readsNestedMapObjectNamedAndInlineTypes() {
        final String description =
                """
                method Wide(
                  a: ?[]string,
                  b: []Thing,
                  c: [string]Thing,
                  d: object,
                  e: (one, two),
                  f: ?(x: string,
                       y: []?int),
                  g: []?Thing
                ) -> ()
                """;

        assertThat(ContractParameters.read(description).get("Wide"))
                .containsExactly(
                        new Parameter("a", "[]string", true),
                        new Parameter("b", "[]Thing", false),
                        new Parameter("c", "[string]Thing", false),
                        new Parameter("d", "object", false),
                        new Parameter("e", "(one, two)", false),
                        new Parameter("f", "(x: string, y: []?int)", true),
                        new Parameter("g", "[]?Thing", false));
    }

    @Test
    void aMethodWithoutParametersHasNone() {
        assertThat(ContractParameters.read("method Bare() -> (x: int)\n"))
                .containsExactly(Map.entry("Bare", List.of()));
    }

    @Test
    void aParameterItCannotReadIsRefusedNamingItsMethod() {
        assertThatThrownBy(() -> ContractParameters.read("method Broken(task) -> ()\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Broken")
                .hasMessageContaining("task");
        assertThatThrownBy(() -> ContractParameters.read("method Open(task: string -> ()\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Open");
    }

    @Test
    void readsEveryMethodTheContractDeclaresAndKnownParametersOfIt() {
        final String description = PoreloDaemon.description();
        final Set<String> declared = new TreeSet<>();
        final Matcher matcher =
                Pattern.compile("(?m)^method\\s+([A-Za-z][A-Za-z0-9]*)\\s*\\(")
                        .matcher(description);
        while (matcher.find()) {
            declared.add(matcher.group(1));
        }

        final Map<String, List<Parameter>> methods = ContractParameters.read(description);

        assertThat(declared).hasSizeGreaterThan(50);
        assertThat(new TreeSet<>(methods.keySet())).isEqualTo(declared);
        assertThat(methods.get("Models"))
                .containsExactly(
                        new Parameter("provider", "string", false),
                        new Parameter("agent", "string", true),
                        new Parameter("fresh", "bool", true));
        assertThat(methods.get("Tighten")).containsExactly(new Parameter("dryRun", "bool", false));
        assertThat(methods.get("Doctor")).isEmpty();
    }
}
