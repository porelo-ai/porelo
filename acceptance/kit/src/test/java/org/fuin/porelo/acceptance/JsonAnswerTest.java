package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Tests for how {@link JsonAnswer} reads a path, and how it fails on one that is not there. */
class JsonAnswerTest {

    private static final String ANSWER =
            "{\"agents\":[{\"name\":\"stub\",\"resume\":true,\"defaultProvider\":null,"
                    + "\"commits\":{\"name\":\"Stub\",\"email\":\"stub@agents.invalid\"}}],"
                    + "\"count\":2,\"a.b\":{\"[x]\":\"odd\"},\"repositories\":{\"own\":\"shop\"}}";

    @Test
    void readsKeysIndexesAndQuotedKeys() {
        final JsonAnswer answer = Recorded.parsed(ANSWER);

        assertThat(answer.text("agents[0].name")).isEqualTo(AgentsAnswer.STUB);
        assertThat(answer.text("agents[0].commits.email")).isEqualTo("stub@agents.invalid");
        assertThat(answer.text("repositories.own")).isEqualTo("shop");
        assertThat(answer.text("[\"a.b\"][\"[x]\"]")).isEqualTo("odd");
    }

    @Test
    void readsABooleanANumberAndNullByTheirJsonText() {
        final JsonAnswer answer = Recorded.parsed(ANSWER);

        assertThat(answer.text("agents[0].resume")).isEqualTo("true");
        assertThat(answer.text("count")).isEqualTo("2");
        assertThat(answer.text("agents[0].defaultProvider"))
                .as("a null is there, and reads as null")
                .isEqualTo("null");
    }

    @Test
    void aMissingKeyFailsNamingThePathAndTheKeysThere() {
        final JsonAnswer answer = Recorded.parsed(ANSWER);

        assertThatThrownBy(() -> answer.text("agents[0].trailer"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no agents[0].trailer")
                .hasMessageContaining(
                        "agents[0] has the keys [name, resume, defaultProvider, commits]")
                .hasMessageContaining("\"count\":2");
    }

    @Test
    void anIndexPastTheEndAndAStepIntoAStringFailNamingWhere() {
        final JsonAnswer answer = Recorded.parsed(ANSWER);

        assertThatThrownBy(() -> answer.text("agents[1].name"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no agents[1].name")
                .hasMessageContaining("agents has 1 entries, no [1]");
        assertThatThrownBy(() -> answer.text("repositories.own.name"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("repositories.own is a string, not an object");
    }

    @Test
    void aPartReadFurtherNamesItsPathFromTheWholeAnswer() {
        final JsonAnswer stub = Recorded.parsed(ANSWER).entries("agents").get(0);

        assertThatThrownBy(() -> stub.text("trailer"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no agents[0].trailer");
    }

    @Test
    void aFailureShowsTheAnswerCut() {
        final String longer = "{\"text\":\"" + "x".repeat(5000) + "\"}";

        assertThatThrownBy(() -> Recorded.parsed(longer).text("missing"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("(3011 more characters)")
                .satisfies(
                        failure ->
                                assertThat(failure.getMessage().length())
                                        .isLessThan(JsonAnswer.SHOWN + 400));
    }

    @Test
    void anAnswerThatIsNoJsonFailsShowingWhatWasPrinted() {
        assertThatThrownBy(
                        () ->
                                JsonAnswer.parse(
                                        "porelo task status x --json",
                                        "task   x\nstate  running\n",
                                        shown -> shown))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("'porelo task status x --json' did not answer JSON")
                .hasMessageContaining("state  running");
    }

    @Test
    void aFailureHidesASecretThatWasPrinted() {
        assertThatThrownBy(
                        () ->
                                JsonAnswer.parse(
                                                "recorded",
                                                "{\"said\":\"sk-hidden\"}",
                                                shown ->
                                                        shown.replace(
                                                                "sk-hidden", "<value of KEY>"))
                                        .text("missing"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("<value of KEY>")
                .hasMessageNotContaining("sk-hidden");
    }

    @Test
    void refusesWhatIsNoPath() {
        assertThatThrownBy(() -> JsonAnswer.steps("")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JsonAnswer.steps("a..b"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JsonAnswer.steps("a[x]"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JsonAnswer.steps("a."))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JsonAnswer.steps("[\"a.b"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(JsonAnswer.steps("[0].name")).containsExactly(0, "name");
    }

    @Test
    void refusesAKeyRightAfterAnIndex() {
        // Read as a[0].b, a typo would name a field nobody meant.
        assertThatThrownBy(() -> JsonAnswer.steps("a[0]b"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'a[0]b' is no path");
        assertThatThrownBy(() -> JsonAnswer.steps("[\"a.b\"]c"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(JsonAnswer.steps("a[0][1].b")).containsExactly("a", 0, 1, "b");
    }

    @Test
    void aPartWrittenBackHidesASecret() {
        final JsonAnswer row =
                JsonAnswer.parse(
                                "recorded",
                                "{\"tasks\":[{\"lastMessage\":\"sk-hidden-0123\"}]}",
                                shown -> shown.replace("sk-hidden-0123", "<value of KEY>"))
                        .entries("tasks")
                        .get(0);

        assertThat(row.json()).contains("<value of KEY>").doesNotContain("sk-hidden-0123");
    }
}
