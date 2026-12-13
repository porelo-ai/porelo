package org.fuin.porelo.app.vault;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** A safe gathered-transfer refusal, never carrying a credential. */
public final class HostGatherRefusal extends RuntimeException {
    public enum Kind {
        HOST,
        VAULT_SHUT,
        MISSING_CENTRAL_TOKEN,
        CENTRAL_TOKEN_REFUSED,
        NOTHING_TO_PUSH,
        HOST_TOKEN,
        PUSH,
        CANCELLED
    }

    /**
     * How a shut vault is opened, chosen where the push finds it shut: each route with its word on
     * the wire and the command that opens it.
     */
    public enum Unlock {
        /** There is no vault yet. */
        INIT("init", List.of("porelo", "vault", "init")),
        /** The vault opens with its passphrase. */
        PASSPHRASE("passphrase", List.of("porelo", "vault", "unlock")),
        /** A host vault, opened from the person's own computer; the client fills in the host. */
        HOST("host", List.of("porelo", "host", "unlock", "<host>")),
        /** The vault opens only with an enrolled device, through no command. */
        DEVICE("device", List.of());

        private final String word;
        private final List<String> command;

        Unlock(final String word, final List<String> command) {
            this.word = word;
            this.command = command;
        }

        /**
         * Returns the route's word, as the contract's {@code unlock} carries it.
         *
         * @return For example {@code passphrase}.
         */
        public String word() {
            return word;
        }

        /**
         * Returns the command that opens the vault this way.
         *
         * @return The command, empty for the enrolled device's flow.
         */
        public List<String> command() {
            return command;
        }
    }

    private final int code;
    private final Kind kind;
    private final java.util.Map<String, Object> details;
    private final @Nullable Unlock unlock;

    /** Public for {@code app.project}, which uses it from its own package. */
    public HostGatherRefusal(int code, String message) {
        this(Kind.HOST, code, message, java.util.Map.of());
    }

    /**
     * Makes a refusal of any kind but a shut vault, which {@link #vaultShut} makes.
     *
     * @param kind What refused.
     * @param code The host command's exit code for it.
     * @param message The words, for the command line.
     * @param details What the refusal names.
     * @throws IllegalArgumentException For a shut vault, whose unlock route this does not name.
     */
    public HostGatherRefusal(
            Kind kind, int code, String message, java.util.Map<String, Object> details) {
        this(kind, code, message, details, null);
    }

    private HostGatherRefusal(
            final Kind kind,
            final int code,
            final String message,
            final java.util.Map<String, Object> details,
            final @Nullable Unlock unlock) {
        super(message);
        if ((kind == Kind.VAULT_SHUT) != (unlock != null)) {
            throw new IllegalArgumentException(
                    "a shut vault's refusal, and only it, names its unlock route");
        }
        this.code = code;
        this.kind = kind;
        this.details = java.util.Map.copyOf(details);
        this.unlock = unlock;
    }

    /**
     * Refuses a push because the vault is shut, naming how to open it.
     *
     * @param code The host command's exit code.
     * @param message The words, for the command line.
     * @param unlock How the vault is opened, as the push chose it.
     * @return The refusal.
     */
    public static HostGatherRefusal vaultShut(
            final int code, final String message, final Unlock unlock) {
        return new HostGatherRefusal(Kind.VAULT_SHUT, code, message, java.util.Map.of(), unlock);
    }

    /**
     * Returns how the shut vault is opened.
     *
     * @return The route, set exactly for {@link Kind#VAULT_SHUT}.
     */
    public @Nullable Unlock unlock() {
        return unlock;
    }

    public Kind kind() {
        return kind;
    }

    public java.util.Map<String, Object> details() {
        return details;
    }

    public static HostGatherRefusal host(String reason, int code, String message) {
        return new HostGatherRefusal(Kind.HOST, code, message, java.util.Map.of("reason", reason));
    }

    /** Public for {@code app.project}, which uses it from its own package. */
    public HostGatherRefusal withDetails(java.util.Map<String, Object> extra) {
        final var values = new java.util.LinkedHashMap<String, Object>(details);
        values.putAll(extra);
        return new HostGatherRefusal(kind, code, String.valueOf(getMessage()), values, unlock);
    }

    /** The same refusal with each token, and its Basic form, taken out of the message. */
    public HostGatherRefusal redacted(char[] first, char[] second) {
        return new HostGatherRefusal(
                kind, code, redact(String.valueOf(getMessage()), first, second), details, unlock);
    }

    /** The text with each token, its Basic form and control characters taken out. */
    public static String redact(String text, char[] first, char[] second) {
        String safe = text;
        for (char[] token : java.util.List.of(first, second))
            if (token.length > 0) {
                final String encoded = basic(token);
                safe =
                        safe.replace("Authorization: Basic " + encoded, "<redacted>")
                                .replace(encoded, "<redacted>")
                                .replace(new String(token), "<redacted>");
            }
        return safe.replaceAll("[\\p{Cntrl}&&[^\n\t]]", "?");
    }

    /** The Basic credential Git's header carries for a token. */
    public static String basic(char[] token) {
        final byte[] bytes =
                ("x-access-token:" + new String(token))
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try {
            return java.util.Base64.getEncoder().encodeToString(bytes);
        } finally {
            java.util.Arrays.fill(bytes, (byte) 0);
        }
    }

    public int code() {
        return code;
    }
}
