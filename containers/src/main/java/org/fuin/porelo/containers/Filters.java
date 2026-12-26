package org.fuin.porelo.containers;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** What a listing or a prune is narrowed to. */
final class Filters {

    private final Map<String, List<String>> wanted;

    private Filters(final Map<String, List<String>> wanted) {
        this.wanted = wanted;
    }

    /**
     * Reads the parameter.
     *
     * @param text Its value, empty for no filter.
     * @param known The filters the call knows; any other is refused by its name.
     * @return The filters.
     */
    static Filters read(final String text, final Set<String> known) {
        final Map<String, List<String>> wanted = new HashMap<>();
        if (!text.isEmpty()) {
            final StrictObject object = StrictObject.parse(text.getBytes(StandardCharsets.UTF_8));
            for (final String each : known) {
                wanted.put(each, object.choices(each));
            }
            object.end(Map.of());
        }
        return new Filters(wanted);
    }

    private List<String> of(final String name) {
        return wanted.getOrDefault(name, List.of());
    }

    private boolean any(final String name, final Predicate<String> meets) {
        final List<String> values = of(name);
        return values.isEmpty() || values.stream().anyMatch(meets);
    }

    /** Whether a container carries every label asked for. */
    boolean labels(final ContainerRecord record) {
        for (final String each : of("label")) {
            final int equals = each.indexOf('=');
            final String value = record.labels().get(equals < 0 ? each : each.substring(0, equals));
            if (value == null || equals >= 0 && !value.equals(each.substring(equals + 1))) {
                return false;
            }
        }
        return true;
    }

    /** Whether a container meets what is asked, but for how it is now. */
    boolean meets(final ContainerRecord record, final ContainerPolicy policy) {
        return labels(record)
                && any("id", each -> record.id().startsWith(each))
                && any("name", each -> named(record, each))
                && any("ancestor", each -> madeFrom(record, each, policy));
    }

    /** Whether a status is asked for, which reaches those that do not run too. */
    boolean narrowsStatus() {
        return !of("status").isEmpty();
    }

    boolean status(final String status) {
        return any("status", status::equals);
    }

    /** Docker reads a pattern here; a build that means one name writes it between ^ and $. */
    private static boolean named(final ContainerRecord record, final String asked) {
        final boolean from = asked.startsWith("^");
        final boolean to = asked.length() > 1 && asked.endsWith("$");
        final String bare = asked.substring(from ? 1 : 0, asked.length() - (to ? 1 : 0));
        final String plain = bare.startsWith("/") ? bare.substring(1) : bare;
        if (from && to) {
            return record.name().equals(plain);
        }
        if (from) {
            return record.name().startsWith(plain);
        }
        return to ? record.name().endsWith(plain) : record.name().contains(plain);
    }

    private static boolean madeFrom(
            final ContainerRecord record, final String asked, final ContainerPolicy policy) {
        if (asked.equals("sha256:" + record.imageId())) {
            return true;
        }
        try {
            return policy.named(asked).id().equals(record.imageId());
        } catch (Refused ex) {
            return false;
        }
    }
}
