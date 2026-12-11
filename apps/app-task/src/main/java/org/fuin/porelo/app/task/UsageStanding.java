package org.fuin.porelo.app.task;

import java.time.Instant;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.UsageLimits;

/**
 * The account's agents' usage limits and its deputy, as List, Watch and {@code task list --json}
 * answer them, beside the account's held starts.
 */
public final class UsageStanding {

    /** The deputy's state while the account has none, which is every account's for now. */
    public static final String NO_DEPUTY = "NONE";

    private UsageStanding() {}

    /**
     * Puts usageReached and deputy into an answer: usageReached where the account's limit records
     * read (empty on a fresh account, absent when they exist and cannot be read), deputy always.
     *
     * @param context The machine.
     * @param answer The answer to add them to.
     * @param skipped Told one line for each limit record that does not read and is left out.
     */
    public static void put(
            final PoreloContext context,
            final Map<String, Object> answer,
            final Consumer<String> skipped) {
        new UsageLimits(context.paths().tasks().usageLimits())
                .standing(Instant.now(), skipped)
                .ifPresent(
                        limits ->
                                answer.put(
                                        "usageReached",
                                        limits.stream().map(UsageLimits.Limit::asMap).toList()));
        answer.put("deputy", Map.of("state", NO_DEPUTY));
    }
}
