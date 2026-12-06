package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.access.KeptStore;
import org.fuin.porelo.wire.Json;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** A detached display refresh; its result grants no authority to a caller. */
@Command(name = "refresh-view", hidden = true)
public class OrgRefreshCommand extends OrgReading {
    private static final Duration RETRY = Duration.ofSeconds(10);

    /** How long one display refresh may take. */
    static final Duration LIMIT = Duration.ofMinutes(2);

    /** How long a cancelled refresh's worker has to end. */
    static final Duration WORKER_END = Duration.ofSeconds(10);

    Duration limit = LIMIT;

    /**
     * Returns the least time before a display refresh is tried again.
     *
     * @param limits The factors.
     * @return {@code RETRY} under {@code retries}.
     */
    static Duration retry(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.retryPause(RETRY);
    }

    /**
     * Returns how long one display refresh may take.
     *
     * @param limits The factors.
     * @param limit Its default, {@link #LIMIT} unless a test sets another.
     * @return The default under {@code machines}.
     */
    static Duration refreshLimit(
            final org.fuin.porelo.wire.LimitFactors limits, final Duration limit) {
        return limits.machines(limit);
    }

    /**
     * Returns how long a cancelled refresh's worker has to end.
     *
     * @param limits The factors.
     * @return {@link #WORKER_END} under {@code machines}.
     */
    static Duration workerEnd(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.machines(WORKER_END);
    }

    @Option(names = "--repository", required = true)
    private String repository = "";

    @Option(names = "--after", required = true)
    private String after = "";

    @Override
    Map<String, @Nullable Object> answer(PoreloContext machine) throws IOException {
        final var worker =
                Executors.newSingleThreadExecutor(
                        Thread.ofPlatform().daemon(true).name("organization-refresh").factory());
        final var future = worker.submit(() -> refresh(machine));
        final Map<String, @Nullable Object> answer;
        try {
            answer = awaited(future, machine);
        } catch (RuntimeException | Error ex) {
            // A worker that does not end fails the refresh, even one that refused.
            if (!ended(future, worker, machine)) {
                final Refused failed = failed();
                failed.addSuppressed(ex);
                throw failed;
            }
            throw ex;
        }
        // A worker that does not end fails the refresh, even one that answered.
        if (!ended(future, worker, machine)) throw failed();
        return answer;
    }

    /** The refresh's answer, within its limit; any other end is the refresh failing. */
    private Map<String, @Nullable Object> awaited(
            final Future<Map<String, @Nullable Object>> future, final PoreloContext machine) {
        try {
            return future.get(
                    refreshLimit(machine.limits(), limit).toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw failed();
        } catch (TimeoutException ex) {
            throw failed();
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof Refused refused) throw refused;
            throw failed();
        }
    }

    /** Cancels the refresh and waits for its worker to end, within the worker's own limit. */
    private static boolean ended(
            final Future<?> future, final ExecutorService worker, final PoreloContext machine) {
        future.cancel(true);
        worker.shutdownNow();
        boolean interrupted = Thread.interrupted();
        final long until = System.nanoTime() + workerEnd(machine.limits()).toNanos();
        try {
            while (!worker.isTerminated() && System.nanoTime() < until) {
                try {
                    worker.awaitTermination(
                            Math.max(1, until - System.nanoTime()), TimeUnit.NANOSECONDS);
                } catch (InterruptedException ex) {
                    interrupted = true;
                }
            }
            return worker.isTerminated();
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private Map<String, @Nullable Object> refresh(PoreloContext machine) throws IOException {
        if (!repository.equals(OrgAccess.repository(machine).orElse(null)))
            return outcome("superseded");
        final Path state = machine.paths().xdg().state().resolve("organization");
        return FileLocks.holdingIfFree(
                        state.resolve("refresh.lock"),
                        machine.limits(),
                        () -> {
                            if (!repository.equals(OrgAccess.repository(machine).orElse(null)))
                                return outcome("superseded");
                            final OrgAccess.Opened opened = opener.open(machine, repository);
                            final Optional<KeptStore.Checked> last = opened.store().lastChecked();
                            if (last.isPresent()
                                    && last.orElseThrow().checkedAt() != null
                                    && !String.valueOf(last.orElseThrow().checkedAt())
                                            .equals(after)) {
                                return outcome("refreshed");
                            }
                            final Path receipt = state.resolve(OrgAccess.REFRESH_RECEIPT);
                            if (recent(receipt, retry(machine.limits()))) return outcome("joined");
                            try {
                                final Optional<OrganizationQuestions> refreshed =
                                        opened.store()
                                                .refresh(
                                                        opened.identities(),
                                                        () ->
                                                                repository.equals(
                                                                        OrgAccess.repository(
                                                                                        machine)
                                                                                .orElse(null)));
                                if (refreshed.isEmpty()) return outcome("superseded");
                                final OrganizationQuestions read = refreshed.orElseThrow();
                                final String result = read.whole() ? "refreshed" : "incomplete";
                                receipt(
                                        receipt,
                                        result,
                                        read.whole() ? null : OrgAccess.StaleWhy.incomplete(read));
                                if (!read.whole()) throw failed();
                                return outcome(result);
                            } catch (OrganizationUnreachable ex) {
                                // Git's own lines only: what the forge said is left out of them.
                                receipt(receipt, "failed", OrgAccess.StaleWhy.of(ex));
                                throw failed();
                            } catch (IOException | RuntimeException ex) {
                                // Remote diagnostics can quote credentials; the helper keeps only a
                                // safe outcome.
                                receipt(receipt, "failed", OrgAccess.StaleWhy.failed());
                                throw failed();
                            }
                        })
                .orElseGet(() -> outcome("joined"));
    }

    private boolean recent(Path receipt, Duration retry) throws IOException {
        if (!Files.isRegularFile(receipt, LinkOption.NOFOLLOW_LINKS) || Files.size(receipt) > 16384)
            return false;
        try {
            final Object parsed = Json.parse(Files.readString(receipt));
            return parsed instanceof Map<?, ?> held
                    && repository.equals(held.get("repository"))
                    && after.equals(held.get("after"))
                    && held.get("attempted_at") instanceof String when
                    && Duration.between(Instant.parse(when), Instant.now()).compareTo(retry) < 0;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private void receipt(Path file, String result, OrgAccess.@Nullable StaleWhy why)
            throws IOException {
        final Path staged =
                Files.createTempFile(
                        file.getParent(),
                        ".refresh-",
                        ".json",
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
        try {
            final Map<String, @Nullable Object> written = new java.util.LinkedHashMap<>();
            written.put("repository", repository);
            written.put("after", after);
            written.put("attempted_at", why == null ? Instant.now().toString() : why.at());
            written.put("outcome", result);
            if (why != null) {
                written.put("cause", why.cause());
                written.put("said", why.said());
            }
            Files.writeString(staged, Json.write(written));
            Files.move(
                    staged,
                    file,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static Map<String, @Nullable Object> outcome(String result) {
        return Map.of("outcome", result);
    }

    private static Refused failed() {
        return new Refused(
                Refused.CANNOT_SAY,
                "the organization refresh did not complete; the display stays stale. Run porelo org --refresh to try again",
                null);
    }

    @Override
    void text(Map<String, @Nullable Object> answer) {
        line("Organization refresh: " + answer.get("outcome"));
    }
}
