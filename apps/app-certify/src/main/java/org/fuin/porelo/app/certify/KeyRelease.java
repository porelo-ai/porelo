package org.fuin.porelo.app.certify;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.vault.SshCertificate;
import org.jspecify.annotations.Nullable;

/**
 * What a task key is released for, carried in its certificate without interpreting the work.
 *
 * @param purpose The stock's opaque purpose, kept exactly as supplied.
 * @param work The person's description of what starts, or empty.
 * @param repositories The repositories it may change, stored in character-code order.
 * @param projectReads Whether it may read the whole project.
 */
public record KeyRelease(
        String purpose, String work, List<String> repositories, boolean projectReads) {

    /** The optional certificate extension carrying the release. */
    public static final String EXTENSION = "release@porelo";

    /** The most ASCII characters in the complete value, before its SSH string framing. */
    public static final int VALUE_MOST = 2048;

    /** The most Unicode code points in a stock's purpose. */
    public static final int PURPOSE_MOST = 200;

    /** The most Unicode code points in the description of what starts. */
    public static final int WORK_MOST = 300;

    private static final java.time.format.DateTimeFormatter END =
            java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
                    .withZone(java.time.ZoneOffset.UTC);

    private static final Pattern NAME = Pattern.compile(Repository.NAME_PATTERN);
    private static final Pattern BASE64URL = Pattern.compile("[A-Za-z0-9_-]*");

    /**
     * Checks the release and keeps an immutable, sorted repository list.
     *
     * @param purpose The purpose.
     * @param work The work description.
     * @param repositories The repositories, none twice.
     * @param projectReads Whether the whole project may be read.
     * @throws IllegalArgumentException If a field or the complete value is outside its bounds.
     */
    public KeyRelease {
        final String refusal = purposeRefusal(purpose);
        if (refusal != null) {
            throw new IllegalArgumentException("release: purpose " + refusal);
        }
        if (work.codePointCount(0, work.length()) > WORK_MOST) {
            throw new IllegalArgumentException(
                    "release: work is longer than " + WORK_MOST + " code points");
        }
        if (work.codePoints().anyMatch(KeyRelease::forbiddenWorkCharacter)) {
            throw new IllegalArgumentException("release: work holds a forbidden character");
        }
        repositories = repositories.stream().sorted().toList();
        if (repositories.isEmpty() && !projectReads) {
            throw new IllegalArgumentException("release: own reads need a repository");
        }
        for (int index = 0; index < repositories.size(); index++) {
            final String name = repositories.get(index);
            if (!NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("release: a repository name is not valid");
            }
            if (index > 0 && name.equals(repositories.get(index - 1))) {
                throw new IllegalArgumentException("release: a repository is named twice");
            }
        }
        checkLength(value(purpose, work, repositories, projectReads).length());
    }

    /**
     * Says why a purpose cannot name a stock, or {@code null} when it can.
     *
     * <p>The purpose is the caller's own and opaque to Porelo, so nothing else of it is judged.
     *
     * @param purpose The purpose, as given.
     * @return The reason, or {@code null}.
     */
    public static @Nullable String purposeRefusal(final String purpose) {
        if (purpose.isEmpty()) {
            return "is empty";
        }
        if (purpose.codePointCount(0, purpose.length()) > PURPOSE_MOST) {
            return "is longer than " + PURPOSE_MOST + " characters";
        }
        if (purpose.codePoints().anyMatch(Character::isISOControl)) {
            return "holds a control character";
        }
        if (purpose.codePoints().anyMatch(cp -> Character.getType(cp) == Character.SURROGATE)) {
            return "holds an unpaired surrogate";
        }
        return null;
    }

    /**
     * Writes the one canonical ASCII spelling for {@code ssh-keygen -O extension:release@porelo=}.
     *
     * @return The extension's value, without its SSH string framing.
     */
    public String value() {
        return value(purpose, work, repositories, projectReads);
    }

    /**
     * Reads the canonical value, checking its whole bound before splitting or decoding.
     *
     * @param value The value without SSH string framing.
     * @return The release.
     * @throws IllegalArgumentException If it cannot be read, naming only the failing rule.
     */
    public static KeyRelease read(final String value) {
        checkLength(value.length());
        if (value.chars().anyMatch(character -> character < 0x20 || character > 0x7e)) {
            throw new IllegalArgumentException("release: value is not printable ASCII");
        }
        final String[] parts = value.split(":", -1);
        if (parts.length != 5) {
            throw new IllegalArgumentException("release: value must have exactly five parts");
        }
        if (!parts[0].equals("v1")) {
            throw new IllegalArgumentException("release: version is not supported");
        }
        final String purpose = decoded(parts[1], "purpose");
        final String work = decoded(parts[2], "work");
        final boolean projectReads =
                switch (parts[3]) {
                    case "own" -> false;
                    case "project" -> true;
                    default ->
                            throw new IllegalArgumentException(
                                    "release: reads must be own or project");
                };
        final KeyRelease release =
                new KeyRelease(
                        purpose,
                        work,
                        parts[4].isEmpty() ? List.of() : List.of(parts[4].split(",", -1)),
                        projectReads);
        // Compare with the input itself: decoding can accept unused, nonzero base64 bits.
        if (!release.value().equals(value)) {
            throw new IllegalArgumentException("release: value is not canonical");
        }
        return release;
    }

    /**
     * Reads the extension's base64 data as exactly one SSH string, with no trailing bytes.
     *
     * @param certificate The certificate whose signature has already been checked by its reader.
     * @return Empty only when the certificate has no release extension.
     * @throws IllegalArgumentException If the extension is present but cannot be read.
     */
    public static Optional<KeyRelease> of(final SshCertificate certificate) {
        final String data = certificate.extensions().get(EXTENSION);
        if (data == null) {
            return Optional.empty();
        }
        // Bound the outer encoding too, before allocating anything from untrusted data.
        if (data.length() > ((VALUE_MOST + 4 + 2) / 3) * 4) {
            checkLength(VALUE_MOST + 1);
        }
        final byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(data);
        } catch (final IllegalArgumentException ex) {
            throw new IllegalArgumentException("release: extension data is not base64");
        }
        final ByteBuffer in = ByteBuffer.wrap(bytes);
        if (in.remaining() < 4) {
            throw new IllegalArgumentException("release: extension data must be one SSH string");
        }
        final int length = in.getInt();
        checkLength(length);
        if (length < 0 || length != in.remaining()) {
            throw new IllegalArgumentException("release: extension data must be one SSH string");
        }
        final byte[] value = new byte[length];
        in.get(value);
        for (final byte character : value) {
            if (character < 0x20 || character > 0x7e) {
                throw new IllegalArgumentException("release: value is not printable ASCII");
            }
        }
        return Optional.of(read(new String(value, StandardCharsets.US_ASCII)));
    }

    private static void checkLength(final int length) {
        if (length > VALUE_MOST) {
            throw new IllegalArgumentException(
                    "release: value is longer than " + VALUE_MOST + " ASCII characters");
        }
    }

    private static boolean forbiddenWorkCharacter(final int codePoint) {
        return switch (Character.getType(codePoint)) {
            case Character.CONTROL,
                    Character.FORMAT,
                    Character.SURROGATE,
                    Character.PRIVATE_USE,
                    Character.UNASSIGNED,
                    Character.LINE_SEPARATOR,
                    Character.PARAGRAPH_SEPARATOR ->
                    true;
            default -> false;
        };
    }

    private static String value(
            final String purpose,
            final String work,
            final List<String> repositories,
            final boolean projectReads) {
        return "v1:"
                + encoded(purpose)
                + ":"
                + encoded(work)
                + ":"
                + (projectReads ? "project" : "own")
                + ":"
                + String.join(",", repositories);
    }

    private static String encoded(final String text) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String decoded(final String text, final String field) {
        if (!BASE64URL.matcher(text).matches()) {
            throw new IllegalArgumentException(
                    "release: " + field + " is not base64url without padding");
        }
        final byte[] bytes;
        try {
            bytes = Base64.getUrlDecoder().decode(text);
        } catch (final IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "release: " + field + " is not base64url without padding");
        }
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (final CharacterCodingException ex) {
            throw new IllegalArgumentException("release: " + field + " is not UTF-8");
        }
    }

    /**
     * The sentence a person reads before the keys of a stock are signed: what these keys may start,
     * claiming no total for the work, since keys left from an earlier release may start tasks in
     * the same repositories.
     *
     * @param count How many keys are signed now, or at most.
     * @param until The end of their certificates.
     * @return The sentence.
     */
    public String signingSentence(final int count, final java.time.Instant until) {
        final StringBuilder said =
                new StringBuilder("The keys signed now may start at most ")
                        .append(count)
                        .append(count == 1 ? " task" : " tasks")
                        .append(" for \"")
                        .append(Printable.text(purpose))
                        .append("\" until ")
                        .append(END.format(until))
                        .append(" UTC");
        if (!repositories.isEmpty()) {
            said.append(", in ").append(String.join(", ", repositories));
        }
        if (projectReads) {
            said.append(" and may read the whole project");
        }
        return said.append('.').toString();
    }
}
