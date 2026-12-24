package org.fuin.porelo.shield;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Decides by name what a task reaches: the one rule its resolver and its proxy both ask, so a name
 * that resolves is a name that is let through.
 *
 * <p>An entry stands for its name and every name under it, but a host service only for its own. A
 * refused name is refused whatever allows it. What was granted to the running task counts beside
 * what it was started with, and is read again at each decision. A withdrawal takes out the entry of
 * exactly its name, granted or given at the start: a name under it that has an entry of its own
 * stays, as it does in a servers file a withdrawal took one line out of.
 *
 * <p>It knows no security class: an offline task is given no allowed name.
 */
public final class NamePolicy {

    /** What a name is to the task. */
    public enum Answer {
        /** The task may reach it through its proxy. */
        REACHED,
        /** A declared service of this host. */
        HOST_SERVICE,
        /** Everything else. */
        REFUSED
    }

    /**
     * What changed for the task since it was started.
     *
     * @param granted The names granted to it.
     * @param withdrawn The names whose last change is a withdrawal; one still granted as well is
     *     withdrawn, since a withdrawal is written down before the grant is taken out.
     */
    public record Changes(Collection<String> granted, Collection<String> withdrawn) {

        /** Copies both. */
        public Changes {
            granted = List.copyOf(granted);
            withdrawn = List.copyOf(withdrawn);
        }
    }

    private final List<String> allowed;

    private final List<String> refused;

    private final List<String> hostServices;

    private final Supplier<Changes> changes;

    /**
     * Constructor.
     *
     * @param allowed The names the task was started with.
     * @param refused The names refused to it, whatever allows them.
     * @param hostServices The declared services of this host.
     * @param changes Reads what changed since, asked at each decision; what it throws, the decision
     *     throws.
     */
    public NamePolicy(
            Collection<String> allowed,
            Collection<String> refused,
            Collection<String> hostServices,
            Supplier<Changes> changes) {
        this.allowed = plain(allowed);
        this.refused = plain(refused);
        this.hostServices = plain(hostServices);
        this.changes = changes;
    }

    /**
     * Decides on one name.
     *
     * @param name A host name, in any case, with or without its last dot.
     * @return What it is to the task now.
     */
    public Answer of(String name) {
        final String asked = plain(name);
        if (asked.isEmpty() || covered(refused, asked)) {
            return Answer.REFUSED;
        }
        if (hostServices.contains(asked)) {
            return Answer.HOST_SERVICE;
        }
        final Changes now = changes.get();
        final List<String> entries = new ArrayList<>(allowed);
        entries.addAll(plain(now.granted()));
        entries.removeAll(plain(now.withdrawn()));
        return covered(entries, asked) ? Answer.REACHED : Answer.REFUSED;
    }

    private static boolean covered(List<String> entries, String name) {
        return entries.stream().anyMatch(entry -> name.equals(entry) || name.endsWith("." + entry));
    }

    private static List<String> plain(Collection<String> names) {
        return names.stream().map(NamePolicy::plain).filter(name -> !name.isEmpty()).toList();
    }

    private static String plain(String name) {
        final String lower = name.strip().toLowerCase(Locale.ROOT);
        return lower.endsWith(".") ? lower.substring(0, lower.length() - 1) : lower;
    }
}
