package org.fuin.porelo.app.task;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fuin.porelo.agent.api.UserInformation;
import org.fuin.porelo.app.model.StartStep;

/**
 * The last lines of the log of a helper, or of what a start ran in the task, said by a start that
 * fails because of it.
 *
 * <p>Such a start may remove the task's state directory and the log in it, so the message holds the
 * lines and not the file's name. The last line stands in the message's first, which is all an
 * interface shows; those before it follow. What it says reaches a terminal and an interface and is
 * copied freely: only the end of the file is read, a link is never followed, control characters and
 * escape sequences are gone, and secrets are masked by {@link CommandMask} before a line is cut, so
 * no part of one is left at the cut.
 */
final class HelperLogEnd {

    /** The most lines that are said. */
    static final int LINES = 20;

    /** The most bytes that are read, which is also the most {@link CommandMask} searches. */
    static final int BYTES = CommandMask.MOST_SEARCHED;

    /** The most characters of one line. */
    static final int LONGEST = 500;

    /** What follows a line that was cut. */
    static final String CUT = " ...";

    /** What is said where the log is missing, not readable, or holds nothing to say. */
    static final String NOTHING = "; its log holds no line to show";

    /** What is said where the vault's values cannot be looked for. */
    static final String SHUT =
            "; its log is not shown while the vault is shut: open it with 'porelo vault unlock' and"
                    + " start again";

    /**
     * The shortest value that is masked before the shapes are looked for: a shorter one, such as a
     * bracket on a line of its own, could take apart what a shape is known by.
     */
    static final int SHORTEST = 8;

    private static final Pattern ENCODED = Pattern.compile("%[0-9A-F]{2}");

    private HelperLogEnd() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns where a log ends now: what a helper started next writes begins there.
     *
     * @param log The log, which need not exist.
     * @return Its size, or zero without one.
     */
    static long now(final Path log) {
        try {
            return Files.isRegularFile(log, LinkOption.NOFOLLOW_LINKS) ? Files.size(log) : 0;
        } catch (final IOException ex) {
            return 0;
        }
    }

    /**
     * Returns a message with the last lines of the helper's log after it, for a log begun anew for
     * this helper.
     *
     * @param what What failed.
     * @param log The helper's log.
     * @param secrets The values that must not be said, beside what is masked by its shape.
     * @return The message, of one line or more.
     */
    static String after(final String what, final Path log, final Collection<String> secrets) {
        return after(what, log, 0, secrets);
    }

    /**
     * As {@link #after(String, Path, long, Collection)}, for the log of what is given or reads a
     * credential: while a vault is there and its values cannot be read, no line is said, since one
     * may hold a value nobody can look for.
     *
     * @param what What failed.
     * @param log The log.
     * @param from Where its own lines begin, as {@link #now} said before its start.
     * @param vault The vault's values, or empty when it is shut or cannot be read.
     * @param own What else it was given that must not be said.
     * @return The message, of one line or more.
     */
    static String afterCredentials(
            final String what,
            final Path log,
            final long from,
            final Optional<List<String>> vault,
            final List<String> own) {
        return vault.map(
                        values ->
                                after(
                                        what,
                                        log,
                                        from,
                                        Stream.concat(values.stream(), own.stream()).toList()))
                .orElse(what + SHUT);
    }

    /**
     * Returns a message with the last lines a helper wrote to its log after it.
     *
     * @param what What failed.
     * @param log The helper's log.
     * @param from Where this helper's own lines begin, as {@link #now} said before its start.
     * @param secrets The values that must not be said, beside what is masked by its shape.
     * @return The message, of one line or more.
     */
    static String after(
            final String what, final Path log, final long from, final Collection<String> secrets) {
        final List<String> lines = lines(read(log, from), secrets);
        if (lines.isEmpty()) {
            return what + NOTHING;
        }
        final String last = what + "; the last line of its log: " + lines.getLast();
        return lines.size() == 1
                ? last
                : last
                        + "\n  before it:"
                        + lines.subList(0, lines.size() - 1).stream()
                                .map(line -> "\n    " + line)
                                .collect(Collectors.joining());
    }

    /**
     * Returns a text of one line or more as another process may read it: without the secrets given,
     * what is masked by its shape and the user of an address.
     *
     * @param text The text.
     * @param secrets The values that must not be said, beside what is masked by its shape.
     * @return The text, its blank lines left out.
     */
    static String withheld(final String text, final Collection<String> secrets) {
        return String.join("\n", masked(text, secrets));
    }

    private static List<String> lines(final String text, final Collection<String> secrets) {
        final List<String> all = masked(text, secrets);
        return all.subList(Math.max(0, all.size() - LINES), all.size());
    }

    private static List<String> masked(final String text, final Collection<String> secrets) {
        // Cleaned first: an escape sequence inside a secret would hide it from the mask. Masked as
        // one text, since a key block spans lines.
        final Map<Boolean, List<String>> forms =
                secrets.stream()
                        .flatMap(HelperLogEnd::forms)
                        .collect(Collectors.partitioningBy(form -> form.length() >= SHORTEST));
        final CommandMask brief = new CommandMask(forms.getOrDefault(false, List.of()));
        return new CommandMask(forms.getOrDefault(true, List.of()))
                .mask(CommandMask.withoutCutKey(cleaned(text)))
                .lines()
                .filter(line -> !line.isBlank())
                .map(line -> shortened(brief.mask(withoutUsers(line.stripTrailing()))))
                .toList();
    }

    /** Returns a text as it is said, which a secret has to be compared as too. */
    private static String cleaned(final String text) {
        return StartStep.cleanLines(text.replace('\t', ' '));
    }

    /** Returns every form a secret may stand in on a line: each of its lines, and it encoded. */
    private static Stream<String> forms(final String secret) {
        return Arrays.stream(secret.split("\\R", -1))
                .map(String::strip)
                .filter(line -> !CommandMask.isKeyMark(cleaned(line)))
                .flatMap(
                        line ->
                                Stream.concat(
                                        Stream.of(cleaned(line).strip()),
                                        Stream.of(line, cleaned(line).strip())
                                                .flatMap(HelperLogEnd::encoded)));
    }

    /** Returns a text as a form and as an address encodes it, with either case of its digits. */
    private static Stream<String> encoded(final String text) {
        final String form = URLEncoder.encode(text, StandardCharsets.UTF_8);
        final String address = form.replace("+", "%20").replace("*", "%2A").replace("%7E", "~");
        return Stream.of(form, address)
                .flatMap(
                        each ->
                                Stream.of(
                                        each,
                                        ENCODED.matcher(each)
                                                .replaceAll(
                                                        digits ->
                                                                digits.group()
                                                                        .toLowerCase(
                                                                                Locale.ROOT))));
    }

    /**
     * Masks an address that still holds user information once it was masked: a password with an
     * {@code @} of its own is masked up to that one only.
     */
    private static String withoutUsers(final String line) {
        return Arrays.stream(line.split(" ", -1))
                .map(
                        word ->
                                UserInformation.in(word.replace(CommandMask.MASK + "@", ""))
                                        ? CommandMask.MASK
                                        : word)
                .collect(Collectors.joining(" "));
    }

    private static String shortened(final String line) {
        if (line.length() <= LONGEST) {
            return line;
        }
        final int end = Character.isHighSurrogate(line.charAt(LONGEST - 1)) ? LONGEST - 1 : LONGEST;
        return line.substring(0, end) + CUT;
    }

    /** Reads the end of the file, without the line its beginning was cut from. */
    private static String read(final Path log, final long from) {
        // Asked first: a pipe in its place would hold the start at the opening.
        if (!Files.isRegularFile(log, LinkOption.NOFOLLOW_LINKS)) {
            return "";
        }
        try (SeekableByteChannel channel =
                Files.newByteChannel(
                        log, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
            final long start = Math.max(from, channel.size() - BYTES);
            final ByteBuffer end = ByteBuffer.allocate(BYTES);
            channel.position(start);
            while (end.hasRemaining() && channel.read(end) >= 0) {
                // Until the buffer is full or the file ends.
            }
            final String text = new String(end.array(), 0, end.position(), StandardCharsets.UTF_8);
            // A line cut at its beginning may begin within a secret, which no mask would know.
            if (start == from) {
                return text;
            }
            final int first = text.indexOf('\n');
            return first < 0 ? "" : text.substring(first + 1);
        } catch (final IOException ex) {
            return "";
        }
    }
}
