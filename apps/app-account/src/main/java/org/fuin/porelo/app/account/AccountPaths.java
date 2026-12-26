package org.fuin.porelo.app.account;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.wire.adapter.AdapterDirectory;

/**
 * Where the files of the account and of the machine lie that an answer about the person or the
 * organization needs. It names no location of a task, an agent, the gate or the egress.
 */
public interface AccountPaths {

    /**
     * Names a directory to read the packaged locations under instead of {@code /}. Set by the build
     * for its unit tests and nowhere else: a test that read {@code /usr/libexec/porelo} passed on a
     * machine without the package and failed on one with it - eight of them, the morning the
     * package was installed on a developer's machine.
     */
    String PACKAGED_ROOT = "porelo.packaged.root";

    /** Environment variable naming a vault other than this user's own. */
    String VAULT_VARIABLE = "PORELO_VAULT";

    /** Returns the base directories. */
    XdgPaths xdg();

    /** Returns where a package would have put the adapters, one directory each. */
    Path packagedAdapters();

    /** Returns the host's privileged helper. */
    Path hostProgram();

    /** Returns the host's configuration directory. */
    Path hostDirectory();

    /**
     * Returns where a packaged location is on this machine.
     *
     * @param absolute The location as the package installs it.
     * @return It, under {@link #PACKAGED_ROOT} when that is set.
     */
    static Path packaged(Path absolute) {
        final String root = System.getProperty(PACKAGED_ROOT);
        return root == null || root.isBlank()
                ? absolute
                : Path.of(root)
                        .resolve(
                                absolute.getRoot() == null
                                        ? absolute
                                        : absolute.getRoot().relativize(absolute));
    }

    /**
     * Returns the adapter roots of this machine, the account's own before packages.
     *
     * @return The roots, over {@code adapters/<name>/adapter} in both places.
     */
    default List<Path> adapterRoots() {
        return List.of(AdapterDirectory.own(xdg().data()), packagedAdapters());
    }

    /**
     * Returns the file unhandled failures are appended to.
     *
     * <p>Under the state directory, which is where logs and audit trails live and which {@code
     * doctor} already prints - so somebody told a command failed has one place to look and was
     * already shown it.
     *
     * @return The failure log.
     */
    default Path failureLog() {
        return xdg().state().resolve("failures.log");
    }

    /**
     * Returns the socket the daemon serves on.
     *
     * <p>Named here rather than in the daemon, because the CLI has to find the same file: it is
     * what {@code porelo daemon connect} bridges to, and a second spelling of this path is a client
     * that connects to nothing on a machine where the daemon is running perfectly.
     *
     * @return The daemon's socket.
     */
    default Path daemonSocket() {
        return xdg().runtime().resolve("porelod.sock");
    }

    /**
     * Returns where the files of projects: what a start placed, its clones, its signers and its
     * records are.
     *
     * @return Their locations.
     */
    default ProjectPaths projects() {
        return new ProjectPaths(this);
    }

    /**
     * Returns where the files of the vault and the credentials declared on this machine are.
     *
     * @return Their locations.
     */
    default VaultPaths vault() {
        return new VaultPaths(this);
    }
}
