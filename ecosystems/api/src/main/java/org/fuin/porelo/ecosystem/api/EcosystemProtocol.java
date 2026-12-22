package org.fuin.porelo.ecosystem.api;

import java.util.List;
import org.fuin.porelo.contracts.adapter.ecosystem.Operation;

/**
 * The contract between Porelo and a build-tool plugin.
 *
 * <p>Porelo and the plugins are packaged, versioned and installed separately, so a machine will one
 * day hold a combination nobody tested. A plugin states which version of the contract it was built
 * against. Only the exact contract version is understood; optional behavior is named explicitly in
 * the adapter's describe.
 */
public final class EcosystemProtocol {

    /** Returns what a plugin recognizes of its tool in a directory. */
    public static final String DETECT = Operation.DETECT.path();

    /** Returns the settings files a plugin's tool needs in a task. */
    public static final String CONFIGURE = Operation.CONFIGURE.path();

    /**
     * Looks up what a plugin's own {@code Detect} read: the one method that may open a connection,
     * asked only when a project file is made.
     */
    public static final String RESOLVE = Operation.RESOLVE.path();

    /** Returns the credentials a plugin's tool settings hold for repositories and mirrors. */
    public static final String OFFERED_CREDENTIALS = Operation.OFFERED_CREDENTIALS.path();

    /** Returns the plain secret of one offered credential, once the person confirmed the offer. */
    public static final String OFFERED_SECRET = Operation.OFFERED_SECRET.path();

    /**
     * How long one request of a plugin's {@code Resolve} may take, which the plugin keeps itself.
     * An unmeasured first figure.
     */
    public static final long RESOLVE_REQUEST_SECONDS = 5;

    /** How long Porelo waits for a whole {@code Resolve}. An unmeasured first figure. */
    public static final long RESOLVE_CALL_SECONDS = 20;

    /**
     * The variables a plugin is started with for {@code Resolve}, and for nothing else, where the
     * person has them set: a proxy is how a machine reaches the vendors at all.
     */
    public static final List<String> PROXY_VARIABLES =
            List.of(
                    "HTTP_PROXY",
                    "HTTPS_PROXY",
                    "NO_PROXY",
                    "http_proxy",
                    "https_proxy",
                    "no_proxy");

    private EcosystemProtocol() {
        throw new UnsupportedOperationException("Constants");
    }
}
