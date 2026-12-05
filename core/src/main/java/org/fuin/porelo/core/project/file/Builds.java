package org.fuin.porelo.core.project.file;

import org.jspecify.annotations.Nullable;

/**
 * The {@code builds} section: how an {@code online} project's tasks learn what the build of their
 * own push did.
 *
 * @param adapter The adapter that reads the builds, by the name {@code porelo forge list} shows
 *     ({@code adapter}), required.
 * @param address The forge instance's {@code https://host[:port]/} address ({@code address}),
 *     required.
 * @param api The forge API's address ({@code api}).
 * @param logs {@code failure} or {@code all} ({@code logs}).
 * @param credential The id of the credential that reads the builds, where a person settled the
 *     choice ({@code credential}).
 */
public record Builds(
        @Nullable String adapter,
        @Nullable String address,
        @Nullable String api,
        @Nullable String logs,
        @Nullable String credential) {}
