package org.fuin.porelo.daemon;

import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.telemetry.Span;
import org.jspecify.annotations.Nullable;

/** Stands around every handler of a socket, so that each call has its span and its measure. */
final class TracedRoutes {

    private static final String TASK = "porelo.task";

    private static final String OUTCOME = "porelo.call.outcome";

    /** The spans of the calls being answered. */
    private static final Set<Span> OPEN = ConcurrentHashMap.newKeySet();

    private TracedRoutes() {}

    /**
     * Ends the spans of the calls still being answered, which would never be sent otherwise: a list
     * someone watches is open until porelod stops.
     */
    static void endOpen() {
        // Cancelled, as a program's run says it, and no failure: nothing went wrong with the call.
        OPEN.forEach(span -> span.put(OUTCOME, "Cancelled").close());
    }

    /**
     * Records the calls on the person's own socket, each in the trace its caller sends.
     *
     * @param routes The socket's contracts.
     * @param context The machine, whose tasks a call may name.
     * @return The same contracts, recorded.
     */
    static List<ContractRoutes> ofPerson(
            final List<ContractRoutes> routes, final PoreloContext context) {
        return traced(routes, true, call -> recordedTask(call, context));
    }

    /**
     * Records the calls on a task's own socket, each in a trace of its own: the task chooses what
     * it sends, so its trace is only linked.
     *
     * @param routes The socket's contracts.
     * @param task The socket's task.
     * @return The same contracts, recorded.
     */
    static List<ContractRoutes> ofTask(final List<ContractRoutes> routes, final String task) {
        return traced(routes, false, call -> task);
    }

    private static List<ContractRoutes> traced(
            final List<ContractRoutes> routes,
            final boolean trusted,
            final Function<Call<? extends WireRecord>, @Nullable String> task) {
        return routes.stream()
                .map(each -> RunningTelemetry.current().served(named(each, task), trusted))
                .toList();
    }

    private static ContractRoutes named(
            final ContractRoutes routes,
            final Function<Call<? extends WireRecord>, @Nullable String> task) {
        return routes.wrapped(
                (route, handler) ->
                        (call, answers) -> {
                            final Span span = RunningTelemetry.current().current();
                            final String name = task.apply(call);
                            if (name != null) {
                                span.put(TASK, name);
                            }
                            OPEN.add(span);
                            try {
                                handler.handle(call, answers);
                            } finally {
                                OPEN.remove(span);
                            }
                        });
    }

    /** Only the name of a task there is: any other text is the caller's words. */
    private static @Nullable String recordedTask(
            final Call<? extends WireRecord> call, final PoreloContext context) {
        final String name = call.text("task");
        return name != null
                        && ContainerName.isTask(name)
                        && name.indexOf('/') < 0
                        && Files.isDirectory(context.paths().tasks().taskRecord(name))
                ? name
                : null;
    }
}
