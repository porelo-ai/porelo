package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * Keeps from a task where its sources lie: an address names a private repository or a path on the
 * person's machine, and a task's work goes there without the task ever naming it.
 */
final class SourceAddresses {

    private SourceAddresses() {}

    /**
     * Returns replies without the address of any source and without the path of a made checkout.
     *
     * @param replies Where the replies go.
     * @return The replies to answer through.
     */
    static VarlinkServer.Replies hidden(final VarlinkServer.Replies replies) {
        return new VarlinkServer.Replies() {
            @Override
            public void more(final Map<String, Object> parameters) throws IOException {
                replies.more(hidden(parameters));
            }

            @Override
            public void last(final Map<String, Object> parameters) throws IOException {
                replies.last(hidden(parameters));
            }

            @Override
            public boolean streaming() {
                return replies.streaming();
            }

            @Override
            public boolean open() {
                return replies.open();
            }
        };
    }

    /**
     * Returns an answer without them, whatever it carries them in.
     *
     * @param fields The answer.
     * @return Its copy.
     */
    static Map<String, Object> hidden(final Map<?, ?> fields) {
        final Map<String, Object> kept = new LinkedHashMap<>();
        final boolean source =
                fields.containsKey("directory") && fields.get("address") instanceof String;
        fields.forEach(
                (key, value) -> {
                    final String name = String.valueOf(key);
                    if (name.equals("checkoutMade")) {
                        return;
                    }
                    if (source && name.equals("address")) {
                        // Where the contract lets it be absent it is; a task's own source keeps
                        // the field, empty.
                        if (!fields.containsKey("outcome") && !fields.containsKey("addressFrom")) {
                            kept.put(name, "");
                        }
                        return;
                    }
                    if (source && name.equals("addressFrom")) {
                        return;
                    }
                    kept.put(name, within(value));
                });
        return kept;
    }

    private static Object within(final Object value) {
        if (value instanceof Map<?, ?> map) {
            return hidden(map);
        }
        if (value instanceof List<?> list
                && list.stream().anyMatch(each -> each instanceof Map<?, ?>)) {
            return list.stream().map(SourceAddresses::within).toList();
        }
        return value;
    }
}
