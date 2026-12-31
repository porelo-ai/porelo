package org.fuin.porelo.core.hardening;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.fuin.porelo.core.hardening.AccessList.Entry;
import org.fuin.porelo.core.hardening.AccessList.Tag;
import org.jspecify.annotations.Nullable;

/**
 * What Porelo changed in one access list of a person's directory, so exactly that is undone.
 *
 * <p>It is written before the change, so it is compared with what the list holds when it is undone:
 * a change that was never made, or that somebody changed since, is left as it is.
 *
 * @param made Whether the directory had no such list and Porelo made it.
 * @param entries Each account Porelo gave all rights, with the rights it had there before, {@link
 *     #NONE} for an account without an entry.
 * @param mask The rights of the mask before Porelo raised it, {@link #NONE} where there was no
 *     mask, or {@code null} when Porelo changed nothing of it.
 * @param lowered The entries set to what the mask had left them, since the raised one would have
 *     given them more.
 */
public record AccessChange(
        boolean made, Map<Long, Integer> entries, @Nullable Integer mask, List<Lowered> lowered) {

    /** Where there was no entry. */
    public static final int NONE = -1;

    /** Nothing changed. */
    public static final AccessChange NOTHING = new AccessChange(false, Map.of(), null, List.of());

    /**
     * An entry set lower.
     *
     * @param tag Whom it is for.
     * @param id The number it names.
     * @param before Its rights before.
     * @param after Its rights since.
     */
    public record Lowered(Tag tag, long id, int before, int after) {}

    /** Keeps the accounts in the order of their numbers. */
    public AccessChange {
        entries = java.util.Collections.unmodifiableMap(new TreeMap<>(entries));
        lowered = List.copyOf(lowered);
    }

    /**
     * A list with what was changed to get it.
     *
     * @param list The list, or {@code null} for none.
     * @param change What Porelo changed in it, all told.
     */
    public record Changed(@Nullable AccessList list, AccessChange change) {}

    /**
     * Gives accounts all rights in a list, and nobody else any.
     *
     * @param now The list as it is, or {@code null} where an inherited one is to be made.
     * @param accounts The accounts' numbers on this host.
     * @return The list it becomes and what was changed, this change included.
     */
    public Changed granting(final @Nullable AccessList now, final List<Long> accounts) {
        final boolean making = now == null;
        // What is made in the directory is then the person's and the task's alone: the mode a
        // program asks for no longer passes the person's umask, which a list switches off.
        AccessList next =
                now != null
                        ? now
                        : new AccessList(
                                List.of(
                                        new Entry(Tag.OWNER, 0, AccessList.ALL),
                                        new Entry(Tag.OWNING_GROUP, 0, 0),
                                        new Entry(Tag.OTHERS, 0, 0)));
        final Map<Long, Integer> before = new LinkedHashMap<>(entries);
        final AccessList start = next;
        for (final long account : accounts) {
            final Entry held = next.entry(Tag.USER, account);
            if (held == null || next.effective(held) != AccessList.ALL) {
                before.putIfAbsent(account, held == null ? NONE : held.rights());
                next = next.with(new Entry(Tag.USER, account, AccessList.ALL));
            }
        }
        final Entry bound = start.entry(Tag.MASK, 0);
        if (bound != null && bound.rights() == AccessList.ALL) {
            return new Changed(next, new AccessChange(made || making, before, mask, lowered));
        }
        final List<Lowered> less = new ArrayList<>(lowered);
        for (final Entry entry : start.bounded()) {
            final int left = start.effective(entry);
            if (left == entry.rights()
                    || entry.tag() == Tag.USER
                            && (before.containsKey(entry.id()) || accounts.contains(entry.id()))) {
                continue;
            }
            next = next.with(new Entry(entry.tag(), entry.id(), left));
            final Lowered known = loweredOf(less, entry);
            less.remove(known);
            less.add(
                    new Lowered(
                            entry.tag(),
                            entry.id(),
                            known == null || known.after() != entry.rights()
                                    ? entry.rights()
                                    : known.before(),
                            left));
        }
        next = next.with(new Entry(Tag.MASK, 0, AccessList.ALL));
        return new Changed(
                next,
                new AccessChange(
                        made || making,
                        before,
                        mask != null
                                ? mask
                                : Integer.valueOf(bound == null ? NONE : bound.rights()),
                        less));
    }

    private static @Nullable Lowered loweredOf(final List<Lowered> all, final Entry entry) {
        return all.stream()
                .filter(each -> each.tag() == entry.tag() && each.id() == entry.id())
                .findFirst()
                .orElse(null);
    }

    /**
     * Takes one account's rights back, while another task still uses the directory.
     *
     * @param now The list as it is.
     * @param account The account's number.
     * @return The list it becomes and what is still changed.
     */
    public Changed takingBack(final @Nullable AccessList now, final long account) {
        final Integer before = entries.get(account);
        if (before == null) {
            return new Changed(now, this);
        }
        final Map<Long, Integer> left = new LinkedHashMap<>(entries);
        left.remove(account);
        return new Changed(
                now == null ? null : without(now, account, before),
                new AccessChange(made, left, mask, lowered));
    }

    private static AccessList without(final AccessList now, final long account, final int before) {
        final Entry held = now.entry(Tag.USER, account);
        if (held == null) {
            return now;
        }
        if (before == NONE) {
            return now.without(Tag.USER, account);
        }
        // Somebody set it since: that stays.
        return held.rights() == AccessList.ALL
                ? now.with(new Entry(Tag.USER, account, before))
                : now;
    }

    /**
     * Takes everything back that Porelo changed and that is still as it left it. The mask goes back
     * only where nobody's rights change with it.
     *
     * @param now The list as it is.
     * @return The list it becomes, {@code null} for none.
     */
    public @Nullable AccessList undone(final @Nullable AccessList now) {
        if (now == null) {
            return null;
        }
        AccessList next = now;
        for (final Map.Entry<Long, Integer> entry : entries.entrySet()) {
            next = without(next, entry.getKey(), entry.getValue());
        }
        final AccessList bounded = withFormerMask(next);
        if (bounded != null) {
            next = bounded;
        }
        return made && !next.namesAnybody() && asMade(next) ? null : next;
    }

    /** Whether only the rights Porelo made a new inherited list with are left in it. */
    private static boolean asMade(final AccessList list) {
        return list.entries().stream()
                .allMatch(
                        entry ->
                                switch (entry.tag()) {
                                    case OWNER, MASK -> entry.rights() == AccessList.ALL;
                                    case OWNING_GROUP, OTHERS -> entry.rights() == 0;
                                    case USER, GROUP -> false;
                                });
    }

    private @Nullable AccessList withFormerMask(final AccessList now) {
        final Entry held = now.entry(Tag.MASK, 0);
        if (mask == null || held == null || held.rights() != AccessList.ALL) {
            return null;
        }
        AccessList next = now;
        for (final Lowered each : lowered) {
            final Entry entry = now.entry(each.tag(), each.id());
            if (entry != null && entry.rights() == each.after()) {
                next = next.with(new Entry(each.tag(), each.id(), each.before()));
            }
        }
        if (mask == NONE) {
            if (now.namesAnybody()) {
                return null;
            }
            next = next.without(Tag.MASK, 0);
        } else {
            next = next.with(new Entry(Tag.MASK, 0, mask));
        }
        for (final Entry entry : now.bounded()) {
            final Entry then = next.entry(entry.tag(), entry.id());
            if (then == null || next.effective(then) != now.effective(entry)) {
                // The account Porelo raised back to its own entry is the one that may lose here.
                if (entry.tag() == Tag.USER && entries.containsKey(entry.id())) {
                    continue;
                }
                return null;
            }
        }
        return next;
    }

    /**
     * Returns it as it is kept.
     *
     * @return Its members, as a JSON text takes them.
     */
    public Map<String, Object> asMap() {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("made", made);
        final Map<String, Object> accounts = new LinkedHashMap<>();
        entries.forEach((account, rights) -> accounts.put(String.valueOf(account), rights));
        map.put("entries", accounts);
        if (mask != null) {
            map.put("mask", mask);
        }
        map.put(
                "lowered",
                lowered.stream()
                        .map(
                                each ->
                                        Map.<String, Object>of(
                                                "tag", each.tag().name(),
                                                "id", each.id(),
                                                "before", each.before(),
                                                "after", each.after()))
                        .toList());
        return map;
    }

    /**
     * Reads what {@link #asMap} wrote.
     *
     * @param from What a JSON text gave.
     * @return The change.
     * @throws IOException For anything else, which is never taken for no change.
     */
    public static AccessChange read(final @Nullable Object from) throws IOException {
        if (!(from instanceof Map<?, ?> map)
                || !(map.get("made") instanceof Boolean made)
                || !(map.get("entries") instanceof Map<?, ?> accounts)
                || !(map.get("lowered") instanceof List<?> less)) {
            throw new IOException("a change of an access list does not read");
        }
        final Map<Long, Integer> entries = new LinkedHashMap<>();
        final List<Lowered> lowered = new ArrayList<>();
        try {
            accounts.forEach(
                    (account, rights) ->
                            entries.put(Long.valueOf(String.valueOf(account)), number(rights)));
            for (final Object each : less) {
                if (!(each instanceof Map<?, ?> one)) {
                    throw new IOException("a lowered entry of an access list does not read");
                }
                lowered.add(
                        new Lowered(
                                Tag.valueOf(String.valueOf(one.get("tag"))),
                                whole(one.get("id")),
                                number(one.get("before")),
                                number(one.get("after"))));
            }
            return new AccessChange(
                    made,
                    entries,
                    map.get("mask") == null ? null : number(map.get("mask")),
                    lowered);
        } catch (final IllegalArgumentException | ArithmeticException ex) {
            throw new IOException("a change of an access list does not read", ex);
        }
    }

    private static int number(final @Nullable Object value) {
        return Math.toIntExact(whole(value));
    }

    /** A whole number, which a JSON text gives as one with a fraction of zero. */
    private static long whole(final @Nullable Object value) {
        if (value instanceof Number number && number.doubleValue() == number.longValue()) {
            return number.longValue();
        }
        throw new IllegalArgumentException("not a whole number: " + value);
    }
}
