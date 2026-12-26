package org.fuin.porelo.containers;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One call that is served.
 *
 * @param method Its method.
 * @param path Its path, where <code>{}</code> stands for one part and <code>{...}</code> for one or
 *     more.
 * @param read The parameters its answer reads.
 * @param ignored The parameters that change nothing here.
 * @param handler Answers it.
 */
record Route(
        String method, List<String> path, Set<String> read, Set<String> ignored, Handler handler) {

    private static final String ONE = "{}";

    private static final String SOME = "{...}";

    /** Answers one call. */
    @FunctionalInterface
    interface Handler {

        /**
         * Reads the call's body and answers it.
         *
         * @param call The call.
         * @param part What stands in the path's open place, empty where it has none.
         * @param reply Where the answer goes.
         * @throws IOException When the body does not arrive or the client is gone.
         */
        void answer(Call call, String part, Reply reply) throws IOException;
    }

    static Route of(
            final String method,
            final String path,
            final Set<String> read,
            final Set<String> ignored,
            final Handler handler) {
        return new Route(method, List.of(path.substring(1).split("/")), read, ignored, handler);
    }

    /** Returns what stands in the open place, or {@code null} when the call is another one. */
    @Nullable String part(final Call call) {
        final List<String> asked = call.path();
        final int more = asked.size() - path.size();
        if (!method.equals(call.method()) || more < 0) {
            return null;
        }
        String part = "";
        int at = 0;
        for (final String each : path) {
            if (SOME.equals(each)) {
                part = String.join("/", asked.subList(at, at + more + 1));
                at += more + 1;
            } else if (ONE.equals(each)) {
                part = asked.get(at++);
            } else if (!each.equals(asked.get(at++))) {
                return null;
            }
        }
        return at == asked.size() ? part : null;
    }

    /** Refuses a parameter with a value that this call does not know. */
    void check(final Call call) {
        for (final Map.Entry<String, String> each : call.query().entrySet()) {
            if (!read.contains(each.getKey())
                    && !ignored.contains(each.getKey())
                    && !Set.of("", "0", "false").contains(each.getValue())) {
                throw new Refused(
                        400,
                        "the parameter "
                                + StrictObject.shown(each.getKey())
                                + " is not served for "
                                + call.named());
            }
        }
    }
}
