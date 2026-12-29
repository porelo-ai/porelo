package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.organization.OrganizationQuestions.SigningKey;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.jspecify.annotations.Nullable;

/** Owns an unread project fetch while its organization is checked. */
final class ProjectShowFetch implements AutoCloseable {
    @FunctionalInterface
    interface Opening {
        ProjectFiles.Fetched fetch() throws IOException;
    }

    private final CompletableFuture<ProjectFiles.Fetched> fetched = new CompletableFuture<>();
    private final Thread worker;
    private boolean closed;
    private final long deadline;
    private final Instant began;

    ProjectShowFetch(Opening opening) {
        this(opening, Duration.ofMinutes(10));
    }

    ProjectShowFetch(Opening opening, Duration limit) {
        began = Instant.now();
        deadline = System.nanoTime() + limit.toNanos();
        worker =
                Thread.ofVirtual()
                        .unstarted(
                                RunningTelemetry.carried(
                                        () -> {
                                            try {
                                                fetched.complete(opening.fetch());
                                            } catch (IOException | RuntimeException | Error ex) {
                                                fetched.completeExceptionally(ex);
                                            }
                                        }));
        worker.start();
    }

    Instant began() {
        return began;
    }

    ProjectFiles.@Nullable Read read(List<SigningKey> keys) throws IOException {
        if (closed) throw new IllegalStateException("the early fetch is closed");
        CalledOff.check();
        final ProjectFiles.Fetched copy;
        try {
            copy = fetched.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new CalledOff(ex);
        } catch (TimeoutException ex) {
            close();
            return null;
        } catch (ExecutionException ex) {
            final Throwable cause = ex.getCause();
            if (cause instanceof Error error) throw error;
            CalledOff.passOn(ex);
            close();
            return null;
        }
        final ProjectFiles.Read read = copy.judge(keys);
        CalledOff.check();
        if (ProjectFiles.READ.equals(read.state())) return read;
        // The repository may have moved on since: only a copy fetched after the check is refused.
        close();
        return null;
    }

    @Override
    public void close() throws IOException {
        if (closed) return;
        closed = true;
        worker.interrupt();
        boolean interrupted = Thread.interrupted();
        try {
            while (worker.isAlive()) {
                try {
                    worker.join();
                } catch (InterruptedException ex) {
                    interrupted = true;
                    worker.interrupt();
                }
            }
            if (!fetched.isCompletedExceptionally()) fetched.join().close();
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
