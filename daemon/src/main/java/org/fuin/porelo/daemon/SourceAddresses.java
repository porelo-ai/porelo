package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.gate.SourceInputs;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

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
        return hidden(replies, List::of);
    }

    /**
     * Returns replies that also name no address known from elsewhere, as a start's lines do that
     * carry one in their words alone.
     *
     * @param replies Where the replies go.
     * @param known The addresses, asked for at each reply.
     * @return The replies to answer through.
     */
    static VarlinkServer.Replies hidden(
            final VarlinkServer.Replies replies, final Supplier<List<String>> known) {
        return new VarlinkServer.Replies() {
            @Override
            public void more(final Map<String, Object> parameters) throws IOException {
                replies.more(hidden(parameters, known.get()));
            }

            @Override
            public void last(final Map<String, Object> parameters) throws IOException {
                replies.last(hidden(parameters, known.get()));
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
        return hidden(fields, List.of());
    }

    private static Map<String, Object> hidden(
            final Map<?, ?> fields, final Collection<String> known) {
        final Set<String> addresses = new LinkedHashSet<>(known);
        named(fields, addresses);
        return without(fields, addresses);
    }

    /** Collects the addresses of the sources an answer holds, which its texts may repeat. */
    private static void named(final @Nullable Object value, final Set<String> addresses) {
        if (value instanceof Map<?, ?> map) {
            if (map.containsKey("directory") && map.get("address") instanceof String address) {
                addresses.add(address);
            }
            map.values().forEach(each -> named(each, addresses));
        } else if (value instanceof List<?> list) {
            list.forEach(each -> named(each, addresses));
        }
    }

    private static Map<String, Object> without(
            final Map<?, ?> fields, final Set<String> addresses) {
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
                    kept.put(name, within(value, addresses));
                });
        return kept;
    }

    private static Object within(final Object value, final Set<String> addresses) {
        if (value instanceof Map<?, ?> map) {
            return without(map, addresses);
        }
        if (value instanceof List<?> list
                && list.stream()
                        .anyMatch(each -> each instanceof Map<?, ?> || each instanceof String)) {
            return list.stream().map(each -> within(each, addresses)).toList();
        }
        if (value instanceof String text) {
            String plain = text;
            for (final String address : addresses) {
                if (!address.isEmpty()) {
                    plain =
                            plain.replace(address, "its address")
                                    .replace(SourceInputs.shown(address), "its address");
                }
            }
            return plain;
        }
        return value;
    }
}
