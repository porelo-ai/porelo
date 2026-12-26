package org.fuin.porelo.wire;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Who may write a file or folder of a Mac, by its owner, its mode and its access list. */
final class MacAccess implements ProgramWriters.Access {

    /** Asks the system one short question. */
    @FunctionalInterface
    interface Ask {
        String answer(List<String> command) throws IOException;
    }

    private static final Path APPLICATIONS = Path.of("/Applications");

    /** The group {@code admin}, the same on every Mac. */
    private static final int ADMIN = 80;

    private static final int GROUP_WRITES = 0020;

    private static final int OTHERS_WRITE = 0002;

    private static final Duration LIMIT = Duration.ofSeconds(10);

    /** An entry of an access list as {@code ls -e} writes it below the file's line. */
    private static final Pattern ENTRY = Pattern.compile("\\s*\\d+: (.*) allow (.*)");

    /** Every right that changes a file, a folder, what lies in it or who may. */
    private static final Pattern WRITING =
            Pattern.compile(
                    "\\b(?:write|append|delete|add_file|add_subdirectory|delete_child|writeattr"
                            + "|writeextattr|writesecurity|chown)\\b");

    private final Ask ask;

    private final long own;

    MacAccess(final Ask ask) throws IOException {
        this.ask = ask;
        this.own = number(ask.answer(List.of("/usr/bin/id", "-u")).strip());
    }

    static MacAccess here() throws IOException {
        return new MacAccess(MacAccess::asked);
    }

    @Override
    public @Nullable String fault(final Path step, final ProgramWriters.Place place)
            throws IOException {
        final Map<String, Object> read =
                Files.readAttributes(step, "unix:uid,gid,mode", LinkOption.NOFOLLOW_LINKS);
        final String fault =
                fault(
                        step,
                        Integer.toUnsignedLong(value(read, "uid")),
                        value(read, "gid"),
                        value(read, "mode"));
        return fault != null ? fault : listed(step);
    }

    /** Judges an owner and a mode. */
    @Nullable String fault(final Path step, final long uid, final int gid, final int mode)
            throws IOException {
        if (uid != 0 && uid != own && !administrator(uid)) {
            return "it belongs to the account with the number " + uid;
        }
        if ((mode & OTHERS_WRITE) != 0) {
            return "every account may write it";
        }
        // As macOS sets it up; an administrator is no stranger.
        final boolean applications = step.equals(APPLICATIONS) && gid == ADMIN;
        return (mode & GROUP_WRITES) != 0 && !applications ? "its group may write it" : null;
    }

    private boolean administrator(final long uid) throws IOException {
        return List.of(
                        ask.answer(List.of("/usr/bin/id", "-G", Long.toString(uid)))
                                .strip()
                                .split("\\s+"))
                .contains(Integer.toString(ADMIN));
    }

    /** Looks at the access list, which adds to the mode and which Java does not read there. */
    private @Nullable String listed(final Path step) throws IOException {
        final List<String> lines =
                ask.answer(List.of("/bin/ls", "-lde", step.toString())).lines().toList();
        if (lines.isEmpty()) {
            throw new IOException("ls says nothing of it");
        }
        for (final String line : lines.subList(1, lines.size())) {
            final Matcher entry = ENTRY.matcher(line);
            if (entry.matches()
                    && WRITING.matcher(entry.group(2)).find()
                    && !entry.group(2).contains("only_inherit")) {
                return "its access list lets " + entry.group(1) + " write it";
            }
        }
        return null;
    }

    /** Whether the access list of a file or folder lets nobody in past its mode. */
    static boolean letsNobodyIn(final Path path, final Ask ask) throws IOException {
        final List<String> lines =
                ask.answer(List.of("/bin/ls", "-lde", path.toString())).lines().toList();
        if (lines.isEmpty()) {
            throw new IOException("ls says nothing of " + path);
        }
        return lines.stream().skip(1).noneMatch(line -> ENTRY.matcher(line).matches());
    }

    private static int value(final Map<String, Object> read, final String name) throws IOException {
        if (read.get(name) instanceof Integer number) {
            return number;
        }
        throw new IOException("its " + name + " is not told");
    }

    private static long number(final String said) throws IOException {
        try {
            return Long.parseLong(said);
        } catch (NumberFormatException ex) {
            throw new IOException("id names this account with no number", ex);
        }
    }

    /** Asks a program of the system, for a moment at most. */
    static String asked(final List<String> command) throws IOException {
        return asked(command, LIMIT);
    }

    /** Takes how long the program may take, for a test; one still running then is ended. */
    static String asked(final List<String> command, final Duration limit) throws IOException {
        final ProcessBuilder builder =
                new ProcessBuilder(command)
                        .redirectInput(HostSystem.current().nullDevice())
                        .redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        builder.environment().put("LC_ALL", "C");
        final Process process = builder.start();
        // The read below ends with the program's output, so the program has to end in time.
        process.onExit()
                .orTimeout(limit.toMillis(), TimeUnit.MILLISECONDS)
                .whenComplete(
                        (ended, late) -> {
                            if (late != null) {
                                process.destroyForcibly();
                            }
                        });
        try {
            final String said =
                    new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS)
                    || process.exitValue() != 0) {
                throw new IOException(command.getFirst() + " gave no answer");
            }
            return said;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException(command.getFirst() + " was not waited for", ex);
        } finally {
            process.destroyForcibly();
        }
    }
}
