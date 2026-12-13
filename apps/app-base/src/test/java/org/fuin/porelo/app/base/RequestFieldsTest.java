package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The strict readers every request record reads a call with. Harm guarded: a field that is missing
 * or of another type than the contract's reads as a default, and the method acts on a call it
 * should have refused.
 */
class RequestFieldsTest {

    @Test
    void aRequiredTextIsRefusedWhenMissingNullOrOfAnotherType() {
        assertThat(RequestFields.text(Map.of("name", ""), "name")).isEmpty();
        refused(() -> RequestFields.text(Map.of(), "name"), "name");
        refused(() -> RequestFields.text(withNull("name"), "name"), "name");
        refused(() -> RequestFields.text(Map.of("name", 5L), "name"), "name");
        refused(() -> RequestFields.text(Map.of("name", true), "name"), "name");
    }

    @Test
    void anOptionalTextReadsAbsentAndNullAsNoneAndRefusesAnotherType() {
        assertThat(RequestFields.optionalText(Map.of(), "name")).isNull();
        assertThat(RequestFields.optionalText(withNull("name"), "name")).isNull();
        assertThat(RequestFields.optionalText(Map.of("name", ""), "name")).isEmpty();
        refused(() -> RequestFields.optionalText(Map.of("name", 5L), "name"), "name");
        refused(() -> RequestFields.empty(Map.of("name", List.of()), "name"), "name");
        refused(() -> RequestFields.absent(Map.of("name", Map.of()), "name"), "name");
    }

    @Test
    void aWellTypedEmptyTextKeepsItsMeaning() {
        assertThat(RequestFields.empty(Map.of("name", ""), "name")).isNull();
        assertThat(RequestFields.absent(Map.of("name", "  "), "name")).isNull();
        assertThat(RequestFields.empty(Map.of("name", "  "), "name")).isEqualTo("  ");
    }

    @Test
    void aFlagIsABooleanAndNothingElse() {
        assertThat(RequestFields.flag(Map.of("dryRun", true), "dryRun")).isTrue();
        assertThat(RequestFields.optionalFlag(withNull("dryRun"), "dryRun")).isNull();
        refused(() -> RequestFields.flag(Map.of(), "dryRun"), "dryRun");
        refused(() -> RequestFields.optionalFlag(Map.of("dryRun", "true"), "dryRun"), "dryRun");
        refused(() -> RequestFields.optionalFlag(Map.of("dryRun", 1L), "dryRun"), "dryRun");
    }

    @Test
    void aWholeNumberRefusesADoubleAndText() {
        // A value that reaches a reader as a Double is no whole number, 1.0 included; the wire
        // itself reads the numeral 1.0 as the Long 1 before any reader sees it.
        assertThat(RequestFields.number(Map.of("count", 3L), "count")).isEqualTo(3L);
        assertThat(RequestFields.wholeInt(Map.of("count", 3), "count")).isEqualTo(3);
        assertThat(RequestFields.optionalInt(withNull("count"), "count")).isNull();
        refused(() -> RequestFields.number(Map.of("count", 1.0), "count"), "count");
        refused(() -> RequestFields.number(Map.of("count", 1.5), "count"), "count");
        refused(() -> RequestFields.optionalNumber(Map.of("count", "3"), "count"), "count");
        refused(() -> RequestFields.wholeInt(Map.of("count", 1.0), "count"), "count");
        refused(() -> RequestFields.optionalInt(Map.of("count", 1L << 40), "count"), "count");
    }

    @Test
    void anEnumIsOneOfItsValuesExactly() {
        final Set<String> outcomes = Set.of("DONE", "BLOCKED");
        assertThat(RequestFields.optionalOneOf(Map.of("outcome", "DONE"), "outcome", outcomes))
                .isEqualTo("DONE");
        assertThat(RequestFields.optionalOneOf(Map.of(), "outcome", outcomes)).isNull();
        refused(
                () -> RequestFields.optionalOneOf(Map.of("outcome", "done"), "outcome", outcomes),
                "outcome");
        refused(
                () -> RequestFields.optionalOneOf(Map.of("outcome", 5L), "outcome", outcomes),
                "outcome");
    }

    @Test
    void aListOfStringsRefusesAnElementOfAnotherType() {
        assertThat(RequestFields.strings(Map.of("names", List.of("a", "b")), "names"))
                .containsExactly("a", "b");
        assertThat(RequestFields.optionalStrings(withNull("names"), "names")).isNull();
        refused(() -> RequestFields.strings(Map.of(), "names"), "names");
        refused(() -> RequestFields.strings(Map.of("names", "a"), "names"), "names");
        refused(() -> RequestFields.strings(Map.of("names", List.of("a", 5L)), "names"), "names");
    }

    @Test
    void aMapOfTextsRefusesAValueOfAnotherType() {
        assertThat(RequestFields.optionalTexts(Map.of("values", Map.of("a", "b")), "values"))
                .containsExactly(Map.entry("a", "b"));
        assertThat(RequestFields.optionalTexts(Map.of(), "values")).isNull();
        refused(
                () -> RequestFields.optionalTexts(Map.of("values", Map.of("a", 5L)), "values"),
                "values");
        refused(() -> RequestFields.optionalTexts(Map.of("values", List.of()), "values"), "values");
    }

    @Test
    void aFaultInsideANestedFieldNamesTheOuterOne() {
        final Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("kind", "PERSON");
        inner.put("identity", null);

        assertThat(RequestFields.object(Map.of("holder", inner), "holder", RequestFieldsTest::held))
                .as("an inner field sent as null reads as absent")
                .isEqualTo("PERSON/");
        refused(() -> RequestFields.object(Map.of(), "holder", RequestFieldsTest::held), "holder");
        refused(
                () ->
                        RequestFields.object(
                                Map.of("holder", Map.of("kind", 5L)),
                                "holder",
                                RequestFieldsTest::held),
                "holder");
        refused(
                () ->
                        RequestFields.optionalObject(
                                Map.of("holder", "PERSON"), "holder", RequestFieldsTest::held),
                "holder");
        refused(
                () ->
                        RequestFields.objects(
                                Map.of("holders", List.of(Map.of("kind", "PERSON"), "PERSON")),
                                "holders",
                                RequestFieldsTest::held),
                "holders");
        refused(
                () ->
                        RequestFields.optionalObjects(
                                Map.of("holders", Map.of("a", Map.of())),
                                "holders",
                                RequestFieldsTest::held),
                "holders");
    }

    @Test
    void aGoneFieldIsRefusedEvenAsNullAndAnUnknownOneOnlyWhereAsked() {
        RequestFields.gone(Map.of(), "role");
        refused(() -> RequestFields.gone(withNull("role"), "role"), "role");
        RequestFields.onlyKnown(Map.of("task", "a"), Set.of("task"));
        refused(
                () -> RequestFields.onlyKnown(Map.of("task", "a", "extra", 1L), Set.of("task")),
                "extra");
    }

    private static String held(final Map<String, Object> holder) {
        final String identity = RequestFields.optionalText(holder, "identity");
        return RequestFields.text(holder, "kind") + "/" + (identity == null ? "" : identity);
    }

    private static Map<String, Object> withNull(final String name) {
        final Map<String, Object> fields = new HashMap<>();
        fields.put(name, null);
        return fields;
    }

    private static void refused(final Runnable read, final String name) {
        assertThatThrownBy(read::run)
                .isInstanceOf(BadRequest.class)
                .extracting(thrown -> ((BadRequest) thrown).field())
                .isEqualTo(name);
    }
}
