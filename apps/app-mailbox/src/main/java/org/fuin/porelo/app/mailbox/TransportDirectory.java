package org.fuin.porelo.app.mailbox;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.kernel.MessagingPaths;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.jspecify.annotations.Nullable;

/**
 * The transports installed on this machine.
 *
 * <p>A transport carries a message from one task's mailbox to another's. It is a package rather
 * than something Porelo knows about: what a transport is called, what it can do and what it reaches
 * is the transport's own business, and Porelo branches on what it answers rather than on its name.
 *
 * <p><strong>Found as any adapter is.</strong> A transport is an adapter in a directory of its own,
 * {@code adapters/<name>/adapter}, that describes a {@code transport} service; the finder runs only
 * that file and reads nothing else in its directory.
 */
public class TransportDirectory {

    /** The service a transport describes. */
    public static final String SERVICE = "transport";

    private static final Duration WAIT = Duration.ofSeconds(10);

    private final AdapterDirectory adapters;

    /**
     * Constructor with the directories to look in, nearest first.
     *
     * @param locations The {@code adapters} directories, which need not exist.
     */
    public TransportDirectory(final List<Path> locations) {
        this.adapters = new AdapterDirectory(locations);
    }

    /**
     * Returns the transports installed for this user, their own before the packaged ones.
     *
     * @param paths The account's messaging paths.
     * @return The directory.
     */
    public static TransportDirectory of(final MessagingPaths paths) {
        return new TransportDirectory(paths.paths().adapterRoots());
    }

    /**
     * Returns the directory for one user, their own adapters before the packaged ones.
     *
     * @param dataHome The user's data directory.
     * @return Directory.
     */
    public static TransportDirectory standard(final Path dataHome) {
        return new TransportDirectory(AdapterDirectory.standard(dataHome).roots());
    }

    /**
     * Returns the directories this looks in.
     *
     * @return Directories, nearest first.
     */
    public List<Path> locations() {
        return adapters.roots();
    }

    /**
     * Returns the adapters that describe a transport service, refused ones with their refusal.
     *
     * @return One per name, sorted.
     */
    public List<AdapterDirectory.Found> found() {
        try {
            return adapters.serving(SERVICE, TransportContracts.KNOWN, WAIT);
        } catch (java.io.UncheckedIOException ex) {
            throw new Unreadable(String.valueOf(ex.getMessage()), ex);
        }
    }

    /** A directory that exists and cannot be listed, so transports in it may be hidden. */
    public static final class Unreadable extends IllegalStateException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor.
         *
         * @param message Which directory, and that it cannot be listed.
         * @param cause Why.
         */
        public Unreadable(final String message, final Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Returns every usable transport, by its adapter's name.
     *
     * <p>An adapter in a nearer directory shadows a packaged one of the same name, so an operator
     * can try one of their own without removing what a package installed.
     *
     * @return Name to executable, ordered by name.
     */
    public Map<String, Path> byName() {
        final Map<String, Path> found = new LinkedHashMap<>();
        for (final AdapterDirectory.Found each : found()) {
            if (each.usable()) {
                found.put(each.name(), each.executable());
            }
        }
        return found;
    }

    /**
     * Returns the adapter for one transport.
     *
     * @param transport Name, as {@link #byName()} reports it.
     * @return The executable, or {@code null} when this machine has no such transport.
     */
    public @Nullable Path find(final String transport) {
        return byName().get(transport);
    }

    /**
     * Returns the name of a transport from its executable.
     *
     * @param executable The adapter.
     * @return Its directory's name.
     */
    public static String name(final Path executable) {
        final Path directory = executable.getParent();
        return String.valueOf(
                directory == null ? executable.getFileName() : directory.getFileName());
    }
}
