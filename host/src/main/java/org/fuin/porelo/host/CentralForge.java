package org.fuin.porelo.host;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.DeployKey;
import org.fuin.porelo.build.api.DeployKeyAdded;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/** One central adapter session, bounded by the enclosing follow and never retrying a write. */
final class CentralForge implements AutoCloseable {
    /** The typed operations of the installed Admin interface, replaceable by a test stand-in. */
    interface Admin extends AutoCloseable {
        /** Reads the complete deploy-key list. */
        List<DeployKey> list(ProjectAddress address);

        /** Adds one key, with the read-only flag supplied by this boundary. */
        DeployKeyAdded add(ProjectAddress address, String title, String key, boolean readOnly);

        /** Returns the user name the adapter declares for a token of its forge. */
        String tokenUser();

        /** Removes a key already selected from the complete list. */
        void remove(ProjectAddress address, String id);

        @Override
        default void close() {}
    }

    private static final Duration SETTLE = Duration.ofSeconds(5);
    private static final Duration STOP = Duration.ofSeconds(1);

    private final Supplier<Admin> opening;
    private final LimitFactors limits;
    private @Nullable Thread pending;
    private boolean closed;
    private @Nullable Admin admin;
    private Clock clock = Clock.systemUTC();
    private @Nullable Instant deadline;

    CentralForge(Supplier<Admin> opening) {
        this(opening, LimitFactors.DEFAULT);
    }

    CentralForge(Supplier<Admin> opening, LimitFactors limits) {
        this.opening = opening;
        this.limits = limits;
    }

    CentralForge until(Clock clock, Instant end) {
        this.clock = clock;
        if (deadline == null || end.isBefore(deadline)) {
            deadline = end;
        }
        return this;
    }

    List<DeployKey> list(ProjectAddress address) {
        return call(() -> checkedList(address), false);
    }

    DeployKeyAdded add(ProjectAddress address, String title, String key) {
        final DeployKeyAdded added = call(() -> connected().add(address, title, key, true), true);
        checkedId(added.id());
        return added;
    }

    /** Returns the user name git sends with the central token. */
    String tokenUser() {
        return call(() -> connected().tokenUser(), false);
    }

    void remove(ProjectAddress address, String id) {
        checkedId(id);
        call(
                () -> {
                    connected().remove(address, id);
                    return Boolean.TRUE;
                },
                true);
    }

    /** A post-write read gets a short budget even when the enclosing follow has expired. */
    List<DeployKey> settle(ProjectAddress address) {
        try {
            return call(() -> checkedList(address), false, limits.services(SETTLE));
        } catch (ForgeAdminRefused | BuildReaderException | FunctionNotSupported ex) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        }
    }

    private List<DeployKey> checkedList(ProjectAddress address) {
        final List<DeployKey> listed = connected().list(address);
        for (DeployKey key : listed) checkedId(key.id());
        return listed;
    }

    private static void checkedId(String id) {
        if (!id.matches("[1-9][0-9]{0,18}")) {
            throw new BuildReaderException("the forge's adapter answered an invalid deploy-key id");
        }
    }

    private Admin connected() {
        if (admin == null) {
            admin = opening.get();
        }
        return admin;
    }

    private <T> T call(Supplier<T> request, boolean write) {
        final Instant end = deadline;
        if (end == null) {
            available();
            return request.get();
        }
        final Duration left = Duration.between(clock.instant(), end);
        if (left.isZero() || left.isNegative()) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.UNREACHABLE);
        }
        return call(request, write, left);
    }

    private <T> T call(Supplier<T> request, boolean write, Duration left) {
        available();
        final FutureTask<T> task = new FutureTask<>(request::get);
        final Thread worker = Thread.ofVirtual().name("central-forge-deadline").start(task);
        pending = worker;
        try {
            return task.get(left.toNanos(), TimeUnit.NANOSECONDS);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException failure) throw failure;
            if (ex.getCause() instanceof Error failure) throw failure;
            throw new BuildReaderException("the forge's adapter failed", ex);
        } catch (TimeoutException ex) {
            throw new ForgeAdminRefused(
                    write
                            ? ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN
                            : ForgeAdminRefused.Reason.UNREACHABLE);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ForgeAdminRefused(
                    write
                            ? ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN
                            : ForgeAdminRefused.Reason.UNREACHABLE);
        } finally {
            task.cancel(true);
            worker.interrupt();
            // A noncooperative worker keeps its session; no next call or close may race it.
            final boolean interrupted = Thread.interrupted();
            try {
                worker.join(limits.machines(STOP));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private void available() {
        if (closed) throw new BuildReaderException("the forge's adapter session is closed");
        if (pending != null && pending.isAlive()) {
            throw new ForgeAdminRefused(ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        }
    }

    static HostRefusal refusal(RuntimeException failure) {
        if (failure instanceof ForgeAdminRefused refused) {
            return new HostRefusal(
                    69,
                    switch (refused.reason()) {
                        case CREDENTIAL_REFUSED, NO_SUCH_REPOSITORY, NO_SUCH_ORGANIZATION ->
                                "the central forge refused the deploy-key request";
                        case UNREACHABLE ->
                                "the central forge did not answer the deploy-key request";
                        case RATE_LIMITED -> "the forge asks to wait; try again later";
                        case WRITE_OUTCOME_UNKNOWN ->
                                "the forge did not say whether the change was made; read the keys again before retrying";
                    });
        }
        return new HostRefusal(
                69,
                failure instanceof FunctionNotSupported
                        ? "the forge's adapter does not keep deploy keys"
                        : "the forge's adapter failed");
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        final Thread worker = pending;
        if (worker != null && worker.isAlive()) {
            Thread.ofVirtual()
                    .name("central-forge-disposal")
                    .start(
                            () -> {
                                try {
                                    worker.join();
                                    dispose();
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                }
                            });
        } else {
            dispose();
        }
    }

    private void dispose() {
        if (admin != null) admin.close();
    }
}
