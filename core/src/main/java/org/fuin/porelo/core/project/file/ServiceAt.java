package org.fuin.porelo.core.project.file;

import org.jspecify.annotations.Nullable;

/**
 * The {@code git}, {@code reviews} or {@code issues} section: the adapter instance a project's
 * repositories are fetched and pushed at, their pull requests reviewed at, or its issues read from,
 * as it is written.
 *
 * @param adapter The adapter's name, as its describe gives it ({@code adapter}).
 * @param address The instance's address: scheme, host and port, ending in {@code /} ({@code
 *     address}).
 * @param credential The id of the credential that answers this service, where a person settled the
 *     choice ({@code credential}); only under {@code reviews} and {@code issues}.
 * @param comments The review comment policy, or null for the default extended policy.
 * @param scope The tracker's container the issues live in ({@code scope}); only under {@code
 *     issues}.
 * @param ciPaths The repository paths of CI definitions the project names ({@code ci_paths}); only
 *     under {@code reviews}; empty when none.
 */
public record ServiceAt(
        @Nullable String adapter,
        @Nullable String address,
        @Nullable String credential,
        @Nullable String comments,
        @Nullable String scope,
        java.util.List<String> ciPaths) {

    /**
     * Copies the list.
     *
     * @param adapter The adapter.
     * @param address The address.
     * @param credential The credential's id.
     * @param comments The comment policy.
     * @param scope The tracker's container.
     * @param ciPaths The CI paths.
     */
    public ServiceAt {
        ciPaths = java.util.List.copyOf(ciPaths);
    }

    /**
     * A section naming no CI path.
     *
     * @param adapter The adapter.
     * @param address The address.
     * @param credential The credential's id.
     * @param comments The comment policy.
     * @param scope The tracker's container.
     */
    public ServiceAt(
            final @Nullable String adapter,
            final @Nullable String address,
            final @Nullable String credential,
            final @Nullable String comments,
            final @Nullable String scope) {
        this(adapter, address, credential, comments, scope, java.util.List.of());
    }
}
