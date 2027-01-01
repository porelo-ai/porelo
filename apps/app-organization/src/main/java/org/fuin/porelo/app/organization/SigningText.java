package org.fuin.porelo.app.organization;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.fuin.porelo.organization.access.ProjectFiles.Comparison;
import org.fuin.porelo.organization.access.ProjectFiles.Kind;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Help.Ansi.Style;
import picocli.CommandLine.Model.CommandSpec;

/**
 * What a person reads before they sign a file: what changed since its last signed version, or the
 * whole file where they ask for it or there is no such version to compare with.
 */
final class SigningText {

    /**
     * Every character a person cannot see or tell from a plain space: the controls, formats and
     * separators {@code RegistryText} replaces, every space but the plain one, Unicode's {@code
     * Default_Ignorable_Code_Point}, which Java's patterns do not know by name, and the empty
     * Braille pattern. The {@code <} of a number the file itself holds is among them, so that no
     * text passes for a numbered character.
     */
    private static final Pattern UNSEEN =
            Pattern.compile(
                    "<(?=U\\+)|[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}[\\p{Zs}&&[^ ]]"
                            + "\\x{034F}\\x{115F}\\x{1160}\\x{17B4}\\x{17B5}\\x{180B}-\\x{180F}"
                            + "\\x{2060}-\\x{206F}\\x{2800}\\x{3164}"
                            + "\\x{FE00}-\\x{FE0F}\\x{FFA0}" // not-a-citation
                            + "\\x{FFF0}-\\x{FFF8}\\x{1BCA0}-\\x{1BCA3}\\x{1D173}-\\x{1D17A}"
                            + "\\x{E0000}-\\x{E0FFF}]");

    private SigningText() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * A line of the changes as it is shown.
     *
     * @param kind What became of it, which chooses its color.
     * @param text The line with its mark, every unseen character by its number.
     */
    record Shown(Kind kind, String text) {}

    /**
     * Returns the changes as they are shown, the same for a person and a program.
     *
     * @param blocks The changes.
     * @return The lines, each holding nothing that moves a terminal.
     */
    static List<Shown> shown(final List<ProjectFiles.Block> blocks) {
        final List<Shown> shown = new java.util.ArrayList<>();
        for (final ProjectFiles.Block block : blocks) {
            shown.add(new Shown(Kind.NOTE, "@@ line " + block.line() + " @@"));
            for (final ProjectFiles.Line line : block.lines()) {
                final String mark =
                        switch (line.kind()) {
                            case KEPT -> "   ";
                            case REMOVED -> "-  ";
                            case ADDED -> "+  ";
                            case NOTE -> "";
                        };
                shown.add(new Shown(line.kind(), mark + numbered(line.text())));
            }
        }
        return shown;
    }

    /** Puts a number in place of each character that cannot be seen. */
    private static String numbered(final String text) {
        return UNSEEN.matcher(text)
                .replaceAll(found -> "<U+%04X>".formatted(found.group().codePointAt(0)));
    }

    /**
     * Adds to an answer the revision compared with, the changes, and why nothing was compared,
     * which is {@code null} where it was. The changes are {@code null} where nothing was compared,
     * and the revision too where none was found out.
     *
     * @param answer The answer.
     * @param look What was read.
     */
    static void answer(final Map<String, @Nullable Object> answer, final ProjectFiles.Look look) {
        final @Nullable String revision;
        final @Nullable List<String> changes;
        final @Nullable String why;
        switch (look.comparison()) {
            case Comparison.Changed changed -> {
                revision = changed.revision();
                changes = shown(changed.blocks()).stream().map(Shown::text).toList();
                why = null;
            }
            case Comparison.Unchanged unchanged -> {
                revision = unchanged.revision();
                changes = List.of();
                why = null;
            }
            case Comparison.Unreadable unreadable -> {
                revision = unreadable.revision();
                changes = null;
                why = unreadable.why();
            }
            case Comparison.NotFound none -> {
                revision = null;
                changes = null;
                why = "no earlier version with a valid signature was found";
            }
            case null -> {
                revision = null;
                changes = null;
                why = look.blocked();
            }
        }
        answer.put("compared_with", revision);
        answer.put("changes", changes);
        answer.put("not_compared", why);
    }

    /**
     * Prints what a person reads before they sign.
     *
     * @param spec The command that prints.
     * @param look What was read.
     * @param full Whether they asked for the whole file.
     */
    static void print(final CommandSpec spec, final ProjectFiles.Look look, final boolean full) {
        final String text = look.text();
        if (text == null || !full && compared(spec, look.comparison())) {
            return;
        }
        OrgOutput.line(spec, "The file, as signing would take it on:");
        for (final String each : List.of(text.split("\n", -1))) {
            // Anyone with write access wrote it; a line says nothing that moves the terminal.
            OrgOutput.line(spec, each);
        }
    }

    /** Prints what the comparison says, and answers whether it stands for the whole file. */
    private static boolean compared(final CommandSpec spec, final @Nullable Comparison comparison) {
        return switch (comparison) {
            case Comparison.Changed changed -> {
                OrgOutput.line(
                        spec, "Compared with the last signed version, " + changed.revision() + ":");
                for (final Shown line : shown(changed.blocks())) {
                    switch (line.kind()) {
                        case REMOVED -> OrgOutput.line(spec, Style.fg_red, line.text());
                        case ADDED -> OrgOutput.line(spec, Style.fg_green, line.text());
                        case KEPT, NOTE -> OrgOutput.line(spec, line.text());
                    }
                }
                yield true;
            }
            case Comparison.Unchanged unchanged -> {
                OrgOutput.line(
                        spec,
                        "Compared with the last signed version, "
                                + unchanged.revision()
                                + ": the text is unchanged.");
                yield true;
            }
            case Comparison.NotFound none -> {
                OrgOutput.line(
                        spec,
                        "No earlier version with a valid signature was found, so the whole file is"
                                + " shown.");
                yield false;
            }
            case Comparison.Unreadable unreadable -> {
                OrgOutput.line(
                        spec,
                        "The last signed version"
                                + (unreadable.revision() == null
                                        ? ""
                                        : ", " + unreadable.revision() + ",")
                                + " could not be read, so the whole file is shown: "
                                + unreadable.why());
                yield false;
            }
            case null -> false;
        };
    }
}
