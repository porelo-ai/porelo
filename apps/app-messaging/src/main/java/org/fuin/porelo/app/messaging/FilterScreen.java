package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.fuin.porelo.app.base.HelperEnvironment;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.LimitFactors;

/**
 * Has the message filter screen files given to a task, through its {@code screen} function.
 *
 * <p>Each file's text is written to a staging directory of its own (mode 0700, fresh per call)
 * under the file's given name, and the filter is called once with {@code --screen <dir>/<name>} per
 * file. It answers one line per argument, in the order given, starting in column 0: {@code
 * <name>\tACCEPTED} or {@code <name>\tREJECTED\t<n>}, where a name a rule matched may show as
 * {@code sha256-<12 hex>}. Lines that start with a blank are findings and are never read. Exit 0
 * means all accepted, 1 at least one refused, any other code a failure.
 *
 * <p><strong>Fail closed.</strong> Anything else - another exit code, a missing, doubled or foreign
 * verdict line, a REJECTED line beside exit 0, none beside exit 1 - is a {@link Failed}, so a start
 * is stopped rather than run on files nobody screened.
 */
public final class FilterScreen {

    /** The most files one call screens. */
    public static final int MOST_FILES = 16;

    private static final Pattern HASHED = Pattern.compile("sha256-[0-9a-f]{12}");

    private static final Pattern PLAIN_NAME =
            Pattern.compile("[^/\\p{Cntrl}\\\\][^/\\p{Cntrl}\\\\]*");

    /**
     * What the filter decided.
     *
     * @param rejected The given names it refused, in the order given; empty when all were accepted.
     */
    public record Result(List<String> rejected) {

        /**
         * Tells whether every file was accepted.
         *
         * @return Whether none was refused.
         */
        public boolean accepted() {
            return rejected.isEmpty();
        }
    }

    /** The screening could not be done or its answer cannot be trusted. */
    public static final class Failed extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor.
         *
         * @param message What went wrong, without any file's content.
         */
        public Failed(final String message) {
            super(message);
        }
    }

    private FilterScreen() {}

    /**
     * Screens the files.
     *
     * @param runner How commands are run.
     * @param filter The filter's executable.
     * @param limits The factors of the account that runs the filter.
     * @param files Each file's given name and its text, at most {@link #MOST_FILES}.
     * @param staging A directory the staging directory is made in.
     * @return The names refused, none when all were accepted.
     * @throws Failed When anything cannot be trusted.
     */
    public static Result screen(
            final CommandRunner runner,
            final Path filter,
            final LimitFactors limits,
            final Map<String, String> files,
            final Path staging) {
        if (files.size() > MOST_FILES) {
            throw new Failed("more than " + MOST_FILES + " files to screen");
        }
        if (files.isEmpty()) {
            return new Result(List.of());
        }
        final List<String> names = List.copyOf(files.keySet());
        for (final String name : names) {
            if (!PLAIN_NAME.matcher(name).matches() || ".".equals(name) || "..".equals(name)) {
                throw new Failed("a given file's name is no plain file name");
            }
        }
        final Path directory;
        try {
            directory =
                    Files.createTempDirectory(
                            staging,
                            "screen-",
                            PosixFilePermissions.asFileAttribute(
                                    PosixFilePermissions.fromString("rwx------")));
        } catch (final IOException ex) {
            throw new Failed("no staging directory: " + ex.getMessage());
        }
        try {
            final List<String> command = new ArrayList<>();
            command.add(filter.toString());
            command.add(LimitFactors.OPTION);
            command.add(limits.line());
            for (final String name : names) {
                final Path file = directory.resolve(name);
                Files.writeString(
                        file,
                        files.get(name),
                        StandardCharsets.UTF_8,
                        java.nio.file.StandardOpenOption.CREATE_NEW,
                        java.nio.file.StandardOpenOption.WRITE);
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
                command.add("--screen");
                command.add(file.toString());
            }
            final CommandResult result;
            try {
                result =
                        runner.run(
                                HelperEnvironment.chosen(
                                        Command.of(
                                                org.fuin.porelo.wire.NoNewPrivileges.around(
                                                        command))));
            } catch (final RuntimeException ex) {
                throw new Failed("the message filter could not be run: " + ex.getMessage());
            }
            return decided(names, result.exitCode(), result.standardOutput());
        } catch (final IOException ex) {
            throw new Failed("a file could not be staged: " + ex.getMessage());
        } finally {
            remove(directory);
        }
    }

    /**
     * Reads the filter's answer against the names it was given.
     *
     * @param names The given names, in the order passed.
     * @param exitCode The filter's exit code.
     * @param output The filter's standard output.
     * @return The names refused.
     * @throws Failed When the answer cannot be trusted.
     */
    static Result decided(final List<String> names, final int exitCode, final String output) {
        if (exitCode != MessageFiltering.ALL_ACCEPTED
                && exitCode != MessageFiltering.SOMETHING_REFUSED) {
            throw new Failed("the message filter stopped with " + exitCode);
        }
        final List<String> verdicts = new ArrayList<>();
        for (final String line : output.split("\n", -1)) {
            if (!line.isEmpty() && line.charAt(0) != ' ' && line.charAt(0) != '\t') {
                verdicts.add(stripCarriage(line));
            }
        }
        if (verdicts.size() != names.size()) {
            throw new Failed(
                    "the message filter gave "
                            + verdicts.size()
                            + " verdicts for "
                            + names.size()
                            + " files");
        }
        final List<String> rejected = new ArrayList<>();
        for (int at = 0; at < names.size(); at++) {
            final String[] fields = verdicts.get(at).split("\t", -1);
            final boolean accepted = fields.length == 2 && "ACCEPTED".equals(fields[1]);
            final boolean refused =
                    fields.length == 3
                            && "REJECTED".equals(fields[1])
                            && fields[2].matches("[1-9][0-9]{0,8}");
            if (!accepted && !refused) {
                throw new Failed("the message filter's verdict " + (at + 1) + " is not one");
            }
            final String shown = fields[0];
            final boolean named =
                    shown.equals(names.get(at)) || (refused && HASHED.matcher(shown).matches());
            if (!named) {
                throw new Failed(
                        "the message filter's verdict " + (at + 1) + " names another file");
            }
            if (refused) {
                rejected.add(names.get(at));
            }
        }
        if (exitCode == MessageFiltering.ALL_ACCEPTED && !rejected.isEmpty()) {
            throw new Failed("the message filter refused a file and still exited 0");
        }
        if (exitCode == MessageFiltering.SOMETHING_REFUSED && rejected.isEmpty()) {
            throw new Failed("the message filter exited 1 and refused no file");
        }
        return new Result(List.copyOf(rejected));
    }

    private static String stripCarriage(final String line) {
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }

    private static void remove(final Path directory) {
        try (var entries = Files.list(directory)) {
            for (final Path each : entries.toList()) {
                Files.deleteIfExists(each);
            }
            Files.deleteIfExists(directory);
        } catch (final IOException ex) {
            // Left behind in a directory only this account can enter; the next call makes its own.
        }
    }
}
