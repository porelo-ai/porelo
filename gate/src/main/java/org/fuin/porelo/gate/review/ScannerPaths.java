package org.fuin.porelo.gate.review;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;

/** Maps logical report locations without opening a file or following a report-selected link. */
public final class ScannerPaths {
    private ScannerPaths() {}

    /**
     * Returns a logical repository-relative path, only under the verified root.
     *
     * @param given The report URI or absolute local path.
     * @param root The canonical host-selected root.
     * @return A relative path, or empty when mapping would be ambiguous or outside the root.
     */
    public static Optional<String> relative(String given, Path root) {
        try {
            if (given.length() > 2048
                    || given.contains("\\")
                    || given.startsWith("//")
                    || CommentFields.lineCharacterRule(given) != null) {
                return Optional.empty();
            }
            final URI uri = URI.create(given);
            if (uri.getRawAuthority() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || uri.getScheme() != null && !"file".equals(uri.getScheme())) {
                return Optional.empty();
            }
            final String raw = uri.getRawPath();
            if (raw == null || raw.isEmpty()) {
                return Optional.empty();
            }
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            for (int i = 0; i < raw.length(); ) {
                if (raw.charAt(i) == '%') {
                    if (i + 2 >= raw.length()) {
                        return Optional.empty();
                    }
                    final int value = Integer.parseInt(raw.substring(i + 1, i + 3), 16);
                    if (value == '/' || value == '\\' || value == '%') {
                        return Optional.empty();
                    }
                    bytes.write(value);
                    i += 3;
                } else {
                    final int point = raw.codePointAt(i);
                    bytes.writeBytes(
                            new String(Character.toChars(point)).getBytes(StandardCharsets.UTF_8));
                    i += Character.charCount(point);
                }
            }
            final String decoded =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes.toByteArray()))
                            .toString();
            if (CommentFields.lineCharacterRule(decoded) != null) {
                return Optional.empty();
            }
            final boolean absolute = decoded.startsWith("/");
            if (uri.getScheme() != null && !absolute) {
                return Optional.empty();
            }
            final String components = absolute ? decoded.substring(1) : decoded;
            for (final String part : components.split("/", -1)) {
                if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                    return Optional.empty();
                }
            }
            final Path path = Path.of(decoded);
            if (absolute && (!path.startsWith(root) || path.equals(root))) {
                return Optional.empty();
            }
            return Optional.of(absolute ? root.relativize(path).toString() : decoded);
        } catch (java.nio.charset.CharacterCodingException | IllegalArgumentException ex) {
            return Optional.empty();
        }
    }
}
