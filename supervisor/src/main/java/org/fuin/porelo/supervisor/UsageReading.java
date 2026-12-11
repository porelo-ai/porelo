package org.fuin.porelo.supervisor;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AnswerUsage;
import org.jspecify.annotations.Nullable;

/**
 * Bounded, disposable observation of one answer, with no effect on the relay.
 *
 * <p>Frames what the proxy saw - the event blocks of a stream, or the whole body - and hands it to
 * the task's agent adapter, which alone knows the provider's format. What stays here is the
 * framing, the bounds and how the answer ended.
 */
final class UsageReading {
    static final int LIMIT = VaultProxy.USAGE_LIMIT;

    /** The most one streamed answer's event blocks hold in all, in bytes. */
    static final int ANSWER_LIMIT = VaultProxy.USAGE_ANSWER_LIMIT;

    /**
     * The most one call to the adapter may carry, encoded, in bytes: the interface's message limit
     * less a margin for the call's other members and the reply.
     */
    static final int CALL_LIMIT =
            org.fuin.porelo.wire.varlink.VarlinkConnection.MAX_MESSAGE - 256 * 1024;

    private final String adapter;
    private final String target;
    private final byte[] request;
    private final boolean asked;
    private final @Nullable UsageReader reader;
    private final List<String> declared;
    private Map<String, String> answered = Map.of();
    private final java.util.function.Consumer<String> log;
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private final List<String> events = new ArrayList<>();
    private int held;
    private boolean stream;
    private boolean framed;
    private boolean failed;
    private boolean error;
    private boolean carriage;
    private int lineBytes;
    private int status;
    private final String time = Instant.now().toString();
    private LimitSaid limitSaid = LimitSaid.NOTHING;
    private @Nullable String limitResets;
    private @Nullable String limitModel;

    /** What an ended answer said of the agent's usage limit. */
    enum LimitSaid {
        /** The adapter read the limit reached. */
        REACHED,
        /**
         * A positive answer: status 2xx, read whole by the adapter, complete, without an error and
         * without a limit.
         */
        POSITIVE,
        /** Nothing: no reading, a failed or aborted answer, or one the adapter does not read. */
        NOTHING
    }

    /**
     * Starts the observation of one answer.
     *
     * @param adapter The task's agent, as a warning names its adapter.
     * @param target The request's path and query, as the adapter is shown it.
     * @param request The request body as sent upstream, decoded; empty when it was not read.
     * @param asked Whether the request was rewritten to ask for its usage.
     * @param reader The task's agent adapter, or {@code null} when it cannot read usage.
     * @param declared The response headers the agent's definition declares, in lower case; only
     *     these reach the adapter.
     * @param log Where the one warning about a failed reading is said.
     */
    UsageReading(
            String adapter,
            String target,
            byte[] request,
            boolean asked,
            @Nullable UsageReader reader,
            List<String> declared,
            java.util.function.Consumer<String> log) {
        this.adapter = adapter;
        this.target = target;
        this.request = request;
        this.asked = asked;
        this.reader = reader;
        this.declared = List.copyOf(declared);
        this.log = log;
    }

    void start(boolean events, int code) {
        stream |= events;
        status = code;
        error |= code < 200 || code >= 300;
    }

    /**
     * Keeps the answer's headers the agent declared, and no other: a header the definition does not
     * name never reaches the adapter. A header given more than once is joined by {@code ", "}.
     *
     * @param all Every response header, by name as received.
     */
    void headers(Map<String, List<String>> all) {
        final Map<String, String> kept = new LinkedHashMap<>();
        for (final Map.Entry<String, List<String>> header : all.entrySet()) {
            final String name = header.getKey().toLowerCase(java.util.Locale.ROOT);
            if (declared.contains(name) && !header.getValue().isEmpty()) {
                kept.merge(name, String.join(", ", header.getValue()), (a, b) -> a + ", " + b);
            }
        }
        answered = Map.copyOf(kept);
    }

    /** Marks an answer the agent never got, whatever the provider's status said. */
    void withhold() {
        error = true;
    }

    void invalidate() {
        failed = true;
        buffer.reset();
        events.clear();
    }

    void accept(byte[] bytes, int length) {
        if (failed) return;
        if (!framed) {
            if (length > LIMIT - buffer.size()) {
                invalidate();
                return;
            }
            buffer.write(bytes, 0, length);
            final byte[] first = buffer.toByteArray();
            if (!stream && VaultProxy.undecided(first)) return;
            // A streamed answer can be labeled JSON; its opening, not the label, shows it.
            stream |= VaultProxy.opensAsEvents(first);
            framed = true;
            buffer.reset();
            acceptFramed(first, first.length);
            return;
        }
        acceptFramed(bytes, length);
    }

    private void acceptFramed(byte[] bytes, int length) {
        try {
            for (int i = 0; i < length && !failed; i++) {
                final int b = bytes[i] & 255;
                if (stream && (b == '\r' || b == '\n')) {
                    if (b == '\n' && carriage) {
                        carriage = false;
                        continue;
                    }
                    carriage = b == '\r';
                    if (lineBytes == 0) {
                        event();
                    } else {
                        if (buffer.size() >= LIMIT) {
                            invalidate();
                            return;
                        }
                        buffer.write('\n');
                        lineBytes = 0;
                    }
                } else {
                    carriage = false;
                    if (buffer.size() >= LIMIT) {
                        invalidate();
                        return;
                    }
                    buffer.write(b);
                    lineBytes++;
                }
            }
        } catch (RuntimeException | StackOverflowError ex) {
            invalidate();
        }
    }

    /** Closes the event block read so far: its lines as received, without the blank line. */
    private void event() {
        String text = buffer.toString(StandardCharsets.UTF_8);
        if (text.endsWith("\n")) {
            // The last line's own terminator, not part of the block.
            text = text.substring(0, text.length() - 1);
        }
        buffer.reset();
        lineBytes = 0;
        if (text.isEmpty()) {
            return;
        }
        held += text.getBytes(StandardCharsets.UTF_8).length;
        if (held > ANSWER_LIMIT) {
            invalidate();
            return;
        }
        events.add(text);
    }

    /**
     * Ends the observation and asks the adapter.
     *
     * @param closedBy Who ended the answer early, or {@code null} when it ended by itself.
     * @return The usage line, from the adapter's record and what porelo itself saw.
     */
    Map<String, Object> finish(@Nullable String closedBy) {
        AnswerUsage usage = null;
        if (stream && !failed && buffer.size() > 0) {
            // A stream that ended without its closing blank line: the last block still counts.
            event();
        }
        if (!failed && reader != null) {
            final List<String> blocks =
                    stream ? List.copyOf(events) : List.of(buffer.toString(StandardCharsets.UTF_8));
            String asking = new String(request, StandardCharsets.UTF_8);
            long size = encoded(target) + 64;
            for (final Map.Entry<String, String> header : answered.entrySet()) {
                size += encoded(header.getKey()) + encoded(header.getValue()) + 8;
            }
            for (final String block : blocks) {
                size += encoded(block) + 4;
            }
            if (size > CALL_LIMIT) {
                log.accept(
                        "usage -> unknown: the answer is too large to hand to the agent adapter "
                                + adapter);
            } else {
                if (size + encoded(asking) > CALL_LIMIT) {
                    // Never a cut body: the adapter reads what it can without it.
                    asking = "";
                }
                try {
                    usage = reader.read(target, asking, stream, blocks, status, answered);
                } catch (RuntimeException | StackOverflowError ex) {
                    // One line, without the exception's words, which may hold the answer's bytes.
                    log.accept(
                            "usage -> unknown: the agent adapter "
                                    + adapter
                                    + " gave no usable answer to read-usage");
                }
            }
        }
        final boolean failedAnswer = error || usage != null && usage.error();
        final boolean complete = usage == null || usage.complete();
        final String end =
                failedAnswer ? "error" : closedBy != null || !complete ? "aborted" : "complete";
        final Map<String, Object> line = new LinkedHashMap<>();
        line.put("time", time);
        line.put("format", usage == null ? null : usage.format());
        line.put("model_asked", usage == null ? null : usage.modelAsked());
        line.put("model_answered", usage == null ? null : usage.modelAnswered());
        line.put("input", usage == null ? null : usage.input());
        line.put("cache_read", usage == null ? null : usage.cacheRead());
        line.put("cache_write", usage == null ? null : usage.cacheWrite());
        line.put("output", usage == null ? null : usage.output());
        line.put("reasoning", usage == null ? null : usage.reasoning());
        line.put("reported", usage == null ? null : reported(usage));
        line.put("asked", asked);
        line.put("tools", usage == null ? Map.of() : new LinkedHashMap<>(usage.tools()));
        line.put(
                "reported_cost",
                usage == null ? Map.of() : new LinkedHashMap<>(usage.reportedCost()));
        line.put("finish_reason", usage == null ? null : usage.finishReason());
        line.put("end", end);
        line.put(
                "closed_by",
                end.equals("aborted") ? closedBy == null ? "provider" : closedBy : null);
        line.put("status", status);
        limitModel = usage == null ? null : usage.modelAsked();
        if (usage != null && Boolean.TRUE.equals(usage.limitReached())) {
            limitSaid = LimitSaid.REACHED;
            limitResets = usage.limitResets();
        } else if (usage != null
                && !failed
                && end.equals("complete")
                && status >= 200
                && status < 300) {
            limitSaid = LimitSaid.POSITIVE;
        }
        return line;
    }

    /**
     * @return What the ended answer said of the agent's usage limit; {@link LimitSaid#NOTHING}
     *     before {@link #finish}.
     */
    LimitSaid limitSaid() {
        return limitSaid;
    }

    /**
     * @return The reset time the adapter read with a reached limit, or {@code null}.
     */
    @Nullable String limitResets() {
        return limitResets;
    }

    /**
     * @return The model the request asked, as the adapter read it, or {@code null}.
     */
    @Nullable String limitModel() {
        return limitModel;
    }

    /**
     * Says one line where a failed reading is said, the agent adapter named.
     *
     * @param what What failed, without any of the answer's words.
     */
    void say(String what) {
        log.accept(what + " for the agent adapter " + adapter);
    }

    /**
     * @return When the answer's observation began, before its request went upstream.
     */
    Instant began() {
        return Instant.parse(time);
    }

    /**
     * The bytes a text takes in a call, counting every escape and every non-ASCII character at the
     * most they can take, so the sum is never below the real size.
     */
    static long encoded(String text) {
        long size = 0;
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            size += c < 0x20 || c == '"' || c == '\\' ? 6 : c < 0x80 ? 1 : 6;
        }
        return size;
    }

    /** The kinds the format carries, named as the line's own fields are. */
    private static List<String> reported(AnswerUsage usage) {
        return usage.reported().stream()
                .map(
                        kind ->
                                switch (kind) {
                                    case "cacheRead" -> "cache_read";
                                    case "cacheWrite" -> "cache_write";
                                    default -> kind;
                                })
                .toList();
    }
}
