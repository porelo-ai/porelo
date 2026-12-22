package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

/** A stand-in filter adapter: it describes the filter service and does nothing else. */
public final class FilterFixture {

    /** The name tests give a filter program where only a file name is needed. */
    public static final String NAME = "a-message-filter";

    /** A describe of a filter that follows contract version 1 with all its functions. */
    public static final String DESCRIBE =
            "{\"adapter\":\"%s\",\"services\":[{\"name\":\"filter\",\"contract\":\"Filter\","
                    + "\"version\":\"1.0\",\"functions\":[\"mailbox\",\"inbound\",\"screen\"],"
                    + "\"credentialKinds\":[]}]}";

    /**
     * Installs a stand-in filter among an account's adapters.
     *
     * @param adaptersRoot The {@code adapters} directory.
     * @param name The adapter's name.
     * @return The adapter's file.
     */
    public static Path install(final Path adaptersRoot, final String name) throws IOException {
        final Path file = org.fuin.porelo.testing.Adapters.file(adaptersRoot, name);
        Files.writeString(
                file,
                "#!/bin/sh\ncase \" $* \" in *\" describe \"*) cat <<'EOF'\n"
                        + DESCRIBE.formatted(name)
                        + "\nEOF\nexit 0;; esac\nexit 0\n");
        return Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
    }

    /**
     * Installs a stand-in filter that answers {@code --screen}: a file holding {@code BAD} is
     * {@code REJECTED}, any other {@code ACCEPTED}, and its exit code is 1 when one was rejected,
     * else the given one.
     *
     * @param adaptersRoot The {@code adapters} directory.
     * @param name The adapter's name.
     * @param exitWhenAccepted The exit code when nothing was rejected.
     * @return The adapter's file.
     */
    public static Path installScreening(
            final Path adaptersRoot, final String name, final int exitWhenAccepted)
            throws IOException {
        final Path file = org.fuin.porelo.testing.Adapters.file(adaptersRoot, name);
        Files.writeString(
                file,
                "#!/bin/sh\ncase \" $* \" in *\" describe \"*) cat <<'EOF'\n"
                        + DESCRIBE.formatted(name)
                        + "\nEOF\nexit 0;; esac\nrc="
                        + exitWhenAccepted
                        + "\nwhile [ $# -gt 0 ]; do\n  if [ \"$1\" = --screen ]; then\n"
                        + "    n=$(basename \"$2\")\n"
                        + "    if grep -q BAD \"$2\"; then printf '%s\\tREJECTED\\t1\\n' \"$n\"; rc=1;\n"
                        + "    else printf '%s\\tACCEPTED\\n' \"$n\"; fi\n    shift\n  fi\n"
                        + "  shift\ndone\nexit $rc\n");
        return Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
    }

    private FilterFixture() {}
}
