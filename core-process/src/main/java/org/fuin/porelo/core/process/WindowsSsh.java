package org.fuin.porelo.core.process;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

/**
 * The ssh programs Windows brings, by their whole path: only these reach the agent of Windows, and
 * one of the same name that is found first on the path does not.
 */
public final class WindowsSsh {

    private WindowsSsh() {}

    /**
     * Returns one of the programs.
     *
     * @param name Its name, such as {@code ssh}.
     * @return Its path, with slashes that a shell and git's settings leave as they are.
     */
    public static String program(final String name) {
        return program(name, System.getenv("SystemRoot"));
    }

    /**
     * Returns one of the programs from the system folder Windows itself names, for one that asks a
     * passphrase: no variable of the environment chooses it.
     *
     * @param name Its name, such as {@code ssh-keygen}.
     * @return Its path, with slashes that a shell and git's settings leave as they are.
     * @throws IOException If Windows does not name the folder.
     */
    public static String ofSystem(final String name) throws IOException {
        return WindowsFolders.system()
                .resolve("OpenSSH")
                .resolve(name + ".exe")
                .toString()
                .replace('\\', '/');
    }

    /**
     * Returns one of the programs git brings for itself on Windows: with Windows' own {@code
     * ssh-keygen} git finds no signature right.
     *
     * @param name Its name, such as {@code ssh-keygen}.
     * @param programs What {@code git --exec-path} answers.
     * @return Its path; one beside git's own programs where git brings none, which does not start.
     */
    public static String ofGit(final String name, final String programs) {
        final Path folder = Path.of(programs);
        for (Path step = folder; step != null; step = step.getParent()) {
            final Path found = step.resolve("usr").resolve("bin").resolve(name + ".exe");
            if (Files.isRegularFile(found)) {
                return found.toString().replace('\\', '/');
            }
        }
        return folder.resolve(name + ".exe").toString().replace('\\', '/');
    }

    /** Takes the folder Windows lies in, for a test. */
    static String program(final String name, final @Nullable String root) {
        return (root == null || root.isBlank() ? "C:\\Windows" : root).replace('\\', '/')
                + "/System32/OpenSSH/"
                + name
                + ".exe";
    }
}
