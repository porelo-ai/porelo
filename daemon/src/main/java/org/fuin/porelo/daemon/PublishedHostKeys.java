package org.fuin.porelo.daemon;

import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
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
import java.util.function.LongSupplier;
import org.fuin.porelo.app.base.ForgeAdapters;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.ForgeServices;
import org.fuin.porelo.app.model.HostKeys;
import org.jspecify.annotations.Nullable;

/**
 * The ssh host keys a forge publishes, asked over https through the installed adapter that covers
 * the host, without a token. They are shown beside the keys the host offers and trust nothing by
 * themselves.
 *
 * <p>An answer belongs to the one host it was asked of: an adapter that serves any host may cover a
 * stranger's forge and the person's own. It is kept for an hour, so a key the forge withdraws stops
 * being named, and a failure for a minute. Nobody waits longer than a few seconds for one; what is
 * still under way then is ready for the next question.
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

    private record Asked(CompletableFuture<Answer> answer, long at) {}

    private static final Map<Machine, PublishedHostKeys> MACHINES = new ConcurrentHashMap<>();

    private final Map<String, Asked> asked = new ConcurrentHashMap<>();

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

    /** The questions of one answer, which end together. */
    final class Asking {

        /** What is left of the time, which only waiting for a forge uses up. */
        private long left = wait.toNanos();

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
            final Set<String> known = fingerprints(address.host().toLowerCase(Locale.ROOT), left);
            left = Math.max(0, left - (System.nanoTime() - begun));
            return known == null || known.isEmpty() ? null : known.contains(fingerprint);
        }
    }

    private @Nullable Set<String> fingerprints(final String host, final long left) {
        asked.values().removeIf(each -> !fresh(each));
        final Asked question =
                asked.computeIfAbsent(
                        host, name -> left > 0 && asking.tryAcquire() ? ask(name) : null);
        if (question == null) {
            // No time left for this answer, or too many forges are being asked: nothing is known.
            return null;
        }
        try {
            return question.answer().get(left, TimeUnit.NANOSECONDS).fingerprints();
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (final TimeoutException | ExecutionException ex) {
            return null;
        }
    }

    private boolean fresh(final Asked each) {
        final Answer answer = each.answer().getNow(null);
        final Duration kept = answer != null && answer.fingerprints() == null ? KEPT_FAILURE : KEPT;
        return nanos.getAsLong() - each.at() < kept.toNanos();
    }

    private Asked ask(final String host) {
        final CompletableFuture<Answer> answer = new CompletableFuture<>();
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
                        });
        return new Asked(answer, nanos.getAsLong());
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
