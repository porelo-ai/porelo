package org.fuin.porelo.app.vault;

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

    private final int code;
    private final Kind kind;
    private final java.util.Map<String, Object> details;

    /** Public for {@code app.project}, which uses it from its own package. */
    public HostGatherRefusal(int code, String message) {
        this(Kind.HOST, code, message, java.util.Map.of());
    }

    public HostGatherRefusal(
            Kind kind, int code, String message, java.util.Map<String, Object> details) {
        super(message);
        this.code = code;
        this.kind = kind;
        this.details = java.util.Map.copyOf(details);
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
        return new HostGatherRefusal(kind, code, String.valueOf(getMessage()), values);
    }

    /** The same refusal with each token, and its Basic form, taken out of the message. */
    public HostGatherRefusal redacted(char[] first, char[] second) {
        return new HostGatherRefusal(
                kind, code, redact(String.valueOf(getMessage()), first, second), details);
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
