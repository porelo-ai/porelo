package org.fuin.porelo.core.feature;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * What one long-running process needs of each feature, held as {@code doc/feature-locks.md} says:
 * one hold per feature while any need of it lasts, its reason naming every kind of need by its
 * count, rewritten as needs begin and end, and let go when the last one ends.
 *
 * <p>Safe for many threads: every change of a feature's needs, its hold and its record happens
 * under this object's one lock, so a need never sees the hold half taken or half let go.
 */
public final class FeatureNeeds implements AutoCloseable {

    /**
     * One kind of need, as its reason names it: {@code "<verb> <count> <one|many>"}, such as
     * "screens the messages of 2 tasks". Read by every account, so it names no project,
     * conversation, task, path or secret.
     *
     * @param verb What the process does, such as "screens the messages of".
     * @param one The thing it does it for, counted once, such as "task".
     * @param many The same counted more than once, such as "tasks".
     */
    public record Kind(String verb, String one, String many) {

        /** The kind's part of a reason for a count. */
        String said(final int count) {
            return verb + " " + count + " " + (count == 1 ? one : many);
        }
    }

    /** What became of a need. */
    public sealed interface Outcome {}

    /**
     * The feature is held until the need is closed, with every other need of it.
     *
     * @param need The need, which ends when closed.
     */
    public record Needed(Need need) implements Outcome {}

    /** The feature has no lock file: it is not installed, or its removal ended. */
    public record NotInstalled() implements Outcome {}

    /** A removal holds the feature: it is being taken out, and what needs it is refused. */
    public record BeingTakenOut() implements Outcome {}

    /**
     * The feature's lock or its record could not be checked or written; nothing was counted.
     *
     * @param reason Why, for a person.
     */
    public record CannotCheck(String reason) implements Outcome {}

    /** One need of a feature; closing it ends that need, a second close does nothing. */
    public interface Need extends AutoCloseable {

        /** Ends the need; the feature is let go when it was the last one. */
        @Override
        void close();
    }

    private final FeatureLocks locks;

    private final String holder;

    private final Consumer<String> said;

    private final Object lock = new Object();

    /** The held features with their counts per kind, under {@link #lock}. */
    private final Map<String, Held> held = new HashMap<>();

    /** Whether {@link #close} ran: nothing new is held then; under {@link #lock}. */
    private boolean closed;

    /**
     * Needs held under a holder's name, with a failure to rewrite or remove a record dropped.
     *
     * @param locks The machine's feature locks.
     * @param holder The holding program's name in each record.
     */
    public FeatureNeeds(final FeatureLocks locks, final String holder) {
        this(locks, holder, line -> {});
    }

    /**
     * Needs held under a holder's name.
     *
     * @param locks The machine's feature locks.
     * @param holder The holding program's name in each record.
     * @param said Told, in words for a person, when a need ending could not rewrite or remove its
     *     record; the lock is right even then.
     */
    public FeatureNeeds(
            final FeatureLocks locks, final String holder, final Consumer<String> said) {
        this.locks = locks;
        this.holder = holder;
        this.said = said;
    }

    /**
     * Begins one need of a feature: the first holds it, each other rewrites its reason. Never waits
     * for a removal.
     *
     * @param feature The feature.
     * @param kind What needs it.
     * @return The need, or why there is none; nothing is counted then.
     */
    public Outcome need(final String feature, final Kind kind) {
        Features.requireName(feature);
        synchronized (lock) {
            if (closed) {
                return new CannotCheck(
                        "cannot hold the feature " + feature + ": its holder is ending");
            }
            final Held known = held.get(feature);
            if (known != null) {
                known.counts.merge(kind, 1, Integer::sum);
                try {
                    known.hold.why(known.why());
                } catch (IOException | RuntimeException ex) {
                    known.counts.merge(kind, -1, Integer::sum);
                    known.counts.remove(kind, 0);
                    return new CannotCheck(reason(feature, ex));
                }
                return new Needed(new Ended(feature, kind));
            }
            final Map<Kind, Integer> counts = new LinkedHashMap<>();
            counts.put(kind, 1);
            final FeatureLocks.HoldOutcome outcome;
            try {
                outcome = locks.hold(feature, holder, Held.why(counts));
            } catch (IOException | RuntimeException ex) {
                return new CannotCheck(reason(feature, ex));
            }
            return switch (outcome) {
                case FeatureLocks.Held taken -> {
                    held.put(feature, new Held(taken.hold(), counts));
                    yield new Needed(new Ended(feature, kind));
                }
                case FeatureLocks.NotInstalled _ -> new NotInstalled();
                case FeatureLocks.BeingTakenOut _ -> new BeingTakenOut();
            };
        }
    }

    /**
     * The features held now, with their reasons, for a person to read.
     *
     * @return Each held feature's reason by its name.
     */
    public Map<String, String> held() {
        synchronized (lock) {
            final Map<String, String> reasons = new LinkedHashMap<>();
            held.forEach((feature, known) -> reasons.put(feature, known.why()));
            return reasons;
        }
    }

    /**
     * Needs of one kind kept by name, as a process derives them from what it finds at each look.
     *
     * @param kind What needs the features.
     * @return The kept needs, none held yet.
     */
    public Kept kept(final Kind kind) {
        return new Kept(kind);
    }

    /**
     * Needs of one kind, each under a name of the caller's, kept as the caller finds them: at each
     * {@link #keep}, a name newly found is needed, a name gone or now naming another feature is
     * ended, and a name whose feature could not be held is asked again at the next keep.
     */
    public final class Kept {

        private final Kind kind;

        /** The needs held, by name, with their feature; under this object's monitor. */
        private final Map<String, Map.Entry<String, Need>> needs = new HashMap<>();

        private Kept(final Kind kind) {
            this.kind = kind;
        }

        /**
         * Holds what is needed now and lets go of the rest: what is newly needed is taken first, so
         * a feature one name lets go of while another takes it is never let go between.
         *
         * @param needed The feature each name needs now.
         */
        public synchronized void keep(final Map<String, String> needed) {
            final List<Need> departed = new ArrayList<>();
            final var held = needs.entrySet().iterator();
            while (held.hasNext()) {
                final var entry = held.next();
                if (!entry.getValue().getKey().equals(needed.get(entry.getKey()))) {
                    departed.add(entry.getValue().getValue());
                    held.remove();
                }
            }
            for (final Map.Entry<String, String> wanted : needed.entrySet()) {
                if (needs.containsKey(wanted.getKey())) continue;
                switch (need(wanted.getValue(), kind)) {
                    case Needed taken ->
                            needs.put(wanted.getKey(), Map.entry(wanted.getValue(), taken.need()));
                    case CannotCheck failed -> said.accept(failed.reason());
                    case NotInstalled _, BeingTakenOut _ -> {
                        // Asked again at the next keep: nothing to hold now.
                    }
                }
            }
            departed.forEach(Need::close);
        }

        /**
         * The names whose need is held now.
         *
         * @return Them.
         */
        public synchronized java.util.Set<String> held() {
            return java.util.Set.copyOf(needs.keySet());
        }
    }

    /**
     * Lets go of every feature held and holds nothing new: each later need is refused as one that
     * cannot be checked, and closing a need taken before does nothing more.
     */
    @Override
    public void close() {
        synchronized (lock) {
            closed = true;
            for (final Map.Entry<String, Held> known : held.entrySet()) {
                try {
                    known.getValue().hold.close();
                } catch (IOException ex) {
                    said.accept(
                            "let go of "
                                    + known.getKey()
                                    + " but could not remove its record: "
                                    + ex.getMessage());
                }
            }
            held.clear();
        }
    }

    /** Ends one need, under {@link #lock}. */
    private void end(final String feature, final Kind kind) {
        synchronized (lock) {
            final Held known = held.get(feature);
            if (known == null) return;
            known.counts.merge(kind, -1, Integer::sum);
            known.counts.remove(kind, 0);
            if (known.counts.isEmpty()) {
                held.remove(feature);
                try {
                    known.hold.close();
                } catch (IOException ex) {
                    said.accept(
                            "let go of "
                                    + feature
                                    + " but could not remove its record: "
                                    + ex.getMessage());
                }
                return;
            }
            try {
                known.hold.why(known.why());
            } catch (IOException | RuntimeException ex) {
                said.accept(
                        "still holds "
                                + feature
                                + " but could not rewrite its reason: "
                                + ex.getMessage());
            }
        }
    }

    private static String reason(final String feature, final Exception ex) {
        final String message = ex.getMessage();
        return "cannot check the feature "
                + feature
                + (message == null || message.isBlank() ? "" : ": " + message);
    }

    /** A held feature and its needs by kind, in the order they first came. */
    private static final class Held {

        private final FeatureHold hold;

        private final Map<Kind, Integer> counts;

        Held(final FeatureHold hold, final Map<Kind, Integer> counts) {
            this.hold = hold;
            this.counts = counts;
        }

        String why() {
            return why(counts);
        }

        static String why(final Map<Kind, Integer> counts) {
            final List<String> parts = new ArrayList<>();
            counts.forEach((kind, count) -> parts.add(kind.said(count)));
            return String.join("; ", parts);
        }
    }

    /** One need, ended once. */
    private final class Ended implements Need {

        private final String feature;

        private final Kind kind;

        private boolean closed;

        Ended(final String feature, final Kind kind) {
            this.feature = feature;
            this.kind = kind;
        }

        @Override
        public void close() {
            synchronized (lock) {
                if (closed) return;
                closed = true;
                end(feature, kind);
            }
        }
    }
}
