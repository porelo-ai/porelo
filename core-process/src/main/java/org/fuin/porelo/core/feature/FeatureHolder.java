package org.fuin.porelo.core.feature;

import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One process that holds a feature's lock, as {@code /proc/locks} shows it, with its live record if
 * it wrote one.
 *
 * @param pid The process the kernel names for the lock.
 * @param user Its account's login, or null when the process has ended.
 * @param start Its start time in clock ticks, or null when it has ended.
 * @param comm Its program name from {@code /proc/<pid>/comm}, or null when it has ended.
 * @param record Its live record, or null when it gave no reason.
 */
public record FeatureHolder(
        long pid,
        @Nullable String user,
        @Nullable Long start,
        @Nullable String comm,
        @Nullable FeatureRecord record) {

    /** Whether it said why it holds. */
    public boolean gaveReason() {
        return record != null;
    }

    /** One line for a person: who holds, as whom, since when and why. */
    public String line() {
        final FeatureRecord known = record;
        if (known != null)
            return known.holder()
                    + " ("
                    + known.user()
                    + ", pid "
                    + pid
                    + ", since "
                    + DateTimeFormatter.ISO_INSTANT.format(known.since())
                    + "): "
                    + known.why();
        if (comm == null) return "pid " + pid + ", which has ended, still holds it: gave no reason";
        return comm + " (" + user + ", pid " + pid + "): gave no reason";
    }

    /**
     * The holder as {@code porelo feature holders --json} and the daemon answer it: a live record's
     * fields, or {@code holder}, {@code since} and {@code why} null and {@code comm} set.
     */
    public Map<String, @Nullable Object> json() {
        final Map<String, @Nullable Object> json = new LinkedHashMap<>();
        final FeatureRecord known = record;
        json.put("holder", known == null ? null : known.holder());
        json.put("user", known == null ? user : known.user());
        json.put("pid", pid);
        json.put("start", known == null ? start : (Long) known.start());
        json.put(
                "since",
                known == null ? null : DateTimeFormatter.ISO_INSTANT.format(known.since()));
        json.put("why", known == null ? null : known.why());
        if (known == null) json.put("comm", comm);
        return json;
    }
}
