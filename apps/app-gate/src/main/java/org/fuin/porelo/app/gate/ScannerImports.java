package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.review.ScannerBounds;
import org.fuin.porelo.gate.review.Completeness;
import org.fuin.porelo.gate.review.ProfileRefused;
import org.fuin.porelo.gate.review.ProfileTranslator;
import org.fuin.porelo.gate.review.ScannerImportJournal;
import org.fuin.porelo.gate.review.ScannerImportState;
import org.fuin.porelo.gate.review.ScannerPage;
import org.fuin.porelo.gate.review.ScannerRead;
import org.fuin.porelo.gate.review.ScannerRefused;
import org.fuin.porelo.gate.review.ScannerTarget;
import org.jspecify.annotations.Nullable;

/**
 * Blocking scanner intake for a caller-owned background thread. One service owns its journal and
 * serializes imports. It has no daemon wiring, executor, or admission queue. Closing cancels the
 * active child; the caller joins its own thread to observe the recorded terminal outcome.
 */
public final class ScannerImports implements AutoCloseable {
    private final ScannerImportJournal journal;
    private final Supplier<ScannerImportRun> workers;
    private final TargetCheck targets;
    private final boolean owned;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile boolean closed;
    private @Nullable ScannerImportRun running;

    @FunctionalInterface
    interface TargetCheck {
        void verify(ScannerTarget target) throws IOException;
    }

    /** Opens and recovers an exclusively owned state root before admitting any imports. */
    public ScannerImports(Path root) throws IOException {
        this(new ScannerImportJournal(root), ScannerImportRun::new, ScannerTargets::verify, true);
        try {
            journal.recover();
        } catch (IOException | RuntimeException ex) {
            journal.close();
            throw ex;
        }
    }

    /** A test's service over a journal the test owns and closes. */
    ScannerImports(
            ScannerImportJournal journal, Supplier<ScannerImportRun> workers, TargetCheck targets) {
        this(journal, workers, targets, false);
    }

    private ScannerImports(
            ScannerImportJournal journal,
            Supplier<ScannerImportRun> workers,
            TargetCheck targets,
            boolean owned) {
        this.journal = journal;
        this.workers = workers;
        this.targets = targets;
        this.owned = owned;
    }

    /**
     * Imports one report, closing its stream on every outcome. The stream must unblock when closed.
     * The root/pin association must come from host-owned state, never the report. Invoke on a
     * non-request thread and retain this service as the journal's sole owner.
     *
     * @param target The recorded scanner, pin and canonical repository root.
     * @param input The raw report, read only by the bounded pump/worker.
     * @return A committed complete or partial outcome, with no clearance authority. After a failed
     *     step the journal is read again, and an import it shows published is returned as such.
     * @throws IOException A failed import, with the reason the journal recorded; the journal
     *     records failure unless storage itself failed.
     */
    public ScannerImportState importReport(ScannerTarget target, InputStream input)
            throws IOException {
        boolean acquired = false;
        boolean begun = false;
        try (input) {
            lock.lockInterruptibly();
            acquired = true;
            synchronized (this) {
                if (closed) {
                    throw new ScannerRefused("cancelled");
                }
            }
            journal.begin(target);
            begun = true;
            targets.verify(target);
            final ScannerImportRun worker = workers.get();
            synchronized (this) {
                if (closed) {
                    throw new ScannerRefused("cancelled");
                }
                running = worker;
            }
            final Staging staging = new Staging(target);
            worker.run(target, input, staging::accept);
            targets.verify(target);
            if (closed) {
                throw new ScannerRefused("cancelled");
            }
            journal.publish(target, staging.pages, new Sequence(target));
            return journal.state(target.id());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return settled(target, begun, "cancelled");
        } catch (IOException | RuntimeException ex) {
            return settled(target, begun, reason(ex));
        } finally {
            if (acquired) {
                synchronized (this) {
                    running = null;
                }
                lock.unlock();
            }
        }
    }

    /**
     * Reports what the journal holds after a failed step: a held import is recorded as failed, a
     * failed one is refused with the reason recorded, and one whose manifest moved before a later
     * step failed is published, so it is returned.
     */
    private ScannerImportState settled(ScannerTarget target, boolean begun, String reason)
            throws IOException {
        if (!begun) {
            throw new ScannerRefused(reason);
        }
        final ScannerImportState state = journal.state(target.id());
        if (state.status() == ScannerImportState.Status.HELD) {
            journal.finish(target, ScannerImportState.Status.FAILED, reason, 0);
            throw new ScannerRefused(reason);
        }
        if (state.status() == ScannerImportState.Status.FAILED) {
            throw new ScannerRefused(state.reason());
        }
        return state;
    }

    /** The fixed word a failure carries, from a refusal however it was wrapped. */
    private static String reason(Throwable failure) {
        if (failure instanceof ScannerRefused refused) {
            return Objects.requireNonNullElse(refused.getMessage(), "import-failed");
        }
        if (failure instanceof UncheckedIOException wrapped
                && wrapped.getCause() instanceof ScannerRefused refused) {
            return Objects.requireNonNullElse(refused.getMessage(), "import-failed");
        }
        return "import-failed";
    }

    /**
     * Cancels the running import and withholds every later publication; once it returns, the
     * cancelled import's outcome is recorded. A service that opened its journal releases it.
     */
    @Override
    public void close() throws IOException {
        final ScannerImportRun worker;
        synchronized (this) {
            closed = true;
            worker = running;
        }
        try {
            if (worker != null) {
                worker.close();
            }
        } finally {
            journal.withhold();
            // The import's own thread records its outcome before it lets go of the lock.
            lock.lock();
            try {
                if (owned) {
                    journal.close();
                }
            } finally {
                lock.unlock();
            }
        }
    }

    /** Each receipt validates one page and drops its translated result after staging the bytes. */
    private final class Staging {
        private final ScannerTarget target;
        private final ProfileTranslator translator = new ProfileTranslator();
        private int pages;

        private Staging(ScannerTarget target) {
            this.target = target;
        }

        private void accept(byte[] document) {
            try {
                if (closed) {
                    throw new ScannerRefused("cancelled");
                }
                final ScannerRead read = translator.readScanner(document, target);
                if (read.page().pageIndex() != pages
                        || pages >= ScannerBounds.PAGES
                        || read.completeness() == Completeness.FAILED) {
                    throw new ScannerRefused("sequence");
                }
                journal.stage(target.id(), pages++, document);
            } catch (ScannerRefused ex) {
                // Its own word, such as an out-of-order page's, reaches the recorded failure.
                throw new UncheckedIOException(ex);
            } catch (IOException | ProfileRefused ex) {
                throw new UncheckedIOException(new ScannerRefused("profile"));
            }
        }
    }

    /** Publication rereads each staged page, retaining counters and a result-index bitmap only. */
    private final class Sequence implements ScannerImportJournal.Publication {
        private final ScannerTarget target;
        private final ProfileTranslator translator = new ProfileTranslator();
        private int pages;
        private int pageCount = -1;
        private int runCount = -1;
        private int runIndex = -1;
        private int emitted;
        private int input;
        private int withheld;
        private int totalInput;
        private int found;
        private Completeness runCompleteness = Completeness.UNKNOWN;
        private final BitSet indexes = new BitSet();
        private boolean partial;

        private Sequence(ScannerTarget target) {
            this.target = target;
        }

        @Override
        public void validate(byte[] document) throws IOException {
            try {
                if (closed) {
                    throw new ScannerRefused("cancelled");
                }
                final ScannerRead read = translator.readScanner(document, target);
                final ScannerPage page = read.page();
                if (page.pageIndex() != pages
                        || pageCount != -1 && page.pageCount() != pageCount
                        || runCount != -1 && page.runCount() != runCount
                        || pages >= page.pageCount()
                        || read.completeness() == Completeness.FAILED) {
                    throw new ScannerRefused("sequence");
                }
                if (page.runIndex() != runIndex) {
                    if (page.runIndex() != runIndex + 1 || runIndex >= 0 && found != emitted) {
                        throw new ScannerRefused("sequence");
                    }
                    runIndex = page.runIndex();
                    emitted = page.emittedResults();
                    input = page.inputResults();
                    withheld = page.withheldResults();
                    runCompleteness = read.completeness();
                    totalInput += input;
                    if (totalInput > ScannerBounds.RESULTS) {
                        throw new ScannerRefused("sequence");
                    }
                    found = 0;
                    indexes.clear();
                }
                if (input != page.inputResults()
                        || emitted != page.emittedResults()
                        || withheld != page.withheldResults()
                        || runCompleteness != read.completeness()) {
                    throw new ScannerRefused("sequence");
                }
                for (final var finding : page.findings()) {
                    if (indexes.get(finding.resultIndex())) {
                        throw new ScannerRefused("sequence");
                    }
                    indexes.set(finding.resultIndex());
                    found++;
                }
                if (found > emitted) {
                    throw new ScannerRefused("sequence");
                }
                partial |= read.completeness() != Completeness.COMPLETE;
                pageCount = page.pageCount();
                runCount = page.runCount();
                pages++;
            } catch (ProfileRefused ex) {
                throw new ScannerRefused("profile");
            }
        }

        @Override
        public ScannerImportState.Status finish() throws ScannerRefused {
            if (closed) {
                throw new ScannerRefused("cancelled");
            }
            if (pages == 0 || pages != pageCount || runIndex + 1 != runCount || found != emitted) {
                throw new ScannerRefused("sequence");
            }
            return partial ? ScannerImportState.Status.PARTIAL : ScannerImportState.Status.COMPLETE;
        }
    }
}
