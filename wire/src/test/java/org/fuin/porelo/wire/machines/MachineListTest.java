package org.fuin.porelo.wire.machines;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.networknt.schema.InputFormat;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.wire.Json;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link MachineList}: the reader, the schema and the published cases agree, so a reader
 * in another language held to the cases or the schema reads the list as this one does.
 */
class MachineListTest {

    @Test
    void everyGoodCaseReadsToWhatItStates() throws IOException {
        final List<?> good = (List<?>) cases().get("good");
        assertThat(good).as("the cases hold good documents").isNotEmpty();
        for (final Object each : good) {
            final Map<?, ?> fields = (Map<?, ?>) each;
            final MachineList read = MachineList.read(document(fields));
            assertThat(read.version())
                    .as("%s", fields.get("about"))
                    .isEqualTo(((Double) Objects.requireNonNull(fields.get("version"))).intValue());
            assertThat(read.machines())
                    .as("%s", fields.get("about"))
                    .isEqualTo(machines((List<?>) fields.get("machines")));
        }
    }

    @Test
    void everyBadCaseIsRefusedNamingItsCause() throws IOException {
        final List<?> bad = (List<?>) cases().get("bad");
        assertThat(bad).as("the cases hold bad documents").isNotEmpty();
        for (final Object each : bad) {
            final Map<?, ?> fields = (Map<?, ?>) each;
            final String document = document(fields);
            assertThatThrownBy(() -> MachineList.read(document))
                    .as("%s", fields.get("about"))
                    .isInstanceOf(MachineListException.class)
                    .hasMessageContaining((String) fields.get("words"));
        }
    }

    @Test
    void theSchemaTakesEveryGoodCaseAndRefusesEveryBadOne() throws IOException {
        final JsonSchema schema = schema();
        for (final Object each : (List<?>) cases().get("good")) {
            final Map<?, ?> fields = (Map<?, ?>) each;
            assertThat(schema.validate(document(fields), InputFormat.JSON))
                    .as("%s", fields.get("about"))
                    .isEmpty();
        }
        for (final Object each : (List<?>) cases().get("bad")) {
            final Map<?, ?> fields = (Map<?, ?>) each;
            assertThat(schema.validate(document(fields), InputFormat.JSON))
                    .as("%s", fields.get("about"))
                    .isNotEmpty();
        }
    }

    @Test
    void textThatIsNotJsonIsRefusedInWords() {
        assertThatThrownBy(() -> MachineList.read("{\"machines\": ["))
                .isInstanceOf(MachineListException.class)
                .hasMessageStartingWith("frontend.json is not JSON");
    }

    @Test
    void aDocumentThatIsNotAnObjectIsRefusedInWords() {
        assertThatThrownBy(() -> MachineList.read("[]"))
                .isInstanceOf(MachineListException.class)
                .hasMessage("frontend.json does not hold an object");
    }

    @Test
    void aListOfAVersionThisReaderDoesNotKnowCannotBeMade() {
        assertThatThrownBy(() -> new MachineList(2, List.of()))
                .isInstanceOf(MachineListException.class)
                .hasMessageContaining("version 2");
    }

    /**
     * A case's file text: its {@code text} as written, so a spelling such as {@code 1.0} reaches
     * the reader unchanged, or else its {@code document} written as JSON.
     */
    private static String document(final Map<?, ?> fields) {
        return fields.get("text") instanceof String text
                ? text
                : Json.write(fields.get("document"));
    }

    private static List<Machine> machines(final List<?> expected) {
        final List<Machine> machines = new ArrayList<>();
        for (final Object each : expected) {
            final Map<?, ?> fields = (Map<?, ?>) each;
            machines.add(
                    new Machine(
                            (String) Objects.requireNonNull(fields.get("name")),
                            text(fields, "kind"),
                            text(fields, "socket"),
                            text(fields, "host"),
                            text(fields, "remoteSocket"),
                            text(fields, "distribution")));
        }
        return machines;
    }

    private static @Nullable String text(final Map<?, ?> fields, final String name) {
        return (String) fields.get(name);
    }

    private static Map<?, ?> cases() throws IOException {
        return (Map<?, ?>) Objects.requireNonNull(Json.parse(resource(MachineList.CASES)));
    }

    private static JsonSchema schema() throws IOException {
        return JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
                .getSchema(resource(MachineList.SCHEMA));
    }

    private static String resource(final String name) throws IOException {
        try (InputStream in =
                Objects.requireNonNull(
                        MachineList.class.getResourceAsStream(name),
                        name + " is published beside the class")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
