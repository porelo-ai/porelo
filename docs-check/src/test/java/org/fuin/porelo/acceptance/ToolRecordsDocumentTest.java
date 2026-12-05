package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.cucumberexpressions.ExpressionFactory;
import io.cucumber.cucumberexpressions.ParameterTypeRegistry;
import io.cucumber.java.en.Given;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** The kit's README shows the empty tool call step as the kit declares it. */
class ToolRecordsDocumentTest {

    /** The bare call's empty output, its quotes escaped as the record writes them. */
    private static final String EMPTY = "\\\"output\\\":\\\"\\\"";

    @Test
    void theReadmesExampleHandsTheKitTheBackslashesTheRecordHolds() throws Exception {

        // Copied from the kit's README into a feature: a step that lost the backslashes would
        // declare a text the record never holds, and the bare call would go uncounted again.
        final String example = example();
        final var expression =
                new ExpressionFactory(new ParameterTypeRegistry(Locale.ENGLISH))
                        .createExpression(
                                TerminalSteps.class
                                        .getMethod("anEmptyToolCallLooksLike", String.class)
                                        .getAnnotation(Given.class)
                                        .value());
        final var match = expression.match(example);

        assertThat(match).as("the README's line must be the step the kit declares").isNotNull();
        assertThat(match.getFirst().getValue())
                .as("the step must receive what the record writes")
                .isEqualTo(EMPTY);
    }

    private static String example() throws IOException {
        return Files.readAllLines(
                        Path.of("..", "acceptance", "kit", "README.md"), StandardCharsets.UTF_8)
                .stream()
                .map(String::strip)
                .filter(line -> line.startsWith("And an empty tool call in its records"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("the README shows no such step"))
                .substring("And ".length());
    }
}
