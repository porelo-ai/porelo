package org.fuin.porelo.core.process;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The subcommands that may be recorded, by program. A word on no list is not recorded, since it may
 * as well be an argument.
 */
final class Subcommands {

    /**
     * What is known of one program.
     *
     * @param valued Its options before the subcommand whose value is the next argument.
     * @param words Its subcommands.
     * @param groups Its subcommands that have subcommands of their own.
     */
    private record Known(Set<String> valued, Set<String> words, Map<String, Set<String>> groups) {}

    private static final Map<String, Known> PROGRAMS =
            Map.of(
                    "podman",
                    new Known(
                            Set.of(
                                    "--cgroup-manager",
                                    "--connection",
                                    "--log-level",
                                    "--module",
                                    "--network-config-dir",
                                    "--root",
                                    "--runroot",
                                    "--runtime",
                                    "--storage-driver",
                                    "--storage-opt",
                                    "--url",
                                    "-c"),
                            Set.of(
                                    "attach", "build", "cp", "create", "diff", "exec", "images",
                                    "info", "inspect", "kill", "load", "logs", "port", "ps", "pull",
                                    "rename", "rm", "rmi", "run", "save", "start", "stats", "stop",
                                    "tag", "top", "unshare", "version", "wait"),
                            Map.of(
                                    "container", Set.of("exists", "inspect"),
                                    "image", Set.of("exists", "inspect", "prune"),
                                    "network", Set.of("create", "exists", "inspect", "ls", "rm"),
                                    "system", Set.of("migrate", "renumber"),
                                    "volume", Set.of("create", "exists", "inspect", "ls", "rm"))),
                    "git",
                    new Known(
                            Set.of(
                                    "-C",
                                    "-c",
                                    "--config-env",
                                    "--git-dir",
                                    "--namespace",
                                    "--work-tree"),
                            Set.of(
                                    "add",
                                    "archive",
                                    "branch",
                                    "cat-file",
                                    "check-ref-format",
                                    "checkout",
                                    "clone",
                                    "commit",
                                    "commit-tree",
                                    "config",
                                    "diff",
                                    "diff-tree",
                                    "fetch",
                                    "for-each-ref",
                                    "fsck",
                                    "gc",
                                    "hash-object",
                                    "index-pack",
                                    "init",
                                    "log",
                                    "ls-files",
                                    "ls-remote",
                                    "ls-tree",
                                    "merge",
                                    "merge-base",
                                    "merge-tree",
                                    "mktree",
                                    "push",
                                    "read-tree",
                                    "rebase",
                                    "remote",
                                    "reset",
                                    "rev-list",
                                    "rev-parse",
                                    "show",
                                    "show-ref",
                                    "status",
                                    "symbolic-ref",
                                    "tag",
                                    "update-index",
                                    "update-ref",
                                    "verify-commit",
                                    "verify-tag",
                                    "worktree",
                                    "write-tree"),
                            Map.of()),
                    "systemctl",
                    new Known(
                            Set.of("-H", "-M", "--host", "--machine"),
                            Set.of(
                                    "daemon-reload",
                                    "disable",
                                    "enable",
                                    "is-active",
                                    "is-enabled",
                                    "kill",
                                    "list-units",
                                    "reset-failed",
                                    "restart",
                                    "show",
                                    "start",
                                    "status",
                                    "stop"),
                            Map.of()),
                    "loginctl",
                    new Known(
                            Set.of(),
                            Set.of(
                                    "disable-linger",
                                    "enable-linger",
                                    "show-user",
                                    "terminate-user"),
                            Map.of()));

    private Subcommands() {}

    /**
     * Returns the subcommand a program is called with.
     *
     * @param program The program's file name.
     * @param arguments Its arguments.
     * @return The subcommand, of two words in a group, or {@code null} when it is on no list.
     */
    static @Nullable String of(final String program, final List<String> arguments) {
        final Known known = PROGRAMS.get(program);
        if (known == null) {
            return null;
        }
        final Iterator<String> rest = arguments.iterator();
        while (rest.hasNext()) {
            final String word = rest.next();
            if (known.valued().contains(word)) {
                if (rest.hasNext()) {
                    rest.next();
                }
            } else if (!word.startsWith("-")) {
                if (known.words().contains(word)) {
                    return word;
                }
                final Set<String> group = known.groups().get(word);
                final String second = group != null && rest.hasNext() ? rest.next() : "";
                return group != null && group.contains(second) ? word + " " + second : null;
            }
        }
        return null;
    }
}
