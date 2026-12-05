package org.fuin.porelo.agent.api;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.adapter.AdapterDirectory;

/**
 * Where installed agents are found: the adapters that describe an {@value #SERVICE} service.
 *
 * <p>A directory scan rather than a list, so that installing a package is all it takes for an
 * already-built Porelo to start using an agent. Nothing here knows what it will find: an agent is
 * an adapter in a directory of its own, {@code adapters/<name>/adapter}, found as any adapter is,
 * and asked what it describes. The account's own directory wins over a packaged one of the same
 * name, so an operator can try a build of an agent without root and without disturbing the packaged
 * one.
 */
public class AgentDirectory {

    /** The service an agent describes. */
    public static final String SERVICE = "agent";

    /** How long one adapter may take to describe itself. */
    private static final Duration WAIT = Duration.ofSeconds(10);

    private final AdapterDirectory adapters;

    /**
     * Constructor.
     *
     * @param locations The {@code adapters} directories to scan, most specific first.
     */
    public AgentDirectory(List<Path> locations) {
        this.adapters = new AdapterDirectory(locations);
    }

    /**
     * Returns the standard locations for a user.
     *
     * @param dataHome The user's XDG data directory.
     * @return Directories, the operator's own first.
     */
    public static AgentDirectory standard(Path dataHome) {
        return new AgentDirectory(AdapterDirectory.standard(dataHome).roots());
    }

    /**
     * Returns the directories being scanned.
     *
     * @return Locations, in order.
     */
    public List<Path> locations() {
        return adapters.roots();
    }

    /**
     * Returns the agents found, with those refused and why.
     *
     * @return One per name, sorted by name.
     */
    public List<AdapterDirectory.Found> found() {
        try {
            return adapters.serving(SERVICE, AgentContracts.KNOWN, WAIT);
        } catch (java.io.UncheckedIOException ex) {
            throw new AgentException(String.valueOf(ex.getMessage()), ex);
        }
    }

    /**
     * Finds the agent executables that are installed and usable.
     *
     * @return Executables, one per agent name, the account's own winning.
     */
    public List<Path> executables() {
        final List<Path> usable = new ArrayList<>();
        for (final AdapterDirectory.Found each : found()) {
            if (each.usable()) {
                usable.add(each.executable());
            }
        }
        return List.copyOf(usable);
    }

    /**
     * Returns each installed agent that never runs, with the one that runs instead.
     *
     * <p>The pairing lives here rather than at the caller because the rule that decides it lives
     * with the finder: a caller that matched winners to losers itself would be a second
     * implementation of "which copy is in use".
     *
     * @return Shadowed executable to the one shadowing it, in scan order, possibly empty.
     */
    public Map<Path, Path> shadowedBy() {
        return adapters.shadowed();
    }
}
