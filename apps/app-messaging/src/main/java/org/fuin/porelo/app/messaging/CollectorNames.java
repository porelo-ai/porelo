package org.fuin.porelo.app.messaging;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import org.fuin.porelo.core.process.ProgramLog;
import org.jspecify.annotations.Nullable;

/**
 * Looks up the name of the telemetry collector without holding up a transport's verb: only the
 * first lookup of a name is waited for, and for a short time. Every later verb takes what the last
 * one found, and a lookup that is due runs beside it.
 */
final class CollectorNames {

    /** Those of this process, so that its verbs together wait for a name once. */
    static final CollectorNames SHARED = new CollectorNames(System::nanoTime);

    /** How long the first lookup is waited for, times the account's factor for services. */
    static final Duration WAIT = Duration.ofSeconds(1);

    /** How long an answer, or its absence, is taken before the name is looked up again. */
    static final Duration AGAIN = Duration.ofMinutes(1);

    private final LongSupplier clock;

    private final Map<String, Name> names = new HashMap<>();

    private boolean told;

    /**
     * Knows no name yet.
     *
     * @param clock The time in nanoseconds.
     */
    CollectorNames(final LongSupplier clock) {
        this.clock = clock;
    }

    /** What is known of a name, and the lookup that runs or ran last. */
    private static final class Name {

        private Optional<InetAddress> address = Optional.empty();

        private CompletableFuture<Optional<InetAddress>> lookup;

        private long asked;

        Name(final CompletableFuture<Optional<InetAddress>> lookup, final long asked) {
            this.lookup = lookup;
            this.asked = asked;
        }
    }

    /**
     * Returns the first address of a name.
     *
     * @param host The name.
     * @param resolver Looks it up.
     * @param wait How long the first lookup of the name is waited for.
     * @return The address, or {@code null} when none is known in time.
     */
    @Nullable InetAddress address(
            final String host, final TransportFence.Resolver resolver, final Duration wait) {
        final CompletableFuture<Optional<InetAddress>> first;
        synchronized (this) {
            final Name known = names.get(host);
            if (known != null) {
                return known(known, host, resolver);
            }
            first = lookup(host, resolver);
            names.put(host, new Name(first, clock.getAsLong()));
        }
        Optional<InetAddress> found = Optional.empty();
        try {
            found = first.get(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (final TimeoutException | ExecutionException ex) {
            // Nothing is known of it, which is said below.
        }
        if (found.isEmpty()) {
            tell(host);
        }
        return found.orElse(null);
    }

    private @Nullable InetAddress known(
            final Name name, final String host, final TransportFence.Resolver resolver) {
        if (name.lookup.isDone()) {
            name.address = name.lookup.getNow(Optional.empty());
            if (clock.getAsLong() - name.asked >= AGAIN.toNanos()) {
                name.lookup = lookup(host, resolver);
                name.asked = clock.getAsLong();
            }
        }
        return name.address.orElse(null);
    }

    /** On a thread of its own: the system's resolver cannot be interrupted. */
    private static CompletableFuture<Optional<InetAddress>> lookup(
            final String host, final TransportFence.Resolver resolver) {
        final CompletableFuture<Optional<InetAddress>> answer = new CompletableFuture<>();
        Thread.ofPlatform()
                .daemon()
                .name("porelo-collector-name")
                .start(() -> answer.complete(resolved(host, resolver)));
        return answer;
    }

    private static Optional<InetAddress> resolved(
            final String host, final TransportFence.Resolver resolver) {
        try {
            return List.of(resolver.resolve(host)).stream().findFirst();
        } catch (final UnknownHostException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    private void tell(final String host) {
        synchronized (this) {
            if (told) {
                return;
            }
            told = true;
        }
        ProgramLog.line(
                "porelo: the telemetry collector's name "
                        + host
                        + " could not be looked up; transports run without telemetry until it can",
                "the telemetry collector's name could not be looked up");
    }
}
