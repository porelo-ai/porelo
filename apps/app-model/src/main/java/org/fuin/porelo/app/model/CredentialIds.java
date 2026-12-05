package org.fuin.porelo.app.model;

import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Names a credential the person did not name: the one place its id is made. */
public final class CredentialIds {

    private CredentialIds() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * The id {@code <login>-<host>}, with a number where it repeats; from the host alone without a
     * login.
     *
     * @param login The login the credential acts as, or {@code null} where none is known.
     * @param host The instance's host.
     * @param used The ids that exist.
     * @return An id that matches {@code [a-z][a-z0-9-]{0,62}} and is not among {@code used}.
     */
    public static String fresh(
            final @Nullable String login, final String host, final Set<String> used) {
        final String base = part((login == null ? "" : login + "-") + host);
        String id = base;
        for (int number = 2; used.contains(id); number++) {
            final String suffix = "-" + number;
            id = base.substring(0, Math.min(base.length(), 63 - suffix.length())) + suffix;
        }
        return id;
    }

    private static String part(final String text) {
        String id =
                text.toLowerCase(Locale.ROOT)
                        .replaceAll("[^a-z0-9]+", "-")
                        .replaceAll("^-+|-+$", "");
        if (id.isEmpty() || !Character.isLetter(id.charAt(0))) {
            id = "h-" + id;
        }
        id = id.length() > 56 ? id.substring(0, 56).replaceAll("-+$", "") : id;
        return id;
    }
}
