package org.fuin.porelo.daemon;

import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.LongSupplier;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.account.ForgeServices;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.base.PoreloContext;
import org.jspecify.annotations.Nullable;

/**
 * The ssh host keys a forge publishes, asked over https through the installed adapter that covers
 * the host, without a token. They are shown beside the keys the host offers and trust nothing by
 * themselves.
 *
 * <p>An answer belongs to the one host it was asked of: an adapter that serves any host may cover a
 * stranger's forge and the person's own. It is kept for an hour, so a key the forge withdraws stops
 * being named, and a failure for a minute. Nobody waits longer than a few seconds for one. What is
 * still under way when an {@link Asking} is closed ends with it, the adapter it started too, unless
 * another answer waits for the same; left open, it is ready for the next question.
 */
final class PublishedHostKeys {

    /** How long all questions for one answer may take together. */
    static final Duration WAIT = Duration.ofSeconds(5);

    /** How long an answer is kept. */
    static final Duration KEPT = Duration.ofHours(1);

    /** How long a host that could not be asked is not asked again. */
    static final Duration KEPT_FAILURE = Duration.ofMinutes(1);

    /** How many forges are asked at once. */
    static final int AT_ONCE = 8;

    /** Asks for the keys a host's forge publishes, each as {@code <type> <base64>}. */
    @FunctionalInterface
    interface Source {

        /**
         * Asks it.
         *
         * @param host The host, in lower case, without a port.
         * @return The keys; empty when the forge publishes none.
         */
        List<String> keys(String host);
    }

    private record Machine(List<Path> adapters, Path runtime) {}

    private record Answer(@Nullable Set<String> fingerprints) {}

    /** One question to a forge, and who waits for it. */
    private static final class Asked {

        private final CompletableFuture<Answer> answer = new CompletableFuture<>();

        private final Thread thread;

        private final long at;

        /** The answers that wait for it and are not closed. Guarded by the outer object. */
        private final Set<Asking> waiting = new HashSet<>();

        private Asked(final Function<CompletableFuture<Answer>, Thread> asks, final long at) {
            this.thread = asks.apply(answer);
            this.at = at;
        }
    }

    private static final Map<Machine, PublishedHostKeys> MACHINES = new ConcurrentHashMap<>();

    /** Guarded by this. */
    private final Map<String, Asked> asked = new HashMap<>();

    /** One permit for each forge that may be asked at once, one that hangs included. */
    private final Semaphore asking = new Semaphore(AT_ONCE);

    private final Source source;

    private final LongSupplier nanos;

    private final Duration wait;

    /**
     * Constructor.
     *
     * @param source What is asked.
     * @param nanos The clock answers age by, in nanoseconds.
     * @param wait How long all questions for one answer may take together.
     */
    PublishedHostKeys(final Source source, final LongSupplier nanos, final Duration wait) {
        this.source = source;
        this.nanos = nanos;
        this.wait = wait;
    }

    /**
     * Begins one answer, whose questions share one time limit.
     *
     * @param context The machine.
     * @return What is asked for it.
     */
    static Asking asking(final PoreloContext context) {
        return MACHINES.computeIfAbsent(
                        new Machine(
                                List.copyOf(context.paths().adapterRoots()),
                                context.paths().xdg().runtime()),
                        machine ->
                                new PublishedHostKeys(
                                        host -> published(context, host), System::nanoTime, WAIT))
                .asking();
    }

    /**
     * Begins one answer.
     *
     * @return What is asked for it.
     */
    Asking asking() {
        return new Asking();
    }

    /**
     * The questions of one answer, which end together. Whoever closes it ends what still runs for
     * it; whoever does not leaves that to run on.
     */
    final class Asking implements AutoCloseable {

        /** What is left of the time, which only waiting for a forge uses up. */
        private long left = wait.toNanos();

        /** Whether it waits for nothing any more, its time used up. Guarded by the outer object. */
        private boolean spent;

        /** Whether it takes no further question. Guarded by the outer object. */
        private boolean closed;

        private Asking() {}

        /**
         * Tells whether the forge at a host publishes a key the host offers.
         *
         * @param host The host as {@link HostKeys.Address#of} reads it.
         * @param fingerprint The offered key's fingerprint.
         * @return Whether it does, or {@code null} when nothing is known: the forge could not be
         *     asked in time or publishes no key, or the host is on a port of its own, which a
         *     forge's published keys say nothing of.
         */
        @Nullable Boolean published(final String host, final String fingerprint) {
            final HostKeys.Address address = HostKeys.Address.of(host);
            if (address.port() != HostKeys.Address.SSH || fingerprint.isEmpty()) {
                return null;
            }
            final long begun = System.nanoTime();
            final Set<String> known =
                    fingerprints(this, address.host().toLowerCase(Locale.ROOT), left);
            left = Math.max(0, left - (System.nanoTime() - begun));
            return known == null || known.isEmpty() ? null : known.contains(fingerprint);
        }

        /** Ends the questions nobody else waits for, and their adapters with them. */
        @Override
        public void close() {
            ended(this);
        }
    }

    /**
     * Ends what one answer leaves: a forge that did not answer in time counts as one that could not
     * be asked, and one whose question was broken off with the call as never asked.
     */
    private synchronized void ended(final Asking one) {
        one.closed = true;
        final boolean calledOff = Thread.currentThread().isInterrupted();
        final Iterator<Asked> all = asked.values().iterator();
        while (all.hasNext()) {
            final Asked question = all.next();
            if (!question.waiting.remove(one)
                    || question.waiting.stream().anyMatch(each -> !each.spent)
                    || question.answer.isDone()) {
                continue;
            }
            if (calledOff) {
                all.remove();
            }
            question.answer.complete(new Answer(null));
            question.thread.interrupt();
        }
    }

    /** The question to a host, asked now where nobody did; {@code null} where it may not be. */
    private synchronized @Nullable Asked question(
            final Asking one, final String host, final long left) {
        if (one.closed) {
            return null;
        }
        asked.values().removeIf(each -> !fresh(each));
        Asked question = asked.get(host);
        if (question == null) {
            if (left <= 0 || !asking.tryAcquire()) {
                return null;
            }
            question = ask(host);
            asked.put(host, question);
        }
        question.waiting.add(one);
        return question;
    }

    private @Nullable Set<String> fingerprints(
            final Asking one, final String host, final long left) {
        final Asked question = question(one, host, left);
        if (question == null) {
            // No time left for this answer, or too many forges are being asked: nothing is known.
            return null;
        }
        try {
            return question.answer.get(left, TimeUnit.NANOSECONDS).fingerprints();
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            spent(one);
            return null;
        } catch (final TimeoutException ex) {
            spent(one);
            return null;
        } catch (final ExecutionException ex) {
            return null;
        }
    }

    /** Nobody waits for one answer's questions any more, whether or not it is closed. */
    private synchronized void spent(final Asking one) {
        one.spent = true;
    }

    private boolean fresh(final Asked each) {
        final Answer answer = each.answer.getNow(null);
        final Duration kept = answer != null && answer.fingerprints() == null ? KEPT_FAILURE : KEPT;
        return nanos.getAsLong() - each.at < kept.toNanos();
    }

    private Asked ask(final String host) {
        return new Asked(
                answer ->
                        Thread.ofPlatform()
                                .daemon()
                                .name("published-host-keys")
                                .start(
                                        () -> {
                                            try {
                                                answer.complete(answered(host));
                                            } finally {
                                                asking.release();
                                            }
                                        }),
                nanos.getAsLong());
    }

    private Answer answered(final String host) {
        try {
            final Set<String> fingerprints = new HashSet<>();
            for (final String key : source.keys(host)) {
                final String[] parts = key.split(" ", -1);
                final String fingerprint =
                        parts.length == 2 ? HostKeys.fingerprintOf(parts[1]) : "";
                if (fingerprint.isEmpty()) {
                    // One key that is none makes the rest no full list to compare with.
                    return new Answer(null);
                }
                fingerprints.add(fingerprint);
            }
            return new Answer(Set.copyOf(fingerprints));
        } catch (final RuntimeException ex) {
            return new Answer(null);
        }
    }

    private static List<String> published(final PoreloContext context, final String host) {
        final ForgeServices.Installed installed = ForgeServices.directories(context);
        final String instance = "https://" + (host.contains(":") ? "[" + host + "]" : host) + "/";
        final List<String> covering =
                installed.adapters().stream()
                        .map(ForgeAdapters.Described::name)
                        .filter(name -> installed.covers(name, instance))
                        .toList();
        if (covering.size() != 1) {
            throw new IllegalStateException("not exactly one installed adapter covers " + host);
        }
        return installed.ask(
                covering.getFirst(), instance, directory -> directory.hostKeys(instance));
    }
}
