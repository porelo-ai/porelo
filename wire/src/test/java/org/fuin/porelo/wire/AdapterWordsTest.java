package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AdapterWordsTest {

    @Test
    void controlsAndOverridesBecomeSpacesAndLongTextIsCut() {
        // Harm: a program names itself with an escape sequence that steers the terminal showing the
        // refusal.
        assertThat(AdapterWords.shown("a\u001b[31m\u0007\u009b‮b")).isEqualTo("a [31m   b");
        final String shown = AdapterWords.shown("x".repeat(5000));
        assertThat(shown).hasSize(AdapterWords.MOST).endsWith("...");
    }

    @Test
    void everyTextOfADescribedStructureIsMadePrintableAndBounded() {
        // Harm: a describe's nested names reached an answer raw, where a listing printed them.
        final java.util.Map<String, Object> described =
                java.util.Map.of(
                        "adapter",
                        "a\u001bb",
                        "services",
                        java.util.List.of(
                                java.util.Map.of(
                                        "name",
                                        "x".repeat(3000),
                                        "version",
                                        7,
                                        "functions",
                                        java.util.List.of("f\u0007g"))));

        final var shown = AdapterWords.shownMap(described);

        assertThat(shown.get("adapter")).isEqualTo("a b");
        final java.util.Map<?, ?> service =
                (java.util.Map<?, ?>) ((java.util.List<?>) shown.get("services")).getFirst();
        assertThat((String) service.get("name")).hasSize(AdapterWords.MOST);
        assertThat(service.get("version")).isEqualTo(7);
        assertThat(service.get("functions")).isEqualTo(java.util.List.of("f g"));
    }
}
