package org.fuin.porelo.ecosystem.api;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;

/**
 * What a build-tool plugin implements: one build tool, asked about one directory or one task's
 * repositories at a time.
 *
 * <p>A plugin in its own repository implements this, and its main method hands it to {@link
 * EcosystemMain#run}; Porelo asks its describe and its service over HTTP on a socket of the
 * plugin's own, by the contract {@link EcosystemContracts#BUILD_TOOL}. It opens a connection in
 * {@link #resolve} alone, never runs the project's code and holds no credential.
 */
public interface Ecosystem {

    /**
     * Returns the ecosystem this plugin serves, which is the name its executable is installed
     * under.
     *
     * @return Lower-case letters, digits and hyphens.
     */
    default String ecosystem() {
        return describe().adapter();
    }

    /**
     * Returns the adapter's name and the build-tool service it implements, with every function it
     * serves and the credential kinds {@code basic} and {@code header}. The name is its ecosystem,
     * such as {@code maven}. A call needing an unlisted function answers {@code NotSupported}
     * without calling the implementation.
     *
     * @return The description; the same at every call.
     */
    AdapterDescription describe();

    /**
     * Says what this plugin recognizes of its tool in a directory, writing nothing.
     *
     * @param directory The directory to read.
     * @param home The home whose files hold the person's own settings.
     * @return What it recognized.
     * @throws EcosystemRefused When the directory holds nothing of its tool, or a file it needs
     *     cannot be read.
     */
    Detection detect(Path directory, Path home);

    /**
     * Looks up the exact versions of what its own {@link #detect} read, when a project file is
     * made: the one method that may open a connection. The process asked is started with the
     * person's proxy settings ({@link EcosystemProtocol#PROXY_VARIABLES}) and nothing else, keeps
     * each request within {@link EcosystemProtocol#RESOLVE_REQUEST_SECONDS} and the whole within
     * {@link EcosystemProtocol#RESOLVE_CALL_SECONDS}. A proxy setting never goes into the answer.
     *
     * <p>Two kinds of key are placed by their prefix: {@code run.<name>}, image lines ({@code RUN},
     * {@code ARG} and {@code ENV} only), joined in the order of the names, and {@code env.<NAME>},
     * a variable's value for the image.
     *
     * @param directory The directory {@link #detect} read.
     * @param home The home it read.
     * @param findings The findings {@link #detect} answered for them.
     * @param tools The tools it answered with them.
     * @return The findings and the tools that replace those whole.
     * @throws FunctionNotSupported When the adapter does not serve {@code resolve}.
     * @throws EcosystemRefused When it cannot answer.
     */
    default Resolution resolve(
            final Path directory,
            final Path home,
            final List<Finding> findings,
            final List<Tool> tools) {
        throw new FunctionNotSupported("resolve");
    }

    /**
     * Returns the credentials the tool's own settings hold for a repository or a mirror, as offers
     * Porelo may store as records at their address and path, when a project file is made. It reads
     * the files and writes nothing, opens no connection and answers no secret.
     *
     * @param directory The directory {@link #detect} read.
     * @param home The home whose files hold the person's own settings.
     * @return The offers, and the credentials it left out with why; both empty when the settings
     *     hold none.
     * @throws FunctionNotSupported When the adapter does not serve {@code offered-credentials}.
     * @throws EcosystemRefused When a file it needs cannot be read.
     */
    default Offers offeredCredentials(final Path directory, final Path home) {
        throw new FunctionNotSupported("offered-credentials");
    }

    /**
     * Returns the plain secret of one credential it offered, asked only after the person confirmed
     * that offer. Porelo writes it to the vault at once and never shows, logs or passes it on a
     * command line.
     *
     * @param directory The directory {@link #detect} read.
     * @param home The home it read.
     * @param id The offer's {@link Offer#id}.
     * @return The secret alone: a basic credential's password, a header credential's value.
     * @throws FunctionNotSupported When the adapter does not serve {@code offered-secret}.
     * @throws OfferGone When the id is no longer in the settings, is one the person types, or has
     *     no plain secret there.
     */
    default String offeredSecret(final Path directory, final Path home, final String id) {
        throw new FunctionNotSupported("offered-secret");
    }

    /**
     * Returns the files the tool's settings need so that it reaches these repositories, writing
     * nothing itself.
     *
     * @param repositories The repositories a task declares.
     * @return The files.
     * @throws EcosystemRefused When it cannot answer.
     */
    List<File> configure(List<Repository> repositories);

    /**
     * Returns the files the tool's settings need so that it reaches these repositories, given what
     * the project keeps for this adapter, writing nothing itself.
     *
     * <p>An adapter whose tool needs nothing beside the repositories leaves this as it is; one that
     * reads the block validates it and refuses with {@link EcosystemRefused} naming the key, never
     * a value.
     *
     * @param repositories The repositories a task declares.
     * @param extension What the project keeps for this adapter; {@link Extension#NONE} for nothing.
     * @return The files.
     * @throws EcosystemRefused When it cannot answer.
     */
    default List<File> configure(final List<Repository> repositories, final Extension extension) {
        return configure(repositories);
    }

    /**
     * Returns this plugin with the four factors its time limits follow, as Porelo handed them on in
     * {@code --limits}; called once before it serves.
     *
     * <p>One with time limits of its own - a request to its service, a call it waits on - returns
     * itself configured with them. One with none keeps this default.
     *
     * @param limits The factors; all four 1.0 when Porelo named none.
     * @return The plugin to serve.
     */
    default Ecosystem withLimits(final org.fuin.porelo.wire.LimitFactors limits) {
        return this;
    }
}
