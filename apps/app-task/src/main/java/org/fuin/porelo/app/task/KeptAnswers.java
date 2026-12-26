package org.fuin.porelo.app.task;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Keeps for a short time what a repository answered well, so that a window that asks at every
 * change whether a start could go on does not ask each forge as often.
 *
 * <p>Only the question before a start reads it. A start asks anew: what a repository allowed a
 * moment ago says nothing of now, and nothing here sees an access taken away at the forge.
 *
 * <p>An answer is kept with the {@link AccessStamp} of the moment before it was asked for, and ends
 * with it. A refusal is never kept and ends what is kept for its question, since the person is
 * putting it right. Nothing here is written anywhere, and nothing holds a credential.
 */
public final class KeptAnswers {

    /** How long an answer is kept, from the moment it came, under {@code polling}. */
    static final Duration KEPT = Duration.ofSeconds(30);

    /** How many are kept; the oldest goes first. */
    static final int MOST = 256;

    /**
     * What a repository answered.
     *
     * @param <A> The answer.
     * @param answer It.
     * @param good Whether it may be kept: no refusal, and given for an access whose change shows.
     */
    public record Heard<A>(A answer, boolean good) {}

    private record Kept(AccessStamp stamp, Object answer, long nanos, long millis) {}

    /** In the order they came. Guarded by this. */
    private final LinkedHashMap<Object, Kept> kept = new LinkedHashMap<>();

    /** Who asks each question now and has met no refusal to it since. Guarded by this. */
    private final Map<Object, List<Object>> asking = new HashMap<>();

    private final LongSupplier nanos;

    private final LongSupplier millis;

    /** Creates an empty memory. */
    public KeptAnswers() {
        this(System::nanoTime, System::currentTimeMillis);
    }

    /**
     * Constructor.
     *
     * @param nanos The clock that never goes back, which stands still while the machine sleeps.
     * @param millis The clock of the day, which goes on then.
     */
    KeptAnswers(final LongSupplier nanos, final LongSupplier millis) {
        this.nanos = nanos;
        this.millis = millis;
    }

    /**
     * Returns the memory as one check uses it.
     *
     * @param stamp Takes the stamp of the access the check asks with, or {@code null} where none
     *     can be taken.
     * @param limits The factors {@link #KEPT} follows.
     * @return It.
     */
    public Reading reading(final Supplier<@Nullable AccessStamp> stamp, final LimitFactors limits) {
        return new Reading(this, stamp, limits);
    }

    /** The memory as one check uses it, or none. */
    public static final class Reading {

        /** Asks anew and keeps nothing, as a start does. */
        public static final Reading NONE = new Reading(null, () -> null, LimitFactors.DEFAULT);

        private final @Nullable KeptAnswers memory;

        private final Supplier<@Nullable AccessStamp> stamp;

        private final LimitFactors limits;

        private Reading(
                final @Nullable KeptAnswers memory,
                final Supplier<@Nullable AccessStamp> stamp,
                final LimitFactors limits) {
            this.memory = memory;
            this.stamp = stamp;
            this.limits = limits;
        }

        /**
         * Answers a question from the memory, or asks it.
         *
         * @param <A> The answer.
         * @param question The question; two that are equal are the same.
         * @param type The answer's type.
         * @param ask Asks it.
         * @return The answer.
         */
        public <A> A of(final Object question, final Class<A> type, final Supplier<Heard<A>> ask) {
            return memory == null
                    ? ask.get().answer()
                    : memory.of(question, type, stamp.get(), limits.polling(KEPT), ask);
        }
    }

    private <A> A of(
            final Object question,
            final Class<A> type,
            final @Nullable AccessStamp stamp,
            final Duration life,
            final Supplier<Heard<A>> ask) {
        final Object token = new Object();
        synchronized (this) {
            forget(stamp, life);
            final Kept known = kept.get(question);
            if (stamp != null && known != null && known.stamp().equals(stamp)) {
                return type.cast(known.answer());
            }
            asking.computeIfAbsent(question, any -> new ArrayList<>()).add(token);
        }
        boolean good = false;
        try {
            final Heard<A> heard = ask.get();
            // One that was called off may have come from a question broken off half way.
            good = heard.good() && !Thread.currentThread().isInterrupted();
            if (good && stamp != null) {
                keep(question, stamp, heard.answer(), token);
            }
            return heard.answer();
        } finally {
            ended(question, token, good);
        }
    }

    private synchronized void keep(
            final Object question,
            final AccessStamp stamp,
            final Object answer,
            final Object token) {
        if (!asking.getOrDefault(question, List.of()).contains(token)) {
            // The question was refused to another who asked it later.
            return;
        }
        // Put anew, so that it stands last.
        kept.remove(question);
        kept.put(question, new Kept(stamp, answer, nanos.getAsLong(), millis.getAsLong()));
        final Iterator<Object> oldest = kept.keySet().iterator();
        while (kept.size() > MOST) {
            oldest.next();
            oldest.remove();
        }
    }

    private synchronized void ended(final Object question, final Object token, final boolean good) {
        if (!good) {
            kept.remove(question);
            asking.remove(question);
            return;
        }
        final List<Object> others = asking.get(question);
        if (others != null) {
            others.remove(token);
            if (others.isEmpty()) {
                asking.remove(question);
            }
        }
    }

    /** Drops what is too old, and what an access that changed since was given for. */
    private void forget(final @Nullable AccessStamp now, final Duration life) {
        if (now == null) {
            kept.clear();
            return;
        }
        final long tick = nanos.getAsLong();
        final long time = millis.getAsLong();
        kept.values()
                .removeIf(
                        each ->
                                tick - each.nanos() >= life.toNanos()
                                        || time - each.millis() >= life.toMillis()
                                        || time < each.millis()
                                        || each.stamp().sameScope(now)
                                                && !each.stamp().equals(now));
    }
}
