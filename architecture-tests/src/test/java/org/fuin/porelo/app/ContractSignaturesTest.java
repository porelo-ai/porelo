package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.fuin.porelo.agent.api.AgentContracts;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.ecosystem.api.EcosystemContracts;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.adapter.ServiceContract.Declaration;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;
import org.fuin.porelo.wire.adapter.ServiceContract.Signature;
import org.junit.jupiter.api.Test;

/**
 * Holds each contract's table, the signature of every method its functions cover and every type and
 * error it declares, to the committed {@code .varlink} file: the same methods, each with the same
 * parameters and reply, and the same declarations, each with the same members.
 */
class ContractSignaturesTest {

    /** The six contracts with a {@code .varlink} file and the class whose jar carries it. */
    private static final Map<ServiceContract, Class<?>> CONTRACTS =
            Map.of(
                    AgentContracts.AGENT, AgentContracts.class,
                    EcosystemContracts.BUILD_TOOL, EcosystemContracts.class,
                    ForgeContracts.REVIEW, ForgeContracts.class,
                    ForgeContracts.BUILD, ForgeContracts.class,
                    ForgeContracts.DIRECTORY, ForgeContracts.class,
                    ForgeContracts.ADMIN, ForgeContracts.class);

    @Test
    void everyContractsTableEqualsItsFileMethodByMethod() throws IOException {
        for (final Map.Entry<ServiceContract, Class<?>> each : CONTRACTS.entrySet()) {
            final ServiceContract contract = each.getKey();
            assertThat(contract.signatures())
                    .as("%s states a signature per method", contract.contract())
                    .isNotEmpty();
            assertThat(contract.declarations())
                    .as("%s states its types and errors", contract.contract())
                    .isNotEmpty();
            assertThat(differences(contract, idl(each.getValue(), contract)))
                    .as("%s against its file", contract.contract())
                    .isEmpty();
        }
    }

    @Test
    void aParameterChangedInTheTableIsNamed() {
        final ServiceContract planted =
                FIXTURE.withSignatures(
                        Signature.of("Read", "name: ?string", "text: string"),
                        Signature.of("Fork", "name: string", "copy: string"));

        assertThat(differences(planted, IDL))
                .containsExactly(
                        "Fixture.Read: the table says (name: ?string) -> (text: string), the file"
                                + " (name: string) -> (text: string)");
    }

    @Test
    void aReplyMemberAddedInTheFileIsNamed() {
        final String more = IDL.replace("-> (copy: string)", "-> (copy: string, at: ?string)");

        assertThat(differences(FIXTURE, more))
                .containsExactly(
                        "Fixture.Fork: the table says (name: string) -> (copy: string), the file"
                                + " (name: string) -> (copy: string, at: ?string)");
    }

    @Test
    void aMethodOnlyOneSideHasIsNamed() {
        final String fewer = IDL.replace("method Fork(name: string) -> (copy: string)\n", "");

        assertThat(differences(FIXTURE, fewer))
                .containsExactly("Fixture.Fork: in the table, not in the file");
        assertThat(differences(FIXTURE, IDL + "method Merge() -> ()\n"))
                .containsExactly("Fixture.Merge: in the file, not in the table");
    }

    @Test
    void aMemberAddedToADeclaredTypeIsNamed() {
        final String more =
                IDL.replace("type Row (id: string)", "type Row (id: string, at: ?string)");

        assertThat(differences(FIXTURE, more))
                .containsExactly(
                        "Fixture type Row: the table says (id: string), the file (id: string, at: ?string)");
    }

    @Test
    void aDeclarationOnlyOneSideHasIsNamed() {
        assertThat(differences(FIXTURE, IDL.replace("error Gone ()\n", "")))
                .containsExactly("Fixture error Gone: in the table, not in the file");
        assertThat(differences(FIXTURE, IDL + "type Extra (a: (x, y))\n"))
                .containsExactly("Fixture type Extra: in the file, not in the table");
    }

    @Test
    void anEnumAndANestedObjectAreComparedAsWritten() {
        final ServiceContract contract =
                new ServiceContract(
                                "fixture",
                                "Fixture",
                                1,
                                List.of(Function.mandatory("read", "Read")))
                        .withSignatures(
                                Signature.of(
                                        "Read",
                                        "kind: (a, b)",
                                        "list: []?string, at: [string](x: int, y: ?bool)"));
        final String idl =
                """
                interface org.fuin.porelo.Fixture1
                method Read(kind: (a, b)) -> (list: []?string, at: [string](x: int, y: ?bool))
                """;

        assertThat(differences(contract, idl)).isEmpty();
    }

    private static final ServiceContract FIXTURE =
            new ServiceContract(
                            "fixture",
                            "Fixture",
                            2,
                            List.of(
                                    Function.mandatory("read", "Read"),
                                    Function.optional("fork", "Fork")))
                    .withSignatures(
                            Signature.of("Read", "name: string", "text: string"),
                            Signature.of("Fork", "name: string", "copy: string"))
                    .withDeclarations(
                            Declaration.type("Row", "id: string"), Declaration.error("Gone", ""));

    private static final String IDL =
            """
            interface org.fuin.porelo.Fixture2

            # Reads.
            method Read(name: string) -> (text: string)

            # Forks.
            method Fork(name: string) -> (copy: string)

            type Row (id: string)

            error Gone ()
            """;

    /** One line per method whose table and file disagree, naming both sides. */
    private static List<String> differences(final ServiceContract contract, final String idl) {
        final VarlinkContract file = VarlinkContract.read(idl);
        final List<String> lines = new ArrayList<>();
        for (final Signature signature : contract.signatures()) {
            final VarlinkContract.Method declared = file.methods().get(signature.method());
            final String said = "(" + signature.parameters() + ") -> (" + signature.reply() + ")";
            if (declared == null) {
                lines.add(
                        contract.contract()
                                + "."
                                + signature.method()
                                + ": in the table, not in the file");
            } else {
                final String written =
                        written(declared.request()) + " -> " + written(declared.reply());
                if (!written.equals(said)) {
                    lines.add(
                            contract.contract()
                                    + "."
                                    + signature.method()
                                    + ": the table says "
                                    + said
                                    + ", the file "
                                    + written);
                }
            }
        }
        for (final String method : file.methods().keySet()) {
            if (contract.signature(method).isEmpty()) {
                lines.add(contract.contract() + "." + method + ": in the file, not in the table");
            }
        }
        final Map<String, String> written = new LinkedHashMap<>();
        file.types().forEach((name, type) -> written.put("type " + name, members(type)));
        file.errors().forEach((name, error) -> written.put("error " + name, members(error)));
        final Map<String, String> said = new LinkedHashMap<>();
        contract.declarations()
                .forEach(each -> said.put(each.kind() + " " + each.name(), each.members()));
        said.forEach(
                (name, members) -> {
                    final String inFile = written.get(name);
                    final String where = contract.contract() + " " + name;
                    if (inFile == null) {
                        lines.add(where + ": in the table, not in the file");
                    } else if (!inFile.equals(members)) {
                        lines.add(
                                where
                                        + ": the table says ("
                                        + members
                                        + "), the file ("
                                        + inFile
                                        + ")");
                    }
                });
        written.keySet().stream()
                .filter(name -> !said.containsKey(name))
                .forEach(
                        name ->
                                lines.add(
                                        contract.contract()
                                                + " "
                                                + name
                                                + ": in the file, not in the table"));
        return lines;
    }

    /** A declaration's members as the file writes them, without the outer parentheses. */
    private static String members(final VarlinkContract.Type type) {
        final String text = written(type);
        return text.substring(1, text.length() - 1);
    }

    /** A type as the file writes it, an enum in its parentheses. */
    private static String written(final VarlinkContract.Type type) {
        return switch (type) {
            case VarlinkContract.Named named -> named.name();
            case VarlinkContract.OptionalType optional -> "?" + written(optional.value());
            case VarlinkContract.Array array -> "[]" + written(array.value());
            case VarlinkContract.Dictionary dictionary -> "[string]" + written(dictionary.value());
            case VarlinkContract.Struct struct ->
                    struct.fields().entrySet().stream()
                            .map(field -> field.getKey() + ": " + written(field.getValue()))
                            .collect(Collectors.joining(", ", "(", ")"));
            case VarlinkContract.EnumType enumeration ->
                    String.join(", ", enumeration.values()).transform(text -> "(" + text + ")");
        };
    }

    private static String idl(final Class<?> owner, final ServiceContract contract)
            throws IOException {
        final String file = contract.varlinkInterface() + ".varlink";
        try (InputStream in = owner.getResourceAsStream(file)) {
            assertThat(in).as(file).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
