package org.fuin.porelo.runtime;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Porelo's one {@code commit-msg} hook in a task, and the command it runs for the task's agent.
 *
 * <p>An agent that wrote its own hook and set {@code core.hooksPath} for it took the place of every
 * other hook, Porelo's among them. So the hook is Porelo's, written where only root writes, and
 * named once in the image's system git configuration; what differs between agents is the command it
 * runs, which the agent's definition names and which prints the trailer lines its commits carry.
 *
 * <p>The command's words are written one per line into a file of their own and read back into an
 * argument vector, so the hook runs them as given: no shell of the hook's ever reads them as a
 * script.
 */
public final class CommitHook {

    /** The directory {@code core.hooksPath} names, holding the hook alone. */
    public static final String DIRECTORY = "/etc/porelo/git-hooks";

    /** The hook itself. */
    public static final String HOOK = DIRECTORY + "/commit-msg";

    /** The agent's trailer command, one word a line; absent when its agent names none. */
    public static final String TRAILER_COMMAND = "/etc/porelo/commit-trailer";

    /** A trailer line as the hook takes it: a key, a colon and a space, and a value on one line. */
    static final String TRAILER_LINE = "^[A-Za-z0-9][A-Za-z0-9-]*: [^[:cntrl:]]+$";

    private CommitHook() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the image lines, run as root, that install the hook and the agent's command.
     *
     * @param trailerArguments The command the agent's definition names, or {@code null} when it
     *     names none: then the hook runs no command and only removes {@code Co-Authored-By} lines.
     * @return Containerfile lines.
     */
    public static List<String> layer(@Nullable List<String> trailerArguments) {
        final List<String> lines = new ArrayList<>();
        lines.add(
                "# Porelo's one commit-msg hook, named in the system git configuration, and the command");
        lines.add(
                "# it runs for this agent to print the trailer lines its commits carry. Root's, so the");
        lines.add("# agent changes neither.");
        lines.add("RUN mkdir -p " + DIRECTORY + " \\");
        lines.add("    && printf '%s\\n' \\");
        for (final String line : script(TRAILER_COMMAND).split("\n")) {
            lines.add("        " + ShellWords.quote(List.of(line)) + " \\");
        }
        lines.add("        > " + HOOK + " \\");
        lines.add("    && chmod 0755 " + DIRECTORY + " " + HOOK + " \\");
        lines.add("    && rm -f " + TRAILER_COMMAND + " \\");
        if (trailerArguments != null) {
            lines.add("    && " + writeArguments(trailerArguments, TRAILER_COMMAND) + " \\");
            lines.add("    && chmod 0644 " + TRAILER_COMMAND + " \\");
        }
        lines.add("    && git config --system core.hooksPath " + DIRECTORY);
        return List.copyOf(lines);
    }

    /**
     * Returns the shell command that writes a command's words into a file, one a line.
     *
     * @param arguments The words, none holding a control character.
     * @param file Where they go.
     * @return One shell command.
     * @throws IllegalArgumentException If the list is empty or a word holds a control character,
     *     which one line could not carry.
     */
    static String writeArguments(List<String> arguments, String file) {
        if (arguments.isEmpty()) {
            throw new IllegalArgumentException("A trailer command needs at least one word");
        }
        for (final String argument : arguments) {
            if (argument.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
                throw new IllegalArgumentException(
                        "A trailer command's word holds a control character");
            }
        }
        return "printf '%s\\n' " + ShellWords.quote(arguments) + " > " + file;
    }

    /** How long the agent's command may take before the commit is refused, in seconds. */
    static final int SECONDS = 30;

    /**
     * Returns the hook's script.
     *
     * <p>git runs it with the message file's path and the repository's top directory as its working
     * directory, before its own cleanup of the message. As root it does nothing: root's commits in
     * a task are Porelo's own, and neither the agent's command, in a file the agent may write, nor
     * a rewrite of the agent's repository runs as root. It leaves an empty message alone, as git
     * aborts that commit anyway: one of only blank lines when git edits nothing - it says so with
     * {@code GIT_EDITOR=:}, and keeps a line such as {@code #123} - and one of only blank and
     * comment lines after an editor, whose comments git strips after this hook ran; a trailer added
     * to that was all that was left, and git committed it. Otherwise it runs the agent's command
     * within {@value #SECONDS} seconds, with the commit's environment and the message file's path
     * as its last argument, and applies each line it prints with {@code git interpret-trailers
     * --if-exists replace --no-divider}. A command that fails or outlasts its time, an unreadable
     * or empty command file, a line that is no {@code Key: value}, and a key of Porelo's own
     * ({@code Porelo-}) refuse the commit. Every {@code Co-Authored-By} line goes, whoever wrote
     * it.
     *
     * @param trailerCommand The file holding the agent's command, one word a line.
     * @return The script.
     */
    static String script(String trailerCommand) {
        return String.join(
                "\n",
                "#!/bin/sh",
                "# Porelo's commit-msg hook: the trailer lines of the agent's command, no Co-Authored-By.",
                "set -u",
                "[ \"$(id -u)\" -ne 0 ] || exit 0",
                "refuse() { echo \"porelo: $*, so the commit is refused\" >&2; exit 1; }",
                "msg=$1",
                "case $msg in /*) ;; *) msg=$(pwd)/$msg ;; esac",
                "top=$(git rev-parse --show-toplevel) || exit 1",
                "cd \"$top\" || exit 1",
                "if [ \"${GIT_EDITOR:-}\" = : ]; then",
                "    grep -q '[^[:space:]]' \"$msg\" || exit 0",
                "else",
                "    [ -n \"$(git stripspace --strip-comments < \"$msg\")\" ] || exit 0",
                "fi",
                "if [ -e " + trailerCommand + " ]; then",
                "    [ -r "
                        + trailerCommand
                        + " ] || refuse \"cannot read "
                        + trailerCommand
                        + "\"",
                "    set --",
                "    while IFS= read -r word || [ -n \"$word\" ]; do set -- \"$@\" \"$word\"; done < "
                        + trailerCommand
                        + " || refuse \"cannot read "
                        + trailerCommand
                        + "\"",
                "    [ $# -gt 0 ] || refuse \"" + trailerCommand + " names no command\"",
                "    command -v timeout > /dev/null || refuse \"this image has no timeout\"",
                "    out=$(mktemp) || exit 1",
                "    trap 'rm -f \"$out\"' EXIT",
                "    bound=" + SECONDS,
                "    timeout \"$bound\" \"$@\" \"$msg\" < /dev/null > \"$out\"",
                "    code=$?",
                "    [ $code -ne 124 ] || refuse \"the agent's trailer command did not finish within"
                        + " $bound seconds\"",
                "    [ $code -eq 0 ] || refuse \"the agent's trailer command exited $code\"",
                "    if grep -q -v -E '" + TRAILER_LINE + "' \"$out\"; then",
                "        grep -v -E '" + TRAILER_LINE + "' \"$out\" | sed 's/^/porelo:   /' >&2",
                "        refuse \"the agent's trailer command printed a line that is no 'Key: value'\"",
                "    fi",
                "    if grep -q -i '^porelo-' \"$out\"; then",
                "        grep -i '^porelo-' \"$out\" | sed 's/^/porelo:   /' >&2",
                "        refuse \"the agent's trailer command printed a trailer of Porelo's own\"",
                "    fi",
                "    while IFS= read -r line || [ -n \"$line\" ]; do",
                "        git interpret-trailers --in-place --no-divider --if-exists replace"
                        + " --trailer \"$line\" \"$msg\" || exit 1",
                "    done < \"$out\"",
                "fi",
                "if grep -q -i '^co-authored-by:' \"$msg\"; then",
                "    kept=$(mktemp) || exit 1",
                "    grep -v -i '^co-authored-by:' \"$msg\" > \"$kept\"",
                "    cat \"$kept\" > \"$msg\"; rm -f \"$kept\"",
                "fi",
                "exit 0");
    }
}
