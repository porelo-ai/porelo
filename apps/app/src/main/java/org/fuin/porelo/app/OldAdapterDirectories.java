package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.AccountPaths;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.jspecify.annotations.Nullable;

/**
 * Finds the programs left in the directories adapters were looked for in before each had one of its
 * own - per kind, with a prefix in the name - and says, for each, the command that moves it.
 * Nothing is moved and nothing in them is used or run: the names are read, never the files.
 */
final class OldAdapterDirectories {

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{0,62}");

    /** An old per-kind directory and what its file names start with. */
    private record Old(String directory, String prefix) {}

    private static final List<Old> KINDS =
            List.of(
                    new Old("agents", "porelo-agent-"),
                    new Old("ecosystems", ""),
                    new Old("transports", "porelo-message-transport-"),
                    new Old("builds", ""));

    private OldAdapterDirectories() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Lists what is left in an old directory of this account or of the packages.
     *
     * @param paths The machine's locations.
     * @return Notes of kind, file and what to do, in the shape the doctor's notes have.
     */
    static List<String[]> left(final PoreloPaths paths) {
        final List<String[]> notes = new ArrayList<>();
        final Path account = paths.xdg().data();
        final Path accountAdapters = account.resolve("adapters");
        final Path packaged = AccountPaths.packaged(Path.of("/usr/libexec/porelo"));
        for (final Old kind : KINDS) {
            read(account.resolve(kind.directory()), kind, accountAdapters, "", notes);
            read(
                    packaged.resolve(kind.directory()),
                    kind,
                    paths.packagedAdapters(),
                    "sudo ",
                    notes);
        }
        read(account.resolve("agents.d"), null, accountAdapters, "", notes);
        read(
                AccountPaths.packaged(Path.of("/usr/share/porelo/agents.d")),
                null,
                paths.packagedAdapters(),
                "sudo ",
                notes);
        return notes;
    }

    private static void read(
            final Path directory,
            final @Nullable Old kind,
            final Path adapters,
            final String as,
            final List<String[]> notes) {
        if (!Files.isDirectory(directory)) {
            return;
        }
        final List<Path> entries;
        try (Stream<Path> listed = Files.list(directory)) {
            entries = listed.sorted().toList();
        } catch (IOException ex) {
            return;
        }
        for (final Path entry : entries) {
            final String file = String.valueOf(entry.getFileName());
            if (kind == null) {
                if (file.endsWith(".yaml") && Files.isRegularFile(entry)) {
                    final String name = file.substring(0, file.length() - ".yaml".length());
                    if (NAME.matcher(name).matches()) {
                        notes.add(
                                new String[] {
                                    "not used",
                                    entry.toString(),
                                    "an agent description in an old directory is not read; install"
                                            + " the agent's package for this version, or put its"
                                            + " program at "
                                            + adapters.resolve(name).resolve("adapter")
                                            + " and remove this file: "
                                            + as
                                            + "rm "
                                            + quoted(entry)
                                });
                    }
                }
                continue;
            }
            if (!Files.isRegularFile(entry) || !file.startsWith(kind.prefix())) {
                continue;
            }
            final String name = file.substring(kind.prefix().length());
            if (!NAME.matcher(name).matches()) {
                continue;
            }
            final Path target = adapters.resolve(name);
            notes.add(
                    new String[] {
                        "not used",
                        entry.toString(),
                        "an adapter is no longer looked for in "
                                + directory
                                + "; move it with: "
                                + as
                                + "mkdir -p -m 755 "
                                + quoted(target)
                                + " && "
                                + as
                                + "mv "
                                + quoted(entry)
                                + " "
                                + quoted(target.resolve("adapter"))
                    });
        }
    }

    static String quoted(final Path path) {
        return "'" + path.toString().replace("'", "'\\''") + "'";
    }
}
