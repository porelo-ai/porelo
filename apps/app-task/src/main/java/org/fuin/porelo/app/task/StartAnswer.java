package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.certify.RemoteStart;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * What a detached start answers a program under {@code --json} on standard output: one JSON object,
 * the started task's or the refusal's, and never a second one. A refusal object names the refusal
 * ({@code refused}), its exit code ({@code exit}), its lines without Porelo's prefix ({@code
 * detail}), for {@link StartRefusal#AGENT_REFUSED} only the provider the start named ({@code
 * provider}), and for {@link StartRefusal#COMMAND_FAILED} only the task that stands ({@code task}).
 */
final class StartAnswer implements RemoteStart.Answer {

    private final PrintWriter out;

    private final @Nullable String provider;

    /** Set by the one answer, whichever thread gives it first. */
    private final java.util.concurrent.atomic.AtomicBoolean given =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * Answers on a writer.
     *
     * @param out Standard output, which holds the one answer alone.
     * @param provider The provider the start named, or {@code null} when it named none.
     */
    StartAnswer(final PrintWriter out, final @Nullable String provider) {
        this.out = out;
        this.provider = provider;
    }

    /**
     * Whether the one answer was given.
     *
     * @return {@code true} once it was.
     */
    boolean given() {
        return given.get();
    }

    /**
     * Answers a started task, unless an answer was given.
     *
     * @param started Its fields, in their order.
     */
    void started(final Map<String, Object> started) {
        line(Json.write(started));
    }

    /**
     * Answers a refusal, unless an answer was given.
     *
     * @param reason Why.
     * @param exit The exit code the start answers.
     * @param lines The lines a person reads about it, with or without Porelo's prefix.
     */
    void refused(final StartRefusal reason, final int exit, final List<String> lines) {
        line(Json.write(refusal(reason, exit, lines, provider)));
    }

    /**
     * Answers an agent's run that ended otherwise than well, unless an answer was given.
     *
     * @param container The task's container, which stands.
     * @param exit The exit code the start answers.
     * @param lines The lines a person reads about it.
     */
    void ranBadly(final String container, final int exit, final List<String> lines) {
        final Map<String, Object> answer =
                refusal(StartRefusal.COMMAND_FAILED, exit, lines, provider);
        // The task stands after its run failed; a program finds it by this name alone.
        answer.put("task", container);
        line(Json.write(answer));
    }

    @Override
    public void refused(
            final RemoteStart.Refusal reason, final int exit, final List<String> lines) {
        refused(
                switch (reason) {
                    case HOST_KEY_MISMATCH -> StartRefusal.HOST_KEY_MISMATCH;
                    case HOST_NOT_CERTIFIED -> StartRefusal.HOST_NOT_CERTIFIED;
                    case HOST_ANSWER_UNREADABLE -> StartRefusal.HOST_ANSWER_UNREADABLE;
                },
                exit,
                lines);
    }

    @Override
    public boolean reads(final String line, final int exit) {
        return agrees(line, exit);
    }

    /**
     * Passes on an answer as it came, unless an answer was given: a host's own, read whole.
     *
     * @param answer One JSON object on one line.
     */
    @Override
    public void passed(final String answer) {
        line(answer);
    }

    private void line(final String text) {
        if (!given.compareAndSet(false, true)) {
            return;
        }
        synchronized (out) {
            out.println(text);
            out.flush();
        }
    }

    /**
     * The refusal object.
     *
     * @param reason Why.
     * @param exit The exit code.
     * @param lines Its lines; Porelo's prefix is taken off each that has it.
     * @param provider The provider the start named, given for {@link StartRefusal#AGENT_REFUSED}
     *     only.
     * @return Its fields, in their order.
     */
    static Map<String, Object> refusal(
            final StartRefusal reason,
            final int exit,
            final List<String> lines,
            final @Nullable String provider) {
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("refused", reason.name());
        answer.put("exit", exit);
        final List<String> detail = new ArrayList<>(lines.size());
        for (final String line : lines) {
            detail.add(
                    line.startsWith(StartLines.PREFIX)
                            ? line.substring(StartLines.PREFIX.length())
                            : line);
        }
        answer.put("detail", detail);
        if (reason == StartRefusal.AGENT_REFUSED && provider != null) {
            answer.put("provider", provider);
        }
        return answer;
    }

    /**
     * Whether a line is one answer a start gives under {@code --json} and agrees with the exit code
     * the start ended with: a started task's object with 0, a refusal's with the non-zero code its
     * {@code exit} names.
     *
     * @param line The line.
     * @param exit The start's exit code.
     * @return {@code true} for one that reads and agrees.
     */
    static boolean agrees(final String line, final int exit) {
        final Map<?, ?> read = kind(line);
        if (read == null) {
            return false;
        }
        if (!read.containsKey("refused")) {
            return exit == 0;
        }
        return exit != 0 && read.get("exit") instanceof Number number && number.longValue() == exit;
    }

    /** The answer a line holds, a started task's or a refusal's, or {@code null}. */
    private static @Nullable Map<?, ?> kind(final String line) {
        final Object read;
        try {
            read = Json.parseExact(line);
        } catch (org.fuin.porelo.contracts.base.JsonException ex) {
            return null;
        }
        if (!(read instanceof Map<?, ?> map)) {
            return null;
        }
        final boolean started =
                map.get("task") instanceof String
                        && map.get("mode") instanceof String
                        && map.get("noAgent") instanceof Boolean;
        final boolean refusal =
                map.get("refused") instanceof String
                        && map.get("exit") instanceof Number
                        && map.get("detail") instanceof List<?>;
        return started != refusal ? map : null;
    }
}
