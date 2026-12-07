package org.fuin.porelo.core.project;

import java.net.URI;

/**
 * How an {@code online} project's tasks learn what the build of their own push did: which forge
 * runs it, and, where a person settled the choice, the credential that reads it there.
 *
 * <p>Only {@code online}: there a task pushes to the upstream and a build starts within seconds. In
 * {@code guarded} the forge builds nothing until a person approves the work at the gate, so
 * watching a build is waiting on a person; in {@code offline} there is no build at all.
 *
 * @param adapter The adapter that reads the builds, by the name {@code porelo forge list} shows.
 * @param address The forge instance's address: {@code https://host[:port]/}, or {@code http://} on
 *     this machine's loopback.
 * @param api The forge API's address; "" for the forge's own public one.
 * @param logs Which jobs' logs reach the task: {@link #FAILURE}, each failed one, or {@link #ALL},
 *     every one once the verdict is final.
 * @param credential The id of the credential that reads the builds, where a person settled the
 *     choice; {@code null} lets the person's credential that answers the builds' need be used. It
 *     stays on the host and never enters a task.
 */
public record Builds(
        String adapter,
        String address,
        String api,
        String logs,
        @org.jspecify.annotations.Nullable String credential) {

    /**
     * The log of each failed job: what a task needs to fix its push, at the fewest questions to the
     * forge.
     */
    public static final String FAILURE = "failure";

    /** The log of every job, the successful ones too. */
    public static final String ALL = "all";

    /**
     * Constructor with checks.
     *
     * @param adapter The adapter.
     * @param address The instance's address.
     * @param api The API's address, or "".
     * @param logs Which logs.
     * @param credential The credential's id, or {@code null}.
     */
    public Builds {
        if (!adapter.matches("[a-z][a-z0-9-]{0,62}")) {
            throw new ProjectException(
                    "'builds.adapter' must name an adapter, as 'porelo forge list' shows it, not '"
                            + adapter
                            + "'");
        }
        if (!ServiceInstance.isInstanceAddress(address)) {
            throw new ProjectException(
                    "'builds.address' must be the instance's https://host[:port]/ address, or"
                            + " http:// on this machine's loopback, ending in '/', not '"
                            + address
                            + "'");
        }
        if (credential != null && !credential.matches("[a-z][a-z0-9-]{0,62}")) {
            throw new ProjectException(
                    "'builds.credential' names a credential by its id, as 'porelo credentials list' shows it, in"
                            + " the form [a-z][a-z0-9-]{0,62}, not '"
                            + credential
                            + "'");
        }
        if (!FAILURE.equals(logs) && !ALL.equals(logs)) {
            throw new ProjectException(
                    "'builds.logs' is '" + logs + "'; it is '" + FAILURE + "' or '" + ALL + "'");
        }
        if (!api.isEmpty() && !permittedApi(api)) {
            throw new ProjectException(
                    "'builds.api' must be an https:// address, or http:// on this machine's"
                            + " loopback (127.0.0.1, ::1, localhost), not '"
                            + api
                            + "'");
        }
    }

    /**
     * Says why an API at another host than the instance's is refused: the token that reads the
     * builds is the instance's, and no credential is sent to another host, named or not. The one
     * exception is an API host that an installed adapter declares to answer for the instance's
     * host, as an exact pair.
     *
     * @param address The instance's address.
     * @param api The API's address, or empty.
     * @param aliases Each pair of a web host and the API host that answers for it, as the installed
     *     adapters declare them; empty when none does.
     * @return The refusal, or {@code null} when the API is acceptable.
     */
    public static @org.jspecify.annotations.Nullable String apiElsewhere(
            final String address,
            final String api,
            final java.util.Collection<java.util.Map.Entry<String, String>> aliases) {
        if (api.isEmpty() || sameHostOrAlias(address, api, aliases)) {
            return null;
        }
        return "'builds.api' is at another host than 'builds.address', and the token that reads the"
                + " builds is the instance's own, which is sent to no other host; name the API at"
                + " the address's host (or leave it out)";
    }

    private static boolean sameHostOrAlias(
            final String address,
            final String api,
            final java.util.Collection<java.util.Map.Entry<String, String>> aliases) {
        final String instance = host(address);
        final String reached = host(api);
        return instance != null
                && reached != null
                && (instance.equals(reached)
                        || aliases.stream()
                                .anyMatch(
                                        pair ->
                                                pair.getKey().equals(instance)
                                                        && pair.getValue().equals(reached)));
    }

    private static @org.jspecify.annotations.Nullable String host(final String address) {
        try {
            final String host = URI.create(address).getHost();
            return host == null ? null : host.toLowerCase(java.util.Locale.ROOT);
        } catch (final IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean permittedApi(final String api) {
        final URI uri;
        try {
            uri = URI.create(api);
        } catch (final IllegalArgumentException ex) {
            return false;
        }
        // A host is required for https too: "https:forge.example" names none to trust.
        return ("https".equals(uri.getScheme()) && uri.getHost() != null)
                || ("http".equals(uri.getScheme())
                        && uri.getUserInfo() == null
                        && ("127.0.0.1".equals(uri.getHost())
                                || "[::1]".equals(uri.getHost())
                                || "localhost".equalsIgnoreCase(uri.getHost())));
    }
}
