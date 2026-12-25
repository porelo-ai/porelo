package org.fuin.porelo.app.messaging;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.core.feature.FeatureNeeds;
import org.fuin.porelo.core.feature.Features;

/**
 * What the daemon holds of the installation's features for what its pass finds, as {@code
 * doc/feature-locks.md} says: the message filter for each running task whose messages it screens,
 * the forge for each running task that holds a forge token of the host's forge, and the feature a
 * conversation's transport named in its settings answer for each conversation it polls.
 *
 * <p>Derived from what the pass finds rather than told by each start, since a start made by the
 * command line ends long before its task does: whoever started a task, the daemon holds for it from
 * its next pass on. A start holds each feature for itself alone while it checks it.
 */
final class FeatureUse {

    /** A running task whose messages the filter screens. */
    static final FeatureNeeds.Kind SCREENS =
            new FeatureNeeds.Kind("screens the messages of", "task", "tasks");

    /** A running task that holds a forge token of the host's forge. */
    static final FeatureNeeds.Kind LENDS =
            new FeatureNeeds.Kind("lends forge tokens to", "task", "tasks");

    /** A running task whose kernel gVisor is. */
    static final FeatureNeeds.Kind RUNS = new FeatureNeeds.Kind("runs", "task", "tasks");

    /** A conversation the daemon polls. */
    static final FeatureNeeds.Kind POLLS =
            new FeatureNeeds.Kind("polls", "conversation", "conversations");

    private final FeatureNeeds.Kept screened;

    private final FeatureNeeds.Kept lent;

    private final FeatureNeeds.Kept polled;

    private final FeatureNeeds.Kept run;

    /**
     * Holds through the daemon's one set of needs.
     *
     * @param needs The daemon's needs.
     */
    FeatureUse(final FeatureNeeds needs) {
        this.screened = needs.kept(SCREENS);
        this.lent = needs.kept(LENDS);
        this.polled = needs.kept(POLLS);
        this.run = needs.kept(RUNS);
    }

    /**
     * Holds what a pass found needed and lets go of the rest.
     *
     * @param running The tasks whose containers run now.
     * @param gvisor Those of them that run under gVisor.
     * @param screened The tasks whose mailboxes the pass moves, which the filter screens.
     * @param forgeTokens The tasks whose forge token of the host's forge is kept, or empty when
     *     that cannot be read now, as while the vault is shut: then what is held for a task still
     *     running stays held.
     * @param conversations The feature each polled conversation needs, by the conversation's key.
     */
    void keep(
            final Set<String> running,
            final Set<String> gvisor,
            final Set<String> screened,
            final Optional<Set<String>> forgeTokens,
            final Map<String, String> conversations) {
        final Map<String, String> screening = new LinkedHashMap<>();
        for (final String task : screened) {
            if (running.contains(task)) screening.put(task, Features.FILTER);
        }
        this.screened.keep(screening);
        final Set<String> lending = forgeTokens.orElseGet(lent::held);
        final Map<String, String> lends = new LinkedHashMap<>();
        for (final String task : lending) {
            if (running.contains(task)) lends.put(task, Features.FORGE);
        }
        lent.keep(lends);
        polled.keep(conversations);
        final Map<String, String> runs = new LinkedHashMap<>();
        for (final String task : gvisor) {
            runs.put(task, Features.GVISOR);
        }
        run.keep(runs);
    }
}
