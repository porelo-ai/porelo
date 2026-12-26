package org.fuin.porelo.client;

import java.nio.file.Path;
import org.fuin.porelo.app.account.AccountPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.wire.adapter.AdapterDirectory;

/**
 * Where this program's files lie: the same places {@code porelo} uses, as both share one account's
 * state.
 *
 * @param xdg The base directories.
 * @param packagedAdapters Where a package puts the adapters, one directory each.
 * @param hostProgram The host's privileged helper.
 * @param hostDirectory The host's configuration directory.
 */
record ClientPaths(XdgPaths xdg, Path packagedAdapters, Path hostProgram, Path hostDirectory)
        implements AccountPaths {

    /** Returns the paths of the account this program runs under. */
    static ClientPaths current() {
        return new ClientPaths(
                XdgPaths.current(),
                AccountPaths.packaged(AdapterDirectory.packaged()),
                Path.of("/usr/sbin/porelo-host"),
                Path.of("/etc/porelo-host"));
    }
}
