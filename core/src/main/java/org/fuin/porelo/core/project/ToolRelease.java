package org.fuin.porelo.core.project;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.jspecify.annotations.Nullable;

/**
 * What of one service may be called: what a project's file releases of it, and what a task's start
 * granted. It is judged at each call and never against a list of what the service offers, so a
 * pattern covers an operation the service adds later.
 *
 * @param tools The tools.
 * @param access The class of tools allowed whatever their name, or {@code null} for none; only a
 *     service that says each operation's class is judged by it.
 * @param resources The resources, by their address.
 * @param prompts The prompts.
 * @param sampling Whether the service may ask the task's model.
 */
public record ToolRelease(
        Entries tools,
        @Nullable Access access,
        Entries resources,
        Entries prompts,
        boolean sampling) {

    /** The longest name judged; a longer one is granted by nothing. */
    public static final int LONGEST_NAME = 2048;

    /**
     * The most characters one match may look at. A task chooses the name and a pattern with nested
     * repeats takes exponential time, so the length alone is no bound.
     */
    static final int MOST_STEPS = 1_000_000;

    /** A release of nothing. */
    public static final ToolRelease NOTHING =
            new ToolRelease(Entries.NONE, null, Entries.NONE, Entries.NONE, false);

    private static final Set<String> MEMBERS =
            Set.of("tools", "patterns", "access", "resources", "prompts", "sampling");

    /** Requires every part but the access. */
    public ToolRelease {
        Objects.requireNonNull(tools, "tools");
        Objects.requireNonNull(resources, "resources");
        Objects.requireNonNull(prompts, "prompts");
    }

    /** What is called. */
    public enum Kind {
        /** A tool, or an operation of a service of Porelo's. */
        TOOL,
        /** A resource. */
        RESOURCE,
        /** A prompt. */
        PROMPT,
        /** A request of the service to the task's model; it has no name. */
        SAMPLING;

        /**
         * Returns the word a contract and a refusal use.
         *
         * @return The word.
         */
        public String word() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** The class of an operation, as its service gives it. */
    public enum Access {
        /** It changes nothing. */
        READ,
        /** It changes something. */
        WRITE;

        /**
         * Returns the word a project file and a contract use.
         *
         * @return The word.
         */
        public String word() {
            return name().toLowerCase(Locale.ROOT);
        }

        /**
         * Reads a word.
         *
         * @param word The word.
         * @return The class, or empty for any other word.
         */
        public static Optional<Access> named(final String word) {
            for (final Access each : values()) {
                if (each.word().equals(word)) {
                    return Optional.of(each);
                }
            }
            return Optional.empty();
        }

        private boolean covers(final Access asked) {
            return this == WRITE || asked == READ;
        }
    }

    /**
     * The names and patterns of one kind.
     *
     * @param names The exact names.
     * @param patterns Regular expressions, each matched against the whole name.
     */
    public record Entries(List<String> names, List<String> patterns) {

        /**
         * A path's segment of one or two dots, which a server resolves to another place than the
         * one a pattern saw.
         */
        private static final Pattern DOTS =
                Pattern.compile("(?:^|[/\\\\?#;:=&])\\.{1,2}(?:[/\\\\?#;:=&]|\\z)");

        private static final Pattern ENCODED = Pattern.compile("%([0-9a-fA-F]{2})");

        /** No entry. */
        public static final Entries NONE = new Entries(List.of(), List.of());

        /**
         * Copies the lists.
         *
         * @throws IllegalArgumentException When a pattern is no regular expression, naming it.
         */
        public Entries {
            names = List.copyOf(names);
            patterns = List.copyOf(patterns);
            for (final String pattern : patterns) {
                try {
                    Pattern.compile(pattern);
                } catch (PatternSyntaxException ex) {
                    throw new IllegalArgumentException(
                            "'" + pattern + "' is no regular expression: " + ex.getDescription(),
                            ex);
                }
            }
        }

        /**
         * Tells whether a name is covered.
         *
         * @param name The name.
         * @return Whether it is listed or a pattern matches it whole. No pattern covers a name with
         *     a segment of dots, plain or encoded up to twice: only listing it does.
         */
        public boolean covers(final String name) {
            return name.length() <= LONGEST_NAME
                    && (names.contains(name)
                            || !climbs(name)
                                    && patterns.stream()
                                            .anyMatch(pattern -> matches(pattern, name)));
        }

        private static boolean climbs(final String name) {
            String text = name;
            for (int decoded = 0; decoded <= 2; decoded++) {
                // Readers of an address pass over these characters.
                text = text.replaceAll("[\\t\\r\\n]", "");
                if (DOTS.matcher(text).find()) {
                    return true;
                }
                text =
                        ENCODED.matcher(text)
                                .replaceAll(
                                        each ->
                                                java.util.regex.Matcher.quoteReplacement(
                                                        String.valueOf(
                                                                (char)
                                                                        Integer.parseInt(
                                                                                each.group(1),
                                                                                16))));
            }
            return false;
        }

        /** Returns the first entry of another one that these do not cover. */
        private Optional<String> beyond(
                final Entries asked, final String name, final String pattern) {
            return asked.names.stream()
                    .filter(each -> !covers(each))
                    .findFirst()
                    .map(each -> name + " " + each)
                    .or(
                            () ->
                                    // Whether one expression lies within another is not decided.
                                    asked.patterns.stream()
                                            .filter(each -> !patterns.contains(each))
                                            .findFirst()
                                            .map(each -> pattern + " " + each));
        }

        /** Returns these without the entries another one does not cover. */
        private Entries within(final Entries released) {
            return new Entries(
                    names.stream().filter(released::covers).toList(),
                    patterns.stream().filter(released.patterns::contains).toList());
        }

        private void write(
                final Map<String, Object> document, final String name, final String pattern) {
            if (!names.isEmpty()) {
                document.put(name, names);
            }
            if (!patterns.isEmpty()) {
                document.put(pattern, patterns);
            }
        }

        private static Entries of(final @Nullable Object kept) {
            if (kept == null) {
                return NONE;
            }
            if (!(kept instanceof Map<?, ?> document)
                    || !Set.of("names", "patterns").containsAll(document.keySet())) {
                throw new IllegalArgumentException("no names and patterns in a task's grant");
            }
            return new Entries(texts(document.get("names")), texts(document.get("patterns")));
        }

        private static List<String> texts(final @Nullable Object kept) {
            if (kept == null) {
                return List.of();
            }
            if (!(kept instanceof List<?> list)) {
                throw new IllegalArgumentException("no list in a task's grant");
            }
            final List<String> texts = new ArrayList<>();
            for (final Object each : list) {
                if (!(each instanceof String text)) {
                    throw new IllegalArgumentException("no text in a task's grant");
                }
                texts.add(text);
            }
            return texts;
        }
    }

    /**
     * Tells whether a call is allowed.
     *
     * @param kind What is called.
     * @param name Its name, which a request for sampling has not.
     * @param given The class the service gives a tool, or {@code null} where it gives none; then no
     *     access allows it.
     * @return Whether this release covers it.
     */
    public boolean allows(
            final Kind kind, final @Nullable String name, final @Nullable Access given) {
        if (kind == Kind.SAMPLING) {
            return sampling;
        }
        if (name == null || name.length() > LONGEST_NAME) {
            return false;
        }
        return switch (kind) {
            case TOOL ->
                    tools.covers(name) || access != null && given != null && access.covers(given);
            case RESOURCE -> resources.covers(name);
            case PROMPT -> prompts.covers(name);
            case SAMPLING -> sampling;
        };
    }

    /**
     * Tells whether a task may call something now: its start was granted it and the project's file
     * still releases it. So a file that releases less takes effect at the next call, and one that
     * releases more gives a running task nothing.
     *
     * @param granted What the start recorded, or {@code null} for nothing.
     * @param released What the file releases as it reads now, or {@code null} for nothing.
     * @param kind What is called.
     * @param name Its name, which a request for sampling has not.
     * @param given The class the service gives a tool, or {@code null} where it gives none.
     * @return Whether both cover it.
     */
    public static boolean allowed(
            final @Nullable ToolRelease granted,
            final @Nullable ToolRelease released,
            final Kind kind,
            final @Nullable String name,
            final @Nullable Access given) {
        return granted != null
                && released != null
                && granted.allows(kind, name, given)
                && released.allows(kind, name, given);
    }

    /**
     * Returns what another release has beyond this one, so a start or a child is held to it. A name
     * is never held against an access: the class of a name is not known here, so a grant by name
     * needs the name or a pattern in the release.
     *
     * @param asked The other release.
     * @return The first entry this one does not contain, as a refusal names it: its place, a blank
     *     and its value, such as {@code tools getPage}; empty when this one contains it whole.
     */
    public Optional<String> beyond(final ToolRelease asked) {
        return tools.beyond(asked.tools, "tools", "patterns")
                .or(
                        () ->
                                asked.access != null
                                                && (access == null || !access.covers(asked.access))
                                        ? Optional.of("access " + asked.access.word())
                                        : Optional.empty())
                .or(
                        () ->
                                resources.beyond(
                                        asked.resources, "resources.names", "resources.patterns"))
                .or(() -> prompts.beyond(asked.prompts, "prompts.names", "prompts.patterns"))
                .or(
                        () ->
                                asked.sampling && !sampling
                                        ? Optional.of("sampling true")
                                        : Optional.empty());
    }

    /**
     * Returns what of this another one still releases, such as a task's grant after its project
     * file released less.
     *
     * @param released The other one.
     * @return This without every entry that {@link #beyond} would name.
     */
    public ToolRelease within(final ToolRelease released) {
        final Access both = released.access == Access.WRITE ? access : released.access;
        return new ToolRelease(
                tools.within(released.tools),
                access == null ? null : both,
                resources.within(released.resources),
                prompts.within(released.prompts),
                sampling && released.sampling);
    }

    /**
     * Returns the release as the contract and a task's record write it, a member that grants
     * nothing left out.
     *
     * @return The document, without the service's name.
     */
    public Map<String, Object> document() {
        final Map<String, Object> document = new LinkedHashMap<>();
        tools.write(document, "tools", "patterns");
        if (access != null) {
            document.put("access", access.word());
        }
        final Map<String, Object> named = new LinkedHashMap<>();
        resources.write(named, "names", "patterns");
        if (!named.isEmpty()) {
            document.put("resources", named);
        }
        final Map<String, Object> asked = new LinkedHashMap<>();
        prompts.write(asked, "names", "patterns");
        if (!asked.isEmpty()) {
            document.put("prompts", asked);
        }
        if (sampling) {
            document.put("sampling", Boolean.TRUE);
        }
        return document;
    }

    /**
     * Reads a release as {@link #document} writes it.
     *
     * @param document The members, without the service's name.
     * @return The release.
     * @throws IllegalArgumentException When it is none; never read as any default.
     */
    public static ToolRelease of(final Map<?, ?> document) {
        final Object asked = document.get("sampling");
        if (!MEMBERS.containsAll(document.keySet())
                || asked != null && !(asked instanceof Boolean)) {
            throw new IllegalArgumentException("no grant in a task's parts");
        }
        final Access access =
                document.containsKey("access")
                        ? Access.named(String.valueOf(document.get("access")))
                                .orElseThrow(
                                        () ->
                                                new IllegalArgumentException(
                                                        "no access in a task's grant"))
                        : null;
        return new ToolRelease(
                new Entries(
                        Entries.texts(document.get("tools")),
                        Entries.texts(document.get("patterns"))),
                access,
                Entries.of(document.get("resources")),
                Entries.of(document.get("prompts")),
                Boolean.TRUE.equals(asked));
    }

    private static boolean matches(final String pattern, final String name) {
        try {
            return Pattern.compile(pattern).matcher(new Counted(name, new int[1])).matches();
        } catch (TooManySteps | StackOverflowError ex) {
            // Not found to match, so not granted.
            return false;
        }
    }

    /** A name that ends a match which looks at it too often. */
    private record Counted(CharSequence text, int[] steps) implements CharSequence {

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public char charAt(final int index) {
            if (++steps[0] > MOST_STEPS) {
                throw new TooManySteps();
            }
            return text.charAt(index);
        }

        @Override
        public CharSequence subSequence(final int start, final int end) {
            return new Counted(text.subSequence(start, end), steps);
        }

        @Override
        public String toString() {
            return text.toString();
        }
    }

    private static final class TooManySteps extends RuntimeException {

        private static final long serialVersionUID = 1L;

        TooManySteps() {
            super("the match took too many steps", null, false, false);
        }
    }
}
