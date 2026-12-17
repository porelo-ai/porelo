package org.fuin.porelo.gate.review;

import java.net.URI;
import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;
import org.fuin.porelo.build.api.ReviewAddress;

/** Host-owned identity and root of an import; the application verifies its pin before use. */
public record ScannerTarget(Scanner scanner, String id, String repository, String head, Path root) {
    /** Refuses identities or paths that cannot be part of the fixed worker protocol. */
    public ScannerTarget {
        Objects.requireNonNull(scanner, "scanner");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(repository, "repository");
        Objects.requireNonNull(head, "head");
        Objects.requireNonNull(root, "root");
        if (!UUID.fromString(id).toString().equals(id)
                || UUID.fromString(id).version() != 4
                || !head.matches("[0-9a-f]{40}|[0-9a-f]{64}")
                || !root.isAbsolute()
                || !root.equals(root.normalize())
                || repository.length() > 2048
                || CommentFields.lineCharacterRule(repository) != null) {
            throw new IllegalArgumentException("invalid scanner target");
        }
        final URI uri = URI.create(repository);
        if (!(repository.startsWith("urn:porelo:repository:")
                        || ReviewAddress.origin(repository) != null)
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("invalid scanner repository");
        }
    }
}
