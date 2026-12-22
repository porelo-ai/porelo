package org.fuin.porelo.agent.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.fuin.porelo.agent.api.AgentEnd;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Every path of {@link PiFamilyJsonFormatter}, in every configuration a member uses, prints one
 * line: no line separator can forge a line of the log, no bidirectional or invisible mark can turn
 * its text around, and no control character but a tab reaches the terminal.
 */
@ParameterizedClass(name = "{0}")
@MethodSource("org.fuin.porelo.agent.support.FormatterConfiguration#all")
class PiFamilyJsonFormatterOneLineTest {

    /** A line separator before a forged mark, and a right-to-left override after it. */
    private static final String FORGED = "a [error] forged‮b";

    /** Every other character that must not reach the log as it came. */
    private static final String HIDDEN = "c d​e\u0085f\u001b[2Jg\u009bh\u0007i";

    private final PiFamilyJsonFormatter formatter;

    /**
     * Creates the run of one configuration.
     *
     * @param configuration The configuration.
     */
    PiFamilyJsonFormatterOneLineTest(final FormatterConfiguration configuration) {
        this.formatter = configuration.formatter();
    }

    private static String quoted(final String text) {
        return Json.write(text);
    }

    private static void oneLine(final String path, final String shown) {
        assertThat(shown)
                .as("%s: %s", path, shown)
                .doesNotContain("\n", "\r", " ", " ", "\u0085", "‮", "​");
        assertThat(shown.codePoints().filter(c -> Character.isISOControl(c) && c != '\t'))
                .as("%s: control characters in %s", path, shown)
                .isEmpty();
    }

    private void shows(final String path, final String line) {
        final String shown = formatter.format(line);
        assertThat(shown).as("%s shows something", path).isNotNull();
        oneLine(path, shown);
    }

    @Test
    void aLineThatIsNotJson() {
        shows("plain text", FORGED);
        shows("plain text with more", FORGED + HIDDEN);
        assertThat(formatter.format(FORGED)).isEqualTo("a [error] forgedb");
    }

    @Test
    void aLineThatOnlyStartsLikeJson() {
        shows("broken JSON", "{" + FORGED + HIDDEN);
        shows("JSON that is no object", "[" + quoted(FORGED + HIDDEN) + "]");
    }

    @Test
    void anEventItCannotRead() {

        // The marks stand in the raw line as they came, which JSON allows in a string.
        final String raw = "\"" + FORGED + "\"";
        shows("an unreadable end", "{\"type\":\"agent_end\",\"messages\":" + raw + "}");
        shows("an unreadable message", "{\"type\":\"message_end\",\"message\":" + raw + "}");
        shows("an unreadable tool start", "{\"type\":\"tool_execution_start\",\"x\":" + raw + "}");
    }

    @Test
    void theAssistantsText() {
        shows(
                "assistant text",
                "{\"type\":\"message_end\",\"message\":{\"role\":\"assistant\",\"content\":"
                        + "[{\"type\":\"text\",\"text\":"
                        + quoted(FORGED + HIDDEN)
                        + "}],\"stopReason\":\"stop\"}}");
    }

    @Test
    void aFailedMessageAndAFailedEnd() {
        final String failed =
                "{\"role\":\"assistant\",\"content\":[],\"stopReason\":\"error\",\"errorMessage\":"
                        + quoted(FORGED + HIDDEN)
                        + "}";
        shows("a failed message", "{\"type\":\"message_end\",\"message\":" + failed + "}");
        shows(
                "a failed end",
                "{\"type\":\"agent_end\",\"messages\":[" + failed + "],\"willRetry\":false}");
        shows(
                "a failed end to be retried",
                "{\"type\":\"agent_end\",\"messages\":[" + failed + "],\"willRetry\":true}");

        final AgentEnd end =
                PiFamilyJsonFormatter.ended(
                        "{\"type\":\"agent_end\",\"messages\":["
                                + failed
                                + "],\"willRetry\":false}");
        assertThat(end).isNotNull();
        oneLine("how the run ended", end.error());
    }

    @Test
    void aToolAndAnUnknownEvent() {
        final String text = quoted(FORGED + HIDDEN);
        shows(
                "a tool call",
                "{\"type\":\"tool_execution_start\",\"toolName\":"
                        + text
                        + ",\"args\":{\"command\":"
                        + text
                        + "}}");
        shows(
                "a tool result",
                "{\"type\":\"tool_execution_end\",\"toolName\":\"bash\",\"isError\":true,"
                        + "\"result\":{\"content\":[{\"type\":\"text\",\"text\":"
                        + text
                        + "}]}}");
        shows("an unknown error", "{\"type\":\"something_new\",\"error\":" + text + "}");
    }
}
