package org.fuin.porelo.client;

import org.fuin.porelo.app.cli.PoreloVersion;

/** Supplies the version shown by {@code porelo-client --version}. */
public class ClientVersion extends PoreloVersion {

    /** Constructor. */
    public ClientVersion() {
        super("porelo-client");
    }
}
