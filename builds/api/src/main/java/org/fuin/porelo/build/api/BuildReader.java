package org.fuin.porelo.build.api;

import org.fuin.porelo.wire.adapter.AdapterDescription;

/**
 * What a forge adapter implements: its describe, and its build service, asked about one branch or
 * one commit at a time.
 *
 * <p>An adapter in its own repository implements this, and its main method hands it to {@link
 * BuildMain#run}; Porelo finds the executable, starts it, asks its describe over {@link
 * org.fuin.porelo.wire.adapter.AdapterProtocol#INTERFACE} and its build service over {@link
 * BuildProtocol#INTERFACE}. An adapter that also reads reviews implements {@link ReviewReader}.
 */
public interface BuildReader {

    /**
     * Returns what the adapter offers: its name, which is what a project file names and the name
     * its executable is installed under (lower-case letters, digits and hyphens); its services with
     * every function it serves of each, mandatory and optional, and the credential kinds each
     * takes; and the address forms under which its instances host git. The server answers a call
     * needing a function this does not name with {@code NotSupported}, without calling.
     *
     * @return The description; the same at every call.
     */
    AdapterDescription describe();

    /**
     * Returns the commit a branch points at on the forge.
     *
     * @param target Where and with what.
     * @param branch The branch's name, such as {@code fix-login}; not a ref.
     * @return The full sha; "" when the forge has no such branch.
     * @throws BuildRefused When the forge would not answer.
     */
    String head(Target target, String branch);

    /**
     * Returns what the build of one commit did, across everything the forge ran for it.
     *
     * @param target Where and with what.
     * @param commit The full sha.
     * @param logs Which jobs' logs to download and hand over: none, each failed one, or every one
     *     once the verdict is final; jobs are listed even when no logs are requested.
     * @return The build; {@link Build#UNKNOWN} when the forge holds none for the commit.
     * @throws BuildRefused When the forge would not answer.
     */
    Build build(Target target, String commit, Build.Logs logs);

    /**
     * Returns this reader with the four factors its time limits follow, as Porelo handed them on in
     * {@code --limits}; called once before it serves.
     *
     * <p>One with time limits of its own - a request to its service, a call it waits on - returns
     * itself configured with them. One with none keeps this default.
     *
     * @param limits The factors; all four 1.0 when Porelo named none.
     * @return The reader to serve.
     */
    default BuildReader withLimits(final org.fuin.porelo.wire.LimitFactors limits) {
        return this;
    }
}
