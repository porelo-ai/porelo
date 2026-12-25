package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link HelperLogEnd}. Harm guarded: a failed start shows a secret, acts on the terminal
 * it is printed on, floods it, or shows what another file holds.
 */
class HelperLogEndTest {

    private static final String WHAT = "it did not come up";

    /** A forge token's shape, put together here. */
    private static final String TOKEN = "gh" + "p_" + "Ab12".repeat(9);

    /** What stands before the log's last line, which is said first. */
    private static final String LAST = "; the last line of its log: ";

    @TempDir Path dir;

    @Test
    void theLastTwentyOfFiveHundredLinesAreSaid() throws IOException {
        final String said =
                said(
                        IntStream.rangeClosed(1, 500)
                                .mapToObj(each -> "line " + each + "\n")
                                .collect(Collectors.joining()));

        assertThat(said.lines().toList())
                .hasSize(HelperLogEnd.LINES + 1)
                .startsWith(WHAT + LAST + "line 500", "  before it:", "    line 481")
                .endsWith("    line 499");
    }

    @Test
    void aHugeLineIsLeftOutAndTheLinesAfterItAreSaid() throws IOException {
        final String huge = "x".repeat(3 * HelperLogEnd.BYTES);

        assertThat(said(huge + "\nthe reason\n")).isEqualTo(WHAT + LAST + "the reason");
        assertThat(said(huge)).isEqualTo(WHAT + HelperLogEnd.NOTHING);
    }

    @Test
    void aLongLineIsCutAndNoPartOfASecretStaysAtTheCut() throws IOException {
        final String said = said("y".repeat(HelperLogEnd.LONGEST - 10) + " " + TOKEN + "\n");

        assertThat(said).doesNotContain(TOKEN.substring(0, 6)).contains("***");
        assertThat(said("z".repeat(HelperLogEnd.LONGEST + 1)))
                .endsWith("z".repeat(HelperLogEnd.LONGEST) + HelperLogEnd.CUT);
    }

    @Test
    void aSecretCutByTheReadingLimitIsNotSaid() throws IOException {
        // The limit falls within the token, whose rest no mask knows.
        final String rest = "\nthe reason\n";
        final String filler = " " + "w".repeat(HelperLogEnd.BYTES - 20 - rest.length());

        assertThat(said(TOKEN + filler + rest)).isEqualTo(WHAT + LAST + "the reason");
    }

    @Test
    void controlCharactersAndEscapeSequencesAreGoneAndHideNoSecret() throws IOException {
        final String split = TOKEN.substring(0, 9) + "\u001b[31m" + TOKEN.substring(9);

        final String said = said("a\u001b[2J\u0007b\u0000\u009b\u202ec\r\n" + split + " end\n");

        assertThat(said).isEqualTo(WHAT + LAST + "*** end\n  before it:\n    abc");
    }

    @Test
    void aPasswordWithAnAtSignOfItsOwnIsHiddenWhole() throws IOException {
        assertThat(said("fatal: https://someone:first@second@forge.example/x gone\n"))
                .contains("fatal: *** gone")
                .doesNotContain("first", "second");
    }

    @Test
    void aValueGivenAsSecretIsHiddenWhateverItsShape() throws IOException {
        assertThat(HelperLogEnd.after(WHAT, log("has plainword in it\n"), List.of("plainword")))
                .endsWith("has *** in it");
    }

    @Test
    void aKeyWhoseBeginningIsAboveTheShownLinesIsHidden() throws IOException {
        final String said =
                said(
                        "-----BEGIN "
                                + "OPENSSH PRIVATE KEY-----\n"
                                + "keyline\n".repeat(30)
                                + "-----END "
                                + "OPENSSH PRIVATE KEY-----\nthe reason\n");

        assertThat(said).doesNotContain("keyline").contains(LAST + "the reason");
    }

    @Test
    void aValueWithATabIsHidden() throws IOException {
        assertHidden("plain\tvalue-one", "plain\tvalue-one", "value-one");
    }

    @Test
    void aValueOfSeveralLinesIsHiddenHoweverItsLinesEnd() throws IOException {
        assertHidden("first-part-1\r\nsecond-part-2", "first-part-1\r\nsecond-part-2", "part");
        assertHidden("first-part-1\nsecond-part-2", "first-part-1\r\nsecond-part-2", "part");
    }

    @Test
    void aValueWithAControlOrFormatCharacterIsHidden() throws IOException {
        assertHidden("con\u0007trol-value", "con\u0007trol-value", "trol-value");
        assertHidden("for\u200bmat-value", "for\u200bmat-value", "mat-value");
    }

    @Test
    void aValueThatEndsWithALineBreakIsHidden() throws IOException {
        assertHidden("ending-value\n", "ending-value", "ending-value");
    }

    @Test
    void oneLineOfAValueOfSeveralIsHiddenAlone() throws IOException {
        assertHidden("upper-line-1\nlower-line-2\nlast", "lower-line-2", "lower-line-2");
        assertHidden("upper-line-1\npin7\nlast", "pin7", "pin7");
    }

    @Test
    void aUrlEncodedValueIsHidden() throws IOException {
        final String value = "p/w d+\u00e9*~x";

        assertHidden(value, "p%2Fw+d%2B%C3%A9*%7Ex", "p%2F");
        assertHidden(value, "p%2Fw%20d%2B%C3%A9%2A~x", "p%2F");
        assertHidden(value, "p%2fw%20d%2b%c3%a9%2a~x", "p%2f");
        assertHidden("one/part\ntwo/part", "one%2Fpart%0Atwo%2Fpart", "part");
        assertHidden("tab\tvalue", "tab%09value", "tab%09");
    }

    @Test
    void aStoredKeyOrBracketLeavesAnotherSecretsShapeWhole() throws IOException {
        // Harm: masking a line every key shares, or a short one, hides what a shape is known by.
        final String begin = "-----BEGIN " + "PRIVATE KEY-----\n";
        final String end = "-----END " + "PRIVATE KEY-----\n";

        final String said =
                HelperLogEnd.after(
                        WHAT,
                        log(
                                begin
                                        + "otherkeyline\n"
                                        + end
                                        + "https://someone:first-pass@forge.example/x\nreason\n"),
                        List.of(begin + "storedkeyline\n" + end, "{\n/\n}"));

        assertThat(said).doesNotContain("otherkeyline", "first-pass").contains(LAST + "reason");
    }

    @Test
    void aKeyWhoseBeginningWasNotReadIsLeftOutToItsEnd() throws IOException {
        // The limit falls within the key: only its first line would go with the cut.
        final String said =
                said(
                        "-----BEGIN "
                                + "PRIVATE KEY-----\n"
                                + "keyline\n".repeat(HelperLogEnd.BYTES / 4)
                                + "-----END "
                                + "PRIVATE KEY-----\nthe reason\n");

        assertThat(said).isEqualTo(WHAT + LAST + "the reason");
    }

    @Test
    void theFirstLineSaysTheReasonByItself() throws IOException {
        // An interface and an event show the message's first line alone.
        final String said = said("earlier\nthe reason " + TOKEN + "\n");

        assertThat(said.lines().findFirst()).hasValue(WHAT + LAST + "the reason ***");
        assertThat(said).endsWith("\n  before it:\n    earlier");
    }

    @Test
    void nothingOfALogThatMayHoldACredentialIsSaidWhileTheVaultIsShut() throws IOException {
        final Path log = log("holds a value\n");

        assertThat(HelperLogEnd.afterCredentials(WHAT, log, 0, Optional.empty(), List.of()))
                .isEqualTo(WHAT + HelperLogEnd.SHUT);
        assertThat(
                        HelperLogEnd.afterCredentials(
                                WHAT, log, 0, Optional.of(List.of()), List.of("value")))
                .isEqualTo(WHAT + LAST + "holds a ***");
    }

    @Test
    void whatWasThereBeforeTheHelperBeganIsNotSaid() throws IOException {
        final Path log = log("older\n");
        final long from = HelperLogEnd.now(log);
        Files.writeString(log, "newer\n", java.nio.file.StandardOpenOption.APPEND);

        assertThat(HelperLogEnd.after(WHAT, log, from, List.of())).isEqualTo(WHAT + LAST + "newer");
    }

    @Test
    void aLinkIsNeverFollowed() throws IOException {
        final Path other = Files.writeString(dir.resolve("other"), "of another file\n");
        final Path link = Files.createSymbolicLink(dir.resolve("link.log"), other);

        assertThat(HelperLogEnd.after(WHAT, link, List.of()))
                .isEqualTo(WHAT + HelperLogEnd.NOTHING);
        assertThat(HelperLogEnd.now(link)).isZero();
    }

    @Test
    void anEmptyAMissingAndABlankLogGiveOneSentence() throws IOException {
        final String nothing = WHAT + HelperLogEnd.NOTHING;

        assertThat(said("")).isEqualTo(nothing);
        assertThat(said("\n \n")).isEqualTo(nothing);
        assertThat(HelperLogEnd.after(WHAT, dir.resolve("none.log"), List.of())).isEqualTo(nothing);
        assertThat(HelperLogEnd.after(WHAT, dir, List.of())).as("no file").isEqualTo(nothing);
    }

    /** Asserts that a log's text is hidden, given this value, and the words around it are said. */
    private void assertHidden(final String value, final String logged, final String part)
            throws IOException {
        assertThat(HelperLogEnd.after(WHAT, log("begin " + logged + " end\n"), List.of(value)))
                .as("%s", value)
                .doesNotContain(part)
                .contains("begin ***")
                .contains("*** end");
    }

    private String said(final String text) throws IOException {
        return HelperLogEnd.after(WHAT, log(text), List.of());
    }

    private Path log(final String text) throws IOException {
        return Files.writeString(dir.resolve("helper.log"), text, StandardCharsets.UTF_8);
    }
}
