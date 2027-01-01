package org.fuin.porelo.app.organization;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.access.Refusals;
import org.fuin.porelo.vault.RegistryText;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Help.Ansi;
import picocli.CommandLine.Help.Ansi.Style;
import picocli.CommandLine.Model.CommandSpec;

/** How the organization's commands answer: one object, or a refusal by its reason. */
final class OrgOutput {

    private static final Map<String, Integer> EXITS =
            Map.ofEntries(
                    Map.entry(Refused.USAGE, 64),
                    Map.entry(Refused.NO_TOKEN, 64),
                    Map.entry(Refused.NOT_ALLOWED, 65),
                    Map.entry(Refused.MOVED_ON, 65),
                    Map.entry(Refused.LOCKED, 65),
                    Map.entry(Refused.EXISTS, 65),
                    Map.entry(Refused.SEVERAL_FORGE_ADAPTERS, 65),
                    Map.entry(Refused.LAST_OF_ITS_KIND, 65),
                    Map.entry(Refused.RESERVED_NAME, 65),
                    Map.entry(Refused.ON_ANOTHER_HOST, 65),
                    Map.entry(Refused.NO_CARD, 65),
                    Map.entry(Refused.REFUSED_STATE, 65),
                    Map.entry(Refused.BY_HAND, 65),
                    Map.entry(Refused.NOT_FOUND, 66),
                    Map.entry(Refused.NOT_OPENED, 66),
                    Map.entry(Refused.NO_REPOSITORY, 66),
                    Map.entry(Refused.CANNOT_SAY, 69),
                    Map.entry(Refused.UNKNOWN_HOST_KEY, 69),
                    Map.entry(Refused.NO_KEY, 69),
                    Map.entry(Refusals.GIT_MISSING, 69),
                    Map.entry(Refused.VAULT_SHUT, 77),
                    Map.entry(Refused.ADDRESS_NEEDS_SSH, 77),
                    Map.entry(Refused.FORGE_TOKEN_NEEDED, 77),
                    Map.entry(Refused.NO_ORGANIZATION, 78));

    /** A reason this table does not know is nobody's expectation. */
    private static final int FAILED = 70;

    private OrgOutput() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Says a refusal: with {@code --json} one line on standard output, and its words on standard
     * error in any case.
     *
     * @param spec The command.
     * @param json Whether it answers as JSON.
     * @param refused The refusal.
     * @return The exit code.
     */
    static int refuse(final CommandSpec spec, final boolean json, final Refused refused) {
        return refuse(spec, json, refused, Map.of());
    }

    /** Adds display age to a refusal derived from a kept snapshot. */
    static int refuse(
            final CommandSpec spec,
            final boolean json,
            final Refused refused,
            final Map<String, @Nullable Object> extra) {
        if (json && Refused.SEVERAL_FORGE_ADAPTERS.equals(refused.reason())) {
            final Map<String, @Nullable Object> several = new LinkedHashMap<>();
            several.put("reason", refused.reason());
            several.put("words", refused.getMessage());
            several.put("forge_adapters", refused.forgeAdapters());
            answer(spec, several);
        }
        final Map<String, @Nullable Object> more = new LinkedHashMap<>();
        if (Refused.ADDRESS_NEEDS_SSH.equals(refused.reason())) {
            more.put("address", refused.address());
        }
        more.putAll(extra);
        return say(
                spec,
                json && !Refused.SEVERAL_FORGE_ADAPTERS.equals(refused.reason()),
                refused.reason(),
                String.valueOf(refused.getMessage()),
                refused.revision(),
                refused.entry(),
                refused.getCause() instanceof org.fuin.porelo.build.api.LendingRefused lending
                        ? lending.exitCode()
                        : EXITS.getOrDefault(refused.reason(), FAILED),
                more);
    }

    /**
     * Says what nobody expected on standard output, for {@code --json}: the words and the trace go
     * through the handler every command fails through, which keeps the trace in the failure log.
     *
     * @param spec The command.
     * @param json Whether it answers as JSON.
     * @param words What happened.
     */
    static void failed(final CommandSpec spec, final boolean json, final String words) {
        if (json) {
            print(spec, "failed", words, null, null);
        }
    }

    private static int say(
            final CommandSpec spec,
            final boolean json,
            final String reason,
            final String words,
            final @Nullable String revision,
            final @Nullable String entry,
            final int exit,
            final Map<String, @Nullable Object> extra) {
        if (json) {
            print(spec, reason, words, revision, entry, extra);
        }
        // An entry to write keeps its lines, each made printable on its own.
        spec.commandLine()
                .getErr()
                .println(
                        "porelo: "
                                + (Refused.BY_HAND.equals(reason)
                                        ? String.valueOf(safe(words))
                                        : RegistryText.printable(words)));
        spec.commandLine().getErr().flush();
        return exit;
    }

    private static void print(
            final CommandSpec spec,
            final String reason,
            final String words,
            final @Nullable String revision,
            final @Nullable String entry) {
        print(spec, reason, words, revision, entry, Map.of());
    }

    private static void print(
            final CommandSpec spec,
            final String reason,
            final String words,
            final @Nullable String revision,
            final @Nullable String entry,
            final Map<String, @Nullable Object> extra) {
        final Map<String, @Nullable Object> answer = new LinkedHashMap<>();
        answer.put("reason", reason);
        answer.put("words", words);
        answer.put("revision", revision);
        // The YAML a person writes, apart from the words, so a program never cuts it out of them.
        if (entry != null) {
            answer.put("entry", entry);
        }
        answer.putAll(extra);
        answer(spec, answer);
    }

    /** Prints one answer, in which nothing a file held can move a terminal's cursor. */
    static void answer(final CommandSpec spec, final Map<String, @Nullable Object> answer) {
        spec.commandLine().getOut().println(Json.write(safe(answer)));
        spec.commandLine().getOut().flush();
    }

    /** Prints a line for a person, whatever a file put into it. */
    static void line(final CommandSpec spec, final String line) {
        spec.commandLine().getOut().println(RegistryText.printable(line));
        spec.commandLine().getOut().flush();
    }

    /**
     * Prints a line for a person in a color, where standard output is a terminal that shows one.
     * The color goes around a line already made harmless, so nothing a file held can choose it.
     */
    static void line(final CommandSpec spec, final Style color, final String line) {
        final Ansi ansi = spec.commandLine().getColorScheme().ansi();
        final String harmless = RegistryText.printable(line);
        // A variable of the environment can turn picocli's colors on for a pipe too.
        final boolean colored = ansi == Ansi.ON || ansi.enabled() && Offer.atTerminal();
        spec.commandLine()
                .getOut()
                .println(colored ? color.on() + harmless + color.off() : harmless);
        spec.commandLine().getOut().flush();
    }

    /** Keeps a card's lines, which are the card, and makes each line printable. */
    static @Nullable Object safe(final @Nullable Object value) {
        return switch (value) {
            case String text ->
                    Arrays.stream(text.split("\n", -1))
                            .map(RegistryText::printable)
                            .collect(Collectors.joining("\n"));
            case List<?> values -> values.stream().map(OrgOutput::safe).toList();
            case Map<?, ?> values -> {
                final Map<Object, @Nullable Object> shown = new LinkedHashMap<>();
                values.forEach((key, each) -> shown.put(key, safe(each)));
                yield shown;
            }
            case null, default -> value;
        };
    }
}
