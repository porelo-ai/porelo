package org.fuin.porelo.app.task;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.core.process.CalledOff;
import org.jspecify.annotations.Nullable;

/**
 * One start this process makes, on the thread that began it, and its record. It ends once: when its
 * task is handed over, or when its caller closes it.
 *
 * <p>A record that cannot be written stops no start: it is said once, and the start goes on
 * unlisted.
 */
public final class StartUnderWay implements StartSteps.Listed, AutoCloseable {

    /** What a step waits on in words of Porelo's own, which hold no secret. */
    private static final Set<String> OWN_WORDS = Set.of("", "podman build");

    /** Why a start ended without its task. */
    private record Why(
            String reason,
            int exitCode,
            List<String> detail,
            StartEntry.@Nullable Refusal refusal) {}

    private final StartsUnderWay starts;

    private final String id;

    private final Thread thread = Thread.currentThread();

    /** The start as last written; {@code null} until it is accepted. */
    private @Nullable StartEntry entry;

    private @Nullable Why why;

    private @Nullable String leftOver;

    private boolean ended;

    private boolean settled;

    private boolean calledOff;

    private boolean stopped;

    private boolean warned;

    /** Texts taken through what withholds secrets already: opening a vault takes its time. */
    private final Map<String, String> withheld = new LinkedHashMap<>();

    /** The step this start is in before it says one. */
    private final StartStep begins;

    StartUnderWay(final StartsUnderWay starts, final String id, final StartStep.Step first) {
        this.starts = starts;
        this.id = id;
        this.begins = new StartStep(first, StartStep.State.STARTED, "", "", "");
    }

    /**
     * Returns what names this start.
     *
     * @return The id.
     */
    @Override
    public String id() {
        return id;
    }

    /**
     * Says what is started: at its beginning, once more of it is known, and when the person
     * answered a refusal and it begins again. A failure said before is none any more.
     *
     * @param described What is started.
     */
    public synchronized void accepted(final StartEntry.Described described) {
        if (ended) {
            return;
        }
        final boolean again = why != null;
        why = null;
        reopen();
        final StartEntry before = entry;
        final StartEntry.Described listed =
                new StartEntry.Described(
                        said(described.project()),
                        said(described.task()),
                        shown(described.readable()),
                        said(described.agent()),
                        described.mode(),
                        described.callerKey());
        if (before != null && !again && before.described().equals(listed)) {
            return;
        }
        try {
            final String process =
                    before == null ? starts.parts().processes().own() : before.processStart();
            entry =
                    starts.accept(
                            number ->
                                    before == null
                                            ? first(number, process, listed)
                                            : with(before, listed, again));
        } catch (final IOException | RuntimeException ex) {
            warn(ex);
        }
        if (before == null && entry != null) {
            Thread.ofPlatform().daemon().name("porelo-start-asked").start(this::listen);
        }
    }

    private StartEntry first(
            final long number, final String process, final StartEntry.Described described) {
        return new StartEntry(
                id,
                number,
                ProcessHandle.current().pid(),
                process,
                described,
                "",
                starts.parts().clock().instant(),
                StartEntry.State.STARTING,
                begins,
                null,
                null,
                0,
                null,
                0,
                null,
                List.of(),
                null,
                null,
                null,
                null);
    }

    /** The same start with more known of it, or begun again: its place in the order stays. */
    private StartEntry with(
            final StartEntry before, final StartEntry.Described described, final boolean again) {
        return changed(
                before,
                before.number(),
                described,
                before.container(),
                again ? begins : before.step(),
                null,
                null,
                before.progress(),
                again ? null : before.endsAt(),
                again ? 0 : before.laterSeconds());
    }

    private static StartEntry changed(
            final StartEntry before,
            final long number,
            final StartEntry.Described described,
            final String container,
            final @Nullable StartStep step,
            final @Nullable Integer done,
            final @Nullable Integer of,
            final double progress,
            final @Nullable Instant endsAt,
            final long laterSeconds) {
        return new StartEntry(
                before.id(),
                number,
                before.pid(),
                before.processStart(),
                described,
                container,
                before.startedAt(),
                before.state(),
                step,
                done,
                of,
                progress,
                endsAt,
                laterSeconds,
                null,
                List.of(),
                null,
                null,
                null,
                null);
    }

    /** Waits, until the start is over, for somebody who asks that it ends. */
    private void listen() {
        try {
            while (!hasEnded()) {
                if (starts.asked(id)) {
                    callOff();
                }
                Thread.sleep(starts.parts().limits().polling(StartsUnderWay.LOOK));
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private synchronized boolean hasEnded() {
        return ended;
    }

    /** Interrupts the start, unless it settled, ended or was called off before. */
    synchronized void callOff() {
        if (!settled && !ended && !calledOff) {
            calledOff = true;
            thread.interrupt();
        }
    }

    /** {@inheritDoc} */
    @Override
    public synchronized boolean calledOff() {
        return calledOff;
    }

    /** Ends the start here when it was called off, where no wait heard the interrupt. */
    public void endIfCalledOff() {
        if (calledOff()) {
            throw new CalledOff(null);
        }
    }

    /** {@inheritDoc} */
    @Override
    public synchronized boolean settle() {
        if (!settled) {
            settled = true;
            if (calledOff) {
                Thread.interrupted();
            }
        }
        return calledOff;
    }

    /** {@inheritDoc} */
    @Override
    public synchronized boolean settled() {
        return settled;
    }

    /** {@inheritDoc} */
    @Override
    public synchronized void reopen() {
        if (!calledOff) {
            settled = false;
        }
    }

    /** {@inheritDoc} */
    @Override
    public synchronized void step(final StartStep step) {
        final StartEntry now = entry;
        if (ended || now == null) {
            return;
        }
        final StartStep said =
                new StartStep(
                        step.step(),
                        step.state(),
                        said(step.text()),
                        said(step.waitingOn()),
                        said(step.cause()),
                        step.container(),
                        said(step.directory()));
        save(
                changed(
                        now,
                        now.number(),
                        now.described(),
                        now.container(),
                        said,
                        null,
                        null,
                        now.progress(),
                        now.endsAt(),
                        now.laterSeconds()));
    }

    /** {@inheritDoc} */
    @Override
    public synchronized void counted(final int done, final int of) {
        final StartEntry now = entry;
        if (ended || now == null) {
            return;
        }
        save(
                changed(
                        now,
                        now.number(),
                        now.described(),
                        now.container(),
                        now.step(),
                        done,
                        of,
                        now.progress(),
                        now.endsAt(),
                        now.laterSeconds()));
    }

    /** {@inheritDoc} */
    @Override
    public synchronized void measured(
            final double share, final @Nullable Long secondsLeft, final long laterSeconds) {
        final StartEntry now = entry;
        if (ended || now == null) {
            return;
        }
        save(
                changed(
                        now,
                        now.number(),
                        now.described(),
                        now.container(),
                        now.step(),
                        now.done(),
                        now.of(),
                        // Never back, and a share that is no number changes nothing.
                        share > now.progress() ? Math.min(1, share) : now.progress(),
                        secondsLeft == null
                                ? null
                                : starts.parts()
                                        .clock()
                                        .instant()
                                        .plusSeconds(Math.max(0, secondsLeft)),
                        secondsLeft == null ? 0 : Math.max(0, laterSeconds)));
    }

    /** {@inheritDoc} */
    @Override
    public synchronized void named(final String task) {
        final StartEntry now = entry;
        if (ended || now == null) {
            return;
        }
        final StartEntry.Described before = now.described();
        // As at its acceptance: the failure of an earlier start of the same task goes.
        final StartEntry next =
                changed(
                        now,
                        now.number(),
                        new StartEntry.Described(
                                before.project(),
                                said(task),
                                before.readable(),
                                before.agent(),
                                before.mode(),
                                before.callerKey()),
                        now.container(),
                        now.step(),
                        now.done(),
                        now.of(),
                        now.progress(),
                        now.endsAt(),
                        now.laterSeconds());
        entry = next;
        try {
            starts.accept(number -> next);
        } catch (final IOException | RuntimeException ex) {
            warn(ex);
        }
    }

    /** {@inheritDoc} */
    @Override
    public synchronized void container(final String name) {
        final StartEntry now = entry;
        if (ended || now == null || now.container().equals(name)) {
            return;
        }
        save(
                changed(
                        now,
                        now.number(),
                        now.described(),
                        name,
                        now.step(),
                        now.done(),
                        now.of(),
                        now.progress(),
                        now.endsAt(),
                        now.laterSeconds()));
    }

    /** {@inheritDoc} */
    @Override
    public void failed(final String reason, final int exitCode, final List<String> detail) {
        failed(reason, exitCode, detail, null);
    }

    /**
     * Keeps why the start fails, for its end; what is said last counts.
     *
     * @param reason The contract's word.
     * @param exitCode Its exit code.
     * @param detail The lines that say why.
     * @param refusal The named error it was refused with, or {@code null}.
     */
    public synchronized void failed(
            final String reason,
            final int exitCode,
            final List<String> detail,
            final StartEntry.@Nullable Refusal refusal) {
        why = new Why(reason, exitCode, List.copyOf(detail), refusal);
    }

    /**
     * Keeps the named error the start was refused with, beside the reason said for it before, or as
     * a start that failed where none was.
     *
     * @param name The error's name.
     * @param parameters Its parameters.
     * @param detail What is said where no reason was: the error's own words.
     */
    public synchronized void refused(
            final String name,
            final Map<String, @Nullable Object> parameters,
            final String detail) {
        final Why before = why;
        final StartEntry.Refusal refusal =
                new StartEntry.Refusal(name, new LinkedHashMap<>(parameters));
        why =
                before == null
                        ? new Why(
                                StartRefusal.START_FAILED.word(),
                                StartRefusal.START_FAILED.exitCode(),
                                List.of(detail),
                                refusal)
                        : new Why(before.reason(), before.exitCode(), before.detail(), refusal);
    }

    /**
     * Keeps what broke the start off, where nothing said why before.
     *
     * @param failure What ended it.
     */
    public synchronized void broke(final Throwable failure) {
        if (why == null) {
            failed(
                    StartRefusal.START_FAILED.word(),
                    StartRefusal.START_FAILED.exitCode(),
                    List.of(Objects.requireNonNullElse(failure.getMessage(), failure.toString())));
        }
    }

    /** {@inheritDoc} */
    @Override
    public synchronized void stopped() {
        stopped = true;
    }

    /** {@inheritDoc} */
    @Override
    public synchronized void leftOver(final String what) {
        final String before = leftOver;
        leftOver = before == null ? what : before + "\n" + what;
    }

    /** {@inheritDoc} */
    @Override
    public synchronized boolean handedOver() {
        if (ended) {
            return true;
        }
        if (calledOff) {
            return false;
        }
        settled = true;
        end(StartEntry.State.SUCCEEDED, null, List.of(), null, 0);
        return true;
    }

    /** Ends the start where its task was not handed over; nothing for one that has ended. */
    public synchronized void over() {
        if (ended) {
            return;
        }
        final boolean called = settle();
        final Why said = why;
        final String left = leftOver;
        if ((called || stopped) && left == null) {
            end(
                    StartEntry.State.STOPPED,
                    StartRefusal.START_STOPPED.word(),
                    List.of(),
                    null,
                    StartRefusal.START_STOPPED.exitCode());
        } else if (called || stopped) {
            end(
                    StartEntry.State.FAILED,
                    StartRefusal.START_STOPPED.word(),
                    List.of(Objects.requireNonNull(left, "what is left was said")),
                    null,
                    StartRefusal.START_STOPPED.exitCode());
        } else if (said == null) {
            end(
                    StartEntry.State.FAILED,
                    StartRefusal.START_FAILED.word(),
                    List.of("the start ended without its task"),
                    null,
                    StartRefusal.START_FAILED.exitCode());
        } else {
            end(
                    StartEntry.State.FAILED,
                    said.reason(),
                    said.detail(),
                    said.refusal(),
                    said.exitCode());
        }
    }

    /** {@inheritDoc} As {@link #over}. */
    @Override
    public void close() {
        over();
    }

    private void end(
            final StartEntry.State state,
            final @Nullable String reason,
            final List<String> detail,
            final StartEntry.@Nullable Refusal refusal,
            final int exitCode) {
        ended = true;
        final StartEntry now = entry;
        if (now == null) {
            return;
        }
        final Instant at = starts.parts().clock().instant();
        // Masked as one text, since a key block spans lines.
        final List<String> lines =
                detail.isEmpty() ? detail : said(String.join("\n", detail)).lines().toList();
        final StartEntry last =
                now.ended(
                        state,
                        at,
                        reason,
                        lines,
                        refusal == null
                                ? null
                                : new StartEntry.Refusal(
                                        refusal.name(), said(refusal.parameters())),
                        exitCode);
        entry = last;
        try {
            starts.end(last);
        } catch (final IOException | RuntimeException ex) {
            warn(ex);
        }
    }

    /** A readable name as its caller gave it, unless it holds a value of the vault. */
    private String shown(final String readable) {
        final String without = said(readable);
        return without.equals(HelperLogEnd.withheld(readable, List.of())) ? readable : without;
    }

    private String said(final String text) {
        return OWN_WORDS.contains(text)
                ? text
                : withheld.computeIfAbsent(
                        text, raw -> starts.parts().withholding().get().apply(raw));
    }

    private Map<String, @Nullable Object> said(final Map<?, ?> values) {
        final UnaryOperator<String> without = starts.parts().withholding().get();
        final Map<String, @Nullable Object> all = new LinkedHashMap<>();
        values.forEach((name, value) -> all.put(String.valueOf(name), said(without, value)));
        return all;
    }

    private static @Nullable Object said(
            final UnaryOperator<String> without, final @Nullable Object value) {
        return switch (value) {
            case null -> null;
            case String text -> without.apply(text);
            case List<?> items -> items.stream().map(item -> said(without, item)).toList();
            case Map<?, ?> members -> {
                final Map<String, @Nullable Object> all = new LinkedHashMap<>();
                members.forEach(
                        (name, member) -> all.put(String.valueOf(name), said(without, member)));
                yield all;
            }
            default -> value;
        };
    }

    private void save(final StartEntry next) {
        entry = next;
        try {
            starts.save(next);
        } catch (final IOException | RuntimeException ex) {
            warn(ex);
        }
    }

    private void warn(final Exception failure) {
        if (!warned) {
            warned = true;
            starts.parts()
                    .warnings()
                    .println(
                            "porelo: warning: cannot record the start: "
                                    + StartStep.cleanCause(
                                            Objects.requireNonNullElse(
                                                    failure.getMessage(),
                                                    failure.getClass().getSimpleName())));
            starts.parts().warnings().flush();
        }
    }
}
