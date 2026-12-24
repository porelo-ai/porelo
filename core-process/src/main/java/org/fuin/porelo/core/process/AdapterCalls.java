package org.fuin.porelo.core.process;

import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.http.ClientCall;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.fuin.porelo.contracts.http.TraceContext;
import org.fuin.porelo.telemetry.Span;
import org.jspecify.annotations.Nullable;

/**
 * Records every call to an installed adapter with the adapter's name beside the call's, so that a
 * slow or failing one is told from the others, and hands it the call's trace.
 */
public final class AdapterCalls {

    private static final String MEASURE = "rpc.client.call.duration";

    private static final String OUTCOME = "porelo.call.outcome";

    /** An error's name is the adapter's to choose: only a plain word is one. */
    private static final Pattern WORD = Pattern.compile("[A-Za-z]{1,64}");

    private AdapterCalls() {}

    /**
     * Returns what records the calls to one adapter.
     *
     * @param adapter The name it is installed under; its file is named alike in every directory.
     * @return The tracer.
     */
    public static ClientTracer to(final String adapter) {
        return operation -> new Made(adapter, operation);
    }

    /**
     * Returns what records the calls to the adapter with this executable.
     *
     * @param executable Its file, in the directory named as the adapter.
     * @return The tracer.
     */
    public static ClientTracer to(final Path executable) {
        final Path directory = executable.toAbsolutePath().getParent();
        final Path name = directory == null ? null : directory.getFileName();
        return to(String.valueOf(name == null ? executable.getFileName() : name));
    }

    private static final class Made implements ClientCall {

        private final long since = System.nanoTime();

        private final Map<String, Object> measured = new HashMap<>();

        private final Span span;

        private Made(final String adapter, final ContractOperation operation) {
            this.span =
                    RunningTelemetry.current()
                            .span(operation.contract() + "/" + operation.call())
                            .client()
                            .start();
            put("rpc.system", "porelo");
            put("rpc.service", operation.contract());
            put("rpc.method", operation.call());
            put("process.executable.name", adapter);
        }

        @Override
        public @Nullable TraceContext trace() {
            final String trace = span.trace();
            return trace == null ? null : new TraceContext(trace, null);
        }

        @Override
        public void ended(final @Nullable String error) {
            if (error == null) {
                put(OUTCOME, "ok");
            } else {
                final String name = WORD.matcher(error).matches() ? error : "_OTHER";
                put(OUTCOME, name);
                measured.put("error.type", name);
                span.failed(name);
            }
            span.close();
            RunningTelemetry.current()
                    .duration(MEASURE)
                    .record(Duration.ofNanos(System.nanoTime() - since), measured);
        }

        private void put(final String key, final String value) {
            measured.put(key, value);
            span.put(key, value);
        }
    }
}
