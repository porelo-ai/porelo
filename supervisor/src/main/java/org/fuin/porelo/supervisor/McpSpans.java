package org.fuin.porelo.supervisor;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.supervisor.VaultProxy.Route;
import org.fuin.porelo.telemetry.DurationMeasure;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.Telemetry;
import org.jspecify.annotations.Nullable;

/**
 * The spans of a task's MCP calls: one for each message that asks for something, in a trace of its
 * own, with the request to the server below it.
 *
 * <p><strong>Nothing the task or the server wrote is recorded.</strong> A method is the protocol's
 * and a tool is one the server listed or the grant names, or either is {@value #UNKNOWN}; an
 * argument, a result, an id and a session never reach this class's spans. The task's own trace and
 * the one its agent sends are linked and never a parent, so that no task hangs its work into
 * another's trace.
 */
public final class McpSpans {

    /** Stands for every method and tool that is not known. */
    static final String UNKNOWN = "unknown";

    /** The longest tool's name recorded, in characters. */
    static final int LONGEST = 128;

    /** The most tools of one server recorded by name; a list may change without end. */
    static final int MOST = 128;

    /** What a call failed with when its tool said so in its result. */
    private static final String TOOL_ERROR = "tool_error";

    /** The gateway's own status for a server without an answer it can pass on. */
    private static final String NO_ANSWER = "502";

    /** The methods of both revisions a task may send; a new one is unknown until it is here. */
    static final Set<String> METHODS =
            Set.of(
                    "initialize",
                    "ping",
                    "server/discover",
                    "logging/setLevel",
                    "tools/list",
                    "tools/call",
                    "resources/list",
                    "resources/templates/list",
                    "resources/read",
                    "resources/subscribe",
                    "resources/unsubscribe",
                    "prompts/list",
                    "prompts/get",
                    "completion/complete",
                    "subscriptions/listen",
                    "tasks/list",
                    "tasks/get",
                    "tasks/result",
                    "tasks/update",
                    "tasks/cancel",
                    "notifications/initialized",
                    "notifications/cancelled",
                    "notifications/progress",
                    "notifications/roots/list_changed",
                    "notifications/tasks/status");

    /** Records nothing. */
    static final McpSpans NONE = new McpSpans(Telemetry.off(), "", null);

    private final Telemetry telemetry;

    private final DurationMeasure duration;

    private final String task;

    private final @Nullable String trace;

    /** The tools recorded by name so far, by server. */
    private final Map<String, Set<String>> recorded = new ConcurrentHashMap<>();

    McpSpans(final Telemetry telemetry, final String task, final @Nullable String trace) {
        this.telemetry = telemetry;
        this.duration = telemetry.duration("mcp.client.operation.duration");
        this.task = task;
        this.trace = trace;
    }

    /**
     * Records the calls of one task with this process's telemetry.
     *
     * @param task The task's container name, as every other part of Porelo records it; empty for
     *     none.
     * @param trace The task's own trace as the text of a {@code traceparent}, linked by each call;
     *     {@code null} when the gateway was handed none.
     * @return The spans.
     */
    public static McpSpans of(final String task, final @Nullable String trace) {
        return new McpSpans(RunningTelemetry.current(), task, trace);
    }

    /**
     * Prepares the spans of one request.
     *
     * @param route Where it goes.
     * @param head Its head, read before the headers of a trace are taken off it.
     * @param listed Tells whether the server's last list held a tool.
     * @return The request's calls, none of them begun yet.
     */
    Calls calls(final Route route, final HttpHead head, final Predicate<String> listed) {
        return new Calls(
                VaultProxy.destination(route),
                head.method().equals("POST"),
                route.kind() == Route.Kind.MCP,
                head.value("traceparent"),
                tool -> listed.test(tool) || route.judge().names(tool));
    }

    private boolean counted(final String server, final String tool) {
        final Set<String> tools = recorded.computeIfAbsent(server, key -> new HashSet<>());
        synchronized (tools) {
            return tools.contains(tool) || tools.size() < MOST && tools.add(tool);
        }
    }

    /** The calls of one request; its own thread ends them, or the broker that closes meanwhile. */
    final class Calls implements AutoCloseable {

        /** One call. */
        private record Call(Span span, long begun, Map<String, String> said, boolean asks) {}

        private final String server;

        private final boolean posted;

        /** Whether each answer is read, so that a call without one has failed. */
        private final boolean answered;

        private final @Nullable String agents;

        private final Predicate<String> known;

        private final Map<McpMessage, Call> open = new IdentityHashMap<>();

        /** The call of a request no message was read of. */
        private @Nullable Call unread;

        private boolean read;

        private @Nullable Integer status;

        private Calls(
                final String server,
                final boolean posted,
                final boolean answered,
                final @Nullable String agents,
                final Predicate<String> known) {
            this.server = server;
            this.posted = posted;
            this.answered = answered;
            this.agents = agents;
            this.known = known;
        }

        /**
         * Begins a span for each message that asks for something, before anything is judged.
         *
         * @param messages The request's messages; none for one that could not be read.
         */
        synchronized void read(final List<McpMessage> messages) {
            read = true;
            if (messages.isEmpty() && posted) {
                unread = begin(null);
            }
            // The last begun is current: the request stands below the first call that goes on.
            for (final McpMessage each : messages.reversed()) {
                if (each.method() != null) {
                    open.put(each, begin(each));
                }
            }
        }

        private Call begin(final @Nullable McpMessage message) {
            final String asked = message == null ? null : message.method();
            final String method = asked != null && METHODS.contains(asked) ? asked : UNKNOWN;
            final Map<String, String> said = new TreeMap<>();
            said.put("mcp.method.name", method);
            said.put("porelo.target", server);
            String name = method;
            if (message != null && method.equals("tools/call")) {
                final String tool = tool(message.name());
                said.put("gen_ai.tool.name", tool);
                name = method + " " + tool;
            }
            final Span span = telemetry.span(name).client().root().link(trace).link(agents).start();
            said.forEach(span::put);
            if (!task.isEmpty()) {
                span.put("porelo.task", task);
            }
            return new Call(span, System.nanoTime(), said, message != null && message.id() != null);
        }

        private String tool(final @Nullable String name) {
            return name != null
                            && name.length() <= LONGEST
                            && known.test(name)
                            && counted(server, name)
                    ? name
                    : UNKNOWN;
        }

        /**
         * Ends every call that is open: the gateway refused the request.
         *
         * @param status The HTTP status it is refused with.
         */
        synchronized void refused(final int status) {
            if (!read) {
                read(List.of());
            }
            endAll(call -> String.valueOf(status));
        }

        /**
         * Ends the call of a message that does not go on.
         *
         * @param message The message.
         * @param code The JSON-RPC error's code it is refused with.
         */
        synchronized void refused(final McpMessage message, final int code) {
            end(open.remove(message), code(code));
        }

        /**
         * Keeps the status the server answered with.
         *
         * @param status The HTTP status.
         */
        synchronized void status(final int status) {
            this.status = status;
        }

        /**
         * Ends a call whose answer was handed on.
         *
         * @param asked The call's message, or {@code null} for an answer to none of this request.
         * @param answer The server's answer.
         * @param decision What became of it.
         */
        synchronized void answered(
                final @Nullable McpMessage asked,
                final McpMessage answer,
                final McpJudge.Decision decision) {
            if (asked == null) {
                return;
            }
            final Map<?, ?> result = answer.result();
            final String error;
            if (decision instanceof McpJudge.Refuse refuse) {
                error = code(refuse.code());
            } else if (answer.json().get("error") instanceof Map<?, ?> said) {
                error = code(said.get("code"));
            } else {
                error =
                        result != null && Boolean.TRUE.equals(result.get("isError"))
                                ? TOOL_ERROR
                                : null;
            }
            end(open.remove(asked), error);
        }

        /** Ends what is open: a call that was never answered has failed, a notification has not. */
        @Override
        public synchronized void close() {
            endAll(call -> failure(answered && call.asks()));
        }

        /**
         * Ends what is open as failed: the answer did not reach the task whole. The broker may say
         * so from another thread while the request's own still runs.
         */
        synchronized void brokenOff() {
            endAll(call -> failure(true));
        }

        /** Ends what is open without an error: the stream ended for the task to resume it. */
        synchronized void resumable() {
            endAll(call -> failure(false));
        }

        /** The server's status where it is an error, else that no answer came if one is missing. */
        private @Nullable String failure(final boolean missing) {
            final Integer said = status;
            if (said != null && said / 100 != 2) {
                return String.valueOf(said);
            }
            return said == null || missing ? NO_ANSWER : null;
        }

        private void endAll(final java.util.function.Function<Call, @Nullable String> error) {
            final List<Call> left = new ArrayList<>(open.values());
            open.clear();
            if (unread != null) {
                left.add(unread);
                unread = null;
            }
            left.forEach(call -> end(call, error.apply(call)));
        }

        private void end(final @Nullable Call call, final @Nullable String error) {
            if (call == null) {
                return;
            }
            final Map<String, Object> measured = new TreeMap<>(call.said());
            if (status != null) {
                call.span().put("http.response.status_code", status.longValue());
                measured.put("http.response.status_code", status.longValue());
            }
            if (error != null) {
                call.span().failed(error);
                measured.put("error.type", error);
            }
            duration.record(Duration.ofNanos(System.nanoTime() - call.begun()), measured);
            call.span().close();
        }

        /**
         * An error's code where JSON-RPC reserves it; any other number is the server's own word.
         */
        private static String code(final @Nullable Object code) {
            return code instanceof Number number
                            && number.doubleValue() == number.intValue()
                            && number.intValue() >= -32768
                            && number.intValue() <= -32000
                    ? String.valueOf(number.intValue())
                    : UNKNOWN;
        }
    }
}
