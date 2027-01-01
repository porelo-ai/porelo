package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.fuin.porelo.vault.RegistryText;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/**
 * The changes a person reads before they sign. Harm guarded: a line that holds what nobody sees is
 * signed as the line it looks like.
 */
class SigningTextTest {

    private static String shown(final String text) {
        return SigningText.shown(
                        List.of(
                                new ProjectFiles.Block(
                                        1,
                                        List.of(
                                                new ProjectFiles.Line(
                                                        ProjectFiles.Kind.ADDED, text)))))
                .getLast()
                .text();
    }

    @Test
    void everyCharacterThatCouldMoveATerminalOrCannotBeSeenIsShownByItsNumber() {
        final List<Integer> unseen =
                List.of(
                        0x09, 0x0D, 0x1B, 0xA0, 0xAD, 0x034F, 0x061C, 0x115F, 0x1160, 0x17B4,
                        0x180B, 0x180F, 0x2003, 0x200B, 0x202E, 0x202F, 0x2065, 0x2800, 0x3000,
                        0x3164, 0xFE0F, 0xFEFF, 0xFFA0, 0xFFF0, 0x1D173, 0xE0001, 0xE0041, 0xE01EF);
        for (final int each : unseen) {
            assertThat(shown("a" + Character.toString(each) + "b"))
                    .isEqualTo("+  a<U+%04X>b".formatted(each));
        }
        for (int each = 0; each <= Character.MAX_CODE_POINT; each++) {
            final String text = Character.toString(each);
            if (!RegistryText.printable(text).equals(text)) {
                assertThat(shown(text)).isEqualTo("+  <U+%04X>".formatted(each));
            }
        }
    }

    // Harm: a line changed from the character to the text of its number shows the same line twice.
    @Test
    void aNumberWrittenInTheFileIsToldApartFromANumberedCharacter() {
        assertThat(shown("a<U+200B>b")).isEqualTo("+  a<U+003C>U+200B>b");
        assertThat(shown("a\u200bb")).isEqualTo("+  a<U+200B>b");
    }

    @Test
    void whatCanBeSeenStaysAsItIs() {
        final String text = "  - name: J\u00fcrgen \u540d\u524d # <ok> @|red x|@ \ud83d\ude00";

        assertThat(shown(text)).isEqualTo("+  " + text);
    }

    // Harm: the file chooses a color or ends one, so an added line looks like an unchanged one.
    @Test
    void onATerminalRemovedLinesAreRedAndAddedOnesGreenAndNothingElseIsColored() {
        final ProjectFiles.Look look =
                new ProjectFiles.Look(
                        new ProjectFiles.Read(ProjectFiles.REFUSED, null, null, "why", null),
                        "b",
                        "text",
                        null,
                        new ProjectFiles.Comparison.Changed(
                                "c",
                                List.of(
                                        new ProjectFiles.Block(
                                                12,
                                                List.of(
                                                        new ProjectFiles.Line(
                                                                ProjectFiles.Kind.KEPT, "egress:"),
                                                        new ProjectFiles.Line(
                                                                ProjectFiles.Kind.REMOVED, "old"),
                                                        new ProjectFiles.Line(
                                                                ProjectFiles.Kind.ADDED,
                                                                "n\u001b[0mew |@ @|white x|@"))))));

        assertThat(printed(look, CommandLine.Help.Ansi.ON))
                .containsExactly(
                        "Compared with the last signed version, c:",
                        "@@ line 12 @@",
                        "   egress:",
                        "\u001b[31m-  old\u001b[39m",
                        "\u001b[32m+  n<U+001B>[0mew |@ @|white x|@\u001b[39m");
        assertThat(printed(look, CommandLine.Help.Ansi.AUTO))
                .as("no terminal here")
                .containsExactly(
                        "Compared with the last signed version, c:",
                        "@@ line 12 @@",
                        "   egress:",
                        "-  old",
                        "+  n<U+001B>[0mew |@ @|white x|@");
    }

    private static List<String> printed(
            final ProjectFiles.Look look, final CommandLine.Help.Ansi ansi) {
        final StringWriter out = new StringWriter();
        final CommandLine line = new CommandLine(new ProjectSignCommand());
        line.setOut(new PrintWriter(out));
        line.setColorScheme(CommandLine.Help.defaultColorScheme(ansi));
        SigningText.print(line.getCommandSpec(), look, false);
        return out.toString().lines().toList();
    }
}
