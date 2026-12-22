package org.fuin.porelo.core.feature;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * One holder's record beside a feature's lock, as {@code doc/feature-locks.md} defines it: it
 * explains a lock and holds nothing itself.
 *
 * @param feature The feature's name.
 * @param holder The holding program's name.
 * @param user The holding account's login.
 * @param pid The holding process.
 * @param start That process's start time in clock ticks.
 * @param since When the lock was taken, to the second.
 * @param why What needs the feature, said to a person, visible to every account.
 */
public record FeatureRecord(
        String feature,
        String holder,
        String user,
        long pid,
        long start,
        Instant since,
        String why) {

    /**
     * The record's version; a changed meaning raises it, and a reader refuses one it does not know.
     */
    public static final int VERSION = 1;

    /** The largest record, in bytes. */
    public static final int MAX_BYTES = 4096;

    /** The longest {@code why}, in characters. */
    public static final int MAX_WHY = 200;

    /** A holding program's name. */
    public static final Pattern HOLDER = Pattern.compile("[a-z][a-z0-9-]{0,63}");

    private static final Pattern SINCE =
            Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z");

    /** Checks every field as the record's schema does. */
    public FeatureRecord {
        Features.requireName(feature);
        if (!HOLDER.matcher(holder).matches())
            throw new IllegalArgumentException("A holder's name must match " + HOLDER.pattern());
        if (user.isEmpty() || user.indexOf('/') >= 0 || user.indexOf('\0') >= 0)
            throw new IllegalArgumentException("A record names its account's login");
        if (pid < 1) throw new IllegalArgumentException("A record names its process");
        if (start < 0) throw new IllegalArgumentException("A process's start time is not negative");
        since = since.truncatedTo(ChronoUnit.SECONDS);
        requireWhy(why);
    }

    /**
     * Checks a reason as a record takes it.
     *
     * @param why The reason.
     * @return The reason.
     * @throws IllegalArgumentException When it is empty, longer than {@link #MAX_WHY} characters or
     *     holds a line break or another control character.
     */
    public static String requireWhy(String why) {
        if (why.isBlank())
            throw new IllegalArgumentException("A reason says what needs the feature");
        if (why.codePointCount(0, why.length()) > MAX_WHY)
            throw new IllegalArgumentException(
                    "A reason is at most " + MAX_WHY + " characters long");
        if (why.codePoints().anyMatch(c -> c < 0x20 || c == 0x7f))
            throw new IllegalArgumentException(
                    "A reason holds no line break or other control character");
        return why;
    }

    /** The record's file name in the feature's directory. */
    public String fileName() {
        return fileName(user, pid, start);
    }

    static String fileName(String user, long pid, long start) {
        return user + "-" + pid + "-" + start + ".json";
    }

    /** The record as its JSON object, in the order the contract lists the fields. */
    public Map<String, Object> json() {
        final Map<String, Object> json = new LinkedHashMap<>();
        json.put("version", (long) VERSION);
        json.put("feature", feature);
        json.put("holder", holder);
        json.put("user", user);
        json.put("pid", pid);
        json.put("start", start);
        json.put("since", DateTimeFormatter.ISO_INSTANT.format(since));
        json.put("why", why);
        return json;
    }

    /** The record's file content. */
    public String text() {
        return Json.write(json()) + "\n";
    }

    /**
     * Reads a record, refusing an unknown version or key by its name.
     *
     * @param text The file's content.
     * @return The record.
     * @throws IllegalArgumentException When it is not a record of this version.
     */
    public static FeatureRecord parse(String text) {
        final @Nullable Object document;
        try {
            document = Json.parseExact(text);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("A record is not JSON", ex);
        }
        if (!(document instanceof Map<?, ?> map))
            throw new IllegalArgumentException("A record is one JSON object");
        // A field added later without raising the version is read past, as the contract says.
        if (!(map.get("version") instanceof Long version) || version != VERSION)
            throw new IllegalArgumentException(
                    "A record of version " + map.get("version") + " is not read here");
        final String since = text(map, "since");
        if (!SINCE.matcher(since).matches())
            throw new IllegalArgumentException("A record's since is UTC to the second");
        return new FeatureRecord(
                text(map, "feature"),
                text(map, "holder"),
                text(map, "user"),
                number(map, "pid"),
                number(map, "start"),
                instant(since),
                text(map, "why"));
    }

    private static Instant instant(String since) {
        try {
            return Instant.parse(since);
        } catch (java.time.format.DateTimeParseException ex) {
            throw new IllegalArgumentException("A record's since is no time: " + since, ex);
        }
    }

    private static String text(Map<?, ?> map, String key) {
        if (map.get(key) instanceof String value) return value;
        throw new IllegalArgumentException("A record's " + key + " is a string");
    }

    private static long number(Map<?, ?> map, String key) {
        if (map.get(key) instanceof Long value) return value;
        throw new IllegalArgumentException("A record's " + key + " is a whole number");
    }

    /** The fields every record holds, in their order. */
    static List<String> keys() {
        return List.of("version", "feature", "holder", "user", "pid", "start", "since", "why");
    }
}
