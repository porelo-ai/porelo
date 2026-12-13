package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code VaultClear} asks.
 *
 * @param vault The vault the caller means; {@code null} when the call named none, "" for one named
 *     by anything but a string.
 * @param dryRun Whether only to say what would be cleared.
 * @param force Whether to clear although tasks run.
 */
public record VaultClearRequest(
        @Nullable String vault, @Nullable Boolean dryRun, @Nullable Boolean force) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a dryRun or force that is not a boolean reads as {@code null}.
     */
    public static VaultClearRequest from(final Map<String, Object> fields) {
        return new VaultClearRequest(
                RequestFields.textIfSent(fields, "vault"),
                RequestFields.optionalFlag(fields, "dryRun"),
                RequestFields.optionalFlag(fields, "force"));
    }

    /**
     * Whether the call only asks what would be cleared.
     *
     * @return True only for a dryRun sent as {@code true}.
     */
    public boolean dry() {
        return Boolean.TRUE.equals(dryRun);
    }

    /**
     * Whether the call clears although tasks run.
     *
     * @return True only for a force sent as {@code true}.
     */
    public boolean forced() {
        return Boolean.TRUE.equals(force);
    }
}
